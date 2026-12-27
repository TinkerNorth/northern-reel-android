// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.kodi

import android.content.Context
import com.tinkernorth.trivia.core.kodi.KodiBasicAuth
import com.tinkernorth.trivia.core.kodi.KodiClient
import com.tinkernorth.trivia.core.kodi.KodiFailure
import com.tinkernorth.trivia.core.kodi.KodiResult
import com.tinkernorth.trivia.core.kodi.KodiServerConfig
import com.tinkernorth.trivia.core.kodi.KodiServerInfo
import com.tinkernorth.trivia.core.kodi.KodiUrlNormalizer
import com.tinkernorth.trivia.core.net.BYTES_PER_MB
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceMoviesState
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.sources.MediaSourceHub
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import com.tinkernorth.trivia.source.store.verifyOnlyPrefsFile
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class KodiRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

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

    // ── KodiStore ────────────────────────────────────────────────────────────

    @Test
    fun `store persists server config in kodi_connection prefs and recovers from corrupt entries`() {
        val (context, backing) = mapBackedPrefs()
        val store = KodiStore(context, json)
        assertEquals(KodiConnectionState.Disconnected, store.state.value)

        val config =
            KodiServerConfig(
                serverUrl = baseUrl,
                serverName = "Kodi 21.1",
                username = "kodi",
                password = "secret",
            )
        store.saveConnection(config)
        assertEquals(KodiConnectionState.Connected(config), store.state.value)
        verifyOnlyPrefsFile(context, KodiStore.PREFS_NAME)

        val reopened = KodiStore(context, json)
        assertEquals(KodiConnectionState.Connected(config), reopened.state.value)

        reopened.disconnect()
        assertEquals(KodiConnectionState.Disconnected, reopened.state.value)
        assertFalse(backing.containsKey(KodiStore.KEY_SERVER_CONFIG))

        val (corruptContext, _) = mapBackedPrefs(mutableMapOf(KodiStore.KEY_SERVER_CONFIG to "{corrupt"))
        assertEquals(KodiConnectionState.Disconnected, KodiStore(corruptContext, json).state.value)

        val (wrongTypeContext, _) = mapBackedPrefs(mutableMapOf(KodiStore.KEY_SERVER_CONFIG to 123))
        assertEquals(KodiConnectionState.Disconnected, KodiStore(wrongTypeContext, json).state.value)
    }

    // ── Connect, artwork Basic Auth registration, loadMovies, disconnect ─────

    @Test
    fun `connect persists config, registers artwork Basic Auth headers, loads movies, and clears headers on disconnect`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher, kodiInstalled = true)

            assertFalse(env.repository.connectionSummary.value.connected)
            assertTrue(env.repository.loadMovies().isFailure)

            enqueuePingAndInfo(name = "Kodi", major = 21, minor = 1)
            val connected =
                env.repository.connect(
                    serverUrl = "$baseUrl/jsonrpc",
                    username = "kodi",
                    password = "secret",
                ) as KodiResult.Success

            assertEquals(baseUrl, connected.value.serverUrl)
            assertEquals("Kodi 21.1", connected.value.serverName)
            assertEquals(KodiConnectionState.Connected(connected.value), env.repository.connectionState.value)

            // Artwork loader has Basic Auth registered for Kodi /image/... requests.
            val expectedAuth = KodiBasicAuth.encodeHeaderOrNull("kodi", "secret")!!
            assertEquals(
                mapOf("Authorization" to expectedAuth),
                env.artworkLoader.headersForUrl("$baseUrl/image/poster.jpg"),
            )

            runCurrent()
            assertTrue(env.repository.connectionSummary.value.connected)
            assertEquals("Kodi 21.1", env.repository.connectionSummary.value.serverName)

            // Reopening repository from persisted store restores Basic Auth headers automatically.
            val freshArtworkLoader = createArtworkLoader(dispatcher)
            KodiRepository(
                store = KodiStore(env.prefsContext, json),
                client = env.client,
                launcher = env.launcher,
                artworkLoader = freshArtworkLoader,
                appScope = backgroundScope,
                io = dispatcher,
            )
            assertEquals(
                mapOf("Authorization" to expectedAuth),
                freshArtworkLoader.headersForUrl("$baseUrl/image/fanart.jpg"),
            )

            // loadMovies returns mapped SourceMovies.
            server.enqueue(
                jsonResponse(
                    """
                    {
                      "id": 3,
                      "jsonrpc": "2.0",
                      "result": {
                        "movies": [
                          {
                            "movieid": 15,
                            "title": "Interstellar",
                            "year": 2014,
                            "runtime": 10140,
                            "playcount": 0,
                            "art": {"poster": "image://poster.jpg/"},
                            "streamdetails": {
                              "video": [{"width": 3840, "height": 2160, "hdrtype": "hdr10"}],
                              "audio": [{"codec": "truehd", "channels": 8}]
                            }
                          }
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )
            val movies = env.repository.loadMovies(MediaFilter.ALL).getOrThrow()
            assertEquals(1, movies.size)
            assertEquals("15", movies.first().id)
            assertEquals("Interstellar", movies.first().name)
            assertEquals("4K HDR", movies.first().videoBadge)
            assertEquals("TrueHD 7.1", movies.first().audioBadge)

            // Disconnect clears persisted state and strips Basic Auth headers from artwork loader.
            env.repository.disconnect()
            runCurrent()
            assertEquals(KodiConnectionState.Disconnected, env.repository.connectionState.value)
            assertFalse(env.repository.connectionSummary.value.connected)
            assertEquals(emptyMap<String, String>(), env.artworkLoader.headersForUrl("$baseUrl/image/poster.jpg"))
        }

    @Test
    fun `connectLocalDefault targets default loopback url and blank connect falls back to local default`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val (prefsContext, _) = mapBackedPrefs()
            val store = KodiStore(prefsContext, json)
            val mockClient = mockk<KodiClient>()
            every { mockClient.pingAndGetInfo("http://127.0.0.1:8080", "", "") } returns
                KodiResult.Success(KodiServerInfo(name = "Kodi", versionMajor = 21, versionMinor = 1))
            val launcher =
                KodiLauncher(
                    client = mockClient,
                    appScope = backgroundScope,
                    io = dispatcher,
                    localRetryScheduleMs = listOf(0L),
                    remoteRetryScheduleMs = listOf(0L),
                    launchDelegate = FakeLaunchDelegate(installed = true),
                    isLocalTarget = { true },
                )
            val repository = KodiRepository(store, mockClient, launcher, createArtworkLoader(dispatcher), backgroundScope, dispatcher)

            assertEquals("http://127.0.0.1:8080", KodiServerConfig().serverUrl)
            assertEquals("http://127.0.0.1:8080", KodiUrlNormalizer.DEFAULT_LOCAL_URL)

            val localResult = repository.connectLocalDefault() as KodiResult.Success
            assertEquals("http://127.0.0.1:8080", localResult.value.serverUrl)
            assertEquals("Kodi 21.1", localResult.value.serverName)
            verify(exactly = 1) { mockClient.pingAndGetInfo("http://127.0.0.1:8080", "", "") }

            // Blank connect() also defaults cleanly to 127.0.0.1:8080.
            val blankResult = repository.connect("   ") as KodiResult.Success
            assertEquals("http://127.0.0.1:8080", blankResult.value.serverUrl)
            verify(exactly = 2) { mockClient.pingAndGetInfo("http://127.0.0.1:8080", "", "") }

            // Invalid host returns InvalidUrl without clearing an existing connection.
            assertEquals(KodiResult.Error(KodiFailure.InvalidUrl), repository.connect("ftp://bad-scheme"))
        }

    @Test
    fun `connectionSummary updates synchronously after connect and disconnect`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher, kodiInstalled = true)

            assertFalse(env.repository.connectionSummary.value.connected)

            enqueuePingAndInfo(name = "Kodi", major = 21, minor = 1)
            val result = env.repository.connect(serverUrl = baseUrl, username = "kodi", password = "secret")
            assertTrue(result is KodiResult.Success)
            assertTrue(env.repository.connectionSummary.value.connected)
            assertEquals("Kodi 21.1", env.repository.connectionSummary.value.serverName)

            env.repository.disconnect()
            assertFalse(env.repository.connectionSummary.value.connected)
            assertNull(env.repository.connectionSummary.value.serverName)
        }

    @Test
    fun `loadMovies wraps Unauthorized and LocalNetworkRequired failures in typed SourceLoadException`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher, kodiInstalled = true)
            env.store.saveConnection(KodiServerConfig(serverUrl = baseUrl, serverName = "Kodi 21.1"))

            server.enqueue(MockResponse.Builder().code(401).build())
            val unauthorized = env.repository.loadMovies(MediaFilter.ALL)
            assertTrue(unauthorized.isFailure)
            val unauthorizedError = unauthorized.exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Unauthorized, unauthorizedError?.reason)

            val gatedClient =
                KodiClient(
                    json = json,
                    appVersion = "1.0.0",
                    localNetworkAllowed = { false },
                    connectTimeoutMs = 2_000,
                    readTimeoutMs = 1_000,
                )
            val (gatedContext, _) = mapBackedPrefs()
            val gatedStore = KodiStore(gatedContext, json)
            gatedStore.saveConnection(KodiServerConfig(serverUrl = "http://192.168.1.50:8080", serverName = "Kodi LAN"))
            val gatedRepo =
                KodiRepository(
                    store = gatedStore,
                    client = gatedClient,
                    launcher = env.launcher,
                    artworkLoader = env.artworkLoader,
                    appScope = backgroundScope,
                    io = dispatcher,
                )
            val lanBlocked = gatedRepo.loadMovies(MediaFilter.ALL)
            assertTrue(lanBlocked.isFailure)
            val lanError = lanBlocked.exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.LocalNetworkRequired, lanError?.reason)
        }

    // ── KodiLauncher (local TV with retry + remote LAN HTPC) ─────────────────

    @Test
    fun `default local retry schedule spans at least 6000ms for cold Kodi startup`() {
        val schedule = KodiLauncher.DEFAULT_LOCAL_RETRY_SCHEDULE_MS
        assertTrue("Expected non-empty retry schedule", schedule.isNotEmpty())
        assertEquals(0L, schedule.first())
        assertEquals(schedule.sorted(), schedule)
        val totalSpanMs = schedule.last() - schedule.first()
        assertTrue(
            "Expected local retry schedule to span at least 6000ms, was ${totalSpanMs}ms ($schedule)",
            totalSpanMs >= MIN_LOCAL_RETRY_SPAN_MS,
        )
    }

    @Test
    fun `local launch brings kodi app to foreground and retries Player_Open at 0ms, 1_2s, and 2_5s`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher, kodiInstalled = true)
            env.store.saveConnection(KodiServerConfig(serverUrl = baseUrl, serverName = "Kodi 21.1"))

            // Simulate Kodi cold-starting: 0ms and 1.2s fail with 503, 2.5s succeeds!
            server.enqueue(MockResponse.Builder().code(503).build())
            server.enqueue(MockResponse.Builder().code(503).build())
            server.enqueue(jsonResponse("""{"id":1,"jsonrpc":"2.0","result":"OK"}"""))

            val result = env.repository.launchMovie(mockk(relaxed = true), sampleMovie("42"), remoteAutoPlay = true)

            assertEquals(SourceLaunchResult.Launched(MediaSourceKind.KODI, "Kodi"), result)
            assertEquals(1, env.delegate.launchAppCalls)

            // Attempt 1 fires immediately at 0ms.
            runCurrent()
            assertEquals(1, server.requestCount)

            // Attempt 2 fires at 1.2s.
            advanceTimeBy(1_199L)
            runCurrent()
            assertEquals(1, server.requestCount)
            advanceTimeBy(1L)
            runCurrent()
            assertEquals(2, server.requestCount)

            // Attempt 3 fires at 2.5s (1.3s later) and succeeds.
            advanceTimeBy(1_299L)
            runCurrent()
            assertEquals(2, server.requestCount)
            advanceTimeBy(1L)
            runCurrent()
            assertEquals(3, server.requestCount)

            val lastReq =
                buildList {
                    repeat(3) { add(server.takeRequest()) }
                }.last()
            assertEquals("/jsonrpc", lastReq.target)
            assertTrue(lastReq.body!!.utf8().contains(""""method":"Player.Open""""))
            assertTrue(lastReq.body!!.utf8().contains(""""movieid":42"""))
        }

    @Test
    fun `local launch stops retrying early on first success or non-retryable auth failure`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher, kodiInstalled = true)
            env.store.saveConnection(KodiServerConfig(serverUrl = baseUrl, serverName = "Kodi 21.1"))

            // Immediate success on attempt 1 -> does not retry at 1.2s or 2.5s.
            server.enqueue(jsonResponse("""{"id":1,"jsonrpc":"2.0","result":"OK"}"""))
            val launched = env.repository.launchMovie(mockk(relaxed = true), sampleMovie("11"), remoteAutoPlay = true)
            assertEquals(SourceLaunchResult.Launched(MediaSourceKind.KODI, "Kodi"), launched)
            advanceUntilIdle()
            assertEquals(1, server.requestCount)
            server.takeRequest()

            // Non-retryable 401 -> aborts after single attempt.
            server.enqueue(MockResponse.Builder().code(401).build())
            env.repository.launchMovie(mockk(relaxed = true), sampleMovie("12"), remoteAutoPlay = true)
            advanceUntilIdle()
            assertEquals(2, server.requestCount)
        }

    @Test
    fun `local loopback target returns AppNotInstalled when kodi app is absent`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher, kodiInstalled = false)
            env.store.saveConnection(KodiServerConfig(serverUrl = baseUrl, serverName = "Kodi 21.1"))

            val result = env.repository.launchMovie(mockk(relaxed = true), sampleMovie("42"), remoteAutoPlay = true)

            assertEquals(SourceLaunchResult.AppNotInstalled(MediaSourceKind.KODI, "Kodi"), result)
            assertEquals(0, env.delegate.launchAppCalls)
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `remote LAN Kodi host fires Player_Open directly without requiring local kodi app`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val delegate = FakeLaunchDelegate(installed = false)
            val client =
                KodiClient(
                    json = json,
                    appVersion = "1.0.0",
                    localNetworkAllowed = { true },
                    connectTimeoutMs = 2_000,
                    readTimeoutMs = 1_000,
                )

            // Verify target locality classification for loopback, own LAN IP, and remote HTPC IP.
            assertTrue(isLocalKodiUrl("http://127.0.0.1:8080") { emptySet() })
            assertTrue(isLocalKodiUrl("http://192.168.1.42:8080") { setOf("192.168.1.42") })
            assertFalse(isLocalKodiUrl("http://192.168.1.99:8080") { setOf("192.168.1.42") })

            // Remote LAN host with Kodi NOT installed locally sends Player.Open over HTTP directly.
            server.enqueue(jsonResponse("""{"id":1,"jsonrpc":"2.0","result":"OK"}"""))
            val remoteLauncher =
                KodiLauncher(
                    client = client,
                    appScope = this,
                    io = dispatcher,
                    localRetryScheduleMs = KodiLauncher.DEFAULT_LOCAL_RETRY_SCHEDULE_MS,
                    remoteRetryScheduleMs = listOf(0L),
                    launchDelegate = delegate,
                    isLocalTarget = { false },
                )
            val remoteConfig = KodiServerConfig(serverUrl = baseUrl, serverName = "LibreELEC HTPC")
            val remoteResult = remoteLauncher.launchMovie(mockk(relaxed = true), sampleMovie("77"), remoteConfig)
            assertEquals(SourceLaunchResult.Launched(MediaSourceKind.KODI, "Kodi"), remoteResult)
            assertEquals(0, delegate.launchAppCalls)

            advanceUntilIdle()
            assertEquals(1, server.requestCount)
            val req = server.takeRequest()
            assertEquals("/jsonrpc", req.target)
            assertTrue(req.body!!.utf8().contains(""""method":"Player.Open""""))
            assertTrue(req.body!!.utf8().contains(""""movieid":77"""))

            // Demo and invalid movie IDs return DemoPreview / Failed safely.
            assertEquals(
                SourceLaunchResult.DemoPreview("Demo Film"),
                remoteLauncher.launchMovie(mockk(relaxed = true), sampleMovie("1").copy(name = "Demo Film", isDemo = true), remoteConfig),
            )
            assertTrue(
                remoteLauncher.launchMovie(mockk(relaxed = true), sampleMovie("not-an-int"), remoteConfig) is SourceLaunchResult.Failed,
            )
            assertTrue(
                remoteLauncher.launchMovie(mockk(relaxed = true), sampleMovie("5"), null) is SourceLaunchResult.Failed,
            )
        }

    @Test
    fun `kodi provider integrates cleanly with MediaSourceHub for browse, launch, and disconnect`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher, kodiInstalled = true)
            val (hubContext, _) = mapBackedPrefs()
            val hub = MediaSourceHub(hubContext, setOf(env.repository), backgroundScope)
            hub.selectSource(MediaSourceKind.KODI)

            enqueuePingAndInfo(name = "Kodi", major = 21, minor = 2)
            assertTrue(env.repository.connect(baseUrl) is KodiResult.Success)
            runCurrent()

            val summary = hub.sourceSummaries.value.single()
            assertEquals(MediaSourceKind.KODI, summary.kind)
            assertTrue(summary.connected)
            assertTrue(summary.active)
            assertEquals("Kodi 21.2", summary.serverName)

            server.enqueue(
                jsonResponse(
                    """
                    {
                      "id": 10,
                      "jsonrpc": "2.0",
                      "result": {
                        "movies": [{"movieid": 5, "title": "Arrival", "year": 2016}]
                      }
                    }
                    """.trimIndent(),
                ),
            )
            val ready = hub.loadMovies(MediaFilter.ALL) as SourceMoviesState.Ready
            assertEquals(MediaSourceKind.KODI, ready.sourceKind)
            assertEquals(listOf("Arrival"), ready.movies.map { it.name })

            server.enqueue(jsonResponse("""{"id":11,"jsonrpc":"2.0","result":"OK"}"""))
            val launched = hub.launchMovie(mockk(relaxed = true), ready.movies.first())
            assertEquals(SourceLaunchResult.Launched(MediaSourceKind.KODI, "Kodi"), launched)
            advanceUntilIdle()

            hub.disconnect(MediaSourceKind.KODI)
            runCurrent()
            val disconnectedSummary = hub.sourceSummaries.value.single()
            assertFalse(disconnectedSummary.connected)
            assertEquals(SourceMoviesState.Idle, hub.moviesState.value)
        }

    @Test
    fun `loadMoviesPage walks pages via cursor and returns empty terminal page on invalid cursors`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher, kodiInstalled = true)
            assertTrue(env.repository.loadMoviesPage().isFailure)

            env.store.saveConnection(KodiServerConfig(serverUrl = baseUrl, serverName = "Kodi 21.1"))
            server.enqueue(
                jsonResponse(
                    """
                    {
                      "id": 1,
                      "jsonrpc": "2.0",
                      "result": {
                        "limits": {"start": 0, "end": 2, "total": 3},
                        "movies": [
                          {"movieid": 1, "title": "Alien"},
                          {"movieid": 2, "title": "Arrival"}
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(
                jsonResponse(
                    """
                    {
                      "id": 2,
                      "jsonrpc": "2.0",
                      "result": {
                        "limits": {"start": 2, "end": 3, "total": 3},
                        "movies": [
                          {"movieid": 3, "title": "Dune"}
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )

            val page0 = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 2).getOrThrow()
            assertEquals(listOf("Alien", "Arrival"), page0.items.map { it.name })
            assertEquals(3, page0.totalCount)
            assertTrue(page0.hasMore)
            assertEquals("2", page0.nextCursor)

            val page1 = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = page0.nextCursor, pageSize = 2).getOrThrow()
            assertEquals(listOf("Dune"), page1.items.map { it.name })
            assertEquals(3, page1.totalCount)
            assertFalse(page1.hasMore)
            assertNull(page1.nextCursor)

            val requestsBeforeInvalid = server.requestCount
            for (badCursor in listOf("", "   ", "abc", "-1", "+5", " 0 ", "99999999999999999999")) {
                val empty = env.repository.loadMoviesPage(cursor = badCursor).getOrThrow()
                assertTrue(empty.items.isEmpty())
                assertNull(empty.totalCount)
                assertFalse(empty.hasMore)
                assertNull(empty.nextCursor)
            }
            assertEquals(requestsBeforeInvalid, server.requestCount)
        }

    @Test
    fun `loadMoviesPage wraps Unauthorized and LocalNetworkRequired in typed SourceLoadException`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher, kodiInstalled = true)
            env.store.saveConnection(KodiServerConfig(serverUrl = baseUrl, serverName = "Kodi 21.1"))

            server.enqueue(MockResponse.Builder().code(401).build())
            val unauthorized = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = "20", pageSize = 20)
            assertTrue(unauthorized.isFailure)
            val unauthorizedError = unauthorized.exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Unauthorized, unauthorizedError?.reason)

            val gatedClient =
                KodiClient(
                    json = json,
                    appVersion = "1.0.0",
                    localNetworkAllowed = { false },
                    connectTimeoutMs = 2_000,
                    readTimeoutMs = 1_000,
                )
            val (gatedContext, _) = mapBackedPrefs()
            val gatedStore = KodiStore(gatedContext, json)
            gatedStore.saveConnection(KodiServerConfig(serverUrl = "http://192.168.1.50:8080", serverName = "Kodi LAN"))
            val gatedRepo =
                KodiRepository(
                    store = gatedStore,
                    client = gatedClient,
                    launcher = env.launcher,
                    artworkLoader = env.artworkLoader,
                    appScope = backgroundScope,
                    io = dispatcher,
                )
            val lanBlocked = gatedRepo.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 50)
            assertTrue(lanBlocked.isFailure)
            val lanError = lanBlocked.exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.LocalNetworkRequired, lanError?.reason)
        }

    private fun enqueuePingAndInfo(
        name: String,
        major: Int,
        minor: Int,
    ) {
        server.enqueue(jsonResponse("""{"id":1,"jsonrpc":"2.0","result":"pong"}"""))
        server.enqueue(
            jsonResponse(
                """{"id":2,"jsonrpc":"2.0","result":{"name":"$name","version":{"major":$major,"minor":$minor}}}""",
            ),
        )
    }

    private fun TestScope.createEnv(
        dispatcher: CoroutineDispatcher,
        kodiInstalled: Boolean,
    ): TestEnv {
        val (prefsContext, _) = mapBackedPrefs()
        val store = KodiStore(prefsContext, json)
        val client =
            KodiClient(
                json = json,
                appVersion = "1.0.0",
                localNetworkAllowed = { true },
                connectTimeoutMs = 2_000,
                readTimeoutMs = 1_000,
            )
        val delegate = FakeLaunchDelegate(installed = kodiInstalled)
        val launcher =
            KodiLauncher(
                client = client,
                appScope = this,
                io = dispatcher,
                localRetryScheduleMs = KodiLauncher.DEFAULT_LOCAL_RETRY_SCHEDULE_MS,
                remoteRetryScheduleMs = KodiLauncher.DEFAULT_REMOTE_RETRY_SCHEDULE_MS,
                launchDelegate = delegate,
                isLocalTarget = { url -> isLocalKodiUrl(url) { emptySet() } },
            )
        val artworkLoader = createArtworkLoader(dispatcher)
        val repository = KodiRepository(store, client, launcher, artworkLoader, backgroundScope, dispatcher)
        return TestEnv(
            prefsContext = prefsContext,
            store = store,
            client = client,
            delegate = delegate,
            launcher = launcher,
            artworkLoader = artworkLoader,
            repository = repository,
        )
    }

    private fun createArtworkLoader(dispatcher: CoroutineDispatcher): RemoteArtworkLoader =
        RemoteArtworkLoader(
            memoryCacheBytes = 2 * BYTES_PER_MB,
            io = dispatcher,
            diskCacheDir = { File(tempFolder.root, "kodi_art") },
            decodeAsset = { _, _, _ -> null },
            decodeFile = { _, _, _ -> null },
        )

    private fun sampleMovie(id: String): SourceMovie =
        SourceMovie(
            id = id,
            sourceKind = MediaSourceKind.KODI,
            name = "Feature Film",
            year = 2024,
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

    private fun jsonResponse(body: String): MockResponse =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()

    private class FakeLaunchDelegate(
        private val installed: Boolean,
        private val failLaunch: Boolean = false,
    ) : KodiLauncher.LaunchDelegate {
        var launchAppCalls: Int = 0
            private set

        override fun isKodiInstalled(context: Context): Boolean = installed

        override fun launchKodiApp(context: Context): Result<Unit> {
            launchAppCalls += 1
            return if (failLaunch) {
                Result.failure(IllegalStateException("Activity launch failed"))
            } else {
                Result.success(Unit)
            }
        }
    }

    private data class TestEnv(
        val prefsContext: Context,
        val store: KodiStore,
        val client: KodiClient,
        val delegate: FakeLaunchDelegate,
        val launcher: KodiLauncher,
        val artworkLoader: RemoteArtworkLoader,
        val repository: KodiRepository,
    )

    private companion object {
        const val MIN_LOCAL_RETRY_SPAN_MS = 6_000L
    }
}
