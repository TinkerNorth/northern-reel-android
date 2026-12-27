// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.plex

import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

class PlexClientTest {
    private val plexTvServer = MockWebServer()
    private val mediaServer = MockWebServer()
    private val companionServer = MockWebServer()
    private lateinit var plexTvBaseUrl: String
    private lateinit var serverBaseUrl: String
    private lateinit var companionBaseUrl: String
    private lateinit var client: PlexClient

    @Before
    fun setUp() {
        plexTvServer.start()
        mediaServer.start()
        companionServer.start()
        plexTvBaseUrl = plexTvServer.url("/").toString().trimEnd('/')
        serverBaseUrl = mediaServer.url("/").toString().trimEnd('/')
        companionBaseUrl = companionServer.url("/").toString().trimEnd('/')
        client =
            PlexClient(
                appVersion = TEST_APP_VERSION,
                plexTvBaseUrl = plexTvBaseUrl,
                localNetworkAllowed = { true },
                connectTimeoutMs = 2_000,
                readTimeoutMs = 500,
                companionTimeoutMs = 500,
            )
    }

    @After
    fun tearDown() {
        plexTvServer.close()
        mediaServer.close()
        companionServer.close()
    }

    // ── URL normalization & deep links ───────────────────────────────────────

    @Test
    fun `PlexUrlNormalizer applies Plex port 32400 for local bare hosts and https for public domains`() {
        assertEquals(PlexResult.Success("http://192.168.1.50:32400"), PlexUrlNormalizer.normalize("192.168.1.50"))
        assertEquals(PlexResult.Success("http://nas.local:32400"), PlexUrlNormalizer.normalize("nas.local"))
        assertEquals(PlexResult.Success("http://localhost:32400"), PlexUrlNormalizer.normalize("localhost"))
        assertEquals(PlexResult.Success("https://plex.example.com"), PlexUrlNormalizer.normalize("plex.example.com"))
        assertEquals(
            PlexResult.Success("https://plex.example.com:8443/plex"),
            PlexUrlNormalizer.normalize("https://plex.example.com:8443/plex/"),
        )
        assertEquals(
            PlexResult.Success("http://192.168.1.50:32401"),
            PlexUrlNormalizer.normalize("http://192.168.1.50:32401/"),
        )
        assertEquals(PlexResult.Error(PlexFailure.InvalidUrl), PlexUrlNormalizer.normalize(""))
        assertEquals(PlexResult.Error(PlexFailure.InvalidUrl), PlexUrlNormalizer.normalize("ftp://192.168.1.50"))
        assertEquals(PlexResult.Error(PlexFailure.InvalidUrl), PlexUrlNormalizer.normalize("javascript:alert(1)"))

        assertTrue(PlexUrlNormalizer.isLoopbackUrl("http://127.0.0.1:32500"))
        assertTrue(PlexUrlNormalizer.isLoopbackUrl("http://localhost:32500"))
        assertFalse(PlexUrlNormalizer.isLoopbackUrl("http://192.168.1.50:32500"))
    }

    @Test
    fun `PlexUrlNormalizer requiresLocalNetworkPermission detects private-IP plex direct and local DNS hosts`() {
        assertTrue(
            PlexUrlNormalizer.requiresLocalNetworkPermission("https://192-168-1-50.abcdef123456.plex.direct:32400"),
        )
        assertTrue(
            PlexUrlNormalizer.requiresLocalNetworkPermission("https://10-0-0-12.abcdef123456.plex.direct:32400"),
        )
        assertTrue(PlexUrlNormalizer.requiresLocalNetworkPermission("http://plex.lan:32400"))
        assertTrue(PlexUrlNormalizer.requiresLocalNetworkPermission("https://plex.home.arpa"))
        assertTrue(PlexUrlNormalizer.requiresLocalNetworkPermission("http://plex.home:32400"))
        assertTrue(PlexUrlNormalizer.requiresLocalNetworkPermission("https://plex.internal"))
        assertTrue(PlexUrlNormalizer.requiresLocalNetworkPermission("http://nas:32400"))

        assertFalse(
            PlexUrlNormalizer.requiresLocalNetworkPermission("https://203-0-113-10.abcdef123456.plex.direct:32400"),
        )
        assertFalse(
            PlexUrlNormalizer.requiresLocalNetworkPermission("https://127-0-0-1.abcdef123456.plex.direct:32400"),
        )
        assertFalse(PlexUrlNormalizer.requiresLocalNetworkPermission("http://127.0.0.1:32400"))
        assertFalse(PlexUrlNormalizer.requiresLocalNetworkPermission("http://localhost:32400"))
        assertFalse(PlexUrlNormalizer.requiresLocalNetworkPermission("https://plex.example.com"))
    }

