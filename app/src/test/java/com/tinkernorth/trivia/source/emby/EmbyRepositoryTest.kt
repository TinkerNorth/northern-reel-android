// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.emby

import android.content.Context
import com.tinkernorth.trivia.core.emby.DiscoveredEmbyServer
import com.tinkernorth.trivia.core.emby.EmbyClient
import com.tinkernorth.trivia.core.emby.EmbyResult
import com.tinkernorth.trivia.core.emby.EmbyServerConfig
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
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
class EmbyRepositoryTest {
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

    // ── EmbyStore ────────────────────────────────────────────────────────────

    @Test
    fun `store persists credentials in dedicated emby_connection prefs and preserves deviceId across disconnect`() {
        val (context, backing) = mapBackedPrefs()
        val store = EmbyStore(context, json)

        assertEquals(EmbyConnectionState.Disconnected, store.state.value)
        val firstDeviceId = store.deviceId()
        assertTrue(firstDeviceId.isNotBlank())
        assertEquals(firstDeviceId, store.deviceId())

        val config =
            EmbyServerConfig(
                serverUrl = baseUrl,
                serverName = "Home Emby",
                serverId = "emby-srv-1",
                userId = "u-1",
                userName = "Host",
                accessToken = "secret-emby-token",
                deviceId = firstDeviceId,
            )
        store.saveConnection(config)

        assertEquals(EmbyConnectionState.Connected(config), store.state.value)
        verifyOnlyPrefsFile(context, EmbyStore.PREFS_NAME)

        val reopened = EmbyStore(context, json)
        assertEquals(EmbyConnectionState.Connected(config), reopened.state.value)
        assertEquals(firstDeviceId, reopened.deviceId())

        reopened.disconnect()
        assertEquals(EmbyConnectionState.Disconnected, reopened.state.value)
        assertEquals(firstDeviceId, reopened.deviceId())
        assertFalse(backing.containsKey(EmbyStore.KEY_SERVER_CONFIG))
    }

    @Test
    fun `store recovers gracefully from corrupt json or wrong preference types`() {
        val (corruptContext, _) =
            mapBackedPrefs(
                mutableMapOf(EmbyStore.KEY_SERVER_CONFIG to "{broken-json"),
            )
        assertEquals(EmbyConnectionState.Disconnected, EmbyStore(corruptContext, json).state.value)

        val (wrongTypeContext, _) = mapBackedPrefs(mutableMapOf(EmbyStore.KEY_SERVER_CONFIG to 42))
        assertEquals(EmbyConnectionState.Disconnected, EmbyStore(wrongTypeContext, json).state.value)
    }

    // ── Discovery ────────────────────────────────────────────────────────────

    @Test
    fun `emby discovery constants and packet parser handle valid packets, endpoint fallback, and invalid payloads`() {
        assertEquals("who is EmbyServer?", EMBY_DISCOVERY_MESSAGE)
        assertEquals(7359, EMBY_DISCOVERY_PORT)

        val valid =
            parseEmbyDiscoveryPacket(
                """{"Id":"emby-1","Name":"Living Room Emby","Address":"http://192.168.1.50:8096/"}""",
                json,
            )
        assertEquals(DiscoveredEmbyServer("emby-1", "Living Room Emby", "http://192.168.1.50:8096"), valid)

        val fallback =
            parseEmbyDiscoveryPacket(
                """{"Id":"emby-2","EndpointAddress":"192.168.1.77"}""",
                json,
            )
        assertEquals(DiscoveredEmbyServer("emby-2", "Emby Server", "http://192.168.1.77:8096"), fallback)

        assertNull(parseEmbyDiscoveryPacket("not json", json))
        assertNull(parseEmbyDiscoveryPacket("""{"Name":"No ID","Address":"192.168.1.50"}""", json))
        assertNull(parseEmbyDiscoveryPacket("""{"Id":"emby-3","Address":"ftp://bad"}""", json))
    }

