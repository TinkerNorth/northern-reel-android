// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.sources

import android.content.Context
import com.tinkernorth.trivia.core.jellyfin.DiscoveredJellyfinServer
import com.tinkernorth.trivia.core.jellyfin.JellyfinClient
import com.tinkernorth.trivia.core.jellyfin.JellyfinServerConfig
import com.tinkernorth.trivia.core.sources.DEFAULT_MOVIE_PAGE_SIZE
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.MoviePage
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceMoviesState
import com.tinkernorth.trivia.core.sources.SourcePageError
import com.tinkernorth.trivia.core.sources.SourceRail
import com.tinkernorth.trivia.core.sources.SourceRailContent
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.source.jellyfin.JellyfinDiscoveryGateway
import com.tinkernorth.trivia.source.jellyfin.JellyfinLaunchResult
import com.tinkernorth.trivia.source.jellyfin.JellyfinLauncher
import com.tinkernorth.trivia.source.jellyfin.JellyfinRepository
import com.tinkernorth.trivia.source.jellyfin.JellyfinStore
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import com.tinkernorth.trivia.source.store.verifyOnlyPrefsFile
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaSourceHubTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
        }
    private val server = MockWebServer()
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        server.start()
        baseUrl = server.url("/").toString().trimEnd('/')
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `hub filters out demo provider, starts null when nothing connected, and migrates demo or corrupt prefs cleanly`() =
        runTest {
            val (freshContext, _) = mapBackedPrefs()
            val demo = DemoSourceProvider()
            val disconnectedPlex = FakeProvider(MediaSourceKind.PLEX, connected = false, serverName = null)
            val emptyHub = MediaSourceHub(freshContext, setOf(disconnectedPlex, demo), backgroundScope)

            assertNull(emptyHub.activeSourceKind.value)
            assertEquals(listOf(MediaSourceKind.PLEX), emptyHub.sourceSummaries.value.map { it.kind })
            assertTrue(emptyHub.connectedRealSources.value.isEmpty())
            assertNull(emptyHub.providerFor(MediaSourceKind.DEMO))
            assertEquals(SourceMoviesState.Idle, emptyHub.loadMovies())
            verifyOnlyPrefsFile(freshContext, MediaSourceHub.PREFS_NAME)

            // selectSource(DEMO) is ignored.
            emptyHub.selectSource(MediaSourceKind.DEMO)
            assertNull(emptyHub.activeSourceKind.value)

            // Persisted "demo", corrupt type, or unknown key migrates to first connected real source or null.
            val connectedEmby = FakeProvider(MediaSourceKind.EMBY, connected = true, serverName = "Living Room Emby")
            val connectedPlex = FakeProvider(MediaSourceKind.PLEX, connected = true, serverName = "Office Plex")

            val (demoKeyCtx, demoKeyBacking) = mapBackedPrefs(mutableMapOf(MediaSourceHub.KEY_ACTIVE_SOURCE to "demo"))
            val migrated = MediaSourceHub(demoKeyCtx, setOf(connectedPlex, connectedEmby, demo), backgroundScope)
            // Canonical MediaSourceKind order puts EMBY before PLEX.
            assertEquals(MediaSourceKind.EMBY, migrated.activeSourceKind.value)
            assertEquals("emby", demoKeyBacking[MediaSourceHub.KEY_ACTIVE_SOURCE])
            assertEquals(listOf(MediaSourceKind.EMBY, MediaSourceKind.PLEX), migrated.connectedRealSources.value.map { it.kind })

            val (badTypeCtx, badTypeBacking) = mapBackedPrefs(mutableMapOf(MediaSourceHub.KEY_ACTIVE_SOURCE to 99))
            val badTypeHub = MediaSourceHub(badTypeCtx, setOf(disconnectedPlex, demo), backgroundScope)
            assertNull(badTypeHub.activeSourceKind.value)
            assertFalse(badTypeBacking.containsKey(MediaSourceHub.KEY_ACTIVE_SOURCE))

            val (unknownKeyCtx, unknownBacking) = mapBackedPrefs(mutableMapOf(MediaSourceHub.KEY_ACTIVE_SOURCE to "betamax"))
            val unknownHub = MediaSourceHub(unknownKeyCtx, setOf(disconnectedPlex, demo), backgroundScope)
            assertNull(unknownHub.activeSourceKind.value)
            assertFalse(unknownBacking.containsKey(MediaSourceHub.KEY_ACTIVE_SOURCE))

            val (disconnectedPersistedCtx, disconnectedBacking) =
                mapBackedPrefs(mutableMapOf(MediaSourceHub.KEY_ACTIVE_SOURCE to "plex"))
            val migratedFromDisconnected =
                MediaSourceHub(disconnectedPersistedCtx, setOf(disconnectedPlex, connectedEmby), backgroundScope)
            assertEquals(MediaSourceKind.EMBY, migratedFromDisconnected.activeSourceKind.value)
            assertEquals("emby", disconnectedBacking[MediaSourceHub.KEY_ACTIVE_SOURCE])
        }

    @Test
    fun `hub persists real source selection, tracks movie counts on unfiltered loads, and promotes on disconnect`() =
        runTest {
            val (context, backing) = mapBackedPrefs()
            val plexMovies = listOf(fakeMovie("p1", MediaSourceKind.PLEX, "Arrival"), fakeMovie("p2", MediaSourceKind.PLEX, "Dune"))
            val kodiMovies = listOf(fakeMovie("k1", MediaSourceKind.KODI, "Blade Runner"))
            val fakePlex = FakeProvider(MediaSourceKind.PLEX, connected = true, serverName = "Living Room Plex", movies = plexMovies)
            val fakeKodi = FakeProvider(MediaSourceKind.KODI, connected = true, serverName = "Theater Kodi", movies = kodiMovies)

            val hub = MediaSourceHub(context, setOf(fakeKodi, fakePlex), backgroundScope)
            assertEquals(MediaSourceKind.PLEX, hub.activeSourceKind.value)
            assertEquals(listOf(MediaSourceKind.PLEX, MediaSourceKind.KODI), hub.sourceSummaries.value.map { it.kind })

            // Unfiltered load populates movieCount; filtered or searched loads leave it intact.
            val allReady = hub.loadMovies(MediaFilter.ALL, null) as SourceMoviesState.Ready
            assertEquals(2, allReady.movies.size)
            assertEquals(2, hub.summaryOf(MediaSourceKind.PLEX).movieCount)
            assertEquals(2, hub.connectedSummaryOf(MediaSourceKind.PLEX).movieCount)

            hub.loadMovies(MediaFilter.FAVORITES, "Arrival")
            assertEquals(2, hub.summaryOf(MediaSourceKind.PLEX).movieCount)

            // Select Kodi, persist, and reopen.
            hub.selectSource(MediaSourceKind.KODI)
            assertEquals(MediaSourceKind.KODI, hub.activeSourceKind.value)
            assertEquals("kodi", backing[MediaSourceHub.KEY_ACTIVE_SOURCE])
            val reopened = MediaSourceHub(context, setOf(fakeKodi, fakePlex), backgroundScope)
            assertEquals(MediaSourceKind.KODI, reopened.activeSourceKind.value)

            hub.loadMovies(MediaFilter.ALL, null)
            assertEquals(1, hub.summaryOf(MediaSourceKind.KODI).movieCount)
            hub.disconnect(MediaSourceKind.KODI)
            assertEquals(MediaSourceKind.PLEX, hub.activeSourceKind.value)
            assertEquals("plex", backing[MediaSourceHub.KEY_ACTIVE_SOURCE])
            val promotedReady = hub.moviesState.value as SourceMoviesState.Ready
            assertEquals(MediaSourceKind.PLEX, promotedReady.sourceKind)
            assertEquals(listOf("p1"), promotedReady.movies.map { it.id })
            assertEquals(2, hub.summaryOf(MediaSourceKind.PLEX).movieCount)
            assertNull(hub.summaryOf(MediaSourceKind.KODI).movieCount)
            assertEquals(listOf(MediaSourceKind.PLEX), hub.connectedRealSources.value.map { it.kind })

            // Disconnect last connected source (Plex) -> activeSourceKind becomes null and pref clears.
            hub.disconnect()
            assertNull(hub.activeSourceKind.value)
            assertFalse(backing.containsKey(MediaSourceHub.KEY_ACTIVE_SOURCE))
            assertEquals(SourceMoviesState.Idle, hub.moviesState.value)
            assertNull(hub.summaryOf(MediaSourceKind.PLEX).movieCount)
            assertTrue(hub.connectedRealSources.value.isEmpty())
        }

    @Test
    fun `jellyfin source adapter connects, loads remote movies with count, launches, and disconnects via hub`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val (jfContext, _) = mapBackedPrefs()
            val store = JellyfinStore(jfContext, json)
            val client =
                JellyfinClient(
                    json = json,
                    appVersion = "1.0.0",
                    localNetworkAllowed = { true },
                    connectTimeoutMs = 2_000,
                    readTimeoutMs = 1_000,
                )
            val discovery =
                object : JellyfinDiscoveryGateway {
                    override suspend fun discover(timeoutMs: Long): List<DiscoveredJellyfinServer> = emptyList()
                }
            val launcher =
                JellyfinLauncher(
                    client = client,
                    appScope = backgroundScope,
                    io = dispatcher,
                    remotePollDelaysMs = listOf(10L),
                    launchDelegate =
                        object : JellyfinLauncher.LaunchDelegate {
                            override fun tryLaunchAndroidTv(
                                context: Context,
                                movieId: String,
                                userId: String?,
                            ): JellyfinLaunchResult = JellyfinLaunchResult.LaunchedAndroidTv

                            override fun tryLaunchMobile(
                                context: Context,
                                movieId: String,
                            ): JellyfinLaunchResult? = null
                        },
                )
            val repository = JellyfinRepository(store, client, discovery, launcher, dispatcher)
            val adapter = JellyfinSourceAdapter(repository, backgroundScope)
            val (hubContext, _) = mapBackedPrefs()
            val hub = MediaSourceHub(hubContext, setOf(adapter, DemoSourceProvider()), backgroundScope)

            // Disconnected initially: activeSourceKind is null and loadMovies stays Idle.
            assertFalse(adapter.connectionSummary.value.connected)
            assertNull(hub.activeSourceKind.value)
            assertEquals(SourceMoviesState.Idle, hub.loadMovies())

            // Connect Jellyfin -> hub promotes Jellyfin reactively.
            val config =
                JellyfinServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Theater Jellyfin",
                    serverId = "jf-srv-9",
                    userId = "user-1",
                    userName = "Emir",
                    accessToken = "tok-99",
                    deviceId = store.deviceId(),
                )
            store.saveConnection(config)
            runCurrent()

            assertEquals(MediaSourceKind.JELLYFIN, hub.activeSourceKind.value)
            val jfSummary = hub.sourceSummaries.value.first { it.kind == MediaSourceKind.JELLYFIN }
            assertTrue(jfSummary.connected)
            assertTrue(jfSummary.active)
            assertEquals("Theater Jellyfin", jfSummary.serverName)
            assertEquals("Emir", jfSummary.subtitle)

            server.enqueue(
                MockResponse
                    .Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body(
                        """
                        {
                          "Items": [
                            {
                              "Id": "movie-101",
                              "Name": "Interstellar",
                              "ProductionYear": 2014,
                              "RunTimeTicks": 101400000000
                            }
                          ]
                        }
                        """.trimIndent(),
                    ).build(),
            )

            val ready = hub.loadMovies(MediaFilter.ALL) as SourceMoviesState.Ready
            assertEquals(MediaSourceKind.JELLYFIN, ready.sourceKind)
            assertEquals(1, ready.movies.size)
            assertEquals(1, hub.summaryOf(MediaSourceKind.JELLYFIN).movieCount)
            val loadedMovie = ready.movies.first()
            assertEquals("movie-101", loadedMovie.id)
            assertEquals("jf-srv-9", loadedMovie.serverIdentifier)
            assertEquals("2h 49m", loadedMovie.formattedRuntime())

            val launchResult = hub.launchMovie(mockk(relaxed = true), loadedMovie, remoteAutoPlay = false)
            assertEquals(
                SourceLaunchResult.Launched(MediaSourceKind.JELLYFIN, "Jellyfin for Android TV"),
                launchResult,
            )

            hub.disconnect(MediaSourceKind.JELLYFIN)
            runCurrent()
            val disconnectedSummary = hub.sourceSummaries.value.first { it.kind == MediaSourceKind.JELLYFIN }
            assertFalse(disconnectedSummary.connected)
            assertNull(disconnectedSummary.movieCount)
            assertNull(hub.activeSourceKind.value)
            assertEquals(SourceMoviesState.Idle, hub.moviesState.value)
        }

    @Test
    fun `launchById routes multi-source identifiers to the matching provider and handles unbound sources`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val plex = FakeProvider(MediaSourceKind.PLEX, connected = true, serverName = "My Plex")
            val stremio = FakeProvider(MediaSourceKind.STREMIO, connected = true, serverName = "Stremio")
            val hub = MediaSourceHub(context, setOf(plex, stremio, DemoSourceProvider()), backgroundScope)

            val plexResult =
                hub.launchById(
                    context = mockk(relaxed = true),
                    sourceKind = MediaSourceKind.PLEX,
                    movieId = "4242",
                    title = "Arrival",
                    externalUri = "plex://play/?metadataKey=%2Flibrary%2Fmetadata%2F4242",
                    serverId = "machine-xyz",
                    imdbId = "tt2543164",
                    isDemo = false,
                    remoteAutoPlay = true,
                )
            assertEquals(SourceLaunchResult.Launched(MediaSourceKind.PLEX, "Plex"), plexResult)
            val launchedPlex = checkNotNull(plex.lastLaunchedMovie)
            assertEquals("4242", launchedPlex.id)
            assertEquals("plex://play/?metadataKey=%2Flibrary%2Fmetadata%2F4242", launchedPlex.externalPlaybackUri)
            assertEquals("machine-xyz", launchedPlex.serverIdentifier)
            assertEquals("tt2543164", launchedPlex.imdbId)

            val demoResult =
                hub.launchById(
                    context = mockk(relaxed = true),
                    sourceKind = MediaSourceKind.JELLYFIN,
                    movieId = "demo:chrono-drift",
                    title = "Chrono Drift",
                    isDemo = true,
                    remoteAutoPlay = false,
                )
            assertEquals(SourceLaunchResult.DemoPreview("Chrono Drift"), demoResult)

            // Unbound source returns Failed cleanly.
            val missingResult =
                hub.launchById(
                    context = mockk(relaxed = true),
                    sourceKind = MediaSourceKind.KODI,
                    movieId = "12",
                    title = "Blade Runner",
                )
            assertTrue(missingResult is SourceLaunchResult.Failed)
            assertNotNull(hub.providerFor(MediaSourceKind.STREMIO))
        }

    @Test
    fun `switching sources keeps peer loads isolated and superseding a source discards stale results`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val firstPlexGate = CompletableDeferred<Result<MoviePage>>()
            val secondPlexGate = CompletableDeferred<Result<MoviePage>>()
            val slowPlex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Slow Plex",
                    pageHandler = { req ->
                        if (req.forceRefresh) secondPlexGate.await() else firstPlexGate.await()
                    },
                )
            val fastStremio =
                FakeProvider(
                    kind = MediaSourceKind.STREMIO,
                    connected = true,
                    serverName = "Stremio",
                    movies = listOf(fakeMovie("tt1", MediaSourceKind.STREMIO, "Metropolis")),
                )
            val hub = MediaSourceHub(context, setOf(slowPlex, fastStremio), backgroundScope)
            hub.selectSource(MediaSourceKind.PLEX)

            val slowJob = async { hub.loadMovies() }
            runCurrent()
            assertEquals(SourceMoviesState.Loading, hub.moviesState.value)

            hub.selectSource(MediaSourceKind.STREMIO)
            assertEquals(SourceMoviesState.Idle, hub.moviesState.value)

            val stremioReady = hub.loadMovies() as SourceMoviesState.Ready
            assertEquals(MediaSourceKind.STREMIO, stremioReady.sourceKind)
            assertEquals(1, hub.summaryOf(MediaSourceKind.STREMIO).movieCount)

            hub.retryBrowseSource(MediaSourceKind.PLEX)
            runCurrent()
            secondPlexGate.complete(
                Result.success(MoviePage(items = listOf(fakeMovie("p-fresh", MediaSourceKind.PLEX, "Fresh")), totalCount = 1)),
            )
            runCurrent()
            firstPlexGate.complete(
                Result.success(
                    MoviePage(
                        items =
                            listOf(
                                fakeMovie("p-stale-1", MediaSourceKind.PLEX, "Stale 1"),
                                fakeMovie("p-stale-2", MediaSourceKind.PLEX, "Stale 2"),
                            ),
                        totalCount = 2,
                    ),
                ),
            )
            slowJob.await()

            assertEquals(stremioReady, hub.moviesState.value)
            val plexRailReady = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf("p-fresh"), plexRailReady.movies.map { it.id })
            assertEquals(1, hub.summaryOf(MediaSourceKind.PLEX).movieCount)
        }

    @Test
    fun `cancelling caller coroutine mid-load does not leave moviesState stranded in Loading`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val gate = CompletableDeferred<Result<List<SourceMovie>>>()
            val expectedMovie = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val slowPlex =
                FakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Slow Plex",
                    deferredResult = gate,
                )
            val hub = MediaSourceHub(context, setOf(slowPlex), backgroundScope)

            val callerJob = launch { hub.loadMovies() }
            runCurrent()
            assertEquals(SourceMoviesState.Loading, hub.moviesState.value)

            callerJob.cancel()
            runCurrent()

            gate.complete(Result.success(listOf(expectedMovie)))
            runCurrent()

            val expectedReady = SourceMoviesState.Ready(sourceKind = MediaSourceKind.PLEX, movies = listOf(expectedMovie))
            assertEquals(expectedReady, hub.moviesState.value)
        }

    @Test
    fun `loadMovies deduplicates movies with duplicate ids in Ready state`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val duplicateMovies =
                listOf(
                    fakeMovie("m1", MediaSourceKind.PLEX, "Arrival"),
                    fakeMovie("m2", MediaSourceKind.PLEX, "Dune"),
                    fakeMovie("m1", MediaSourceKind.PLEX, "Arrival Duplicate"),
                )
            val plex =
                FakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Living Room Plex",
                    movies = duplicateMovies,
                )
            val hub = MediaSourceHub(context, setOf(plex), backgroundScope)

            val ready = hub.loadMovies() as SourceMoviesState.Ready

            assertEquals(listOf("m1", "m2"), ready.movies.map { it.id })
            assertEquals(listOf("Arrival", "Dune"), ready.movies.map { it.name })
            assertEquals(2, hub.summaryOf(MediaSourceKind.PLEX).movieCount)
        }

    @Test
    fun `disconnecting active source promotes remaining connected source and loads its movies`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val plexMovies = listOf(fakeMovie("p1", MediaSourceKind.PLEX, "Arrival"))
            val kodiMovies = listOf(fakeMovie("k1", MediaSourceKind.KODI, "Blade Runner"))
            val plex =
                FakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Living Room Plex",
                    movies = plexMovies,
                )
            val kodi =
                FakeProvider(
                    kind = MediaSourceKind.KODI,
                    connected = true,
                    serverName = "Theater Kodi",
                    movies = kodiMovies,
                )
            val hub = MediaSourceHub(context, setOf(plex, kodi), backgroundScope)
            hub.selectSource(MediaSourceKind.KODI)
            hub.loadMovies()

            hub.disconnect(MediaSourceKind.KODI)
            runCurrent()

            assertEquals(MediaSourceKind.PLEX, hub.activeSourceKind.value)
            val expectedReady = SourceMoviesState.Ready(sourceKind = MediaSourceKind.PLEX, movies = plexMovies)
            assertEquals(expectedReady, hub.moviesState.value)
        }

    @Test
    fun `load failure with SourceLoadException surfaces failure reason on Failed state`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val errorMessage = "Allow local network access to reach Plex"
            val failure =
                SourceLoadException(
                    message = errorMessage,
                    reason = SourceLoadFailureReason.LocalNetworkRequired,
                )
            val failingPlex =
                FakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Living Room Plex",
                    deferredResult = CompletableDeferred(Result.failure(failure)),
                )
            val hub = MediaSourceHub(context, setOf(failingPlex), backgroundScope)

            val failed = hub.loadMovies() as SourceMoviesState.Failed

            assertEquals(MediaSourceKind.PLEX, failed.sourceKind)
            assertEquals(errorMessage, failed.message)
            assertEquals(SourceLoadFailureReason.LocalNetworkRequired, failed.reason)
            assertEquals(failed, hub.moviesState.value)
        }

    @Test
    fun `reconnecting the same active source via onSourceConnected clears stale count, resets filter, and loads fresh movies`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val initialMovies =
                listOf(
                    fakeMovie("p1", MediaSourceKind.PLEX, "Arrival"),
                    fakeMovie("p2", MediaSourceKind.PLEX, "Dune"),
                )
            val reconnectedMovies = listOf(fakeMovie("p3", MediaSourceKind.PLEX, "Interstellar"))
            val plex =
                FakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Living Room Plex",
                    movies = initialMovies,
                )
            val hub = MediaSourceHub(context, setOf(plex), backgroundScope)

            hub.loadMovies(MediaFilter.ALL)
            assertEquals(2, hub.summaryOf(MediaSourceKind.PLEX).movieCount)

            hub.loadMovies(MediaFilter.FAVORITES)
            assertEquals(MediaFilter.FAVORITES, hub.activeFilter.value)

            val reconnectGate = CompletableDeferred<Result<List<SourceMovie>>>()
            plex.deferredResult = reconnectGate
            hub.onSourceConnected(MediaSourceKind.PLEX)

            assertEquals(MediaFilter.ALL, hub.activeFilter.value)
            assertNull(hub.summaryOf(MediaSourceKind.PLEX).movieCount)

            runCurrent()
            assertEquals(SourceMoviesState.Loading, hub.moviesState.value)

            reconnectGate.complete(Result.success(reconnectedMovies))
            runCurrent()

            val expectedReady = SourceMoviesState.Ready(sourceKind = MediaSourceKind.PLEX, movies = reconnectedMovies)
            assertEquals(expectedReady, hub.moviesState.value)
            assertEquals(1, hub.summaryOf(MediaSourceKind.PLEX).movieCount)
        }

    @Test
    fun `loadBrowseRails loads connected sources in parallel and publishes each rail independently`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val jellyfinGate = CompletableDeferred<Result<MoviePage>>()
            val plexGate = CompletableDeferred<Result<MoviePage>>()
            val jellyfin =
                PagedFakeProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    connected = true,
                    serverName = "Theater Jellyfin",
                    pageHandler = { jellyfinGate.await() },
                )
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Office Plex",
                    pageHandler = { plexGate.await() },
                )
            val disconnectedKodi = PagedFakeProvider(kind = MediaSourceKind.KODI, connected = false, serverName = null)
            val hub = MediaSourceHub(context, setOf(plex, disconnectedKodi, jellyfin), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)

            assertEquals(listOf(MediaSourceKind.JELLYFIN, MediaSourceKind.PLEX), hub.browseRails.value.map { it.kind })
            assertEquals(SourceRailContent.Loading, hub.browseRailOf(MediaSourceKind.JELLYFIN).content)
            assertEquals(SourceRailContent.Loading, hub.browseRailOf(MediaSourceKind.PLEX).content)
            assertEquals(SourceMoviesState.Loading, hub.moviesState.value)

            val jfMovie = fakeMovie("jf1", MediaSourceKind.JELLYFIN, "Arrival")
            jellyfinGate.complete(Result.success(MoviePage(items = listOf(jfMovie), totalCount = 12, nextCursor = "1", hasMore = true)))
            runCurrent()

            val jfReady = hub.browseRailOf(MediaSourceKind.JELLYFIN).content as SourceRailContent.Ready
            assertEquals(listOf(jfMovie), jfReady.movies)
            assertEquals(12, jfReady.totalCount)
            assertEquals(12, hub.summaryOf(MediaSourceKind.JELLYFIN).movieCount)
            assertEquals(SourceRailContent.Loading, hub.browseRailOf(MediaSourceKind.PLEX).content)
            assertEquals(SourceMoviesState.Ready(MediaSourceKind.JELLYFIN, listOf(jfMovie)), hub.moviesState.value)

            val plexMovie = fakeMovie("p1", MediaSourceKind.PLEX, "Dune")
            plexGate.complete(Result.success(MoviePage(items = listOf(plexMovie), totalCount = 1_240, nextCursor = "50", hasMore = true)))
            runCurrent()

            val plexReady = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf(plexMovie), plexReady.movies)
            assertEquals(1_240, hub.summaryOf(MediaSourceKind.PLEX).movieCount)
            assertEquals(12, hub.summaryOf(MediaSourceKind.JELLYFIN).movieCount)
            assertEquals(1, jellyfin.requests.size)
            assertEquals(DEFAULT_MOVIE_PAGE_SIZE, jellyfin.requests.single().pageSize)
            assertTrue(disconnectedKodi.requests.isEmpty())
        }

    @Test
    fun `ensureBrowseRailsLoaded loads only idle or filter mismatched rails and skips ready or failed rails`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val jellyfin =
                PagedFakeProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    connected = true,
                    serverName = "Jellyfin",
                    pageHandler = { req ->
                        Result.success(MoviePage(items = listOf(fakeMovie("jf-${req.filter}", MediaSourceKind.JELLYFIN, "Arrival"))))
                    },
                )
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Plex",
                    pageHandler = { req ->
                        if (req.filter == MediaFilter.ALL) {
                            Result.failure(SourceLoadException("Offline", SourceLoadFailureReason.LocalNetworkRequired))
                        } else {
                            Result.success(MoviePage(items = listOf(fakeMovie("px-${req.filter}", MediaSourceKind.PLEX, "Dune"))))
                        }
                    },
                )
            val kodi =
                PagedFakeProvider(
                    kind = MediaSourceKind.KODI,
                    connected = false,
                    serverName = null,
                    pageHandler = { req ->
                        Result.success(MoviePage(items = listOf(fakeMovie("kd-${req.filter}", MediaSourceKind.KODI, "Blade Runner"))))
                    },
                )
            val hub = MediaSourceHub(context, setOf(jellyfin, plex, kodi), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            runCurrent()
            assertTrue(hub.browseRailOf(MediaSourceKind.JELLYFIN).content is SourceRailContent.Ready)
            assertTrue(hub.browseRailOf(MediaSourceKind.PLEX).content is SourceRailContent.Failed)
            assertEquals(1, jellyfin.requests.size)
            assertEquals(1, plex.requests.size)

            kodi.setConnected(true, "Theater Kodi")
            runCurrent()
            assertEquals(SourceRailContent.Idle, hub.browseRailOf(MediaSourceKind.KODI).content)

            hub.ensureBrowseRailsLoaded(MediaFilter.ALL)
            runCurrent()

            assertEquals(1, jellyfin.requests.size)
            assertEquals(1, plex.requests.size)
            assertEquals(1, kodi.requests.size)
            assertTrue(hub.browseRailOf(MediaSourceKind.KODI).content is SourceRailContent.Ready)

            hub.ensureBrowseRailsLoaded(MediaFilter.FAVORITES)
            runCurrent()

            assertEquals(MediaFilter.FAVORITES, hub.activeFilter.value)
            assertEquals(2, jellyfin.requests.size)
            assertEquals(2, plex.requests.size)
            assertEquals(2, kodi.requests.size)
            assertEquals(MediaFilter.FAVORITES, hub.browseRailOf(MediaSourceKind.JELLYFIN).filter)
            assertTrue(hub.browseRailOf(MediaSourceKind.PLEX).content is SourceRailContent.Ready)

            hub.ensureBrowseRailsLoaded(MediaFilter.FAVORITES)
            runCurrent()
            assertEquals(2, jellyfin.requests.size)
            assertEquals(2, plex.requests.size)
            assertEquals(2, kodi.requests.size)
        }

    @Test
    fun `loadMoreBrowse appends deduplicated pages preserves authoritative totalCount and ignores concurrent duplicates`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val page2Gate = CompletableDeferred<Result<MoviePage>>()
            val p1 = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val p2 = fakeMovie("p2", MediaSourceKind.PLEX, "Dune")
            val p3 = fakeMovie("p3", MediaSourceKind.PLEX, "Interstellar")
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Plex",
                    pageHandler = { req ->
                        if (req.cursor == null) {
                            Result.success(MoviePage(items = listOf(p1, p2), totalCount = 1_240, nextCursor = "cursor-2", hasMore = true))
                        } else {
                            page2Gate.await()
                        }
                    },
                )
            val hub = MediaSourceHub(context, setOf(plex), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            runCurrent()

            val page1Ready = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf("p1", "p2"), page1Ready.movies.map { it.id })
            assertEquals(1_240, page1Ready.totalCount)
            assertTrue(page1Ready.canLoadMore)
            assertEquals(1_240, hub.summaryOf(MediaSourceKind.PLEX).movieCount)

            hub.loadMoreBrowse(MediaSourceKind.PLEX)
            hub.loadMoreBrowse(MediaSourceKind.PLEX)
            runCurrent()

            val loadingMore = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf("p1", "p2"), loadingMore.movies.map { it.id })
            assertTrue(loadingMore.isLoadingMore)
            assertFalse(loadingMore.canLoadMore)
            assertEquals(2, plex.requests.size)
            assertEquals("cursor-2", plex.requests[1].cursor)

            page2Gate.complete(
                Result.success(
                    MoviePage(
                        items = listOf(p2, p3, p3),
                        totalCount = 1_240,
                        nextCursor = null,
                        hasMore = false,
                    ),
                ),
            )
            runCurrent()

            val page2Ready = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf("p1", "p2", "p3"), page2Ready.movies.map { it.id })
            assertEquals(1_240, page2Ready.totalCount)
            assertFalse(page2Ready.hasMore)
            assertNull(page2Ready.nextCursor)
            assertFalse(page2Ready.isLoadingMore)
            assertEquals(1_240, hub.summaryOf(MediaSourceKind.PLEX).movieCount)
            assertEquals(listOf("p1", "p2", "p3"), (hub.moviesState.value as SourceMoviesState.Ready).movies.map { it.id })

            hub.loadMoreBrowse(MediaSourceKind.PLEX)
            runCurrent()
            assertEquals(2, plex.requests.size)
        }

    @Test
    fun `loadMoreBrowse tail failure preserves loaded movies and retryBrowseSource retries failed cursor or page zero`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            var failTail = true
            var failJellyfinPage0 = true
            val p1 = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val p2 = fakeMovie("p2", MediaSourceKind.PLEX, "Dune")
            val p3 = fakeMovie("p3", MediaSourceKind.PLEX, "Blade Runner")
            val j1 = fakeMovie("j1", MediaSourceKind.JELLYFIN, "Solaris")
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Plex",
                    pageHandler = { req ->
                        when {
                            req.cursor == null ->
                                Result.success(MoviePage(items = listOf(p1, p2), totalCount = 3, nextCursor = "offset:2", hasMore = true))
                            failTail ->
                                Result.failure(SourceLoadException("Allow local network", SourceLoadFailureReason.LocalNetworkRequired))
                            else ->
                                Result.success(MoviePage(items = listOf(p3), totalCount = 3, nextCursor = null, hasMore = false))
                        }
                    },
                )
            val jellyfin =
                PagedFakeProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    connected = true,
                    serverName = "Jellyfin",
                    pageHandler = {
                        if (failJellyfinPage0) {
                            Result.failure(SourceLoadException("Server unreachable", SourceLoadFailureReason.Other))
                        } else {
                            Result.success(MoviePage(items = listOf(j1), totalCount = 1, nextCursor = null, hasMore = false))
                        }
                    },
                )
            val hub = MediaSourceHub(context, setOf(jellyfin, plex), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            runCurrent()
            assertTrue(hub.browseRailOf(MediaSourceKind.JELLYFIN).content is SourceRailContent.Failed)

            hub.loadMoreBrowse(MediaSourceKind.PLEX)
            runCurrent()

            val failedTail = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf("p1", "p2"), failedTail.movies.map { it.id })
            assertTrue(failedTail.hasMore)
            assertEquals("offset:2", failedTail.nextCursor)
            assertFalse(failedTail.isLoadingMore)
            assertEquals(
                SourcePageError("Allow local network", SourceLoadFailureReason.LocalNetworkRequired),
                failedTail.loadMoreError,
            )

            failTail = false
            hub.retryBrowseSource(MediaSourceKind.PLEX)
            runCurrent()

            val recoveredTail = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf("p1", "p2", "p3"), recoveredTail.movies.map { it.id })
            assertNull(recoveredTail.loadMoreError)
            assertFalse(recoveredTail.hasMore)
            assertEquals(0, plex.invalidateCacheCalls)
            assertEquals(listOf(null, "offset:2", "offset:2"), plex.requests.map { it.cursor })
            assertEquals(1, jellyfin.requests.size)

            failJellyfinPage0 = false
            hub.retryBrowseSource(MediaSourceKind.JELLYFIN)
            runCurrent()

            assertEquals(1, jellyfin.invalidateCacheCalls)
            assertEquals(2, jellyfin.requests.size)
            assertTrue(jellyfin.requests.last().forceRefresh)
            assertEquals(listOf("j1"), (hub.browseRailOf(MediaSourceKind.JELLYFIN).content as SourceRailContent.Ready).movies.map { it.id })
            assertEquals(3, plex.requests.size)
        }

    @Test
    fun `loadMoreBrowse stall guard stops pagination on repeated items without totalCount or identical cursor`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val s1 = fakeMovie("s1", MediaSourceKind.STREMIO, "Metropolis")
            val s2 = fakeMovie("s2", MediaSourceKind.STREMIO, "Nosferatu")
            val stremio =
                PagedFakeProvider(
                    kind = MediaSourceKind.STREMIO,
                    connected = true,
                    serverName = "Stremio",
                    pageHandler = { req ->
                        val next = if (req.cursor == null) "skip:2" else "skip:4"
                        Result.success(MoviePage(items = listOf(s1, s2), totalCount = null, nextCursor = next, hasMore = true))
                    },
                )
            val k1 = fakeMovie("k1", MediaSourceKind.KODI, "Solaris")
            val k2 = fakeMovie("k2", MediaSourceKind.KODI, "Stalker")
            val kodi =
                PagedFakeProvider(
                    kind = MediaSourceKind.KODI,
                    connected = true,
                    serverName = "Kodi",
                    pageHandler = { req ->
                        if (req.cursor == null) {
                            Result.success(MoviePage(items = listOf(k1), totalCount = 10, nextCursor = "same-cursor", hasMore = true))
                        } else {
                            Result.success(MoviePage(items = listOf(k2), totalCount = 10, nextCursor = "same-cursor", hasMore = true))
                        }
                    },
                )
            val hub = MediaSourceHub(context, setOf(stremio, kodi), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            runCurrent()
            assertNull(hub.summaryOf(MediaSourceKind.STREMIO).movieCount)
            hub.loadMoreBrowse(MediaSourceKind.STREMIO)
            hub.loadMoreBrowse(MediaSourceKind.KODI)
            runCurrent()

            val stremioReady = hub.browseRailOf(MediaSourceKind.STREMIO).content as SourceRailContent.Ready
            assertEquals(listOf("s1", "s2"), stremioReady.movies.map { it.id })
            assertFalse(stremioReady.hasMore)
            assertNull(stremioReady.nextCursor)
            assertFalse(stremioReady.canLoadMore)
            assertEquals(2, hub.summaryOf(MediaSourceKind.STREMIO).movieCount)

            val kodiReady = hub.browseRailOf(MediaSourceKind.KODI).content as SourceRailContent.Ready
            assertEquals(listOf("k1", "k2"), kodiReady.movies.map { it.id })
            assertFalse(kodiReady.hasMore)
            assertNull(kodiReady.nextCursor)
            assertFalse(kodiReady.canLoadMore)
        }

    @Test
    fun `searchMovies fans out isolated from browseRails is idempotent and clearSearch cancels searches without touching browse`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val slowSearchGate = CompletableDeferred<Result<MoviePage>>()
            var cancelledSlowSearch = false
            val p1 = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val p2 = fakeMovie("p2", MediaSourceKind.PLEX, "Dune")
            val j1 = fakeMovie("j1", MediaSourceKind.JELLYFIN, "Dune: Part Two")
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Plex",
                    pageHandler = { req ->
                        when (req.searchQuery) {
                            null ->
                                if (req.cursor == null) {
                                    Result.success(MoviePage(items = listOf(p1), totalCount = 2, nextCursor = "p-2", hasMore = true))
                                } else {
                                    Result.success(MoviePage(items = listOf(p2), totalCount = 2, nextCursor = null, hasMore = false))
                                }
                            "Slow" ->
                                try {
                                    slowSearchGate.await()
                                } catch (e: CancellationException) {
                                    cancelledSlowSearch = true
                                    throw e
                                }
                            else ->
                                Result.success(MoviePage(items = listOf(p2), totalCount = 1, nextCursor = null, hasMore = false))
                        }
                    },
                )
            val jellyfin =
                PagedFakeProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    connected = true,
                    serverName = "Jellyfin",
                    pageHandler = { req ->
                        if (req.searchQuery == null) {
                            Result.success(MoviePage(items = listOf(j1), totalCount = 40, nextCursor = null, hasMore = false))
                        } else {
                            Result.success(MoviePage(items = listOf(j1), totalCount = 1, nextCursor = null, hasMore = false))
                        }
                    },
                )
            val hub = MediaSourceHub(context, setOf(plex, jellyfin), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            runCurrent()
            hub.loadMoreBrowse(MediaSourceKind.PLEX)
            runCurrent()
            assertEquals(listOf("p1", "p2"), hub.browseRailOf(MediaSourceKind.PLEX).readyIds())

            hub.searchMovies("  Dune  ")
            runCurrent()

            assertEquals("Dune", hub.searchQuery.value)
            assertEquals(listOf(MediaSourceKind.JELLYFIN, MediaSourceKind.PLEX), hub.searchRails.value.map { it.kind })
            assertEquals(listOf("j1"), hub.searchRailOf(MediaSourceKind.JELLYFIN).readyIds())
            assertEquals(listOf("p2"), hub.searchRailOf(MediaSourceKind.PLEX).readyIds())
            assertEquals(40, hub.summaryOf(MediaSourceKind.JELLYFIN).movieCount)
            assertEquals(2, hub.summaryOf(MediaSourceKind.PLEX).movieCount)

            val plexCountAfterSearch = plex.requests.size
            val jfCountAfterSearch = jellyfin.requests.size
            hub.searchMovies("Dune")
            runCurrent()
            assertEquals(plexCountAfterSearch, plex.requests.size)
            assertEquals(jfCountAfterSearch, jellyfin.requests.size)

            hub.searchMovies("Slow")
            runCurrent()
            assertEquals(SourceRailContent.Loading, hub.searchRailOf(MediaSourceKind.PLEX).content)

            hub.searchMovies("   ")
            runCurrent()

            assertTrue(cancelledSlowSearch)
            assertEquals("", hub.searchQuery.value)
            assertTrue(hub.searchRails.value.isEmpty())
            assertEquals(listOf("p1", "p2"), hub.browseRailOf(MediaSourceKind.PLEX).readyIds())
            assertEquals(listOf("j1"), hub.browseRailOf(MediaSourceKind.JELLYFIN).readyIds())
        }

    @Test
    fun `loadMoreSearch and retrySearchSource paginate and recover independently per source`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            var failJellyfinTail = true
            var failPlexSearch = true
            val j1 = fakeMovie("j1", MediaSourceKind.JELLYFIN, "Star Wars")
            val j2 = fakeMovie("j2", MediaSourceKind.JELLYFIN, "Star Trek")
            val p1 = fakeMovie("p1", MediaSourceKind.PLEX, "Stardust")
            val jellyfin =
                PagedFakeProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    connected = true,
                    serverName = "Jellyfin",
                    pageHandler = { req ->
                        when {
                            req.cursor == null ->
                                Result.success(MoviePage(items = listOf(j1), totalCount = 2, nextCursor = "s-2", hasMore = true))
                            failJellyfinTail ->
                                Result.failure(SourceLoadException("Timeout", SourceLoadFailureReason.Other))
                            else ->
                                Result.success(MoviePage(items = listOf(j2), totalCount = 2, nextCursor = null, hasMore = false))
                        }
                    },
                )
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Plex",
                    pageHandler = {
                        if (failPlexSearch) {
                            Result.failure(SourceLoadException("Denied", SourceLoadFailureReason.LocalNetworkRequired))
                        } else {
                            Result.success(MoviePage(items = listOf(p1), totalCount = 1, nextCursor = null, hasMore = false))
                        }
                    },
                )
            val hub = MediaSourceHub(context, setOf(jellyfin, plex), backgroundScope)

            hub.searchMovies("Star")
            runCurrent()
            assertTrue(hub.searchRailOf(MediaSourceKind.PLEX).content is SourceRailContent.Failed)

            hub.loadMoreSearch(MediaSourceKind.JELLYFIN)
            runCurrent()
            val jfTailFailed = hub.searchRailOf(MediaSourceKind.JELLYFIN).content as SourceRailContent.Ready
            assertEquals(listOf("j1"), jfTailFailed.movies.map { it.id })
            assertEquals(SourcePageError("Timeout", SourceLoadFailureReason.Other), jfTailFailed.loadMoreError)

            failJellyfinTail = false
            hub.retrySearchSource(MediaSourceKind.JELLYFIN)
            runCurrent()
            val jfRecovered = hub.searchRailOf(MediaSourceKind.JELLYFIN).content as SourceRailContent.Ready
            assertEquals(listOf("j1", "j2"), jfRecovered.movies.map { it.id })
            assertNull(jfRecovered.loadMoreError)
            assertEquals(1, plex.requests.size)

            failPlexSearch = false
            hub.retrySearchSource(MediaSourceKind.PLEX)
            runCurrent()
            val plexRecovered = hub.searchRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf("p1"), plexRecovered.movies.map { it.id })
            assertTrue(plex.requests.last().forceRefresh)
            assertEquals("Star", plex.requests.last().searchQuery)
            assertNull(hub.summaryOf(MediaSourceKind.JELLYFIN).movieCount)
            assertNull(hub.summaryOf(MediaSourceKind.PLEX).movieCount)
        }

    @Test
    fun `sourcesNeedingPermission and retryFailedSources target only matching reason across browse and search`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            var localNetworkGranted = false
            val lanFailure = Result.failure<MoviePage>(SourceLoadException("LAN blocked", SourceLoadFailureReason.LocalNetworkRequired))
            val jellyfin =
                conditionalProvider(MediaSourceKind.JELLYFIN, "jf", "Arrival") { req ->
                    if (req.searchQuery == null && !localNetworkGranted) lanFailure else null
                }
            val emby =
                conditionalProvider(MediaSourceKind.EMBY, "em", "Dune") { req ->
                    if (req.searchQuery != null && !localNetworkGranted) lanFailure else null
                }
            val plex =
                PagedFakeProvider(MediaSourceKind.PLEX, connected = true, serverName = "Plex") { req ->
                    when {
                        req.cursor == null ->
                            Result.success(
                                MoviePage(
                                    items = listOf(fakeMovie("px-1", MediaSourceKind.PLEX, "Dune")),
                                    totalCount = 2,
                                    nextCursor = "px-next",
                                    hasMore = true,
                                ),
                            )
                        !localNetworkGranted -> lanFailure
                        else -> Result.success(MoviePage(items = listOf(fakeMovie("px-2", MediaSourceKind.PLEX, "Dune 2")), totalCount = 2))
                    }
                }
            val kodi =
                conditionalProvider(MediaSourceKind.KODI, "kd", "Dune") { req ->
                    if (req.searchQuery == null) {
                        Result.failure(SourceLoadException("Bad creds", SourceLoadFailureReason.Unauthorized))
                    } else {
                        null
                    }
                }
            val localMedia =
                conditionalProvider(MediaSourceKind.LOCAL_MEDIA, "lm", "Dune") { req ->
                    if (req.searchQuery == null) {
                        Result.failure(SourceLoadException("Allow storage", SourceLoadFailureReason.StoragePermissionRequired))
                    } else {
                        null
                    }
                }
            val hub = MediaSourceHub(context, setOf(jellyfin, emby, plex, kodi, localMedia), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            hub.searchMovies("Dune")
            runCurrent()
            hub.loadMoreBrowse(MediaSourceKind.PLEX)
            hub.loadMoreSearch(MediaSourceKind.PLEX)
            runCurrent()

            assertEquals(
                setOf(MediaSourceKind.JELLYFIN, MediaSourceKind.EMBY, MediaSourceKind.PLEX),
                hub.sourcesNeedingPermission(SourceLoadFailureReason.LocalNetworkRequired),
            )
            assertEquals(
                setOf(MediaSourceKind.LOCAL_MEDIA),
                hub.sourcesNeedingPermission(SourceLoadFailureReason.StoragePermissionRequired),
            )
            assertEquals(setOf(MediaSourceKind.KODI), hub.sourcesNeedingPermission(SourceLoadFailureReason.Unauthorized))

            val jfSearchBefore = jellyfin.requests.count { it.searchQuery != null }
            val embyBrowseBefore = emby.requests.count { it.searchQuery == null }
            val kodiBefore = kodi.requests.size
            val localBefore = localMedia.requests.size

            localNetworkGranted = true
            hub.retryFailedSources(SourceLoadFailureReason.LocalNetworkRequired)
            runCurrent()

            assertTrue(hub.sourcesNeedingPermission(SourceLoadFailureReason.LocalNetworkRequired).isEmpty())
            assertTrue(hub.browseRailOf(MediaSourceKind.JELLYFIN).content is SourceRailContent.Ready)
            assertEquals(jfSearchBefore, jellyfin.requests.count { it.searchQuery != null })
            assertTrue(hub.searchRailOf(MediaSourceKind.EMBY).content is SourceRailContent.Ready)
            assertEquals(embyBrowseBefore, emby.requests.count { it.searchQuery == null })
            assertEquals(listOf("px-1", "px-2"), hub.browseRailOf(MediaSourceKind.PLEX).readyIds())
            assertEquals(listOf("px-1", "px-2"), hub.searchRailOf(MediaSourceKind.PLEX).readyIds())
            assertEquals(kodiBefore, kodi.requests.size)
            assertEquals(localBefore, localMedia.requests.size)
            assertEquals(setOf(MediaSourceKind.KODI), hub.sourcesNeedingPermission(SourceLoadFailureReason.Unauthorized))
            assertEquals(
                setOf(MediaSourceKind.LOCAL_MEDIA),
                hub.sourcesNeedingPermission(SourceLoadFailureReason.StoragePermissionRequired),
            )
        }

    @Test
    fun `disconnecting one source or external connect and disconnect leaves peer browse and search rails intact`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val jellyfin =
                PagedFakeProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    connected = true,
                    serverName = "Jellyfin",
                    pageHandler = { Result.success(MoviePage(items = listOf(fakeMovie("j1", MediaSourceKind.JELLYFIN, "Arrival")))) },
                )
            val emby =
                PagedFakeProvider(
                    kind = MediaSourceKind.EMBY,
                    connected = true,
                    serverName = "Emby",
                    pageHandler = { Result.success(MoviePage(items = listOf(fakeMovie("e1", MediaSourceKind.EMBY, "Dune")))) },
                )
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Plex",
                    pageHandler = { Result.success(MoviePage(items = listOf(fakeMovie("p1", MediaSourceKind.PLEX, "Solaris")))) },
                )
            val kodi =
                PagedFakeProvider(
                    kind = MediaSourceKind.KODI,
                    connected = false,
                    serverName = null,
                    pageHandler = { Result.success(MoviePage(items = listOf(fakeMovie("k1", MediaSourceKind.KODI, "Blade Runner")))) },
                )
            val hub = MediaSourceHub(context, setOf(jellyfin, emby, plex, kodi), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            hub.searchMovies("Dune")
            runCurrent()

            val jfRequestsBefore = jellyfin.requests.size
            val embyRequestsBefore = emby.requests.size

            hub.disconnect(MediaSourceKind.PLEX)
            runCurrent()

            assertEquals(listOf(MediaSourceKind.JELLYFIN, MediaSourceKind.EMBY), hub.browseRails.value.map { it.kind })
            assertEquals(listOf(MediaSourceKind.JELLYFIN, MediaSourceKind.EMBY), hub.searchRails.value.map { it.kind })
            assertNull(hub.summaryOf(MediaSourceKind.PLEX).movieCount)
            assertEquals(jfRequestsBefore, jellyfin.requests.size)
            assertEquals(embyRequestsBefore, emby.requests.size)

            jellyfin.setConnected(false, null)
            runCurrent()

            assertEquals(MediaSourceKind.EMBY, hub.activeSourceKind.value)
            assertEquals(listOf(MediaSourceKind.EMBY), hub.browseRails.value.map { it.kind })
            assertEquals(listOf(MediaSourceKind.EMBY), hub.searchRails.value.map { it.kind })
            assertEquals(embyRequestsBefore, emby.requests.size)
            assertEquals(MediaSourceKind.EMBY, (hub.moviesState.value as SourceMoviesState.Ready).sourceKind)

            kodi.setConnected(true, "Theater Kodi")
            runCurrent()

            assertEquals(listOf(MediaSourceKind.EMBY, MediaSourceKind.KODI), hub.searchRails.value.map { it.kind })
            assertEquals(listOf("k1"), (hub.searchRailOf(MediaSourceKind.KODI).content as SourceRailContent.Ready).movies.map { it.id })
            assertEquals(SourceRailContent.Idle, hub.browseRailOf(MediaSourceKind.KODI).content)
            assertEquals(embyRequestsBefore, emby.requests.size)
        }

    @Test
    fun `onSourceConnected invalidates cache and reloads reconnected source without flickering peer ALL rails`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val jellyfin =
                PagedFakeProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    connected = true,
                    serverName = "Jellyfin",
                    pageHandler = { req ->
                        Result.success(MoviePage(items = listOf(fakeMovie("j-${req.filter}", MediaSourceKind.JELLYFIN, "Arrival"))))
                    },
                )
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Plex",
                    pageHandler = { req ->
                        Result.success(MoviePage(items = listOf(fakeMovie("p-${req.filter}", MediaSourceKind.PLEX, "Dune"))))
                    },
                )
            val hub = MediaSourceHub(context, setOf(jellyfin, plex), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            hub.searchMovies("Dune")
            runCurrent()
            val jfRequestsBefore = jellyfin.requests.size

            hub.onSourceConnected(MediaSourceKind.PLEX)

            assertEquals(1, plex.invalidateCacheCalls)
            assertEquals(MediaSourceKind.PLEX, hub.activeSourceKind.value)
            assertEquals(SourceRailContent.Loading, hub.browseRailOf(MediaSourceKind.PLEX).content)
            assertEquals(SourceRailContent.Loading, hub.searchRailOf(MediaSourceKind.PLEX).content)
            assertTrue(hub.browseRailOf(MediaSourceKind.JELLYFIN).content is SourceRailContent.Ready)
            assertTrue(hub.searchRailOf(MediaSourceKind.JELLYFIN).content is SourceRailContent.Ready)

            runCurrent()

            assertEquals(jfRequestsBefore, jellyfin.requests.size)
            assertTrue(plex.requests.takeLast(2).all { it.forceRefresh })

            hub.loadBrowseRails(MediaFilter.FAVORITES)
            runCurrent()
            val jfBeforeFilterReset = jellyfin.requests.size

            hub.onSourceConnected(MediaSourceKind.PLEX)
            runCurrent()

            assertEquals(MediaFilter.ALL, hub.activeFilter.value)
            assertEquals(jfBeforeFilterReset + 1, jellyfin.requests.size)
            assertEquals(MediaFilter.ALL, jellyfin.requests.last().filter)
            assertFalse(jellyfin.requests.last().forceRefresh)
        }

    @Test
    fun `cancellation during page zero or loadMore clears loading state safely`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            var cancelPage0 = true
            var cancelPage1 = true
            val p1 = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Plex",
                    pageHandler = { req ->
                        when {
                            req.cursor == null && cancelPage0 -> throw CancellationException("page 0 cancelled")
                            req.cursor == null ->
                                Result.success(MoviePage(items = listOf(p1), totalCount = 2, nextCursor = "p-2", hasMore = true))
                            cancelPage1 -> throw CancellationException("page 1 cancelled")
                            else ->
                                Result.success(MoviePage(items = listOf(fakeMovie("p2", MediaSourceKind.PLEX, "Dune"))))
                        }
                    },
                )
            val hub = MediaSourceHub(context, setOf(plex), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            runCurrent()
            assertEquals(SourceRailContent.Idle, hub.browseRailOf(MediaSourceKind.PLEX).content)
            assertEquals(SourceMoviesState.Idle, hub.moviesState.value)

            cancelPage0 = false
            hub.loadBrowseRails(MediaFilter.ALL)
            runCurrent()
            hub.loadMoreBrowse(MediaSourceKind.PLEX)
            runCurrent()

            val readyAfterCancelledTail = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf("p1"), readyAfterCancelledTail.movies.map { it.id })
            assertFalse(readyAfterCancelledTail.isLoadingMore)
            assertTrue(readyAfterCancelledTail.canLoadMore)
        }

    @Test
    fun `onSourceConnected on already-connected source does not block later external disconnect and ignores unregistered kind`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val p1 = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Living Room Plex",
                    pageHandler = {
                        Result.success(MoviePage(items = listOf(p1), totalCount = 1, nextCursor = null, hasMore = false))
                    },
                )
            val hub = MediaSourceHub(context, setOf(plex), backgroundScope)
            runCurrent()

            hub.loadBrowseRails(MediaFilter.ALL)
            hub.searchMovies("Arrival")
            runCurrent()

            hub.onSourceConnected(MediaSourceKind.KODI)
            assertEquals(MediaSourceKind.PLEX, hub.activeSourceKind.value)

            hub.onSourceConnected(MediaSourceKind.PLEX)
            runCurrent()
            assertEquals(1, hub.summaryOf(MediaSourceKind.PLEX).movieCount)

            plex.setConnected(false, null)
            runCurrent()

            assertNull(hub.activeSourceKind.value)
            assertTrue(hub.browseRails.value.isEmpty())
            assertTrue(hub.searchRails.value.isEmpty())
            assertEquals(SourceMoviesState.Idle, hub.moviesState.value)
            assertNull(hub.summaryOf(MediaSourceKind.PLEX).movieCount)
        }

    @Test
    fun `empty page zero with hasMore auto-advances to populate rail and bounds repeated empty hops`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val p1 = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Plex",
                    pageHandler = { req ->
                        if (req.cursor == null) {
                            Result.success(MoviePage(items = emptyList(), totalCount = 5, nextCursor = "page-1", hasMore = true))
                        } else {
                            Result.success(MoviePage(items = listOf(p1), totalCount = 5, nextCursor = "page-2", hasMore = true))
                        }
                    },
                )
            val emptyForever =
                PagedFakeProvider(
                    kind = MediaSourceKind.KODI,
                    connected = true,
                    serverName = "Kodi",
                    pageHandler = { req ->
                        val next = "hop-${(req.cursor?.substringAfter("hop-")?.toIntOrNull() ?: 0) + 1}"
                        Result.success(MoviePage(items = emptyList(), totalCount = null, nextCursor = next, hasMore = true))
                    },
                )
            val hub = MediaSourceHub(context, setOf(plex, emptyForever), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            runCurrent()

            val plexReady = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf("p1"), plexReady.movies.map { it.id })
            assertEquals(5, plexReady.totalCount)
            assertEquals("page-2", plexReady.nextCursor)
            assertTrue(plexReady.hasMore)
            assertEquals(listOf(null, "page-1"), plex.requests.map { it.cursor })

            val kodiReady = hub.browseRailOf(MediaSourceKind.KODI).content as SourceRailContent.Ready
            assertTrue(kodiReady.movies.isEmpty())
            assertEquals(4, emptyForever.requests.size)
            assertNull(hub.summaryOf(MediaSourceKind.KODI).movieCount)
        }

    @Test
    fun `unexpected RuntimeException from loadMoviesPage transitions page zero to Failed and tail to loadMoreError`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            var throwOnPageZero = true
            val p1 = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Plex",
                    pageHandler = { req ->
                        when {
                            req.cursor == null && throwOnPageZero -> error("page zero boom")
                            req.cursor == null ->
                                Result.success(MoviePage(items = listOf(p1), totalCount = 2, nextCursor = "p-2", hasMore = true))
                            else -> error("tail page boom")
                        }
                    },
                )
            val hub = MediaSourceHub(context, setOf(plex), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            runCurrent()

            val pageZeroFailed = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Failed
            assertEquals("page zero boom", pageZeroFailed.message)
            assertEquals(SourceLoadFailureReason.Other, pageZeroFailed.reason)

            throwOnPageZero = false
            hub.retryBrowseSource(MediaSourceKind.PLEX)
            runCurrent()

            hub.loadMoreBrowse(MediaSourceKind.PLEX)
            runCurrent()

            val tailFailed = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf("p1"), tailFailed.movies.map { it.id })
            assertFalse(tailFailed.isLoadingMore)
            assertEquals(SourcePageError("tail page boom", SourceLoadFailureReason.Other), tailFailed.loadMoreError)
        }

    @Test
    fun `external disconnect of active source promotes idle peer and loads its browse rail`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val p1 = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val k1 = fakeMovie("k1", MediaSourceKind.KODI, "Blade Runner")
            val plex =
                PagedFakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Plex",
                    pageHandler = { Result.success(MoviePage(items = listOf(p1), totalCount = 1)) },
                )
            val kodi =
                PagedFakeProvider(
                    kind = MediaSourceKind.KODI,
                    connected = true,
                    serverName = "Kodi",
                    pageHandler = { Result.success(MoviePage(items = listOf(k1), totalCount = 1)) },
                )
            val hub = MediaSourceHub(context, setOf(plex, kodi), backgroundScope)
            runCurrent()

            hub.selectSource(MediaSourceKind.KODI)
            hub.loadMovies()
            assertEquals(SourceRailContent.Idle, hub.browseRailOf(MediaSourceKind.PLEX).content)

            kodi.setConnected(false, null)
            runCurrent()

            assertEquals(MediaSourceKind.PLEX, hub.activeSourceKind.value)
            val promotedReady = hub.browseRailOf(MediaSourceKind.PLEX).content as SourceRailContent.Ready
            assertEquals(listOf("p1"), promotedReady.movies.map { it.id })
            assertEquals(SourceMoviesState.Ready(MediaSourceKind.PLEX, listOf(p1)), hub.moviesState.value)
        }

    @Test
    fun `movieCount stays null when totalCount is unknown and hasMore is true until catalog terminates`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val s1 = fakeMovie("s1", MediaSourceKind.STREMIO, "One")
            val s2 = fakeMovie("s2", MediaSourceKind.STREMIO, "Two")
            val s3 = fakeMovie("s3", MediaSourceKind.STREMIO, "Three")
            val stremio =
                PagedFakeProvider(
                    kind = MediaSourceKind.STREMIO,
                    connected = true,
                    serverName = "Stremio",
                    pageHandler = { req ->
                        if (req.cursor == null) {
                            Result.success(MoviePage(items = listOf(s1, s2), totalCount = null, nextCursor = "skip:2", hasMore = true))
                        } else {
                            Result.success(MoviePage(items = listOf(s3), totalCount = null, nextCursor = null, hasMore = false))
                        }
                    },
                )
            val hub = MediaSourceHub(context, setOf(stremio), backgroundScope)

            hub.loadBrowseRails(MediaFilter.ALL)
            runCurrent()
            assertNull(hub.summaryOf(MediaSourceKind.STREMIO).movieCount)

            hub.loadMoreBrowse(MediaSourceKind.STREMIO)
            runCurrent()
            assertEquals(3, hub.summaryOf(MediaSourceKind.STREMIO).movieCount)
        }

    private fun MediaSourceHub.summaryOf(kind: MediaSourceKind): SourceSummary = sourceSummaries.value.first { it.kind == kind }

    private fun MediaSourceHub.connectedSummaryOf(kind: MediaSourceKind): SourceSummary =
        connectedRealSources.value.first { it.kind == kind }

    private fun MediaSourceHub.browseRailOf(kind: MediaSourceKind): SourceRail = browseRails.value.first { it.kind == kind }

    private fun MediaSourceHub.searchRailOf(kind: MediaSourceKind): SourceRail = searchRails.value.first { it.kind == kind }

    private fun SourceRail.readyIds(): List<String> = (content as SourceRailContent.Ready).movies.map { it.id }

    private fun conditionalProvider(
        kind: MediaSourceKind,
        movieId: String,
        movieName: String,
        failureOverride: (PageRequest) -> Result<MoviePage>?,
    ): PagedFakeProvider =
        PagedFakeProvider(kind = kind, connected = true, serverName = kind.storageKey) { req ->
            failureOverride(req) ?: Result.success(MoviePage(items = listOf(fakeMovie(movieId, kind, movieName))))
        }
}