    @Test
    fun `PlexDeepLinks builds preplay URI and strictly localhost 127_0_0_1 32500 Companion playMedia URL`() {
        assertEquals(
            "plex://preplay/?metadataKey=%2Flibrary%2Fmetadata%2F4242&server=machine-xyz",
            PlexDeepLinks.preplayUri("4242", "machine-xyz"),
        )
        assertEquals(
            "plex://preplay/?metadataKey=%2Flibrary%2Fmetadata%2F4242&server=machine-xyz",
            PlexDeepLinks.preplayUri("/library/metadata/4242", "machine-xyz"),
        )

        val lanCompanionUrl =
            PlexDeepLinks.localCompanionPlayMediaUrl(
                serverUrl = "http://192.168.1.50:32400",
                machineIdentifier = "machine-xyz",
                ratingKey = "4242",
                authToken = "tok-secret",
                commandId = 2,
            )
        assertEquals(
            "http://127.0.0.1:32500/player/playback/playMedia" +
                "?key=/library/metadata/4242" +
                "&machineIdentifier=machine-xyz" +
                "&protocol=http" +
                "&address=192.168.1.50" +
                "&port=32400" +
                "&token=tok-secret" +
                "&commandID=2" +
                "&type=video",
            lanCompanionUrl,
        )

        val httpsCompanionUrl =
            PlexDeepLinks.localCompanionPlayMediaUrl(
                serverUrl = "https://plex.example.com",
                machineIdentifier = "machine-xyz",
                ratingKey = "99",
                authToken = "tok-2",
                commandId = 1,
            )
        assertTrue(httpsCompanionUrl.startsWith("http://127.0.0.1:32500/player/playback/playMedia?"))
        assertTrue(httpsCompanionUrl.contains("&protocol=https&address=plex.example.com&port=443&"))
    }

    // ── Plex TV 4-char PIN OAuth ─────────────────────────────────────────────

