// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.stremio

import android.content.Context
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceMoviesState
import com.tinkernorth.trivia.core.stremio.StremioCatalogCapability
import com.tinkernorth.trivia.core.stremio.StremioClient
import com.tinkernorth.trivia.core.stremio.StremioConfig
import com.tinkernorth.trivia.core.stremio.StremioFailure
import com.tinkernorth.trivia.core.stremio.StremioResult
import com.tinkernorth.trivia.source.sources.MediaSourceHub
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import com.tinkernorth.trivia.source.store.verifyOnlyPrefsFile
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StremioRepositoryTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
        }
    private val server = MockWebServer()
    private lateinit var baseUrl: String
    private lateinit var manifestUrl: String

    @Before
    fun setUp() {
        server.start()
        baseUrl = server.url("/").toString().trimEnd('/')
        manifestUrl = "$baseUrl/manifest.json"
    }

    @After
    fun tearDown() {
        server.close()
    }

    // ── StremioStore ─────────────────────────────────────────────────────────

    @Test
    fun `store persists StremioConfig in stremio_connection prefs, reloads cleanly, and disconnects`() {
        val (context, backing) = mapBackedPrefs()
        val store = StremioStore(context, json)

        assertEquals(StremioConnectionState.Disconnected, store.state.value)

        val config =
            StremioConfig(
                addonManifestUrl = manifestUrl,
                addonName = "Cinemeta",
                catalogId = "top",
                availableMovieCatalogIds = listOf("top", "year", "imdbRating"),
            )
        store.saveConnection(config)

        assertEquals(StremioConnectionState.Connected(config), store.state.value)
        verifyOnlyPrefsFile(context, StremioStore.PREFS_NAME)

        val reopened = StremioStore(context, json)
        assertEquals(StremioConnectionState.Connected(config), reopened.state.value)

        reopened.disconnect()
        assertEquals(StremioConnectionState.Disconnected, reopened.state.value)
        assertFalse(backing.containsKey(StremioStore.KEY_ADDON_CONFIG))
    }

    @Test
    fun `store recovers gracefully from corrupt json, wrong pref types, or invalid urls`() {
        val (corruptContext, _) =
            mapBackedPrefs(mutableMapOf(StremioStore.KEY_ADDON_CONFIG to "{broken-json"))
        assertEquals(StremioConnectionState.Disconnected, StremioStore(corruptContext, json).state.value)

        val (wrongTypeContext, _) =
            mapBackedPrefs(mutableMapOf(StremioStore.KEY_ADDON_CONFIG to 42))
        assertEquals(StremioConnectionState.Disconnected, StremioStore(wrongTypeContext, json).state.value)

        val invalidUrlPayload =
            json.encodeToString(
                StremioConfig(
                    addonManifestUrl = "http://public.example.com/manifest.json",
                    addonName = "Unsafe",
                    catalogId = "top",
                ),
            )
        val (invalidUrlContext, _) =
            mapBackedPrefs(mutableMapOf(StremioStore.KEY_ADDON_CONFIG to invalidUrlPayload))
        assertEquals(StremioConnectionState.Disconnected, StremioStore(invalidUrlContext, json).state.value)
    }

    // ── connectCinemeta & loadMovies & disconnect ────────────────────────────

    @Test
    fun `connectCinemeta provides zero-friction connection, loads movies, and disconnects cleanly`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env =
                createEnv(
                    dispatcher = dispatcher,
                    defaultCinemetaConfig =
                        StremioConfig(
                            addonManifestUrl = manifestUrl,
                            addonName = StremioConfig.DEFAULT_ADDON_NAME,
                            catalogId = StremioConfig.DEFAULT_CATALOG_ID,
                        ),
                )

            assertEquals(MediaSourceKind.STREMIO, env.repository.kind)
            assertEquals(StremioConnectionState.Disconnected, env.repository.connectionState.value)
            assertFalse(env.repository.connectionSummary.value.connected)
            assertTrue(env.repository.loadMovies().isFailure)

            val config = env.repository.connectCinemeta()
            assertEquals("Cinemeta", config.addonName)
            assertEquals("top", config.catalogId)
            assertEquals(StremioConnectionState.Connected(config), env.repository.connectionState.value)
            assertTrue(env.repository.connectionSummary.value.connected)
            assertEquals("Cinemeta", env.repository.connectionSummary.value.serverName)
            assertEquals(0, server.requestCount)

            server.enqueue(
                jsonResponse(
                    """
                    {
                      "metas": [
                        {
                          "id": "tt0133093",
                          "type": "movie",
                          "name": "The Matrix",
                          "releaseInfo": "1999",
                          "runtime": "136 min",
                          "imdbRating": "8.7"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )

            val movies = env.repository.loadMovies(MediaFilter.ALL).getOrThrow()
            assertEquals(1, movies.size)
            assertEquals("The Matrix", movies.first().name)
            assertEquals("stremio:///detail/movie/tt0133093", movies.first().externalPlaybackUri)

            env.repository.disconnect()
            assertEquals(StremioConnectionState.Disconnected, env.repository.connectionState.value)
            assertFalse(env.repository.connectionSummary.value.connected)
            assertNull(env.repository.connectionSummary.value.serverName)
            assertTrue(env.repository.loadMovies().isFailure)
        }

    // ── connectAddon ─────────────────────────────────────────────────────────

    @Test
    fun `connectAddon probes custom addon manifest, selects movie catalog, and rejects invalid or series-only addons`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)

            // Series-only addon -> NoMovieCatalogs, stays disconnected
            server.enqueue(
                jsonResponse(
                    """
                    {
                      "id": "com.example.series",
                      "name": "Series Only",
                      "catalogs": [{"type": "series", "id": "popular"}]
                    }
                    """.trimIndent(),
                ),
            )
            assertEquals(
                StremioResult.Error(StremioFailure.NoMovieCatalogs),
                env.repository.connectAddon(manifestUrl),
            )
            assertEquals(StremioConnectionState.Disconnected, env.repository.connectionState.value)

            // Invalid URL -> InvalidUrl without hitting network
            assertEquals(
                StremioResult.Error(StremioFailure.InvalidUrl),
                env.repository.connectAddon("ftp://invalid.example.com/manifest.json"),
            )

            // Valid custom movie addon with base URL (no /manifest.json suffix)
            server.enqueue(
                jsonResponse(
                    """
                    {
                      "id": "com.example.cinema",
                      "name": "Cinema Picks",
                      "description": "Curated films",
                      "catalogs": [
                        {"type": "series", "id": "shows"},
                        {"type": "movie", "id": "curated", "name": "Curated"},
                        {"type": "movie", "id": "year", "name": "Recent"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val connected = (env.repository.connectAddon(baseUrl) as StremioResult.Success).value
            assertEquals(manifestUrl, connected.addonManifestUrl)
            assertEquals("Cinema Picks", connected.addonName)
            assertEquals("curated", connected.catalogId)
            assertEquals(listOf("curated", "year"), connected.availableMovieCatalogIds)
            assertEquals(StremioConnectionState.Connected(connected), env.repository.connectionState.value)
            assertEquals("Cinema Picks", env.repository.connectionSummary.value.serverName)

            // Load movies from custom catalog and verify HTTP error mapping
            server.enqueue(MockResponse.Builder().code(502).build())
            val failed = env.repository.loadMovies(MediaFilter.ALL)
            assertTrue(failed.isFailure)
            assertTrue(failed.exceptionOrNull()?.message?.contains("502") == true)
        }

    // ── launchMovie: installed vs not installed vs fallback ──────────────────

    @Test
    fun `launchMovie opens stremio detail deep link when installed and reports AppNotInstalled when absent`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val launchedDeepLinks = mutableListOf<String>()
            val installedEnv =
                createEnv(
                    dispatcher = dispatcher,
                    launchDelegate =
                        object : StremioLauncher.LaunchDelegate {
                            override fun isStremioInstalled(context: Context): Boolean = true

                            override fun tryLaunchDetail(
                                context: Context,
                                deepLink: String,
                            ): Boolean {
                                launchedDeepLinks += deepLink
                                return true
                            }

                            override fun tryLaunchPackage(context: Context): StremioLauncher.LaunchPackageOutcome =
                                StremioLauncher.LaunchPackageOutcome.Launched
                        },
                )

            val movie = sampleMovie(id = "tt0133093", imdbId = "tt0133093")
            val context = mockk<Context>(relaxed = true)
            assertTrue(installedEnv.repository.isStremioInstalled(context))
            assertEquals(
                SourceLaunchResult.Launched(MediaSourceKind.STREMIO, "Stremio"),
                installedEnv.repository.launchMovie(context, movie, remoteAutoPlay = true),
            )
            assertEquals(listOf("stremio:///detail/movie/tt0133093"), launchedDeepLinks)

            // Demo movie returns DemoPreview without touching delegate
            val demoMovie = movie.copy(isDemo = true)
            assertEquals(
                SourceLaunchResult.DemoPreview(movie.name),
                installedEnv.repository.launchMovie(context, demoMovie, remoteAutoPlay = false),
            )

            // Invalid movie ID returns Failed
            val invalidMovie = movie.copy(id = "../bad", imdbId = null, externalPlaybackUri = null)
            assertTrue(
                installedEnv.repository.launchMovie(context, invalidMovie, remoteAutoPlay = false) is SourceLaunchResult.Failed,
            )

            // Not installed -> AppNotInstalled without attempting deep link
            var detailCalledWhenMissing = false
            val missingEnv =
                createEnv(
                    dispatcher = dispatcher,
                    launchDelegate =
                        object : StremioLauncher.LaunchDelegate {
                            override fun isStremioInstalled(context: Context): Boolean = false

                            override fun tryLaunchDetail(
                                context: Context,
                                deepLink: String,
                            ): Boolean {
                                detailCalledWhenMissing = true
                                return true
                            }

                            override fun tryLaunchPackage(context: Context): StremioLauncher.LaunchPackageOutcome =
                                StremioLauncher.LaunchPackageOutcome.NotInstalled
                        },
                )
            assertFalse(missingEnv.repository.isStremioInstalled(context))
            assertEquals(
                SourceLaunchResult.AppNotInstalled(MediaSourceKind.STREMIO, "Stremio"),
                missingEnv.repository.launchMovie(context, movie, remoteAutoPlay = true),
            )
            assertFalse(detailCalledWhenMissing)

            // Installed, deep link fails, package launch fallback succeeds
            val fallbackEnv =
                createEnv(
                    dispatcher = dispatcher,
                    launchDelegate =
                        object : StremioLauncher.LaunchDelegate {
                            override fun isStremioInstalled(context: Context): Boolean = true

                            override fun tryLaunchDetail(
                                context: Context,
                                deepLink: String,
                            ): Boolean = false

                            override fun tryLaunchPackage(context: Context): StremioLauncher.LaunchPackageOutcome =
                                StremioLauncher.LaunchPackageOutcome.Launched
                        },
                )
            assertEquals(
                SourceLaunchResult.Launched(MediaSourceKind.STREMIO, "Stremio"),
                fallbackEnv.repository.launchMovie(context, movie, remoteAutoPlay = false),
            )
        }

    // ── MediaSourceHub Integration ───────────────────────────────────────────

    @Test
    fun `StremioRepository integrates cleanly with MediaSourceHub as a MediaSourceProvider`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val launchedUris = mutableListOf<String>()
            val env =
                createEnv(
                    dispatcher = dispatcher,
                    defaultCinemetaConfig =
                        StremioConfig(
                            addonManifestUrl = manifestUrl,
                            addonName = "Cinemeta",
                            catalogId = "top",
                        ),
                    launchDelegate =
                        object : StremioLauncher.LaunchDelegate {
                            override fun isStremioInstalled(context: Context): Boolean = true

                            override fun tryLaunchDetail(
                                context: Context,
                                deepLink: String,
                            ): Boolean {
                                launchedUris += deepLink
                                return true
                            }

                            override fun tryLaunchPackage(context: Context): StremioLauncher.LaunchPackageOutcome =
                                StremioLauncher.LaunchPackageOutcome.Launched
                        },
                )
            val (hubContext, _) = mapBackedPrefs()
            val hub = MediaSourceHub(hubContext, setOf(env.repository), backgroundScope)
            hub.selectSource(MediaSourceKind.STREMIO)
            env.repository.connectCinemeta()

            server.enqueue(
                jsonResponse(
                    """
                    {
                      "metas": [
                        {"id": "tt1375666", "type": "movie", "name": "Inception", "releaseInfo": "2010", "runtime": "148 min"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )

            val ready = hub.loadMovies(MediaFilter.ALL) as SourceMoviesState.Ready
            assertEquals(MediaSourceKind.STREMIO, ready.sourceKind)
            assertEquals(listOf("Inception"), ready.movies.map { it.name })

            val launchResult =
                hub.launchById(
                    context = mockk(relaxed = true),
                    sourceKind = MediaSourceKind.STREMIO,
                    movieId = "tt1375666",
                    title = "Inception",
                    imdbId = "tt1375666",
                )
            assertEquals(SourceLaunchResult.Launched(MediaSourceKind.STREMIO, "Stremio"), launchResult)
            assertEquals(listOf("stremio:///detail/movie/tt1375666"), launchedUris)

            hub.disconnect(MediaSourceKind.STREMIO)
            assertEquals(StremioConnectionState.Disconnected, env.repository.connectionState.value)
        }

    @Test
    fun `connectAddon persists catalogCapabilities through StremioStore and loadMoviesPage paginates`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            assertTrue(env.repository.loadMoviesPage().isFailure)

            server.enqueue(
                jsonResponse(
                    """
                    {
                      "id": "com.example.paged",
                      "name": "Paged Cinema",
                      "catalogs": [
                        {
                          "type": "movie",
                          "id": "curated",
                          "extra": [{"name": "skip"}]
                        },
                        {
                          "type": "movie",
                          "id": "finder",
                          "extra": [{"name": "search", "isRequired": true}, {"name": "skip"}]
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )

            val connected = (env.repository.connectAddon(baseUrl) as StremioResult.Success).value
            val expectedCapabilities =
                listOf(
                    StremioCatalogCapability(id = "curated", supportsSkip = true, supportsSearch = false, searchOnly = false),
                    StremioCatalogCapability(id = "finder", supportsSkip = true, supportsSearch = true, searchOnly = true),
                )
            assertEquals(expectedCapabilities, connected.catalogCapabilities)
            val persisted = (env.store.state.value as StremioConnectionState.Connected).config
            assertEquals(expectedCapabilities, persisted.catalogCapabilities)

            server.enqueue(
                jsonResponse(
                    """
                    {
                      "metas": [
                        {"id": "tt0000001", "type": "movie", "name": "First Film"},
                        {"id": "tt0000002", "type": "movie", "name": "Second Film"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(
                jsonResponse(
                    """
                    {
                      "metas": [
                        {"id": "tt0000003", "type": "movie", "name": "Third Film"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(MockResponse.Builder().code(404).build())

            val page0 = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 2).getOrThrow()
            assertEquals(listOf("First Film", "Second Film"), page0.items.map { it.name })
            assertTrue(page0.hasMore)
            assertEquals("v1|curated|browse|2", page0.nextCursor)

            val page1 = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = page0.nextCursor, pageSize = 2).getOrThrow()
            assertEquals(listOf("Third Film"), page1.items.map { it.name })
            assertTrue(page1.hasMore)
            assertEquals("v1|curated|browse|3", page1.nextCursor)

            val page2 = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = page1.nextCursor, pageSize = 2).getOrThrow()
            assertTrue(page2.items.isEmpty())
            assertFalse(page2.hasMore)
            assertNull(page2.nextCursor)
        }

    private fun TestScope.createEnv(
        dispatcher: CoroutineDispatcher,
        defaultCinemetaConfig: StremioConfig = StremioConfig(),
        launchDelegate: StremioLauncher.LaunchDelegate =
            object : StremioLauncher.LaunchDelegate {
                override fun isStremioInstalled(context: Context): Boolean = true

                override fun tryLaunchDetail(
                    context: Context,
                    deepLink: String,
                ): Boolean = true

                override fun tryLaunchPackage(context: Context): StremioLauncher.LaunchPackageOutcome =
                    StremioLauncher.LaunchPackageOutcome.Launched
            },
    ): TestEnv {
        val (context, _) = mapBackedPrefs()
        val store = StremioStore(context, json)
        val client =
            StremioClient(
                json = json,
                appVersion = "1.0.0-test",
                localNetworkAllowed = { true },
                connectTimeoutMs = 2_000,
                readTimeoutMs = 500,
            )
        val launcher = StremioLauncher(launchDelegate = launchDelegate)
        val repository =
            StremioRepository(
                store = store,
                client = client,
                launcher = launcher,
                appScope = backgroundScope,
                io = dispatcher,
                defaultCinemetaConfig = defaultCinemetaConfig,
            )
        return TestEnv(store = store, repository = repository)
    }

    private data class TestEnv(
        val store: StremioStore,
        val repository: StremioRepository,
    )

    private fun sampleMovie(
        id: String,
        imdbId: String? = id,
    ): SourceMovie =
        SourceMovie(
            id = id,
            sourceKind = MediaSourceKind.STREMIO,
            name = "The Matrix",
            year = 1999,
            runtimeTicks = SourceMovie.minutesToTicks(136),
            officialRating = null,
            communityRating = 8.7,
            overview = "A hacker learns the truth about reality.",
            genres = listOf("Action", "Sci-Fi"),
            primaryImageUrl = "https://images.metahub.space/poster/medium/tt0133093/img",
            backdropImageUrl = "https://images.metahub.space/background/medium/tt0133093/img",
            videoBadge = null,
            audioBadge = null,
            played = false,
            externalPlaybackUri = "stremio:///detail/movie/$id",
            imdbId = imdbId,
        )

    private fun jsonResponse(body: String): MockResponse =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()
}
