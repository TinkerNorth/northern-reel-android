// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.jellyfin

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

class JellyfinClientTest {
    private val server = MockWebServer()
    private lateinit var client: JellyfinClient
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        server.start()
        baseUrl = server.url("/").toString().trimEnd('/')
        client =
            JellyfinClient(
                appVersion = TEST_APP_VERSION,
                localNetworkAllowed = { true },
                connectTimeoutMs = 2_000,
                readTimeoutMs = 500,
            )
    }

    @After
    fun tearDown() {
        server.close()
    }

    // ── Authorization header ─────────────────────────────────────────────────

    @Test
    fun `authorization header formats client, device, version, and optional token`() {
        val unauthenticated = JellyfinClient.buildAuthorizationHeader(deviceId = "dev-123", appVersion = "1.4.0")
        assertEquals(
            """MediaBrowser Client="Northern Reel", Device="Android TV", DeviceId="dev-123", Version="1.4.0"""",
            unauthenticated,
        )

        val authenticated =
            JellyfinClient.buildAuthorizationHeader(
                deviceId = "dev-123",
                appVersion = "1.4.0",
                accessToken = "tok-abc",
            )
        assertEquals(
            """MediaBrowser Client="Northern Reel", Device="Android TV", DeviceId="dev-123", Version="1.4.0", Token="tok-abc"""",
            authenticated,
        )
    }

    // ── System Info ──────────────────────────────────────────────────────────

    @Test
    fun `getPublicServerInfo parses server metadata`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "Id": "srv-001",
                  "ServerName": "Living Room Cinema",
                  "Version": "10.10.3",
                  "LocalAddress": "http://192.168.1.50:8096",
                  "StartupWizardCompleted": true
                }
                """.trimIndent(),
            ),
        )

        val result = client.getPublicServerInfo(baseUrl)

        assertEquals(
            JellyfinResult.Success(
                PublicServerInfo(
                    id = "srv-001",
                    serverName = "Living Room Cinema",
                    version = "10.10.3",
                    localAddress = "http://192.168.1.50:8096",
                    startupWizardCompleted = true,
                ),
            ),
            result,
        )
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/System/Info/Public", req.target)
        assertEquals("NorthernReel/$TEST_APP_VERSION", req.headers["User-Agent"])
    }

    @Test
    fun `getPublicServerInfo returns InvalidResponse when id is absent or json is corrupt`() {
        server.enqueue(jsonResponse("""{"ServerName":"No ID"}"""))
        assertEquals(JellyfinResult.Error(JellyfinFailure.InvalidResponse), client.getPublicServerInfo(baseUrl))

        server.enqueue(jsonResponse("not-json"))
        assertEquals(JellyfinResult.Error(JellyfinFailure.InvalidResponse), client.getPublicServerInfo(baseUrl))
    }

    // ── Quick Connect ────────────────────────────────────────────────────────

    @Test
    fun `quick connect checks enabled, initiates, polls, and authenticates`() {
        server.enqueue(jsonResponse("true"))
        assertEquals(JellyfinResult.Success(true), client.isQuickConnectEnabled(baseUrl))
        assertEquals("/QuickConnect/Enabled", server.takeRequest().target)

        server.enqueue(jsonResponse("""{"Secret":"sec+123/=","Code":"482913","Authenticated":false}"""))
        val initResult = client.initiateQuickConnect(baseUrl, TEST_DEVICE_ID)
        assertEquals(
            JellyfinResult.Success(QuickConnectState(secret = "sec+123/=", code = "482913", authenticated = false)),
            initResult,
        )
        val initReq = server.takeRequest()
        assertEquals("POST", initReq.method)
        assertEquals("/QuickConnect/Initiate", initReq.target)
        assertTrue(initReq.headers["Authorization"].orEmpty().contains("""DeviceId="$TEST_DEVICE_ID""""))

        server.enqueue(jsonResponse("""{"Secret":"sec+123/=","Code":"482913","Authenticated":true}"""))
        val pollResult = client.pollQuickConnect(baseUrl, "sec+123/=", TEST_DEVICE_ID)
        assertEquals(
            JellyfinResult.Success(QuickConnectState(secret = "sec+123/=", code = "482913", authenticated = true)),
            pollResult,
        )
        val pollReq = server.takeRequest()
        assertEquals("GET", pollReq.method)
        assertEquals("/QuickConnect/Connect?secret=sec%2B123%2F%3D", pollReq.target)

        server.enqueue(
            jsonResponse(
                """
                {
                  "User": {"Id": "user-7", "Name": "Alex", "ServerId": "srv-99"},
                  "AccessToken": "qc-token-xyz",
                  "ServerId": "srv-99"
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse("""{"Id":"srv-99","ServerName":"Home Theater"}"""))

        val authResult = client.authenticateWithQuickConnect(baseUrl, "sec+123/=", TEST_DEVICE_ID)

        assertEquals(
            JellyfinResult.Success(
                JellyfinServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Home Theater",
                    serverId = "srv-99",
                    userId = "user-7",
                    userName = "Alex",
                    accessToken = "qc-token-xyz",
                    deviceId = TEST_DEVICE_ID,
                ),
            ),
            authResult,
        )
        val authReq = server.takeRequest()
        assertEquals("POST", authReq.method)
        assertEquals("/Users/AuthenticateWithQuickConnect", authReq.target)
        assertEquals("""{"Secret":"sec+123/="}""", authReq.body?.utf8())
        assertEquals("/System/Info/Public", server.takeRequest().target)
    }

    @Test
    fun `initiateQuickConnect maps HTTP 401 to QuickConnectDisabled`() {
        server.enqueue(
            MockResponse
                .Builder()
                .code(401)
                .body("Quick connect is not active")
                .build(),
        )

        val result = client.initiateQuickConnect(baseUrl, TEST_DEVICE_ID)

        assertEquals(JellyfinResult.Error(JellyfinFailure.QuickConnectDisabled), result)
    }

    // ── Password & API Key Auth ──────────────────────────────────────────────

    @Test
    fun `authenticateByName posts credentials and fetches serverName`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "User": {"Id": "u-1", "Name": "Sam"},
                  "AccessToken": "pw-token-1",
                  "ServerId": "srv-1"
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse("""{"Id":"srv-1","ServerName":"Den Jellyfin"}"""))

        val result = client.authenticateByName(baseUrl, "Sam", "s3cr3t", TEST_DEVICE_ID)

        assertEquals(
            JellyfinResult.Success(
                JellyfinServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Den Jellyfin",
                    serverId = "srv-1",
                    userId = "u-1",
                    userName = "Sam",
                    accessToken = "pw-token-1",
                    deviceId = TEST_DEVICE_ID,
                ),
            ),
            result,
        )
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/Users/AuthenticateByName", req.target)
        assertEquals("""{"Username":"Sam","Pw":"s3cr3t"}""", req.body?.utf8())
    }

    @Test
    fun `authenticateWithApiKey skips disabled users and pairs with public server info`() {
        server.enqueue(
            jsonResponse(
                """
                [
                  {"Id": "u-disabled", "Name": "Old", "Policy": {"IsDisabled": true}},
                  {"Id": "u-active", "Name": "Host", "ServerId": "srv-5", "Policy": {"IsDisabled": false}}
                ]
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse("""{"Id":"srv-5","ServerName":"Vault"}"""))

        val result = client.authenticateWithApiKey(baseUrl, "api-key-999", TEST_DEVICE_ID)

        assertEquals(
            JellyfinResult.Success(
                JellyfinServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Vault",
                    serverId = "srv-5",
                    userId = "u-active",
                    userName = "Host",
                    accessToken = "api-key-999",
                    deviceId = TEST_DEVICE_ID,
                ),
            ),
            result,
        )
        val req = server.takeRequest()
        assertEquals("/Users", req.target)
        assertTrue(req.headers["Authorization"].orEmpty().contains("""Token="api-key-999""""))
    }

    @Test
    fun `authenticateWithApiKey prefers active administrator over earlier non-admin user`() {
        server.enqueue(
            jsonResponse(
                """
                [
                  {"Id": "u-disabled", "Name": "Old Admin", "Policy": {"IsDisabled": true, "IsAdministrator": true}},
                  {"Id": "u-guest", "Name": "Guest", "ServerId": "srv-5", "Policy": {"IsDisabled": false, "IsAdministrator": false}},
                  {"Id": "u-admin", "Name": "Owner", "ServerId": "srv-5", "Policy": {"IsDisabled": false, "IsAdministrator": true}}
                ]
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse("""{"Id":"srv-5","ServerName":"Vault"}"""))

        val result = client.authenticateWithApiKey(baseUrl, "api-key-admin", TEST_DEVICE_ID)

        assertEquals(
            JellyfinResult.Success(
                JellyfinServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Vault",
                    serverId = "srv-5",
                    userId = "u-admin",
                    userName = "Owner",
                    accessToken = "api-key-admin",
                    deviceId = TEST_DEVICE_ID,
                ),
            ),
            result,
        )
    }

    // ── Movies & MediaStream badges ──────────────────────────────────────────

    @Test
    fun `fetchMovies parses movie metadata, high-res image urls, and search query parameters`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "Items": [
                    {
                      "Id": "mov-1",
                      "Name": "Nebula Drift",
                      "ProductionYear": 2024,
                      "RunTimeTicks": 82800000000,
                      "OfficialRating": "PG-13",
                      "CommunityRating": 8.6,
                      "Overview": "An interstellar trek.",
                      "Genres": ["Sci-Fi", "Drama"],
                      "ImageTags": {"Primary": "tagP1"},
                      "BackdropImageTags": ["tagB1"],
                      "UserData": {"Played": false},
                      "MediaStreams": [
                        {"Type": "Video", "Width": 3840, "Height": 2160, "VideoRangeType": "DOVIWithHDR10"},
                        {"Type": "Audio", "Codec": "eac3", "Profile": "Dolby Digital Plus + Dolby Atmos", "Channels": 6, "IsDefault": true},
                        {"Type": "Audio", "Codec": "aac", "Channels": 2, "IsDefault": false}
                      ]
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val result =
            client.fetchMovies(
                config = sampleConfig(),
                filter = JellyfinMovieFilter.RECENTLY_ADDED,
                searchTerm = "Nebula Drift",
                limit = 50,
            )

        val first = (result as JellyfinResult.Success).value.single()
        assertEquals("mov-1", first.id)
        assertEquals("Nebula Drift", first.name)
        assertEquals(2024, first.year)
        assertEquals(138, first.runtimeMinutes())
        assertEquals("2h 18m", first.formattedRuntime())
        assertEquals("PG-13", first.officialRating)
        assertEquals(8.6, first.communityRating ?: 0.0, 0.0001)
        assertEquals("An interstellar trek.", first.overview)
        assertEquals(listOf("Sci-Fi", "Drama"), first.genres)
        assertEquals("$baseUrl/Items/mov-1/Images/Primary?fillWidth=800&quality=92&tag=tagP1", first.primaryImageUrl)
        assertEquals("$baseUrl/Items/mov-1/Images/Backdrop/0?maxWidth=3840&quality=95&tag=tagB1", first.backdropImageUrl)
        assertEquals("4K Dolby Vision", first.videoBadge)
        assertEquals("Dolby Atmos", first.audioBadge)
        assertFalse(first.played)
        assertFalse(first.isDemo)

        val req = server.takeRequest()
        assertEquals("GET", req.method)
        val target = req.target
        assertTrue(target, target.startsWith("/Users/user-1/Items?"))
        assertTrue(target, target.contains("IncludeItemTypes=Movie"))
        assertTrue(target, target.contains("Recursive=true"))
        assertTrue(target, target.contains("SortBy=DateCreated&SortOrder=Descending"))
        assertTrue(target, target.contains("SearchTerm=Nebula%20Drift"))
        assertTrue(target, target.contains("Limit=50"))
    }

    @Test
    fun `fetchMovies extracts 4k hdr, 4k, 1080p, truehd 7_1, dts-hd, 5_1, and stereo badges`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "Items": [
                    {
                      "Id": "mov-2",
                      "Name": "Alpine Echo",
                      "ProductionYear": 2021,
                      "UserData": {"Played": true},
                      "MediaSources": [
                        {
                          "MediaStreams": [
                            {"Type": "Video", "Width": 3840, "Height": 2160, "VideoRange": "HDR"},
                            {"Type": "Audio", "Codec": "truehd", "Channels": 8}
                          ]
                        }
                      ]
                    },
                    {
                      "Id": "mov-3",
                      "Name": "Signal Run",
                      "MediaStreams": [
                        {"Type": "Video", "Width": 3840, "Height": 2160},
                        {"Type": "Audio", "Codec": "dts", "Profile": "DTS-HD MA", "Channels": 6}
                      ]
                    },
                    {
                      "Id": "mov-4",
                      "Name": "Harbor Lights",
                      "MediaStreams": [
                        {"Type": "Video", "Width": 1920, "Height": 1080},
                        {"Type": "Audio", "Codec": "aac", "Channels": 2}
                      ]
                    },
                    {
                      "Id": "mov-5",
                      "Name": "Classic Surround",
                      "MediaStreams": [
                        {"Type": "Video", "Width": 1920, "Height": 1080},
                        {"Type": "Audio", "Codec": "ac3", "Channels": 6}
                      ]
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val movies = (client.fetchMovies(sampleConfig()) as JellyfinResult.Success).value
        assertEquals(4, movies.size)

        assertEquals("4K HDR", movies[0].videoBadge)
        assertEquals("TrueHD 7.1", movies[0].audioBadge)
        assertNull(movies[0].primaryImageUrl)
        assertNull(movies[0].backdropImageUrl)
        assertTrue(movies[0].played)

        assertEquals("4K", movies[1].videoBadge)
        assertEquals("DTS-HD", movies[1].audioBadge)

        assertEquals("1080p", movies[2].videoBadge)
        assertEquals("Stereo", movies[2].audioBadge)

        assertEquals("1080p", movies[3].videoBadge)
        assertEquals("5.1", movies[3].audioBadge)
    }

    @Test
    fun `fetchMovies applies unwatched and favorites filter parameters`() {
        server.enqueue(jsonResponse("""{"Items":[]}"""))
        client.fetchMovies(sampleConfig(), filter = JellyfinMovieFilter.UNWATCHED)
        assertTrue(server.takeRequest().target.contains("IsPlayed=false"))

        server.enqueue(jsonResponse("""{"Items":[]}"""))
        client.fetchMovies(sampleConfig(), filter = JellyfinMovieFilter.FAVORITES)
        assertTrue(server.takeRequest().target.contains("IsFavorite=true"))
    }

    @Test
    fun `fetchMovies omits MediaSources from Fields query parameter while keeping MediaStreams`() {
        server.enqueue(jsonResponse("""{"Items":[]}"""))

        val result = client.fetchMovies(sampleConfig())

        assertTrue(result is JellyfinResult.Success)
        val target = server.takeRequest().target
        val fields =
            target
                .substringAfter("Fields=", missingDelimiterValue = "")
                .substringBefore("&")
                .replace("%2C", ",", ignoreCase = true)
                .split(",")
        assertTrue(target, "MediaStreams" in fields)
        assertFalse(target, "MediaSources" in fields)
    }

    @Test
    fun `fetchMovies parses ImageTags containing null values without failing`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "Items": [
                    {
                      "Id": "mov-null-tag",
                      "Name": "Null Tag Cinema",
                      "ProductionYear": 2025,
                      "ImageTags": {"Primary": "tag1", "Logo": null}
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val result = client.fetchMovies(sampleConfig())

        assertTrue("Expected Success, got $result", result is JellyfinResult.Success)
        val movie = (result as JellyfinResult.Success).value.single()
        assertEquals("mov-null-tag", movie.id)
        assertEquals(
            "$baseUrl/Items/mov-null-tag/Images/Primary?fillWidth=800&quality=92&tag=tag1",
            movie.primaryImageUrl,
        )
    }

    @Test
    fun `getPublicServerInfo follows same-origin 301 and 308 redirects`() {
        for (statusCode in listOf(301, 308)) {
            server.enqueue(
                MockResponse
                    .Builder()
                    .code(statusCode)
                    .addHeader("Location", "/jellyfin/System/Info/Public")
                    .build(),
            )
            server.enqueue(
                jsonResponse("""{"Id":"srv-redir-$statusCode","ServerName":"Proxy Jellyfin","Version":"10.10.3"}"""),
            )

            val result = client.getPublicServerInfo(baseUrl)

            assertEquals(
                JellyfinResult.Success(
                    PublicServerInfo(
                        id = "srv-redir-$statusCode",
                        serverName = "Proxy Jellyfin",
                        version = "10.10.3",
                        localAddress = null,
                        startupWizardCompleted = true,
                    ),
                ),
                result,
            )
            assertEquals("/System/Info/Public", server.takeRequest().target)
            assertEquals("/jellyfin/System/Info/Public", server.takeRequest().target)
        }
    }

    @Test
    fun `authenticateByName refuses cross-origin 307 and 308 redirects without forwarding password body`() {
        val otherServer = MockWebServer()
        otherServer.start()
        try {
            val otherUrl = otherServer.url("/Users/AuthenticateByName").toString()
            for (statusCode in listOf(307, 308)) {
                server.enqueue(
                    MockResponse
                        .Builder()
                        .code(statusCode)
                        .addHeader("Location", otherUrl)
                        .build(),
                )

                val result = client.authenticateByName(baseUrl, "Sam", "s3cr3t", TEST_DEVICE_ID)

                assertEquals(JellyfinResult.Error(JellyfinFailure.InvalidUrl), result)
                assertEquals("/Users/AuthenticateByName", server.takeRequest().target)
                assertEquals(0, otherServer.requestCount)
            }
        } finally {
            otherServer.close()
        }
    }

    // ── Sessions & PlayNow ───────────────────────────────────────────────────

    @Test
    fun `fetchActiveSessions and sendPlayNow hit the expected endpoints`() {
        server.enqueue(
            jsonResponse(
                """
                [
                  {
                    "Id": "sess-tv-1",
                    "Client": "Android TV",
                    "DeviceId": "shield-dev-9",
                    "DeviceName": "NVIDIA Shield",
                    "UserId": "user-7",
                    "RemoteEndPoint": "192.168.1.42",
                    "LastActivityDate": "2026-12-19T18:05:00Z",
                    "SupportsRemoteControl": true,
                    "NowPlayingItem": {"Id": "mov-9"}
                  }
                ]
                """.trimIndent(),
            ),
        )

        val sessions = client.fetchActiveSessions(sampleConfig())
        assertEquals(
            JellyfinResult.Success(
                listOf(
                    JellyfinSession(
                        sessionId = "sess-tv-1",
                        client = "Android TV",
                        deviceName = "NVIDIA Shield",
                        supportsRemoteControl = true,
                        nowPlayingItemId = "mov-9",
                        deviceId = "shield-dev-9",
                        userId = "user-7",
                        remoteEndPoint = "192.168.1.42",
                        lastActivityDate = "2026-12-19T18:05:00Z",
                    ),
                ),
            ),
            sessions,
        )
        assertEquals("/Sessions?ActiveWithinSeconds=180", server.takeRequest().target)

        server.enqueue(MockResponse.Builder().code(204).build())
        val play = client.sendPlayNow(sampleConfig(), sessionId = "sess-tv-1", itemId = "mov-42")
        assertEquals(JellyfinResult.Success(Unit), play)

        val playReq = server.takeRequest()
        assertEquals("POST", playReq.method)
        assertEquals(
            "/Sessions/sess-tv-1/Playing?ItemIds=mov-42&PlayCommand=PlayNow&StartPositionTicks=0",
            playReq.target,
        )
    }

    // ── Error mapping & security gates ───────────────────────────────────────

    @Test
    fun `http 401, 403, 500, timeout, and refused sockets map to structured failures`() {
        server.enqueue(MockResponse.Builder().code(401).build())
        assertEquals(JellyfinResult.Error(JellyfinFailure.Unauthorized), client.fetchMovies(sampleConfig()))

        server.enqueue(MockResponse.Builder().code(403).build())
        assertEquals(JellyfinResult.Error(JellyfinFailure.Unauthorized), client.fetchMovies(sampleConfig()))

        server.enqueue(MockResponse.Builder().code(500).build())
        assertEquals(JellyfinResult.Error(JellyfinFailure.Http(500)), client.fetchMovies(sampleConfig()))

        server.enqueue(
            MockResponse
                .Builder()
                .body("{}")
                .headersDelay(2_000, TimeUnit.MILLISECONDS)
                .build(),
        )
        assertEquals(JellyfinResult.Error(JellyfinFailure.Timeout), client.getPublicServerInfo(baseUrl))

        val deadPort = ServerSocket(0, 1, InetAddress.getByName("localhost")).use { it.localPort }
        val unreachable = client.getPublicServerInfo("http://localhost:$deadPort")
        val isUnreachable = unreachable is JellyfinResult.Error && unreachable.failure is JellyfinFailure.Unreachable
        assertTrue("Expected Unreachable, got $unreachable", isUnreachable)
    }

    @Test
    fun `public http hosts are refused and android 17 local network permission gates lan hosts`() {
        assertEquals(
            JellyfinResult.Error(JellyfinFailure.InvalidUrl),
            client.getPublicServerInfo("http://movies.example.com:8096"),
        )

        val gatedClient =
            JellyfinClient(
                appVersion = TEST_APP_VERSION,
                localNetworkAllowed = { false },
                connectTimeoutMs = 500,
                readTimeoutMs = 500,
            )
        assertEquals(
            JellyfinResult.Error(JellyfinFailure.LocalNetworkRequired),
            gatedClient.getPublicServerInfo("http://192.168.1.50:8096"),
        )

        // Loopback remains reachable even when ACCESS_LOCAL_NETWORK is denied.
        server.enqueue(jsonResponse("""{"Id":"local-1","ServerName":"Loopback"}"""))
        val loopbackResult = gatedClient.getPublicServerInfo(baseUrl)
        assertTrue(loopbackResult is JellyfinResult.Success)
    }

    private fun sampleConfig(): JellyfinServerConfig =
        JellyfinServerConfig(
            serverUrl = baseUrl,
            serverName = "Test Server",
            serverId = "srv-1",
            userId = "user-1",
            userName = "Host",
            accessToken = "tok-123",
            deviceId = TEST_DEVICE_ID,
        )

    private fun jsonResponse(body: String): MockResponse =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()

    private companion object {
        const val TEST_APP_VERSION = "2.0.0"
        const val TEST_DEVICE_ID = "tv-device-42"
    }
}