    @Test
    fun `createPin and pollPin send standard Plex headers and parse authToken and expiry`() {
        plexTvServer.enqueue(
            jsonResponse(
                body = """{"id":987654,"code":"WXYZ","authToken":null,"expiresAt":"2026-12-19T20:20:00Z","expiresIn":900}""",
                code = 201,
            ),
        )

        val created = client.createPin(TEST_CLIENT_ID)
        assertEquals(
            PlexResult.Success(
                PlexPinState(
                    pinId = 987654L,
                    code = "WXYZ",
                    authToken = null,
                    expiresAt = "2026-12-19T20:20:00Z",
                ),
            ),
            created,
        )
        val createReq = plexTvServer.takeRequest()
        assertEquals("POST", createReq.method)
        assertEquals("/api/v2/pins?strong=false", createReq.target)
        assertEquals("application/json", createReq.headers["Accept"])
        assertEquals("Northern Reel", createReq.headers["X-Plex-Product"])
        assertEquals(TEST_APP_VERSION, createReq.headers["X-Plex-Version"])
        assertEquals(TEST_CLIENT_ID, createReq.headers["X-Plex-Client-Identifier"])
        assertEquals("Android TV", createReq.headers["X-Plex-Platform"])
        assertEquals("Android TV", createReq.headers["X-Plex-Device"])
        assertNull(createReq.headers["X-Plex-Token"])

        // Pending poll
        plexTvServer.enqueue(
            jsonResponse("""{"id":987654,"code":"WXYZ","authToken":null,"expiresAt":"2026-12-19T20:20:00Z","expiresIn":850}"""),
        )
        val pending = client.pollPin(987654L, TEST_CLIENT_ID) as PlexResult.Success
        assertNull(pending.value.authToken)
        val pollReq1 = plexTvServer.takeRequest()
        assertEquals("GET", pollReq1.method)
        assertEquals("/api/v2/pins/987654", pollReq1.target)

        // Authorized poll
        plexTvServer.enqueue(
            jsonResponse("""{"id":987654,"code":"WXYZ","authToken":"plex-oauth-token-1","expiresAt":"2026-12-19T20:20:00Z"}"""),
        )
        val authorized = client.pollPin(987654L, TEST_CLIENT_ID) as PlexResult.Success
        assertEquals("plex-oauth-token-1", authorized.value.authToken)
        plexTvServer.takeRequest()

        // Expired PIN (HTTP 404 and expiresIn = 0)
        plexTvServer.enqueue(MockResponse.Builder().code(404).build())
        assertEquals(PlexResult.Error(PlexFailure.PinExpired), client.pollPin(987654L, TEST_CLIENT_ID))
        plexTvServer.takeRequest()

        plexTvServer.enqueue(jsonResponse("""{"id":987654,"code":"WXYZ","authToken":null,"expiresIn":0}"""))
        assertEquals(PlexResult.Error(PlexFailure.PinExpired), client.pollPin(987654L, TEST_CLIENT_ID))
    }

    // ── Resources server selection ───────────────────────────────────────────

    @Test
    fun `fetchServers filters non-servers and prioritizes owned servers and local connections before remote`() {
        plexTvServer.enqueue(
            jsonResponse(
                """
                [
                  {
                    "name": "Living Room TV",
                    "provides": "client,player",
                    "clientIdentifier": "tv-player-1",
                    "accessToken": "tok-player",
                    "owned": true,
                    "connections": [
                      {"protocol": "http", "address": "192.168.1.40", "port": 32500, "uri": "http://192.168.1.40:32500", "local": true, "relay": false}
                    ]
                  },
                  {
                    "name": "Friend Cinema",
                    "provides": "server",
                    "clientIdentifier": "shared-srv-1",
                    "accessToken": "shared-tok",
                    "owned": false,
                    "connections": [
                      {"protocol": "https", "address": "198.51.100.8", "port": 32400, "uri": "https://friend.plex.direct:32400", "local": false, "relay": false}
                    ]
                  },
                  {
                    "name": "Home NAS",
                    "provides": "server,controller",
                    "clientIdentifier": "home-srv-1",
                    "accessToken": "home-tok",
                    "owned": true,
                    "connections": [
                      {"protocol": "https", "address": "203.0.113.10", "port": 32400, "uri": "https://203-0-113-10.abc.plex.direct:32400", "local": false, "relay": false},
                      {"protocol": "http", "address": "192.168.1.50", "port": 32400, "uri": "http://192.168.1.50:32400", "local": true, "relay": false},
                      {"protocol": "https", "address": "192.168.1.50", "port": 32400, "uri": "https://192-168-1-50.abc.plex.direct:32400", "local": true, "relay": false},
                      {"protocol": "https", "address": "10.0.0.1", "port": 443, "uri": "https://relay.plex.direct", "local": false, "relay": true}
                    ]
                  }
                ]
                """.trimIndent(),
            ),
        )

        val result = client.fetchServers("account-tok", TEST_CLIENT_ID) as PlexResult.Success
        assertEquals(2, result.value.size)

        val owned = result.value[0]
        assertEquals("Home NAS", owned.name)
        assertEquals("home-srv-1", owned.machineIdentifier)
        assertEquals("home-tok", owned.accessToken)
        assertTrue(owned.owned)
        assertEquals("https://192-168-1-50.abc.plex.direct:32400", owned.bestUri)
        assertEquals(
            listOf(
                "https://192-168-1-50.abc.plex.direct:32400",
                "http://192.168.1.50:32400",
                "https://203-0-113-10.abc.plex.direct:32400",
                "https://relay.plex.direct",
            ),
            owned.allUris,
        )

        val shared = result.value[1]
        assertEquals("Friend Cinema", shared.name)
        assertFalse(shared.owned)
        assertEquals("https://friend.plex.direct:32400", shared.bestUri)

        val req = plexTvServer.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/api/v2/resources?includeHttps=1&includeRelay=0", req.target)
        assertEquals("account-tok", req.headers["X-Plex-Token"])
    }

