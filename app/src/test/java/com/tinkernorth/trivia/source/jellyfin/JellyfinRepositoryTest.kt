// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.jellyfin

import android.content.Context
import com.tinkernorth.trivia.core.jellyfin.DiscoveredJellyfinServer
import com.tinkernorth.trivia.core.jellyfin.JellyfinClient
import com.tinkernorth.trivia.core.jellyfin.JellyfinFailure
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovie
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovieFilter
import com.tinkernorth.trivia.core.jellyfin.JellyfinResult
import com.tinkernorth.trivia.core.jellyfin.JellyfinServerConfig
import com.tinkernorth.trivia.core.net.BYTES_PER_MB
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.sources.JellyfinSourceAdapter
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import com.tinkernorth.trivia.source.store.verifyOnlyPrefsFile
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class JellyfinRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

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

    // ── JellyfinStore ────────────────────────────────────────────────────────

    @Test
    fun `store persists credentials in dedicated jellyfin_store prefs and preserves deviceId across disconnect`() {
        val (context, backing) = mapBackedPrefs()
        val store = JellyfinStore(context, json)

        assertEquals(JellyfinConnectionState.Disconnected, store.state.value)
        val firstDeviceId = store.deviceId()
        assertTrue(firstDeviceId.isNotBlank())
        assertEquals(firstDeviceId, store.deviceId())

        val config =
            JellyfinServerConfig(
                serverUrl = baseUrl,
                serverName = "Home Cinema",
                serverId = "srv-1",
                userId = "u-1",
                userName = "Host",
                accessToken = "secret-token",
                deviceId = firstDeviceId,
            )
        store.saveConnection(config)

        assertEquals(JellyfinConnectionState.Connected(config), store.state.value)
        verifyOnlyPrefsFile(context, JellyfinStore.PREFS_NAME)

        val reopened = JellyfinStore(context, json)
        assertEquals(JellyfinConnectionState.Connected(config), reopened.state.value)
        assertEquals(firstDeviceId, reopened.deviceId())

        reopened.disconnect()
        assertEquals(JellyfinConnectionState.Disconnected, reopened.state.value)
        assertEquals(firstDeviceId, reopened.deviceId())
        assertFalse(backing.containsKey(JellyfinStore.KEY_SERVER_CONFIG))
    }

    @Test
    fun `store recovers gracefully from corrupt json or wrong preference types`() {
        val (corruptContext, _) =
            mapBackedPrefs(
                mutableMapOf(
                    JellyfinStore.KEY_MODE to "connected",
                    JellyfinStore.KEY_SERVER_CONFIG to "{broken-json",
                ),
            )
        assertEquals(JellyfinConnectionState.Disconnected, JellyfinStore(corruptContext, json).state.value)

        val (wrongTypeContext, _) = mapBackedPrefs(mutableMapOf(JellyfinStore.KEY_MODE to 42))
        assertEquals(JellyfinConnectionState.Disconnected, JellyfinStore(wrongTypeContext, json).state.value)
    }

    // ── DemoMoviesCatalog & Discovery Parsing ────────────────────────────────

    @Test
    fun `demo catalog ships all 6 original movies with expected assets and supports filtering`() {
        val all = DemoMoviesCatalog.all()
        assertEquals(6, all.size)
        assertEquals(
            listOf(
                "demo:chrono-drift",
                "demo:starlight-voyager",
                "demo:midnight-hollow",
                "demo:deep-horizon",
                "demo:clockwork-express",
                "demo:summit-of-echoes",
            ),
            all.map { it.id },
        )
        assertTrue(all.all { it.isDemo })
        assertTrue(all.all { it.primaryImageUrl?.startsWith("asset:///demo_movies/") == true })
        assertTrue(all.all { it.backdropImageUrl?.startsWith("asset:///demo_movies/") == true })
        assertTrue(all.all { !it.overview.isNullOrBlank() })

        val recent = DemoMoviesCatalog.movies(JellyfinMovieFilter.RECENTLY_ADDED)
        assertEquals("demo:starlight-voyager", recent.first().id)

        val unwatched = DemoMoviesCatalog.movies(JellyfinMovieFilter.UNWATCHED)
        assertTrue(unwatched.isNotEmpty() && unwatched.all { !it.played })

        val favorites = DemoMoviesCatalog.movies(JellyfinMovieFilter.FAVORITES)
        assertEquals(3, favorites.size)

        val searched = DemoMoviesCatalog.movies(searchTerm = "Clockwork")
        assertEquals(listOf("demo:clockwork-express"), searched.map { it.id })
    }

    @Test
    fun `discovery packet parser handles valid packets, endpoint fallback, and malformed inputs`() {
        val valid =
            parseDiscoveryPacket(
                """{"Id":"srv-1","Name":"Living Room","Address":"http://192.168.1.50:8096/"}""",
                json,
            )
        assertEquals(DiscoveredJellyfinServer("srv-1", "Living Room", "http://192.168.1.50:8096"), valid)

        val endpointFallback =
            parseDiscoveryPacket(
                """{"Id":"srv-2","EndpointAddress":"192.168.1.77"}""",
                json,
            )
        assertEquals(DiscoveredJellyfinServer("srv-2", "Jellyfin Server", "http://192.168.1.77:8096"), endpointFallback)

        assertNull(parseDiscoveryPacket("not json at all", json))
        assertNull(parseDiscoveryPacket("""{"Name":"No ID","Address":"192.168.1.50"}""", json))
        assertNull(parseDiscoveryPacket("""{"Id":"srv-3","Address":"ftp://bad"}""", json))
    }

    // ── Repository Flows ─────────────────────────────────────────────────────

    @Test
    fun `demo mode loads movies immediately, filters them, and returns DemoPreview on launch`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createRepository(dispatcher)

            env.repository.useDemoLibrary()

            assertEquals(JellyfinConnectionState.DemoMode, env.repository.connectionState.value)
            val initial = env.repository.movies.value as JellyfinMoviesState.Ready
            assertEquals(6, initial.movies.size)

            val filtered = env.repository.loadMovies(filter = JellyfinMovieFilter.FAVORITES, searchQuery = "Starlight")
            val ready = filtered as JellyfinMoviesState.Ready
            assertEquals(listOf("demo:starlight-voyager"), ready.movies.map { it.id })
            assertEquals(JellyfinMovieFilter.FAVORITES, ready.filter)
            assertEquals("Starlight", ready.query)

            val launchResult = env.repository.launchMovie(mockk(relaxed = true), ready.movies.first())
            assertEquals(JellyfinLaunchResult.DemoPreview("Starlight Voyager"), launchResult)

            env.repository.disconnect()
            assertEquals(JellyfinConnectionState.Disconnected, env.repository.connectionState.value)
            assertEquals(JellyfinMoviesState.Idle, env.repository.movies.value)
        }

    @Test
    fun `discoverServers toggles discovering flag and publishes discovered servers`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val discovered = listOf(DiscoveredJellyfinServer("lan-1", "Theater NAS", "http://192.168.1.50:8096"))
            val env = createRepository(dispatcher, discoveredServers = discovered)

            val result = env.repository.discoverServers()

            assertEquals(discovered, result)
            assertEquals(discovered, env.repository.discoveredServers.value)
            assertFalse(env.repository.discovering.value)
        }

    @Test
    fun `quick connect flow checks enabled, polls, authenticates, persists connection, and loads movies`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createRepository(dispatcher)

            // Disabled case
            server.enqueue(jsonResponse("false"))
            assertEquals(
                JellyfinResult.Error(JellyfinFailure.QuickConnectDisabled),
                env.repository.startQuickConnect(baseUrl),
            )

            // Enabled + initiate + poll + complete
            server.enqueue(jsonResponse("true"))
            server.enqueue(jsonResponse("""{"Secret":"qc-sec","Code":"991204","Authenticated":false}"""))
            val started = env.repository.startQuickConnect(baseUrl) as JellyfinResult.Success
            assertEquals("991204", started.value.code)
            assertFalse(started.value.authenticated)

            server.enqueue(jsonResponse("""{"Secret":"qc-sec","Code":"991204","Authenticated":true}"""))
            val polled = env.repository.pollQuickConnectOnce(baseUrl, started.value.secret) as JellyfinResult.Success
            assertTrue(polled.value.authenticated)

            server.enqueue(
                jsonResponse(
                    """
                    {
                      "User": {"Id": "user-42", "Name": "Taylor"},
                      "AccessToken": "tok-qc-42",
                      "ServerId": "srv-42"
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(jsonResponse("""{"Id":"srv-42","ServerName":"Movie Vault"}"""))
            val completed = env.repository.completeQuickConnect(baseUrl, started.value.secret) as JellyfinResult.Success
            assertEquals("Movie Vault", completed.value.serverName)
            assertEquals(JellyfinConnectionState.Connected(completed.value), env.repository.connectionState.value)

            // Connected movie load
            server.enqueue(
                jsonResponse(
                    """
                    {
                      "Items": [
                        {
                          "Id": "item-1",
                          "Name": "Cinema Classic",
                          "ProductionYear": 1994,
                          "MediaStreams": [
                            {"Type": "Video", "Width": 3840, "Height": 2160, "VideoRange": "HDR"},
                            {"Type": "Audio", "Codec": "ac3", "Channels": 6}
                          ]
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val loaded = env.repository.loadMovies(JellyfinMovieFilter.ALL) as JellyfinMoviesState.Ready
            assertEquals(1, loaded.movies.size)
            assertEquals("Cinema Classic", loaded.movies.first().name)
            assertEquals("4K HDR", loaded.movies.first().videoBadge)
            assertEquals("5.1", loaded.movies.first().audioBadge)

            // Failed remote load maps into JellyfinMoviesState.Failed
            server.enqueue(MockResponse.Builder().code(503).build())
            val failed = env.repository.loadMovies(JellyfinMovieFilter.ALL)
            assertEquals(JellyfinMoviesState.Failed(JellyfinFailure.Http(503)), failed)
            assertEquals(failed, env.repository.movies.value)
        }

    @Test
    fun `probeServer, password login, and api key login update connection state cleanly`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createRepository(dispatcher)

            server.enqueue(jsonResponse("""{"Id":"srv-p","ServerName":"Den Server","Version":"10.10.3"}"""))
            val probed = env.repository.probeServer(baseUrl) as JellyfinResult.Success
            assertEquals("Den Server", probed.value.serverName)

            server.enqueue(
                jsonResponse(
                    """{"User":{"Id":"u-pw","Name":"Alex"},"AccessToken":"tok-pw","ServerId":"srv-p"}""",
                ),
            )
            server.enqueue(jsonResponse("""{"Id":"srv-p","ServerName":"Den Server"}"""))
            val pwLogin = env.repository.loginWithPassword(baseUrl, "Alex", "secret") as JellyfinResult.Success
            assertEquals("tok-pw", pwLogin.value.accessToken)
            assertEquals(JellyfinConnectionState.Connected(pwLogin.value), env.repository.connectionState.value)

            server.enqueue(
                jsonResponse(
                    """[{"Id":"u-key","Name":"Cinema","ServerId":"srv-p","Policy":{"IsDisabled":false}}]""",
                ),
            )
            server.enqueue(jsonResponse("""{"Id":"srv-p","ServerName":"Den Server"}"""))
            val keyLogin = env.repository.loginWithApiKey(baseUrl, "api-key-777") as JellyfinResult.Success
            assertEquals("api-key-777", keyLogin.value.accessToken)
            assertEquals(JellyfinConnectionState.Connected(keyLogin.value), env.repository.connectionState.value)
        }

    @Test
    fun `remote auto-play polls sessions after android tv launch and sends PlayNow once`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val client =
                JellyfinClient(
                    json = json,
                    appVersion = "1.0.0",
                    localNetworkAllowed = { true },
                    connectTimeoutMs = 2_000,
                    readTimeoutMs = 1_000,
                )
            val fakeDelegate =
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
                }
            val launcher =
                JellyfinLauncher(
                    client = client,
                    appScope = this,
                    io = dispatcher,
                    remotePollDelaysMs = listOf(1_500L, 2_000L, 2_500L),
                    launchDelegate = fakeDelegate,
                    localDeviceNameProvider = { "Living Room" },
                )
            val config =
                JellyfinServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Home",
                    serverId = "s1",
                    userId = "u1",
                    userName = "Host",
                    accessToken = "tok-1",
                    deviceId = "dev-1",
                )
            val movie =
                JellyfinMovie(
                    id = "movie-77",
                    name = "Feature Film",
                    year = 2023,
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
                    isDemo = false,
                )

            val otherTvJson =
                """{"Id":"other-tv-1","Client":"Jellyfin for Android TV","DeviceId":"other-dev",""" +
                    """"DeviceName":"Bedroom TV","RemoteEndPoint":"192.168.1.99","SupportsRemoteControl":true}"""
            val localTvJson =
                """{"Id":"tv-sess-9","Client":"Android TV","DeviceId":"local-jf",""" +
                    """"DeviceName":"Living Room","RemoteEndPoint":"192.168.1.42","SupportsRemoteControl":true}"""
            // Poll #1 (1.5s): only another room's TV is online -> must NOT trigger PlayNow there
            server.enqueue(jsonResponse("[$otherTvJson]"))
            // Poll #2 (3.5s): local TV session appears alongside other TV -> triggers PlayNow strictly on local TV
            server.enqueue(jsonResponse("[$otherTvJson,$localTvJson]"))
            server.enqueue(MockResponse.Builder().code(204).build())

            val launchResult = launcher.launchMovie(mockk(relaxed = true), movie, config, remoteAutoPlay = true)
            assertEquals(JellyfinLaunchResult.LaunchedAndroidTv, launchResult)

            advanceUntilIdle()

            assertEquals(3, server.requestCount)
            assertEquals("/Sessions?ActiveWithinSeconds=180", server.takeRequest().target)
            assertEquals("/Sessions?ActiveWithinSeconds=180", server.takeRequest().target)
            val playReq = server.takeRequest()
            assertEquals("POST", playReq.method)
            assertEquals(
                "/Sessions/tv-sess-9/Playing?ItemIds=movie-77&PlayCommand=PlayNow&StartPositionTicks=0",
                playReq.target,
            )
        }

    @Test
    fun `launcher falls back to mobile or returns NotInstalled when tv app is absent`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val client = JellyfinClient(json = json)
            val movie = DemoMoviesCatalog.all().first().copy(isDemo = false)

            val mobileOnlyLauncher =
                JellyfinLauncher(
                    client = client,
                    appScope = this,
                    io = dispatcher,
                    remotePollDelaysMs = listOf(10L),
                    launchDelegate =
                        object : JellyfinLauncher.LaunchDelegate {
                            override fun tryLaunchAndroidTv(
                                context: Context,
                                movieId: String,
                                userId: String?,
                            ): JellyfinLaunchResult? = null

                            override fun tryLaunchMobile(
                                context: Context,
                                movieId: String,
                            ): JellyfinLaunchResult = JellyfinLaunchResult.LaunchedMobile
                        },
                )
            assertEquals(
                JellyfinLaunchResult.LaunchedMobile,
                mobileOnlyLauncher.launchMovie(mockk(relaxed = true), movie, null, remoteAutoPlay = false),
            )

            val noneInstalledLauncher =
                JellyfinLauncher(
                    client = client,
                    appScope = this,
                    io = dispatcher,
                    remotePollDelaysMs = listOf(10L),
                    launchDelegate =
                        object : JellyfinLauncher.LaunchDelegate {
                            override fun tryLaunchAndroidTv(
                                context: Context,
                                movieId: String,
                                userId: String?,
                            ): JellyfinLaunchResult? = null

                            override fun tryLaunchMobile(
                                context: Context,
                                movieId: String,
                            ): JellyfinLaunchResult? = null
                        },
                )
            assertEquals(
                JellyfinLaunchResult.NotInstalled,
                noneInstalledLauncher.launchMovie(mockk(relaxed = true), movie, null, remoteAutoPlay = false),
            )
        }

    @Test
    fun `JellyfinSourceAdapter connectionSummary updates synchronously after loginWithPassword and disconnect`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createRepository(dispatcher)
            val adapter = JellyfinSourceAdapter(env.repository, backgroundScope)
            assertFalse(adapter.connectionSummary.value.connected)

            server.enqueue(
                jsonResponse(
                    """{"User":{"Id":"u-sync","Name":"Sam"},"AccessToken":"tok-sync","ServerId":"srv-sync"}""",
                ),
            )
            server.enqueue(jsonResponse("""{"Id":"srv-sync","ServerName":"Sync Cinema"}"""))

            val loginResult = env.repository.loginWithPassword(baseUrl, "Sam", "secret")
            assertTrue(loginResult is JellyfinResult.Success)
            assertTrue(adapter.connectionSummary.value.connected)
            assertEquals("Sync Cinema", adapter.connectionSummary.value.serverName)
            assertEquals("Sam", adapter.connectionSummary.value.subtitle)

            env.repository.disconnect()
            assertFalse(adapter.connectionSummary.value.connected)
            assertNull(adapter.connectionSummary.value.serverName)
        }

    @Test
    fun `cancelling loadMovies while HTTP response is pending does not strand movies in Loading`() =
        runTest {
            val env = createRepository(Dispatchers.IO, readTimeoutMs = 5_000)
            val config =
                JellyfinServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Slow Cinema",
                    serverId = "srv-cancel",
                    userId = "user-cancel",
                    userName = "Alex",
                    accessToken = "tok-cancel",
                    deviceId = env.store.deviceId(),
                )
            env.store.saveConnection(config)

            val requestStarted = CountDownLatch(1)
            val releaseResponse = CountDownLatch(1)
            server.dispatcher = blockingItemsDispatcher(requestStarted, releaseResponse)

            val loadJob = launch { env.repository.loadMovies(JellyfinMovieFilter.ALL) }
            try {
                runCurrent()
                assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
                assertEquals(JellyfinMoviesState.Loading, env.repository.movies.value)

                loadJob.cancel()
            } finally {
                releaseResponse.countDown()
            }
            loadJob.join()

            assertFalse(
                "Cancelled loadMovies must not strand movies in Loading",
                env.repository.movies.value == JellyfinMoviesState.Loading,
            )
        }

    @Test
    fun `repository registers and clears Authorization artwork headers across restore, login, demo mode, and disconnect`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val (context, _) = mapBackedPrefs()
            val persistedStore = JellyfinStore(context, json)
            val restoredConfig =
                JellyfinServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Persisted Cinema",
                    serverId = "srv-restore",
                    userId = "u-restore",
                    userName = "Alex",
                    accessToken = "restored-jf-tok",
                    deviceId = persistedStore.deviceId(),
                )
            persistedStore.saveConnection(restoredConfig)

            val env = createRepository(dispatcher, existingStore = JellyfinStore(context, json))
            val artworkUrl = "$baseUrl/Items/mov-1/Images/Primary?fillWidth=800"
            val restoredHeader = env.artworkLoader.headersForUrl(artworkUrl)[JellyfinClient.HEADER_AUTHORIZATION].orEmpty()
            assertTrue(restoredHeader, restoredHeader.contains("""Token="restored-jf-tok""""))

            server.enqueue(
                jsonResponse("""{"User":{"Id":"u-pw","Name":"Sam"},"AccessToken":"pw-jf-tok","ServerId":"srv-pw"}"""),
            )
            server.enqueue(jsonResponse("""{"Id":"srv-pw","ServerName":"Updated Cinema"}"""))
            assertTrue(env.repository.loginWithPassword(baseUrl, "Sam", "secret") is JellyfinResult.Success)
            val updatedHeader = env.artworkLoader.headersForUrl(artworkUrl)[JellyfinClient.HEADER_AUTHORIZATION].orEmpty()
            assertTrue(updatedHeader, updatedHeader.contains("""Token="pw-jf-tok""""))

            val adapter = JellyfinSourceAdapter(env.repository, backgroundScope)
            server.enqueue(MockResponse.Builder().code(401).build())
            val unauthorized = adapter.loadMovies(MediaFilter.ALL)
            val failure = unauthorized.exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Unauthorized, failure?.reason)

            env.repository.useDemoLibrary()
            assertEquals(emptyMap<String, String>(), env.artworkLoader.headersForUrl(artworkUrl))

            server.enqueue(
                jsonResponse("""{"User":{"Id":"u-pw","Name":"Sam"},"AccessToken":"pw-jf-tok-2","ServerId":"srv-pw"}"""),
            )
            server.enqueue(jsonResponse("""{"Id":"srv-pw","ServerName":"Updated Cinema"}"""))
            assertTrue(env.repository.loginWithPassword(baseUrl, "Sam", "secret") is JellyfinResult.Success)
            val reconnectedHeader = env.artworkLoader.headersForUrl(artworkUrl)[JellyfinClient.HEADER_AUTHORIZATION].orEmpty()
            assertTrue(reconnectedHeader, reconnectedHeader.contains("""Token="pw-jf-tok-2""""))

            env.repository.disconnect()
            assertEquals(emptyMap<String, String>(), env.artworkLoader.headersForUrl(artworkUrl))
        }

    private fun blockingItemsDispatcher(
        requestStarted: CountDownLatch,
        releaseResponse: CountDownLatch,
    ): Dispatcher =
        object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestStarted.countDown()
                releaseResponse.await(5, TimeUnit.SECONDS)
                return jsonResponse("""{"Items":[]}""")
            }
        }

    private fun kotlinx.coroutines.test.TestScope.createRepository(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        discoveredServers: List<DiscoveredJellyfinServer> = emptyList(),
        existingStore: JellyfinStore? = null,
        readTimeoutMs: Int = 1_000,
    ): TestEnv {
        val store = existingStore ?: JellyfinStore(mapBackedPrefs().first, json)
        val client =
            JellyfinClient(
                json = json,
                appVersion = "1.0.0",
                localNetworkAllowed = { true },
                connectTimeoutMs = 2_000,
                readTimeoutMs = readTimeoutMs,
            )
        val discovery =
            object : JellyfinDiscoveryGateway {
                override suspend fun discover(timeoutMs: Long): List<DiscoveredJellyfinServer> = discoveredServers
            }
        val launcher = JellyfinLauncher(client, this, dispatcher)
        val artworkLoader =
            RemoteArtworkLoader(
                memoryCacheBytes = 4 * BYTES_PER_MB,
                io = dispatcher,
                diskCacheDir = { File(folder.root, "jellyfin_art") },
                decodeAsset = { _, _, _ -> null },
                decodeFile = { _, _, _ -> null },
            )
        val repository = JellyfinRepository(store, client, discovery, launcher, dispatcher, artworkLoader)
        assertNotNull(repository)
        return TestEnv(repository, store, artworkLoader)
    }

    private data class TestEnv(
        val repository: JellyfinRepository,
        val store: JellyfinStore,
        val artworkLoader: RemoteArtworkLoader,
    )

    private fun jsonResponse(body: String): MockResponse =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()
}
