// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.sources

import android.content.Context
import com.tinkernorth.trivia.core.jellyfin.DiscoveredJellyfinServer
import com.tinkernorth.trivia.core.jellyfin.JellyfinClient
import com.tinkernorth.trivia.core.jellyfin.JellyfinServerConfig
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceMoviesState
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.source.jellyfin.JellyfinDiscoveryGateway
import com.tinkernorth.trivia.source.jellyfin.JellyfinLaunchResult
import com.tinkernorth.trivia.source.jellyfin.JellyfinLauncher
import com.tinkernorth.trivia.source.jellyfin.JellyfinRepository
import com.tinkernorth.trivia.source.jellyfin.JellyfinStore
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import com.tinkernorth.trivia.source.store.verifyOnlyPrefsFile
import io.mockk.mockk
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

            // Disconnect active Kodi -> promotes Plex, clears Kodi's movie count, and starts loading Plex.
            hub.loadMovies(MediaFilter.ALL, null)
            assertEquals(1, hub.summaryOf(MediaSourceKind.KODI).movieCount)
            hub.disconnect(MediaSourceKind.KODI)
            assertEquals(MediaSourceKind.PLEX, hub.activeSourceKind.value)
            assertEquals("plex", backing[MediaSourceHub.KEY_ACTIVE_SOURCE])
            assertEquals(SourceMoviesState.Loading, hub.moviesState.value)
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
    fun `switching sources mid-load discards stale results from the previous source`() =
        runTest {
            val (context, _) = mapBackedPrefs()
            val gate = CompletableDeferred<Result<List<SourceMovie>>>()
            val slowPlex =
                FakeProvider(
                    kind = MediaSourceKind.PLEX,
                    connected = true,
                    serverName = "Slow Plex",
                    deferredResult = gate,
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

            // Switch to Stremio while Plex load is still in flight.
            hub.selectSource(MediaSourceKind.STREMIO)
            assertEquals(SourceMoviesState.Idle, hub.moviesState.value)

            val stremioReady = hub.loadMovies() as SourceMoviesState.Ready
            assertEquals(MediaSourceKind.STREMIO, stremioReady.sourceKind)
            assertEquals(1, hub.summaryOf(MediaSourceKind.STREMIO).movieCount)

            // Stale Plex load finishes later and must not overwrite Stremio's ready state or record a stale count.
            gate.complete(Result.success(listOf(fakeMovie("p1", MediaSourceKind.PLEX, "Late"))))
            slowJob.await()
            assertEquals(stremioReady, hub.moviesState.value)
            assertNull(hub.summaryOf(MediaSourceKind.PLEX).movieCount)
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

    private fun MediaSourceHub.summaryOf(kind: MediaSourceKind): SourceSummary = sourceSummaries.value.first { it.kind == kind }

    private fun MediaSourceHub.connectedSummaryOf(kind: MediaSourceKind): SourceSummary =
        connectedRealSources.value.first { it.kind == kind }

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
}