private data class PageRequest(
    val filter: MediaFilter,
    val searchQuery: String?,
    val cursor: String?,
    val pageSize: Int,
    val forceRefresh: Boolean,
)

private class PagedFakeProvider(
    override val kind: MediaSourceKind,
    connected: Boolean,
    serverName: String?,
    private val pageHandler: suspend (PageRequest) -> Result<MoviePage> = {
        Result.success(MoviePage(items = emptyList(), totalCount = 0, nextCursor = null, hasMore = false))
    },
) : MediaSourceProvider {
    private val summaryFlow =
        MutableStateFlow(
            SourceSummary(
                kind = kind,
                connected = connected,
                active = false,
                subtitle = serverName,
                serverName = serverName,
            ),
        )
    override val connectionSummary: StateFlow<SourceSummary> = summaryFlow.asStateFlow()

    val requests = mutableListOf<PageRequest>()
    var invalidateCacheCalls: Int = 0
        private set

    fun setConnected(
        connected: Boolean,
        serverName: String?,
    ) {
        summaryFlow.value =
            summaryFlow.value.copy(
                connected = connected,
                subtitle = serverName,
                serverName = serverName,
            )
    }

    override suspend fun loadMovies(
        filter: MediaFilter,
        searchQuery: String?,
    ): Result<List<SourceMovie>> = loadMoviesPage(filter = filter, searchQuery = searchQuery).map { it.items }

    override suspend fun loadMoviesPage(
        filter: MediaFilter,
        searchQuery: String?,
        cursor: String?,
        pageSize: Int,
        forceRefresh: Boolean,
    ): Result<MoviePage> {
        val request =
            PageRequest(
                filter = filter,
                searchQuery = searchQuery,
                cursor = cursor,
                pageSize = pageSize,
                forceRefresh = forceRefresh,
            )
        requests += request
        return pageHandler(request)
    }

    override fun invalidateCache() {
        invalidateCacheCalls += 1
    }

    override fun launchMovie(
        context: Context,
        movie: SourceMovie,
        remoteAutoPlay: Boolean,
    ): SourceLaunchResult = SourceLaunchResult.Launched(kind, kind.storageKey)

    override fun disconnect() {
        setConnected(connected = false, serverName = null)
    }
}