    @Test
    fun `fetchServers appends synthesized http fallback URI behind local HTTPS plex direct connection`() {
        plexTvServer.enqueue(
            jsonResponse(
                """
                [
                  {
                    "name": "Home NAS",
                    "provides": "server",
                    "clientIdentifier": "home-srv-direct",
                    "accessToken": "home-tok",
                    "owned": true,
                    "connections": [
                      {
                        "protocol": "https",
                        "address": "192.168.1.50",
                        "port": 32400,
                        "uri": "https://192-168-1-50.abcdef123456.plex.direct:32400",
                        "local": true,
                        "relay": false
                      },
                      {
                        "protocol": "https",
                        "address": "203.0.113.10",
                        "port": 32400,
                        "uri": "https://203-0-113-10.abcdef123456.plex.direct:32400",
                        "local": false,
                        "relay": false
                      }
                    ]
                  }
                ]
                """.trimIndent(),
            ),
        )

        val result = client.fetchServers("account-tok", TEST_CLIENT_ID) as PlexResult.Success
        val server = result.value.single()

        assertTrue(server.hasLocalConnection)
        assertEquals("https://192-168-1-50.abcdef123456.plex.direct:32400", server.bestUri)
        assertEquals(
            listOf(
                "https://192-168-1-50.abcdef123456.plex.direct:32400",
                "http://192.168.1.50:32400",
                "https://203-0-113-10.abcdef123456.plex.direct:32400",
            ),
            server.allUris,
        )
    }

    @Test
    fun `fetchServers sets hasLocalConnection true for local plex direct and false for remote only`() {
        plexTvServer.enqueue(
            jsonResponse(
                """
                [
                  {
                    "name": "Local Direct Plex",
                    "provides": "server",
                    "clientIdentifier": "srv-local-direct",
                    "accessToken": "tok-local",
                    "owned": true,
                    "connections": [
                      {
                        "protocol": "https",
                        "address": "192.168.1.88",
                        "port": 32400,
                        "uri": "https://192-168-1-88.abcdef123456.plex.direct:32400",
                        "local": true,
                        "relay": false
                      }
                    ]
                  },
                  {
                    "name": "Remote Shared Plex",
                    "provides": "server",
                    "clientIdentifier": "srv-remote-only",
                    "accessToken": "tok-remote",
                    "owned": false,
                    "connections": [
                      {
                        "protocol": "https",
                        "address": "198.51.100.12",
                        "port": 32400,
                        "uri": "https://198-51-100-12.abcdef123456.plex.direct:32400",
                        "local": false,
                        "relay": false
                      }
                    ]
                  }
                ]
                """.trimIndent(),
            ),
        )

        val servers = (client.fetchServers("account-tok", TEST_CLIENT_ID) as PlexResult.Success).value
        val localServer = servers.first { it.machineIdentifier == "srv-local-direct" }
        val remoteServer = servers.first { it.machineIdentifier == "srv-remote-only" }

        assertTrue(localServer.hasLocalConnection)
        assertFalse(remoteServer.hasLocalConnection)
    }

    // ── Direct Server API: probe, sections, movies ───────────────────────────

