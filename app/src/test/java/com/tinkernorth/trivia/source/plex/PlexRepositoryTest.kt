// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.plex

import android.content.Context
import com.tinkernorth.trivia.core.net.BYTES_PER_MB
import com.tinkernorth.trivia.core.plex.DiscoveredPlexServer
import com.tinkernorth.trivia.core.plex.PlexClient
import com.tinkernorth.trivia.core.plex.PlexFailure
import com.tinkernorth.trivia.core.plex.PlexResourceServer
import com.tinkernorth.trivia.core.plex.PlexResult
import com.tinkernorth.trivia.core.plex.PlexServerConfig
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
import java.net.InetAddress
import java.net.ServerSocket

@OptIn(ExperimentalCoroutinesApi::class)
class PlexRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val json =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
        }
    private val plexTvServer = MockWebServer()
    private val mediaServer = MockWebServer()
    private val companionServer = MockWebServer()
    private lateinit var plexTvBaseUrl: String
    private lateinit var mediaBaseUrl: String
    private lateinit var companionBaseUrl: String

    @Before
    fun setUp() {
        plexTvServer.start()
        mediaServer.start()
        companionServer.start()
        plexTvBaseUrl = plexTvServer.url("/").toString().trimEnd('/')
        mediaBaseUrl = mediaServer.url("/").toString().trimEnd('/')
        companionBaseUrl = companionServer.url("/").toString().trimEnd('/')
    }

    @After
    fun tearDown() {
        plexTvServer.close()
        mediaServer.close()
        companionServer.close()
    }

    // ── PlexStore ────────────────────────────────────────────────────────────

    @Test
    fun `store persists config in plex_connection prefs and preserves clientIdentifier across disconnect`() {
        val (context, backing) = mapBackedPrefs()
        val store = PlexStore(context, json)

        assertEquals(PlexConnectionState.Disconnected, store.state.value)
        val firstClientId = store.clientIdentifier()
        assertTrue(firstClientId.isNotBlank())
        assertEquals(firstClientId, store.clientIdentifier())

        val config =
            PlexServerConfig(
                serverUrl = mediaBaseUrl,
                serverName = "Living Room Plex",
                machineIdentifier = "machine-01",
                authToken = "plex-token-abc",
                clientIdentifier = firstClientId,
                movieSectionKeys = listOf("1", "3"),
            )
        store.saveConnection(config)

        assertEquals(PlexConnectionState.Connected(config), store.state.value)
        verifyOnlyPrefsFile(context, PlexStore.PREFS_NAME)

        val reopened = PlexStore(context, json)
        assertEquals(PlexConnectionState.Connected(config), reopened.state.value)
        assertEquals(firstClientId, reopened.clientIdentifier())

        reopened.disconnect()
        assertEquals(PlexConnectionState.Disconnected, reopened.state.value)
        assertEquals(firstClientId, reopened.clientIdentifier())
        assertFalse(backing.containsKey(PlexStore.KEY_SERVER_CONFIG))
    }

    @Test
    fun `store recovers gracefully from corrupt json or wrong preference types`() {
        val (corruptContext, _) =
            mapBackedPrefs(mutableMapOf(PlexStore.KEY_SERVER_CONFIG to "{broken-json"))
        assertEquals(PlexConnectionState.Disconnected, PlexStore(corruptContext, json).state.value)

        val (wrongTypeContext, _) =
            mapBackedPrefs(mutableMapOf(PlexStore.KEY_SERVER_CONFIG to 12345))
        assertEquals(PlexConnectionState.Disconnected, PlexStore(wrongTypeContext, json).state.value)
    }

    // ── GDM Discovery Parser ─────────────────────────────────────────────────

    @Test
    fun `parseGdmResponse parses Plex GDM headers, defaults port 32400, and rejects malformed or non-Plex packets`() {
        val fullPacket =
            "HTTP/1.0 200 OK\r\n" +
                "Content-Type: plex/media-server\r\n" +
                "Name: Cinema NAS\r\n" +
                "Port: 32401\r\n" +
                "Resource-Identifier: gdm-machine-99\r\n\r\n"
        assertEquals(
            DiscoveredPlexServer(
                name = "Cinema NAS",
                machineIdentifier = "gdm-machine-99",
                address = "192.168.1.50",
                port = 32401,
            ),
            parseGdmResponse(fullPacket, senderAddress = "192.168.1.50"),
        )

        val hostFallbackPacket =
            "HTTP/1.0 200 OK\r\n" +
                "Host: 192.168.1.60\r\n" +
                "Resource-Identifier: gdm-machine-60\r\n"
        val fallback = parseGdmResponse(hostFallbackPacket, senderAddress = null)
        assertEquals(
            DiscoveredPlexServer(
                name = "Plex Media Server",
                machineIdentifier = "gdm-machine-60",
                address = "192.168.1.60",
                port = 32400,
            ),
            fallback,
        )
        assertEquals("http://192.168.1.60:32400", fallback?.serverUrl())

        assertNull(parseGdmResponse("", senderAddress = "192.168.1.50"))
        assertNull(parseGdmResponse("Name: Missing ID\r\nPort: 32400\r\n", senderAddress = "192.168.1.50"))
        assertNull(
            parseGdmResponse(
                "Content-Type: upnp/router\r\nResource-Identifier: router-1\r\n",
                senderAddress = "192.168.1.1",
            ),
        )
    }

    // ── Full PIN -> Resources -> Connect -> Load -> Launch -> Disconnect ─────

    @Test
    fun `full PIN OAuth flow connects server, loads movies, launches with local Companion auto-play, and disconnects`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val preplayCalls = mutableListOf<String>()
            val env =
                createEnv(
                    dispatcher = dispatcher,
                    discoveredServers = listOf(DiscoveredPlexServer("LAN Plex", "lan-1", "192.168.1.50", 32400)),
                    launchDelegate =
                        object : PlexLauncher.LaunchDelegate {
                            override fun tryLaunchPreplay(
                                context: Context,
                                preplayUri: String,
                            ): Boolean {
                                preplayCalls += preplayUri
                                return true
                            }

                            override fun tryLaunchPackage(context: Context): PlexLauncher.LaunchPackageOutcome =
                                PlexLauncher.LaunchPackageOutcome.NotInstalled
                        },
                )

            // 0. Local GDM discovery
            val localFound = env.repository.discoverLocalServers()
            assertEquals(1, localFound.size)
            assertEquals(localFound, env.repository.discoveredServers.value)
            assertFalse(env.repository.discovering.value)

            // 1. Start PIN sign-in
            plexTvServer.enqueue(
                jsonResponse("""{"id":55501,"code":"QWER","authToken":null,"expiresAt":"2026-12-19T21:00:00Z"}""", code = 201),
            )
            val pin = (env.repository.startPinSignIn() as PlexResult.Success).value
            assertEquals(55501L, pin.pinId)
            assertEquals("QWER", pin.code)
            assertNull(pin.authToken)

            // 2. Poll PIN while still pending -> Success(null)
            plexTvServer.enqueue(jsonResponse("""{"id":55501,"code":"QWER","authToken":null,"expiresIn":880}"""))
            val pendingPoll = env.repository.pollPinAndDiscoverServers(pin.pinId)
            assertEquals(PlexResult.Success(null), pendingPoll)

            // 3. Poll PIN after user links at plex.tv/link -> fetches resources
            val deadPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val unreachableFirstUri = "http://127.0.0.1:$deadPort"
            plexTvServer.enqueue(jsonResponse("""{"id":55501,"code":"QWER","authToken":"user-oauth-tok"}"""))
            plexTvServer.enqueue(jsonResponse(sampleResourceListJson(deadPort, unreachableFirstUri)))
            val servers = (env.repository.pollPinAndDiscoverServers(pin.pinId) as PlexResult.Success).value
            assertEquals(1, servers?.size)
            val chosen = servers!!.single()
            assertEquals(unreachableFirstUri, chosen.bestUri)
            assertEquals(listOf(unreachableFirstUri, mediaBaseUrl), chosen.allUris)

            // 4. Connect resource server: first URI fails, automatically falls back to reachable second URI
            mediaServer.enqueue(
                jsonResponse("""{"MediaContainer":{"machineIdentifier":"srv-machine-77","friendlyName":"Theater Plex"}}"""),
            )
            mediaServer.enqueue(jsonResponse(sampleMovieAndShowSectionsJson()))
            val connectedConfig = (env.repository.connectResourceServer(chosen) as PlexResult.Success).value
            assertEquals(mediaBaseUrl, connectedConfig.serverUrl)
            assertEquals("Theater Plex", connectedConfig.serverName)
            assertEquals("srv-machine-77", connectedConfig.machineIdentifier)
            assertEquals(listOf("1"), connectedConfig.movieSectionKeys)
            assertEquals(PlexConnectionState.Connected(connectedConfig), env.repository.connectionState.value)
            assertTrue(env.repository.connectionSummary.value.connected)
            assertEquals("Theater Plex", env.repository.connectionSummary.value.serverName)

            // 5. Load movies via MediaSourceProvider contract
            mediaServer.enqueue(jsonResponse(sampleSingleMovieJson()))
            val moviesResult = env.repository.loadMovies(MediaFilter.ALL)
            assertTrue(moviesResult.isSuccess)
            val movie = moviesResult.getOrThrow().single()
            assertEquals("777", movie.id)
            assertEquals(MediaSourceKind.PLEX, movie.sourceKind)
            assertEquals("tt0816692", movie.imdbId)
            assertEquals("4K", movie.videoBadge)
            assertEquals("5.1", movie.audioBadge)

            // 6. Launch movie -> deep link + strictly local Companion auto-play retry #1 fails (503), #2 succeeds (200)
            companionServer.enqueue(MockResponse.Builder().code(503).build())
            companionServer.enqueue(
                MockResponse
                    .Builder()
                    .code(200)
                    .body("<Response code=\"200\"/>")
                    .build(),
            )

            val launchResult = env.repository.launchMovie(mockk(relaxed = true), movie, remoteAutoPlay = true)
            assertEquals(SourceLaunchResult.Launched(MediaSourceKind.PLEX, "Plex"), launchResult)
            assertEquals(
                listOf("plex://preplay/?metadataKey=%2Flibrary%2Fmetadata%2F777&server=srv-machine-77"),
                preplayCalls,
            )

            advanceUntilIdle()
            assertEquals(2, companionServer.requestCount)
            val req1 = companionServer.takeRequest()
            val req2 = companionServer.takeRequest()
            assertTrue(req1.target.contains("key=/library/metadata/777") && req1.target.contains("commandID=1"))
            assertTrue(req2.target.contains("key=/library/metadata/777") && req2.target.contains("commandID=2"))

            // 7. Disconnect clears connection & summary
            env.repository.disconnect()
            assertEquals(PlexConnectionState.Disconnected, env.repository.connectionState.value)
            assertFalse(env.repository.connectionSummary.value.connected)
            assertTrue(env.repository.loadMovies().isFailure)
        }

    // ── Manual connection & error cases ──────────────────────────────────────

    @Test
    fun `connectManualServer succeeds with movie sections and reports NoMovieLibraries when none exist`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)

            // Server with only TV sections -> NoMovieLibraries
            mediaServer.enqueue(
                jsonResponse("""{"MediaContainer":{"machineIdentifier":"tv-only-1","friendlyName":"TV Box"}}"""),
            )
            mediaServer.enqueue(
                jsonResponse("""{"MediaContainer":{"Directory":[{"key":"2","type":"show","title":"TV Shows"}]}}"""),
            )
            assertEquals(
                PlexResult.Error(PlexFailure.NoMovieLibraries),
                env.repository.connectManualServer(mediaBaseUrl, "manual-tok"),
            )
            assertEquals(PlexConnectionState.Disconnected, env.repository.connectionState.value)

            // Server with movie section -> Connected
            mediaServer.enqueue(
                jsonResponse("""{"MediaContainer":{"machineIdentifier":"manual-id-1","friendlyName":"Manual Plex"}}"""),
            )
            mediaServer.enqueue(
                jsonResponse("""{"MediaContainer":{"Directory":[{"key":"5","type":"movie","title":"Films"}]}}"""),
            )
            val connected = (env.repository.connectManualServer(mediaBaseUrl, "manual-tok") as PlexResult.Success).value
            assertEquals("Manual Plex", connected.serverName)
            assertEquals(listOf("5"), connected.movieSectionKeys)
            assertEquals(PlexConnectionState.Connected(connected), env.repository.connectionState.value)
        }

    @Test
    fun `connectResourceServer fails fast on Unauthorized without probing fallback URIs`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)

            mediaServer.enqueue(MockResponse.Builder().code(401).build())
            mediaServer.enqueue(MockResponse.Builder().code(401).build())
            val server =
                PlexResourceServer(
                    name = "Protected Plex",
                    machineIdentifier = "id-401",
                    accessToken = "bad-token",
                    bestUri = mediaBaseUrl,
                    allUris = listOf(mediaBaseUrl, "https://unused.example.com:32400"),
                    owned = true,
                )

            assertEquals(PlexResult.Error(PlexFailure.Unauthorized), env.repository.connectResourceServer(server))
            assertEquals(2, mediaServer.requestCount)
            assertEquals("/", mediaServer.takeRequest().target)
            assertEquals("/identity", mediaServer.takeRequest().target)
        }

    @Test
    fun `loadMovies refreshes movie sections on HTTP 404, updates PlexStore, and returns movies from new section`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            val staleConfig =
                PlexServerConfig(
                    serverUrl = mediaBaseUrl,
                    serverName = "Theater Plex",
                    machineIdentifier = "srv-machine-77",
                    authToken = "srv-tok",
                    clientIdentifier = env.store.clientIdentifier(),
                    movieSectionKeys = listOf("99"),
                )
            env.store.saveConnection(staleConfig)

            mediaServer.enqueue(MockResponse.Builder().code(404).build())
            mediaServer.enqueue(
                jsonResponse(
                    """
                    {
                      "MediaContainer": {
                        "Directory": [
                          {"key": "7", "type": "movie", "title": "4K Movies"},
                          {"key": "8", "type": "show", "title": "TV"}
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )
            mediaServer.enqueue(jsonResponse(sampleSingleMovieJson()))

            val result = env.repository.loadMovies(MediaFilter.ALL)

            assertTrue("Expected success after section refresh, got $result", result.isSuccess)
            val movie = result.getOrThrow().single()
            assertEquals("777", movie.id)
            assertEquals("Interstellar", movie.name)

            val updatedState = env.store.state.value as PlexConnectionState.Connected
            assertEquals(listOf("7"), updatedState.config.movieSectionKeys)

            val staleReq = mediaServer.takeRequest()
            assertTrue(staleReq.target, staleReq.target.startsWith("/library/sections/99/all?"))
            assertEquals("/library/sections", mediaServer.takeRequest().target)
            val refreshedReq = mediaServer.takeRequest()
            assertTrue(refreshedReq.target, refreshedReq.target.startsWith("/library/sections/7/all?"))
        }

    @Test
    fun `repository registers and clears X-Plex-Token artwork headers across restore, connect, and disconnect`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val (context, _) = mapBackedPrefs()
            val persistedStore = PlexStore(context, json)
            val restoredConfig =
                PlexServerConfig(
                    serverUrl = mediaBaseUrl,
                    serverName = "Persisted Plex",
                    machineIdentifier = "plex-restore-1",
                    authToken = "restored-plex-tok",
                    clientIdentifier = persistedStore.clientIdentifier(),
                    movieSectionKeys = listOf("1"),
                )
            persistedStore.saveConnection(restoredConfig)

            val env = createEnv(dispatcher, existingStore = PlexStore(context, json))
            val artworkUrl = "$mediaBaseUrl/photo/:/transcode?width=480&height=720&url=%2Flibrary%2Fmetadata%2F1%2Fthumb"
            assertEquals(
                mapOf(PlexClient.HEADER_PLEX_TOKEN to "restored-plex-tok"),
                env.artworkLoader.headersForUrl(artworkUrl),
            )

            mediaServer.enqueue(
                jsonResponse("""{"MediaContainer":{"machineIdentifier":"plex-manual-2","friendlyName":"Rotated Plex"}}"""),
            )
            mediaServer.enqueue(
                jsonResponse("""{"MediaContainer":{"Directory":[{"key":"2","type":"movie","title":"Movies"}]}}"""),
            )
            val connectResult = env.repository.connectManualServer(mediaBaseUrl, "manual-plex-tok")
            assertTrue(connectResult is PlexResult.Success)
            assertEquals(
                mapOf(PlexClient.HEADER_PLEX_TOKEN to "manual-plex-tok"),
                env.artworkLoader.headersForUrl(artworkUrl),
            )

            mediaServer.enqueue(MockResponse.Builder().code(401).build())
            val unauthorized = env.repository.loadMovies(MediaFilter.ALL)
            val failure = unauthorized.exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Unauthorized, failure?.reason)

            env.repository.disconnect()
            assertEquals(emptyMap<String, String>(), env.artworkLoader.headersForUrl(artworkUrl))
        }

    // ── Launcher fallback & MediaSourceHub integration ───────────────────────

    @Test
    fun `launcher falls back to package launch intent when preplay fails and reports AppNotInstalled when absent`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val movie = sampleMovie()

            val fallbackEnv =
                createEnv(
                    dispatcher = dispatcher,
                    launchDelegate =
                        object : PlexLauncher.LaunchDelegate {
                            override fun tryLaunchPreplay(
                                context: Context,
                                preplayUri: String,
                            ): Boolean = false

                            override fun tryLaunchPackage(context: Context): PlexLauncher.LaunchPackageOutcome =
                                PlexLauncher.LaunchPackageOutcome.Launched
                        },
                )
            assertEquals(
                SourceLaunchResult.Launched(MediaSourceKind.PLEX, "Plex"),
                fallbackEnv.repository.launchMovie(mockk(relaxed = true), movie, remoteAutoPlay = false),
            )
            advanceUntilIdle()
            assertEquals(0, companionServer.requestCount)

            val missingEnv =
                createEnv(
                    dispatcher = dispatcher,
                    launchDelegate =
                        object : PlexLauncher.LaunchDelegate {
                            override fun tryLaunchPreplay(
                                context: Context,
                                preplayUri: String,
                            ): Boolean = false

                            override fun tryLaunchPackage(context: Context): PlexLauncher.LaunchPackageOutcome =
                                PlexLauncher.LaunchPackageOutcome.NotInstalled
                        },
                )
            assertEquals(
                SourceLaunchResult.AppNotInstalled(MediaSourceKind.PLEX, "Plex"),
                missingEnv.repository.launchMovie(mockk(relaxed = true), movie, remoteAutoPlay = true),
            )
        }

    @Test
    fun `PlexRepository integrates cleanly with MediaSourceHub as a MediaSourceProvider`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            val (hubContext, _) = mapBackedPrefs()
            val hub = MediaSourceHub(hubContext, setOf(env.repository), backgroundScope)
            hub.selectSource(MediaSourceKind.PLEX)

            mediaServer.enqueue(
                jsonResponse("""{"MediaContainer":{"machineIdentifier":"hub-plex-1","friendlyName":"Hub Plex"}}"""),
            )
            mediaServer.enqueue(
                jsonResponse("""{"MediaContainer":{"Directory":[{"key":"1","type":"movie","title":"Movies"}]}}"""),
            )
            val connectResult = env.repository.connectManualServer(mediaBaseUrl, "hub-tok")
            assertTrue(connectResult is PlexResult.Success)

            mediaServer.enqueue(
                jsonResponse("""{"MediaContainer":{"Metadata":[{"ratingKey":"11","title":"Inception","year":2010}]}}"""),
            )
            val ready = hub.loadMovies(MediaFilter.ALL) as SourceMoviesState.Ready
            assertEquals(MediaSourceKind.PLEX, ready.sourceKind)
            assertEquals(listOf("Inception"), ready.movies.map { it.name })
        }

    private fun TestScope.createEnv(
        dispatcher: CoroutineDispatcher,
        discoveredServers: List<DiscoveredPlexServer> = emptyList(),
        existingStore: PlexStore? = null,
        launchDelegate: PlexLauncher.LaunchDelegate =
            object : PlexLauncher.LaunchDelegate {
                override fun tryLaunchPreplay(
                    context: Context,
                    preplayUri: String,
                ): Boolean = true

                override fun tryLaunchPackage(context: Context): PlexLauncher.LaunchPackageOutcome =
                    PlexLauncher.LaunchPackageOutcome.Launched
            },
    ): TestEnv {
        val store = existingStore ?: PlexStore(mapBackedPrefs().first, json)
        val client =
            PlexClient(
                json = json,
                appVersion = "2.1.0",
                plexTvBaseUrl = plexTvBaseUrl,
                localNetworkAllowed = { true },
                connectTimeoutMs = 2_000,
                readTimeoutMs = 1_000,
                companionTimeoutMs = 500,
            )
        val discovery =
            object : PlexDiscoveryGateway {
                override suspend fun discover(timeoutMs: Long): List<DiscoveredPlexServer> = discoveredServers
            }
        val launcher =
            PlexLauncher(
                client = client,
                appScope = this,
                io = dispatcher,
                companionPollDelaysMs = listOf(1_500L, 2_000L, 2_500L),
                companionBaseUrl = companionBaseUrl,
                launchDelegate = launchDelegate,
            )
        val artworkLoader =
            RemoteArtworkLoader(
                memoryCacheBytes = 4 * BYTES_PER_MB,
                io = dispatcher,
                diskCacheDir = { File(folder.root, "plex_art") },
                decodeAsset = { _, _, _ -> null },
                decodeFile = { _, _, _ -> null },
            )
        val repository =
            PlexRepository(
                store = store,
                client = client,
                discovery = discovery,
                launcher = launcher,
                appScope = backgroundScope,
                io = dispatcher,
                artworkLoader = artworkLoader,
            )
        return TestEnv(repository, store, artworkLoader)
    }

    private data class TestEnv(
        val repository: PlexRepository,
        val store: PlexStore,
        val artworkLoader: RemoteArtworkLoader,
    )

    private fun sampleResourceListJson(
        deadPort: Int,
        unreachableFirstUri: String,
    ): String =
        """
        [
          {
            "name": "Theater Plex",
            "provides": "server",
            "clientIdentifier": "srv-machine-77",
            "accessToken": "srv-access-tok",
            "owned": true,
            "connections": [
              {"protocol": "http", "address": "127.0.0.1", "port": $deadPort, "uri": "$unreachableFirstUri", "local": true, "relay": false},
              {"protocol": "http", "address": "localhost", "port": ${mediaServer.port}, "uri": "$mediaBaseUrl", "local": false, "relay": false}
            ]
          }
        ]
        """.trimIndent()

    private fun sampleMovieAndShowSectionsJson(): String =
        """
        {
          "MediaContainer": {
            "Directory": [
              {"key": "1", "type": "movie", "title": "Movies"},
              {"key": "2", "type": "show", "title": "TV"}
            ]
          }
        }
        """.trimIndent()

    private fun sampleSingleMovieJson(): String =
        """
        {
          "MediaContainer": {
            "Metadata": [
              {
                "ratingKey": "777",
                "title": "Interstellar",
                "year": 2014,
                "duration": 10140000,
                "Guid": [{"id": "imdb://tt0816692"}],
                "Media": [{"videoResolution": "4k", "audioChannels": 6}]
              }
            ]
          }
        }
        """.trimIndent()

    private fun sampleMovie(): SourceMovie =
        SourceMovie(
            id = "4242",
            sourceKind = MediaSourceKind.PLEX,
            name = "Arrival",
            year = 2016,
            runtimeTicks = null,
            officialRating = "PG-13",
            communityRating = 7.9,
            overview = null,
            genres = listOf("Sci-Fi"),
            primaryImageUrl = null,
            backdropImageUrl = null,
            videoBadge = "4K",
            audioBadge = "5.1",
            played = false,
            isDemo = false,
            externalPlaybackUri = "plex://preplay/?metadataKey=%2Flibrary%2Fmetadata%2F4242&server=srv-1",
            serverIdentifier = "srv-1",
            imdbId = "tt2543164",
        )

    private fun jsonResponse(
        body: String,
        code: Int = 200,
    ): MockResponse =
        MockResponse
            .Builder()
            .code(code)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()
}