private fun fakeMovie(
    id: String,
    kind: MediaSourceKind,
    name: String,
): SourceMovie =
    SourceMovie(
        id = id,
        sourceKind = kind,
        name = name,
        year = 2020,
        runtimeTicks = null,
        officialRating = null,
        communityRating = null,
        overview = null,
        genres = emptyList(),
        primaryImageUrl = null,
        backdropImageUrl = null,
        videoBadge = null,
        audioBadge = null,
        played = false,
    )

private class FakeProvider(
    override val kind: MediaSourceKind,
    connected: Boolean,
    serverName: String?,
    private val movies: List<SourceMovie> = emptyList(),
    var deferredResult: CompletableDeferred<Result<List<SourceMovie>>>? = null,
) : MediaSourceProvider {
    private val summaryFlow =
        MutableStateFlow(
            SourceSummary(
                kind = kind,
                connected = connected,
                active = false,
                subtitle = serverName,
                serverName = serverName,
            ),
        )
    override val connectionSummary: StateFlow<SourceSummary> = summaryFlow.asStateFlow()

    var lastLaunchedMovie: SourceMovie? = null
        private set

    override suspend fun loadMovies(
        filter: MediaFilter,
        searchQuery: String?,
    ): Result<List<SourceMovie>> {
        val base = deferredResult?.await() ?: Result.success(movies)
        return base.map { list ->
            val clean = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
            if (clean == null) list else list.filter { it.name.contains(clean, ignoreCase = true) }
        }
    }

    override fun launchMovie(
        context: Context,
        movie: SourceMovie,
        remoteAutoPlay: Boolean,
    ): SourceLaunchResult {
        lastLaunchedMovie = movie
        val playerName = kind.storageKey.replaceFirstChar { it.uppercase() }
        return SourceLaunchResult.Launched(kind, playerName)
    }

    override fun disconnect() {
        summaryFlow.value = summaryFlow.value.copy(connected = false, subtitle = null, serverName = null)
    }
}
