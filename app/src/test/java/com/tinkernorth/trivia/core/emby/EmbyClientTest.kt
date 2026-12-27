// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.emby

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

class EmbyClientTest {
    private val server = MockWebServer()
    private lateinit var client: EmbyClient
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        server.start()
        baseUrl = server.url("/").toString().trimEnd('/')
        client =
            EmbyClient(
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

    @Test
    fun `authorization header formats client, device, deviceId, and version cleanly`() {
        val header = EmbyClient.buildAuthorizationHeader(deviceId = "dev-123", appVersion = "2.1.0")
        assertEquals(
            """MediaBrowser Client="Northern Reel", Device="Android TV", DeviceId="dev-123", Version="2.1.0"""",
            header,
        )

        val sanitized = EmbyClient.buildAuthorizationHeader(deviceId = """bad"id\1""", appVersion = "1.0\n2")
        assertEquals(
            """MediaBrowser Client="Northern Reel", Device="Android TV", DeviceId="badid1", Version="1.02"""",
            sanitized,
        )
    }

    @Test
    fun `getPublicServerInfo hits emby path and falls back to root path on HTTP 404`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "Id": "emby-srv-001",
                  "ServerName": "Living Room Emby",
                  "Version": "4.8.10.0"
                }
                """.trimIndent(),
            ),
        )

        val primary = client.getPublicServerInfo(baseUrl)
        assertEquals(
            EmbyResult.Success(
                EmbyPublicServerInfo(
                    id = "emby-srv-001",
                    serverName = "Living Room Emby",
                    version = "4.8.10.0",
                ),
            ),
            primary,
        )
        val firstReq = server.takeRequest()
        assertEquals("GET", firstReq.method)
        assertEquals("/emby/System/Info/Public", firstReq.target)
        assertEquals("NorthernReel/$TEST_APP_VERSION", firstReq.headers["User-Agent"])

        // Fallback when /emby/System/Info/Public returns 404
        server.enqueue(MockResponse.Builder().code(404).build())
        server.enqueue(jsonResponse("""{"Id":"emby-root-2","ServerName":"Proxy Emby","Version":"4.8.11"}"""))

        val fallback = client.getPublicServerInfo(baseUrl)
        assertEquals(
            EmbyResult.Success(
                EmbyPublicServerInfo(
                    id = "emby-root-2",
                    serverName = "Proxy Emby",
                    version = "4.8.11",
                ),
            ),
            fallback,
        )
        assertEquals("/emby/System/Info/Public", server.takeRequest().target)
        assertEquals("/System/Info/Public", server.takeRequest().target)
    }

    @Test
    fun `getPublicServerInfo avoids double emby prefix and rejects missing id or corrupt json`() {
        server.enqueue(jsonResponse("""{"Id":"srv-sub","ServerName":"Subpath Emby","Version":"4.8.8"}"""))
        val subpathResult = client.getPublicServerInfo("$baseUrl/emby/")
        assertEquals(
            EmbyResult.Success(EmbyPublicServerInfo("srv-sub", "Subpath Emby", "4.8.8")),
            subpathResult,
        )
        assertEquals("/emby/System/Info/Public", server.takeRequest().target)

        server.enqueue(jsonResponse("""{"ServerName":"Missing Id"}"""))
        assertEquals(EmbyResult.Error(EmbyFailure.InvalidResponse), client.getPublicServerInfo(baseUrl))

        server.enqueue(jsonResponse("not-valid-json"))
        assertEquals(EmbyResult.Error(EmbyFailure.InvalidResponse), client.getPublicServerInfo(baseUrl))
    }

    @Test
    fun `authenticateByName posts credentials with X-Emby-Authorization and fetches server info`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "User": {"Id": "u-42", "Name": "Sam"},
                  "AccessToken": "emby-pw-token",
                  "ServerId": "srv-emby-1"
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse("""{"Id":"srv-emby-1","ServerName":"Theater Emby","Version":"4.8.10"}"""))

        val result = client.authenticateByName(baseUrl, "Sam", "s3cr3t", TEST_DEVICE_ID)

        assertEquals(
            EmbyResult.Success(
                EmbyServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Theater Emby",
                    serverId = "srv-emby-1",
                    userId = "u-42",
                    userName = "Sam",
                    accessToken = "emby-pw-token",
                    deviceId = TEST_DEVICE_ID,
                ),
            ),
            result,
        )
        val authReq = server.takeRequest()
        assertEquals("POST", authReq.method)
        assertEquals("/emby/Users/AuthenticateByName", authReq.target)
        assertEquals("""{"Username":"Sam","Pw":"s3cr3t"}""", authReq.body?.utf8())
        assertTrue(authReq.headers["X-Emby-Authorization"].orEmpty().contains("""DeviceId="$TEST_DEVICE_ID""""))
        assertNull(authReq.headers["X-Emby-Token"])
        assertEquals("/emby/System/Info/Public", server.takeRequest().target)
    }

    @Test
    fun `authenticateByName falls back from emby path to root path on HTTP 404`() {
        server.enqueue(MockResponse.Builder().code(404).build())
        server.enqueue(
            jsonResponse(
                """
                {
                  "User": {"Id": "u-root", "Name": "Sam"},
                  "AccessToken": "emby-root-token",
                  "ServerId": "srv-root",
                  "ServerName": "Root Emby"
                }
                """.trimIndent(),
            ),
        )

        val result = client.authenticateByName(baseUrl, "Sam", "s3cr3t", TEST_DEVICE_ID)

        assertEquals(
            EmbyResult.Success(
                EmbyServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Root Emby",
                    serverId = "srv-root",
                    userId = "u-root",
                    userName = "Sam",
                    accessToken = "emby-root-token",
                    deviceId = TEST_DEVICE_ID,
                ),
            ),
            result,
        )
        val firstReq = server.takeRequest()
        assertEquals("POST", firstReq.method)
        assertEquals("/emby/Users/AuthenticateByName", firstReq.target)
        val fallbackReq = server.takeRequest()
        assertEquals("POST", fallbackReq.method)
        assertEquals("/Users/AuthenticateByName", fallbackReq.target)
        assertEquals("""{"Username":"Sam","Pw":"s3cr3t"}""", fallbackReq.body?.utf8())
    }

    @Test
    fun `authenticateWithApiKey sends X-Emby-Token, prefers active admin user, and pairs public server info`() {
        server.enqueue(
            jsonResponse(
                """
                [
                  {"Id": "u-disabled", "Name": "Old Admin", "Policy": {"IsDisabled": true, "IsAdministrator": true}},
                  {"Id": "u-guest", "Name": "Guest", "ServerId": "srv-9", "Policy": {"IsDisabled": false, "IsAdministrator": false}},
                  {"Id": "u-admin", "Name": "Owner", "ServerId": "srv-9", "Policy": {"IsDisabled": false, "IsAdministrator": true}}
                ]
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse("""{"Id":"srv-9","ServerName":"Vault Emby","Version":"4.8.10"}"""))

        val result = client.authenticateWithApiKey(baseUrl, "emby-api-key-999", TEST_DEVICE_ID)

        assertEquals(
            EmbyResult.Success(
                EmbyServerConfig(
                    serverUrl = baseUrl,
                    serverName = "Vault Emby",
                    serverId = "srv-9",
                    userId = "u-admin",
                    userName = "Owner",
                    accessToken = "emby-api-key-999",
                    deviceId = TEST_DEVICE_ID,
                ),
            ),
            result,
        )
        val usersReq = server.takeRequest()
        assertEquals("GET", usersReq.method)
        assertEquals("/emby/Users", usersReq.target)
        assertEquals("emby-api-key-999", usersReq.headers["X-Emby-Token"])
        assertTrue(usersReq.headers["X-Emby-Authorization"].orEmpty().contains("""Client="Northern Reel""""))
        assertEquals("/emby/System/Info/Public", server.takeRequest().target)
    }

    @Test
    fun `fetchMovies maps metadata, poster and backdrop urls, badges, and imdbId to SourceMovie`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "Items": [
                    {
                      "Id": "mov-101",
                      "Name": "Nebula Drift",
                      "ProductionYear": 2024,
                      "RunTimeTicks": 82800000000,
                      "OfficialRating": "PG-13",
                      "CommunityRating": 8.6,
                      "Overview": "An interstellar trek.",
                      "Genres": ["Sci-Fi", "Drama"],
                      "ImageTags": {"Primary": "tagP1"},
                      "BackdropImageTags": ["tagB1"],
                      "ProviderIds": {"Imdb": "tt1234567", "Tmdb": "9988"},
                      "UserData": {"Played": false},
                      "MediaStreams": [
                        {"Type": "Video", "Width": 3840, "Height": 2160, "ExtendedVideoType": "DolbyVision"},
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
                filter = MediaFilter.RECENTLY_ADDED,
                searchQuery = "Nebula Drift",
                limit = 50,
            )

        val movie = (result as EmbyResult.Success).value.single()
        assertEquals("mov-101", movie.id)
        assertEquals(MediaSourceKind.EMBY, movie.sourceKind)
        assertEquals("Nebula Drift", movie.name)
        assertEquals(2024, movie.year)
        assertEquals(138, movie.runtimeMinutes())
        assertEquals("2h 18m", movie.formattedRuntime())
        assertEquals("PG-13", movie.officialRating)
        assertEquals(8.6, movie.communityRating ?: 0.0, 0.0001)
        assertEquals("An interstellar trek.", movie.overview)
        assertEquals(listOf("Sci-Fi", "Drama"), movie.genres)
        assertEquals(
            "$baseUrl/emby/Items/mov-101/Images/Primary?fillWidth=480&quality=90&tag=tagP1",
            movie.primaryImageUrl,
        )
        assertEquals(
            "$baseUrl/emby/Items/mov-101/Images/Backdrop/0?maxWidth=1920&quality=92&tag=tagB1",
            movie.backdropImageUrl,
        )
        assertEquals("4K Dolby Vision", movie.videoBadge)
        assertEquals("Dolby Atmos", movie.audioBadge)
        assertEquals("tt1234567", movie.imdbId)
        assertEquals("srv-1", movie.serverIdentifier)
        assertFalse(movie.played)
        assertFalse(movie.isDemo)

        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("tok-123", req.headers["X-Emby-Token"])
        assertTrue(req.target, req.target.startsWith("/emby/Users/user-1/Items?"))
        assertTrue(req.target, req.target.contains("IncludeItemTypes=Movie"))
        assertTrue(req.target, req.target.contains("Recursive=true"))
        assertTrue(req.target, req.target.contains("ProviderIds"))
        assertTrue(req.target, req.target.contains("UserData"))
        assertTrue(req.target, req.target.contains("SortBy=DateCreated&SortOrder=Descending"))
        assertTrue(req.target, req.target.contains("SearchTerm=Nebula%20Drift"))
        assertTrue(req.target, req.target.contains("Limit=50"))
    }

    @Test
    fun `fetchMovies extracts 4k hdr, 4k, 1080p, truehd 7_1, dts-hd, 5_1, and stereo badges and applies filters`() {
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

        val movies = (client.fetchMovies(sampleConfig()) as EmbyResult.Success).value
        assertEquals(4, movies.size)
        assertTrue(server.takeRequest().target.contains("Limit=200"))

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

        server.enqueue(jsonResponse("""{"Items":[]}"""))
        client.fetchMovies(sampleConfig(), filter = MediaFilter.UNWATCHED)
        assertTrue(server.takeRequest().target.contains("IsPlayed=false"))

        server.enqueue(jsonResponse("""{"Items":[]}"""))
        client.fetchMovies(sampleConfig(), filter = MediaFilter.FAVORITES)
        assertTrue(server.takeRequest().target.contains("IsFavorite=true"))
    }

    @Test
    fun `fetchMovies omits MediaSources from Fields query parameter while keeping MediaStreams`() {
        server.enqueue(jsonResponse("""{"Items":[]}"""))

        val result = client.fetchMovies(sampleConfig())

        assertTrue(result is EmbyResult.Success)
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
    fun `fetchMovies parses null values in ProviderIds and ImageTags without failing`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "Items": [
                    {
                      "Id": "mov-null-maps",
                      "Name": "Null Map Cinema",
                      "ProductionYear": 2025,
                      "ProviderIds": {"Imdb": "tt123", "Tmdb": null},
                      "ImageTags": {"Primary": "p1", "Thumb": null}
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val result = client.fetchMovies(sampleConfig())

        assertTrue("Expected Success, got $result", result is EmbyResult.Success)
        val movie = (result as EmbyResult.Success).value.single()
        assertEquals("mov-null-maps", movie.id)
        assertEquals("tt123", movie.imdbId)
        assertEquals(
            "$baseUrl/emby/Items/mov-null-maps/Images/Primary?fillWidth=480&quality=90&tag=p1",
            movie.primaryImageUrl,
        )
    }

    @Test
    fun `fetchMovies falls back from emby path to root path on HTTP 404`() {
        server.enqueue(MockResponse.Builder().code(404).build())
        server.enqueue(
            jsonResponse(
                """{"Items":[{"Id":"mov-root","Name":"Root Movie","ProductionYear":2023}]}""",
            ),
        )

        val result = client.fetchMovies(sampleConfig())

        assertTrue("Expected Success, got $result", result is EmbyResult.Success)
        val movie = (result as EmbyResult.Success).value.single()
        assertEquals("mov-root", movie.id)
        assertEquals("Root Movie", movie.name)
        assertEquals(2023, movie.year)

        val firstReq = server.takeRequest()
        assertTrue(firstReq.target, firstReq.target.startsWith("/emby/Users/user-1/Items?"))
        val fallbackReq = server.takeRequest()
        assertTrue(fallbackReq.target, fallbackReq.target.startsWith("/Users/user-1/Items?"))
        assertEquals("tok-123", fallbackReq.headers["X-Emby-Token"])
    }

    @Test
    fun `getPublicServerInfo follows same-origin 308 redirect`() {
        server.enqueue(
            MockResponse
                .Builder()
                .code(308)
                .addHeader("Location", "/proxy/emby/System/Info/Public")
                .build(),
        )
        server.enqueue(
            jsonResponse("""{"Id":"emby-redir-308","ServerName":"Redirected Emby","Version":"4.8.11"}"""),
        )

        val result = client.getPublicServerInfo(baseUrl)

        assertEquals(
            EmbyResult.Success(
                EmbyPublicServerInfo(
                    id = "emby-redir-308",
                    serverName = "Redirected Emby",
                    version = "4.8.11",
                ),
            ),
            result,
        )
        assertEquals("/emby/System/Info/Public", server.takeRequest().target)
        assertEquals("/proxy/emby/System/Info/Public", server.takeRequest().target)
    }

    @Test
    fun `authenticateByName refuses cross-origin 307 and 308 redirects without forwarding password body`() {
        val otherServer = MockWebServer()
        otherServer.start()
        try {
            val otherUrl = otherServer.url("/emby/Users/AuthenticateByName").toString()
            for (statusCode in listOf(307, 308)) {
                server.enqueue(
                    MockResponse
                        .Builder()
                        .code(statusCode)
                        .addHeader("Location", otherUrl)
                        .build(),
                )

                val result = client.authenticateByName(baseUrl, "Sam", "s3cr3t", TEST_DEVICE_ID)

                assertEquals(EmbyResult.Error(EmbyFailure.InvalidUrl), result)
                assertEquals("/emby/Users/AuthenticateByName", server.takeRequest().target)
                assertEquals(0, otherServer.requestCount)
            }
        } finally {
            otherServer.close()
        }
    }

    @Test
    fun `fetchActiveSessions and sendPlayNow hit emby session endpoints with auth headers`() {
        server.enqueue(
            jsonResponse(
                """
                [
                  {
                    "Id": "emby-sess-1",
                    "Client": "AndroidTv",
                    "DeviceId": "shield-emby-9",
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
            EmbyResult.Success(
                listOf(
                    EmbySession(
                        sessionId = "emby-sess-1",
                        client = "AndroidTv",
                        deviceName = "NVIDIA Shield",
                        supportsRemoteControl = true,
                        nowPlayingItemId = "mov-9",
                        deviceId = "shield-emby-9",
                        userId = "user-7",
                        remoteEndPoint = "192.168.1.42",
                        lastActivityDate = "2026-12-19T18:05:00Z",
                    ),
                ),
            ),
            sessions,
        )
        val sessionsReq = server.takeRequest()
        assertEquals("/emby/Sessions?ActiveWithinSeconds=180", sessionsReq.target)
        assertEquals("tok-123", sessionsReq.headers["X-Emby-Token"])

        server.enqueue(MockResponse.Builder().code(204).build())
        val play = client.sendPlayNow(sampleConfig(), sessionId = "emby-sess-1", itemId = "mov-42")
        assertEquals(EmbyResult.Success(Unit), play)

        val playReq = server.takeRequest()
        assertEquals("POST", playReq.method)
        assertEquals("tok-123", playReq.headers["X-Emby-Token"])
        assertEquals(
            "/emby/Sessions/emby-sess-1/Playing?ItemIds=mov-42&PlayCommand=PlayNow&StartPositionTicks=0",
            playReq.target,
        )
    }

    @Test
    fun `http 401, 403, 500, timeout, and refused sockets map to structured EmbyFailure values`() {
        server.enqueue(MockResponse.Builder().code(401).build())
        assertEquals(EmbyResult.Error(EmbyFailure.Unauthorized), client.fetchMovies(sampleConfig()))

        server.enqueue(MockResponse.Builder().code(403).build())
        assertEquals(EmbyResult.Error(EmbyFailure.Unauthorized), client.fetchMovies(sampleConfig()))

        server.enqueue(MockResponse.Builder().code(500).build())
        assertEquals(EmbyResult.Error(EmbyFailure.Http(500)), client.fetchMovies(sampleConfig()))

        server.enqueue(
            MockResponse
                .Builder()
                .body("{}")
                .headersDelay(2_000, TimeUnit.MILLISECONDS)
                .build(),
        )
        assertEquals(EmbyResult.Error(EmbyFailure.Timeout), client.getPublicServerInfo(baseUrl))

        val deadPort = ServerSocket(0, 1, InetAddress.getByName("localhost")).use { it.localPort }
        val unreachable = client.getPublicServerInfo("http://localhost:$deadPort")
        val isUnreachable = unreachable is EmbyResult.Error && unreachable.failure is EmbyFailure.Unreachable
        assertTrue("Expected Unreachable, got $unreachable", isUnreachable)
    }

    @Test
    fun `public http hosts are refused and local network permission gates private lan servers`() {
        assertEquals(
            EmbyResult.Error(EmbyFailure.InvalidUrl),
            client.getPublicServerInfo("http://emby.example.com:8096"),
        )

        val gatedClient =
            EmbyClient(
                appVersion = TEST_APP_VERSION,
                localNetworkAllowed = { false },
                connectTimeoutMs = 500,
                readTimeoutMs = 500,
            )
        assertEquals(
            EmbyResult.Error(EmbyFailure.LocalNetworkRequired),
            gatedClient.getPublicServerInfo("http://192.168.1.50:8096"),
        )

        // Loopback remains reachable even when ACCESS_LOCAL_NETWORK is denied.
        server.enqueue(jsonResponse("""{"Id":"local-1","ServerName":"Loopback Emby"}"""))
        val loopbackResult = gatedClient.getPublicServerInfo(baseUrl)
        assertTrue(loopbackResult is EmbyResult.Success)
    }

    private fun sampleConfig(): EmbyServerConfig =
        EmbyServerConfig(
            serverUrl = baseUrl,
            serverName = "Test Emby",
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