    // ── Repository Connect, Persist, Artwork Headers, Load, Disconnect ───────

    @Test
    fun `repository registers artwork token header on init when restored from persisted EmbyStore`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val (context, _) = mapBackedPrefs()
            val persistedStore = EmbyStore(context, json)
            val config =
                EmbyServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Persisted Emby",
                    serverId = "srv-restore",
                    userId = "u-restore",
                    userName = "Alex",
                    accessToken = "restored-emby-tok",
                    deviceId = persistedStore.deviceId(),
                )
            persistedStore.saveConnection(config)

            val env = createEnv(dispatcher, existingStore = EmbyStore(context, json))
            assertEquals(EmbyConnectionState.Connected(config), env.repository.connectionState.value)
            assertEquals(
                mapOf(EmbyClient.HEADER_EMBY_TOKEN to "restored-emby-tok"),
                env.artworkLoader.headersForUrl("$baseUrl/emby/Items/1/Images/Primary?fillWidth=480"),
            )

            env.repository.disconnect()
            assertEquals(
                emptyMap<String, String>(),
                env.artworkLoader.headersForUrl("$baseUrl/emby/Items/1/Images/Primary?fillWidth=480"),
            )
        }

    @Test
    fun `connect, persist, artwork headers, loadMovies, discoverServers, and disconnect work end to end`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val discovered = listOf(DiscoveredEmbyServer("lan-emby", "Theater Emby", "http://192.168.1.60:8096"))
            val env = createEnv(dispatcher, discoveredServers = discovered)

            // Disconnected initially
            assertEquals(MediaSourceKind.EMBY, env.repository.kind)
            assertFalse(env.repository.connectionSummary.value.connected)
            assertTrue(env.repository.loadMovies().isFailure)

            // Discover servers
            val found = env.repository.discoverServers()
            assertEquals(discovered, found)
            assertEquals(discovered, env.repository.discoveredServers.value)
            assertFalse(env.repository.discovering.value)

            // Probe server
            server.enqueue(jsonResponse("""{"Id":"srv-emby","ServerName":"Den Emby","Version":"4.8.10"}"""))
            val probed = env.repository.probeServer(baseUrl) as EmbyResult.Success
            assertEquals("Den Emby", probed.value.serverName)

            // Password login persists config + registers artwork headers + updates connectionSummary
            server.enqueue(
                jsonResponse(
                    """{"User":{"Id":"u-pw","Name":"Alex"},"AccessToken":"tok-pw","ServerId":"srv-emby"}""",
                ),
            )
            server.enqueue(jsonResponse("""{"Id":"srv-emby","ServerName":"Den Emby","Version":"4.8.10"}"""))
            val pwLogin = env.repository.loginWithPassword(baseUrl, "Alex", "secret") as EmbyResult.Success
            runCurrent()

            assertEquals("tok-pw", pwLogin.value.accessToken)
            assertEquals(EmbyConnectionState.Connected(pwLogin.value), env.repository.connectionState.value)
            assertTrue(env.repository.connectionSummary.value.connected)
            assertEquals("Den Emby", env.repository.connectionSummary.value.serverName)
            assertEquals("Alex", env.repository.connectionSummary.value.subtitle)
            assertEquals(
                mapOf(EmbyClient.HEADER_EMBY_TOKEN to "tok-pw"),
                env.artworkLoader.headersForUrl("$baseUrl/emby/Items/mov-1/Images/Primary"),
            )

            // API key login rotates registered token header cleanly
            server.enqueue(
                jsonResponse(
                    """[{"Id":"u-key","Name":"Cinema","ServerId":"srv-emby","Policy":{"IsDisabled":false,"IsAdministrator":true}}]""",
                ),
            )
            server.enqueue(jsonResponse("""{"Id":"srv-emby","ServerName":"Den Emby","Version":"4.8.10"}"""))
            val keyLogin = env.repository.loginWithApiKey(baseUrl, "api-key-777") as EmbyResult.Success
            runCurrent()

            assertEquals("api-key-777", keyLogin.value.accessToken)
            assertEquals(
                mapOf(EmbyClient.HEADER_EMBY_TOKEN to "api-key-777"),
                env.artworkLoader.headersForUrl("$baseUrl/emby/Items/mov-1/Images/Backdrop/0"),
            )

            // loadMovies returns SourceMovie list with EMBY sourceKind
            server.enqueue(
                jsonResponse(
                    """
                    {
                      "Items": [
                        {
                          "Id": "emby-item-1",
                          "Name": "Cinema Classic",
                          "ProductionYear": 1994,
                          "ProviderIds": {"Imdb": "tt0111161"},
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
            val moviesResult = env.repository.loadMovies(MediaFilter.ALL)
            assertTrue(moviesResult.isSuccess)
            val movie = moviesResult.getOrThrow().single()
            assertEquals(MediaSourceKind.EMBY, movie.sourceKind)
            assertEquals("Cinema Classic", movie.name)
            assertEquals("tt0111161", movie.imdbId)
            assertEquals("4K HDR", movie.videoBadge)
            assertEquals("5.1", movie.audioBadge)

            // Failed remote load returns failure Result
            server.enqueue(MockResponse.Builder().code(503).build())
            assertTrue(env.repository.loadMovies(MediaFilter.ALL).isFailure)

            // Disconnect clears artwork headers and resets summary
            env.repository.disconnect()
            runCurrent()
            assertEquals(EmbyConnectionState.Disconnected, env.repository.connectionState.value)
            assertFalse(env.repository.connectionSummary.value.connected)
            assertEquals(
                emptyMap<String, String>(),
                env.artworkLoader.headersForUrl("$baseUrl/emby/Items/mov-1/Images/Backdrop/0"),
            )
        }

    @Test
    fun `connectionSummary updates synchronously after loginWithPassword and disconnect`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            assertFalse(env.repository.connectionSummary.value.connected)

            server.enqueue(
                jsonResponse(
                    """{"User":{"Id":"u-sync","Name":"Alex"},"AccessToken":"tok-sync","ServerId":"srv-sync"}""",
                ),
            )
            server.enqueue(jsonResponse("""{"Id":"srv-sync","ServerName":"Sync Emby","Version":"4.8.10"}"""))

            val login = env.repository.loginWithPassword(baseUrl, "Alex", "secret")
            assertTrue(login is EmbyResult.Success)
            assertTrue(env.repository.connectionSummary.value.connected)
            assertEquals("Sync Emby", env.repository.connectionSummary.value.serverName)
            assertEquals("Alex", env.repository.connectionSummary.value.subtitle)

            server.enqueue(MockResponse.Builder().code(401).build())
            val unauthorized = env.repository.loadMovies(MediaFilter.ALL)
            val failure = unauthorized.exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Unauthorized, failure?.reason)

            env.repository.disconnect()
            assertFalse(env.repository.connectionSummary.value.connected)
            assertNull(env.repository.connectionSummary.value.serverName)
        }

    // ── Launch & Local-Device PlayNow Polling ────────────────────────────────

    @Test
    fun `launchMovie polls emby sessions and triggers PlayNow strictly on local tv, never another room`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env =
                createEnv(
                    dispatcher = dispatcher,
                    remotePollDelaysMs = listOf(1_500L, 1_500L, 2_000L),
                    localDeviceName = "Living Room",
                )
            val config =
                EmbyServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Home Emby",
                    serverId = "s1",
                    userId = "u1",
                    userName = "Host",
                    accessToken = "tok-1",
                    deviceId = "trivia-emby-dev-1",
                )
            env.store.saveConnection(config)

            val movie = sampleMovie("emby-mov-77")
            val otherTvJson =
                """{"Id":"other-tv-1","Client":"Emby for Android TV","DeviceId":"other-dev",""" +
                    """"DeviceName":"Bedroom TV","RemoteEndPoint":"192.168.1.99","SupportsRemoteControl":true}"""
            val localTvJson =
                """{"Id":"emby-tv-sess-9","Client":"AndroidTv","DeviceId":"local-emby",""" +
                    """"DeviceName":"Living Room","RemoteEndPoint":"192.168.1.42","SupportsRemoteControl":true}"""

            // Poll #1 (1.5s): only another room's TV is online -> must NOT send PlayNow
            server.enqueue(jsonResponse("[$otherTvJson]"))
            // Poll #2 (3.0s): local TV session appears alongside other room -> sends PlayNow strictly to local TV
            server.enqueue(jsonResponse("[$otherTvJson,$localTvJson]"))
            server.enqueue(MockResponse.Builder().code(204).build())

            val launchResult = env.repository.launchMovie(mockk(relaxed = true), movie, remoteAutoPlay = true)
            assertEquals(SourceLaunchResult.Launched(MediaSourceKind.EMBY, EmbyLauncher.PLAYER_EMBY_TV), launchResult)

            advanceUntilIdle()

            assertEquals(3, server.requestCount)
            assertEquals("/emby/Sessions?ActiveWithinSeconds=180", server.takeRequest().target)
            assertEquals("/emby/Sessions?ActiveWithinSeconds=180", server.takeRequest().target)
            val playReq = server.takeRequest()
            assertEquals("POST", playReq.method)
            assertEquals("tok-1", playReq.headers["X-Emby-Token"])
            assertEquals(
                "/emby/Sessions/emby-tv-sess-9/Playing?ItemIds=emby-mov-77&PlayCommand=PlayNow&StartPositionTicks=0",
                playReq.target,
            )
        }

    @Test
    fun `launcher falls back to mobile package or returns AppNotInstalled when neither Emby app is installed`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val client = EmbyClient(json = json)
            val movie = sampleMovie("emby-mov-1")

            val mobileOnlyLauncher =
                EmbyLauncher(
                    client = client,
                    appScope = backgroundScope,
                    io = dispatcher,
                    remotePollDelaysMs = listOf(10L),
                    launchDelegate =
                        object : EmbyLauncher.LaunchDelegate {
                            override fun tryLaunchAndroidTv(
                                context: Context,
                                movieId: String,
                                userId: String?,
                            ): SourceLaunchResult? = null

                            override fun tryLaunchMobile(
                                context: Context,
                                movieId: String,
                                userId: String?,
                            ): SourceLaunchResult = SourceLaunchResult.Launched(MediaSourceKind.EMBY, EmbyLauncher.PLAYER_EMBY_MOBILE)
                        },
                )
            assertEquals(
                SourceLaunchResult.Launched(MediaSourceKind.EMBY, EmbyLauncher.PLAYER_EMBY_MOBILE),
                mobileOnlyLauncher.launchMovie(mockk(relaxed = true), movie, null, remoteAutoPlay = false),
            )

            val noneInstalledLauncher =
                EmbyLauncher(
                    client = client,
                    appScope = backgroundScope,
                    io = dispatcher,
                    remotePollDelaysMs = listOf(10L),
                    launchDelegate =
                        object : EmbyLauncher.LaunchDelegate {
                            override fun tryLaunchAndroidTv(
                                context: Context,
                                movieId: String,
                                userId: String?,
                            ): SourceLaunchResult? = null

                            override fun tryLaunchMobile(
                                context: Context,
                                movieId: String,
                                userId: String?,
                            ): SourceLaunchResult? = null
                        },
                )
            assertEquals(
                SourceLaunchResult.AppNotInstalled(MediaSourceKind.EMBY, EmbyLauncher.PLAYER_EMBY_TV),
                noneInstalledLauncher.launchMovie(mockk(relaxed = true), movie, null, remoteAutoPlay = false),
            )
        }

    @Test
    fun `repository plugs cleanly into MediaSourceHub as a MediaSourceProvider`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            val (hubContext, _) = mapBackedPrefs()
            val hub = MediaSourceHub(hubContext, setOf(env.repository), backgroundScope)
            hub.selectSource(MediaSourceKind.EMBY)

            server.enqueue(
                jsonResponse("""{"User":{"Id":"u-hub","Name":"Emir"},"AccessToken":"hub-tok","ServerId":"srv-hub"}"""),
            )
            server.enqueue(jsonResponse("""{"Id":"srv-hub","ServerName":"Hub Emby","Version":"4.8.10"}"""))
            env.repository.loginWithPassword(baseUrl, "Emir", "pw")
            runCurrent()

            val summary = hub.sourceSummaries.value.single()
            assertEquals(MediaSourceKind.EMBY, summary.kind)
            assertTrue(summary.connected)
            assertTrue(summary.active)
            assertEquals("Hub Emby", summary.serverName)

            server.enqueue(jsonResponse("""{"Items":[{"Id":"m-1","Name":"Dune","ProductionYear":2021}]}"""))
            val ready = hub.loadMovies() as SourceMoviesState.Ready
            assertEquals(MediaSourceKind.EMBY, ready.sourceKind)
            assertEquals(listOf("Dune"), ready.movies.map { it.name })
        }

    private fun TestScope.createEnv(
        dispatcher: CoroutineDispatcher,
        discoveredServers: List<DiscoveredEmbyServer> = emptyList(),
        existingStore: EmbyStore? = null,
        remotePollDelaysMs: List<Long> = listOf(10L),
        localDeviceName: String = "Living Room",
    ): TestEnv {
        val store = existingStore ?: EmbyStore(mapBackedPrefs().first, json)
        val client =
            EmbyClient(
                json = json,
                appVersion = "1.0.0",
                localNetworkAllowed = { true },
                connectTimeoutMs = 2_000,
                readTimeoutMs = 1_000,
            )
        val discovery =
            object : EmbyDiscoveryGateway {
                override suspend fun discover(timeoutMs: Long): List<DiscoveredEmbyServer> = discoveredServers
            }
        val launcher =
            EmbyLauncher(
                client = client,
                appScope = this,
                io = dispatcher,
                remotePollDelaysMs = remotePollDelaysMs,
                launchDelegate =
                    object : EmbyLauncher.LaunchDelegate {
                        override fun tryLaunchAndroidTv(
                            context: Context,
                            movieId: String,
                            userId: String?,
                        ): SourceLaunchResult = SourceLaunchResult.Launched(MediaSourceKind.EMBY, EmbyLauncher.PLAYER_EMBY_TV)

                        override fun tryLaunchMobile(
                            context: Context,
                            movieId: String,
                            userId: String?,
                        ): SourceLaunchResult? = null
                    },
                localDeviceNameProvider = { localDeviceName },
            )
        val artworkLoader =
            RemoteArtworkLoader(
                memoryCacheBytes = 4 * BYTES_PER_MB,
                io = dispatcher,
                diskCacheDir = { File(folder.root, "emby_art") },
                decodeAsset = { _, _, _ -> null },
                decodeFile = { _, _, _ -> null },
            )
        val repository =
            EmbyRepository(
                store = store,
                client = client,
                discovery = discovery,
                launcher = launcher,
                artworkLoader = artworkLoader,
                appScope = backgroundScope,
                io = dispatcher,
            )
        return TestEnv(repository, store, artworkLoader)
    }

    private fun sampleMovie(id: String): SourceMovie =
        SourceMovie(
            id = id,
            sourceKind = MediaSourceKind.EMBY,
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
            isDemo = false,
        )

    private data class TestEnv(
        val repository: EmbyRepository,
        val store: EmbyStore,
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