    @Test
    fun `probeServer reads root identity when authenticated and identity endpoint when unauthenticated`() {
        mediaServer.enqueue(
            jsonResponse(
                """{"MediaContainer":{"machineIdentifier":"plex-id-1","friendlyName":"Theater Plex","version":"1.41.0"}}""",
            ),
        )
        val authProbe = client.probeServer(serverBaseUrl, "srv-tok", TEST_CLIENT_ID) as PlexResult.Success
        assertEquals(PlexServerIdentity("plex-id-1", "Theater Plex", "1.41.0"), authProbe.value)
        val req1 = mediaServer.takeRequest()
        assertEquals("/", req1.target)
        assertEquals("srv-tok", req1.headers["X-Plex-Token"])

        mediaServer.enqueue(
            jsonResponse(
                """{"MediaContainer":{"machineIdentifier":"plex-id-1","version":"1.41.0"}}""",
            ),
        )
        val anonProbe = client.probeServer(serverBaseUrl, null, TEST_CLIENT_ID) as PlexResult.Success
        assertEquals("plex-id-1", anonProbe.value.machineIdentifier)
        assertEquals("/identity", mediaServer.takeRequest().target)
    }

    @Test
    fun `probeServer falls back to identity endpoint when root returns HTTP 401 or 403`() {
        for (statusCode in listOf(401, 403)) {
            mediaServer.enqueue(MockResponse.Builder().code(statusCode).build())
            mediaServer.enqueue(
                jsonResponse(
                    """{"MediaContainer":{"machineIdentifier":"plex-id-$statusCode","friendlyName":"Shared Plex","version":"1.41.0"}}""",
                ),
            )

            val result = client.probeServer(serverBaseUrl, "shared-tok", TEST_CLIENT_ID)

            assertEquals(
                PlexResult.Success(PlexServerIdentity("plex-id-$statusCode", "Shared Plex", "1.41.0")),
                result,
            )
            assertEquals("/", mediaServer.takeRequest().target)
            assertEquals("/identity", mediaServer.takeRequest().target)
        }
    }

    @Test
    fun `probeServer follows same-origin 308 redirect`() {
        mediaServer.enqueue(
            MockResponse
                .Builder()
                .code(308)
                .addHeader("Location", "/plex/")
                .build(),
        )
        mediaServer.enqueue(
            jsonResponse(
                """{"MediaContainer":{"machineIdentifier":"plex-redir-1","friendlyName":"Proxy Plex","version":"1.41.0"}}""",
            ),
        )

        val result = client.probeServer(serverBaseUrl, "srv-tok", TEST_CLIENT_ID)

        assertEquals(
            PlexResult.Success(PlexServerIdentity("plex-redir-1", "Proxy Plex", "1.41.0")),
            result,
        )
        assertEquals("/", mediaServer.takeRequest().target)
        val redirectedReq = mediaServer.takeRequest()
        assertEquals("/plex/", redirectedReq.target)
        assertEquals("srv-tok", redirectedReq.headers["X-Plex-Token"])
    }

    @Test
    fun `fetchMovieSections returns only movie library sections`() {
        mediaServer.enqueue(
            jsonResponse(
                """
                {
                  "MediaContainer": {
                    "Directory": [
                      {"key": "1", "type": "movie", "title": "Movies"},
                      {"key": "2", "type": "show", "title": "TV Shows"},
                      {"key": "3", "type": "movie", "title": "4K Cinema"},
                      {"key": "4", "type": "artist", "title": "Music"}
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val sections = (client.fetchMovieSections(serverBaseUrl, "srv-tok", TEST_CLIENT_ID) as PlexResult.Success).value
        assertEquals(
            listOf(
                PlexLibrarySection(key = "1", title = "Movies", type = "movie"),
                PlexLibrarySection(key = "3", title = "4K Cinema", type = "movie"),
            ),
            sections,
        )
        val req = mediaServer.takeRequest()
        assertEquals("/library/sections", req.target)
        assertEquals("srv-tok", req.headers["X-Plex-Token"])
    }

    @Test
    fun `fetchMovies parses 4K DV, 4K HDR, 1080p, Atmos, 5_1, 7_1, IMDb id, transcode urls, and deduplicates sections`() {
        mediaServer.enqueue(jsonResponse(samplePrimarySectionJson()))
        mediaServer.enqueue(jsonResponse(sampleSecondarySectionJson()))

        val config = sampleConfig(movieSectionKeys = listOf("1", "3"))
        val movies = (client.fetchMovies(config, filter = MediaFilter.ALL) as PlexResult.Success).value

        assertEquals(3, movies.size)
        assertEquals(listOf("103", "102", "101"), movies.map { it.id })

        val arrival = movies[0]
        assertEquals(MediaSourceKind.PLEX, arrival.sourceKind)
        assertEquals("1080p", arrival.videoBadge)
        assertEquals("5.1", arrival.audioBadge)
        assertEquals("tt2543164", arrival.imdbId)
        assertFalse(arrival.played)

        val bladeRunner = movies[1]
        assertEquals("4K HDR", bladeRunner.videoBadge)
        assertEquals("7.1", bladeRunner.audioBadge)
        assertEquals(8.1, bladeRunner.communityRating ?: 0.0, 0.0001)

        val dune = movies[2]
        assertEquals("Dune: Part Two", dune.name)
        assertEquals(2024, dune.year)
        assertEquals(99_600_000_000L, dune.runtimeTicks)
        assertEquals("2h 46m", dune.formattedRuntime())
        assertEquals("PG-13", dune.officialRating)
        assertEquals(8.9, dune.communityRating ?: 0.0, 0.0001)
        assertEquals(listOf("Sci-Fi", "Adventure"), dune.genres)
        assertEquals("4K Dolby Vision", dune.videoBadge)
        assertEquals("Dolby Atmos", dune.audioBadge)
        assertTrue(dune.played)
        assertEquals("tt15239678", dune.imdbId)
        assertEquals("plex-machine-42", dune.serverIdentifier)
        assertEquals(
            "plex://preplay/?metadataKey=%2Flibrary%2Fmetadata%2F101&server=plex-machine-42",
            dune.externalPlaybackUri,
        )
        assertEquals(
            "$serverBaseUrl/photo/:/transcode?width=480&height=720&minSize=1&upscale=1" +
                "&url=%2Flibrary%2Fmetadata%2F101%2Fthumb%2F1710",
            dune.primaryImageUrl,
        )
        assertEquals(
            "$serverBaseUrl/photo/:/transcode?width=1920&height=1080&minSize=1&upscale=1" +
                "&url=%2Flibrary%2Fmetadata%2F101%2Fart%2F1710",
            dune.backdropImageUrl,
        )

        val req1 = mediaServer.takeRequest()
        assertTrue(req1.target, req1.target.startsWith("/library/sections/1/all?type=1&includeGuids=1&sort=titleSort:asc"))
        val req2 = mediaServer.takeRequest()
        assertTrue(req2.target, req2.target.startsWith("/library/sections/3/all?type=1&includeGuids=1&sort=titleSort:asc"))
    }

    @Test
    fun `fetchMovies sends expected Plex filter and search query parameters`() {
        val config = sampleConfig(movieSectionKeys = listOf("1"))

        mediaServer.enqueue(jsonResponse("""{"MediaContainer":{"Metadata":[]}}"""))
        client.fetchMovies(config, filter = MediaFilter.RECENTLY_ADDED, searchQuery = "Dune Two")
        val recentTarget = mediaServer.takeRequest().target
        assertTrue(recentTarget, recentTarget.contains("sort=addedAt:desc"))
        assertTrue(recentTarget, recentTarget.contains("title=Dune%20Two"))

        mediaServer.enqueue(jsonResponse("""{"MediaContainer":{"Metadata":[]}}"""))
        client.fetchMovies(config, filter = MediaFilter.UNWATCHED)
        val unwatchedTarget = mediaServer.takeRequest().target
        assertTrue(unwatchedTarget, unwatchedTarget.contains("unwatched=1"))
        assertTrue(unwatchedTarget, unwatchedTarget.contains("sort=titleSort:asc"))

        mediaServer.enqueue(jsonResponse("""{"MediaContainer":{"Metadata":[]}}"""))
        client.fetchMovies(config, filter = MediaFilter.FAVORITES)
        val favoritesTarget = mediaServer.takeRequest().target
        assertTrue(favoritesTarget, favoritesTarget.contains("sort=audienceRating:desc"))
    }

    @Test
    fun `fetchMovies omits X-Plex-Token from primaryImageUrl and backdropImageUrl`() {
        mediaServer.enqueue(jsonResponse(samplePrimarySectionJson()))

        val movies = (client.fetchMovies(sampleConfig(movieSectionKeys = listOf("1"))) as PlexResult.Success).value
        val dune = movies.first { it.id == "101" }
        val primaryUrl = checkNotNull(dune.primaryImageUrl)
        val backdropUrl = checkNotNull(dune.backdropImageUrl)

        assertFalse(primaryUrl, primaryUrl.contains("X-Plex-Token", ignoreCase = true))
        assertFalse(primaryUrl, primaryUrl.contains("plex-tok-99"))
        assertFalse(backdropUrl, backdropUrl.contains("X-Plex-Token", ignoreCase = true))
        assertFalse(backdropUrl, backdropUrl.contains("plex-tok-99"))
    }

    // ── Local Plex Companion Auto-Play ───────────────────────────────────────

    @Test
    fun `sendLocalCompanionPlayMedia hits loopback Companion endpoint and refuses non-loopback hosts`() {
        val config = sampleConfig()

        // Non-loopback host is strictly refused so another TV on the LAN can NEVER be controlled!
        val remoteAttempt =
            client.sendLocalCompanionPlayMedia(
                config = config,
                ratingKey = "4242",
                commandId = 1,
                companionBaseUrl = "http://192.168.1.99:32500",
            )
        assertEquals(PlexResult.Error(PlexFailure.InvalidUrl), remoteAttempt)

        companionServer.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body("""<?xml version="1.0" encoding="utf-8"?><Response code="200" status="OK"/>""")
                .build(),
        )
        val ok =
            client.sendLocalCompanionPlayMedia(
                config = config,
                ratingKey = "4242",
                commandId = 3,
                companionBaseUrl = companionBaseUrl,
            )
        assertEquals(PlexResult.Success(Unit), ok)

        val req = companionServer.takeRequest()
        assertEquals("GET", req.method)
        assertTrue(req.target, req.target.startsWith("/player/playback/playMedia?key=/library/metadata/4242"))
        assertTrue(req.target, req.target.contains("&machineIdentifier=plex-machine-42"))
        assertTrue(req.target, req.target.contains("&token=plex-tok-99"))
        assertTrue(req.target, req.target.contains("&commandID=3&type=video"))
        assertEquals(TEST_CLIENT_ID, req.headers["X-Plex-Client-Identifier"])

        // Unreachable companion port returns structured error and never throws
        val deadPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val unreachable =
            client.sendLocalCompanionPlayMedia(
                config = config,
                ratingKey = "4242",
                commandId = 1,
                companionBaseUrl = "http://127.0.0.1:$deadPort",
            )
        assertTrue(unreachable is PlexResult.Error && unreachable.failure is PlexFailure.Unreachable)
    }

    // ── Error mapping & security gates ───────────────────────────────────────

    @Test
    fun `http errors, timeouts, public cleartext refusal, and Android 17 LAN gate map to PlexFailure`() {
        val config = sampleConfig(movieSectionKeys = listOf("1"))

        mediaServer.enqueue(MockResponse.Builder().code(401).build())
        assertEquals(PlexResult.Error(PlexFailure.Unauthorized), client.fetchMovies(config))

        mediaServer.enqueue(MockResponse.Builder().code(503).build())
        assertEquals(PlexResult.Error(PlexFailure.Http(503)), client.fetchMovies(config))

        mediaServer.enqueue(
            MockResponse
                .Builder()
                .body("{}")
                .headersDelay(2_000, TimeUnit.MILLISECONDS)
                .build(),
        )
        assertEquals(PlexResult.Error(PlexFailure.Timeout), client.probeServer(serverBaseUrl, "tok", TEST_CLIENT_ID))

        assertEquals(
            PlexResult.Error(PlexFailure.InvalidUrl),
            client.probeServer("http://movies.example.com:32400", "tok", TEST_CLIENT_ID),
        )

        val gatedClient =
            PlexClient(
                appVersion = TEST_APP_VERSION,
                plexTvBaseUrl = plexTvBaseUrl,
                localNetworkAllowed = { false },
                connectTimeoutMs = 500,
                readTimeoutMs = 500,
            )
        assertEquals(
            PlexResult.Error(PlexFailure.LocalNetworkRequired),
            gatedClient.probeServer("http://192.168.1.50:32400", "tok", TEST_CLIENT_ID),
        )
    }

    private fun samplePrimarySectionJson(): String =
        """
        {
          "MediaContainer": {
            "Metadata": [
              {
                "ratingKey": "101",
                "title": "Dune: Part Two",
                "titleSort": "Dune: Part Two",
                "year": 2024,
                "duration": 9960000,
                "contentRating": "PG-13",
                "audienceRating": 8.9,
                "rating": 8.4,
                "summary": "Paul Atreides unites with Chani and the Fremen.",
                "thumb": "/library/metadata/101/thumb/1710",
                "art": "/library/metadata/101/art/1710",
                "addedAt": 1710000200,
                "viewCount": 1,
                "Genre": [{"tag": "Sci-Fi"}, {"tag": "Adventure"}],
                "Guid": [{"id": "tmdb://693134"}, {"id": "imdb://tt15239678"}],
                "Media": [
                  {
                    "videoResolution": "4k",
                    "audioChannels": 8,
                    "audioCodec": "truehd",
                    "Part": [
                      {
                        "Stream": [
                          {
                            "streamType": 1,
                            "displayTitle": "4K DoVi/HDR10 (HEVC Main 10)",
                            "colorTrc": "smpte2084",
                            "DOVIPresent": true
                          },
                          {
                            "streamType": 2,
                            "codec": "truehd",
                            "channels": 8,
                            "displayTitle": "English (TRUEHD 7.1 Atmos)",
                            "selected": true
                          }
                        ]
                      }
                    ]
                  }
                ]
              },
              {
                "ratingKey": "102",
                "title": "Blade Runner 2049",
                "year": 2017,
                "duration": 9840000,
                "contentRating": "R",
                "rating": 8.1,
                "addedAt": 1710000100,
                "Media": [
                  {
                    "videoResolution": "4k",
                    "audioChannels": 8,
                    "Part": [
                      {
                        "Stream": [
                          {"streamType": 1, "colorTrc": "smpte2084", "displayTitle": "4K HDR10"},
                          {"streamType": 2, "codec": "eac3", "channels": 8, "displayTitle": "English (EAC3 7.1)"}
                        ]
                      }
                    ]
                  }
                ]
              }
            ]
          }
        }
        """.trimIndent()

    private fun sampleSecondarySectionJson(): String =
        """
        {
          "MediaContainer": {
            "Metadata": [
              {
                "ratingKey": "101",
                "title": "Dune: Part Two",
                "year": 2024
              },
              {
                "ratingKey": "103",
                "title": "Arrival",
                "year": 2016,
                "duration": 6960000,
                "addedAt": 1710000300,
                "Guid": [{"id": "imdb://tt2543164"}],
                "Media": [
                  {
                    "videoResolution": "1080",
                    "audioChannels": 6,
                    "audioCodec": "ac3"
                  }
                ]
              }
            ]
          }
        }
        """.trimIndent()

    private fun sampleConfig(movieSectionKeys: List<String> = listOf("1")): PlexServerConfig =
        PlexServerConfig(
            serverUrl = serverBaseUrl,
            serverName = "Home Plex",
            machineIdentifier = "plex-machine-42",
            authToken = "plex-tok-99",
            clientIdentifier = TEST_CLIENT_ID,
            movieSectionKeys = movieSectionKeys,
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

    private companion object {
        const val TEST_APP_VERSION = "2.1.0"
        const val TEST_CLIENT_ID = "plex-tv-client-42"
    }
}
