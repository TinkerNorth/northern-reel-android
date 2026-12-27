// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.kodi

import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

class KodiClientTest {
    private val server = MockWebServer()
    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var client: KodiClient
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        server.start()
        baseUrl = server.url("/").toString().trimEnd('/')
        client =
            KodiClient(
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

    // ── KodiUrlNormalizer ────────────────────────────────────────────────────

    @Test
    fun `url normalizer defaults bare local hosts to http port 8080 and trims jsonrpc suffix`() {
        assertEquals(KodiResult.Success("http://127.0.0.1:8080"), KodiUrlNormalizer.normalize("127.0.0.1"))
        assertEquals(KodiResult.Success("http://localhost:8080"), KodiUrlNormalizer.normalize("localhost"))
        assertEquals(KodiResult.Success("http://192.168.1.50:8080"), KodiUrlNormalizer.normalize("192.168.1.50"))
        assertEquals(KodiResult.Success("http://kodi.local:8080"), KodiUrlNormalizer.normalize("kodi.local"))
        assertEquals(KodiResult.Success("http://libreelec:8080"), KodiUrlNormalizer.normalize("libreelec"))
        assertEquals(KodiResult.Success("http://192.168.1.50:8081"), KodiUrlNormalizer.normalize("192.168.1.50:8081"))
        assertEquals(
            KodiResult.Success("http://192.168.1.50:8080"),
            KodiUrlNormalizer.normalize("http://192.168.1.50:8080/jsonrpc"),
        )
        assertEquals(
            KodiResult.Success("http://192.168.1.50:8080"),
            KodiUrlNormalizer.normalize("http://192.168.1.50:8080/JSONRPC/"),
        )
        assertEquals(
            KodiResult.Success("http://192.168.1.50:8080/proxy"),
            KodiUrlNormalizer.normalize("http://192.168.1.50:8080/proxy/jsonrpc/"),
        )
        assertEquals(KodiResult.Success("http://[::1]:8080"), KodiUrlNormalizer.normalize("::1"))
        assertEquals(KodiResult.Success("https://kodi.example.com"), KodiUrlNormalizer.normalize("kodi.example.com"))
        assertEquals("http://127.0.0.1:8080/jsonrpc", KodiUrlNormalizer.jsonRpcEndpoint("http://127.0.0.1:8080/"))

        assertTrue(KodiUrlNormalizer.isLoopbackUrl("http://127.0.0.1:8080"))
        assertTrue(KodiUrlNormalizer.isLoopbackUrl("http://localhost:8080"))
        assertTrue(KodiUrlNormalizer.isLoopbackUrl("http://[::1]:8080"))
        assertFalse(KodiUrlNormalizer.isLoopbackUrl("http://192.168.1.50:8080"))
        assertTrue(KodiUrlNormalizer.requiresLocalNetworkPermission("http://192.168.1.50:8080"))
        assertFalse(KodiUrlNormalizer.requiresLocalNetworkPermission("http://127.0.0.1:8080"))
    }

    @Test
    fun `url normalizer rejects empty, embedded-credential, query, and non-http urls`() {
        assertEquals(KodiResult.Error(KodiFailure.InvalidUrl), KodiUrlNormalizer.normalize(""))
        assertEquals(KodiResult.Error(KodiFailure.InvalidUrl), KodiUrlNormalizer.normalize("   "))
        assertEquals(KodiResult.Error(KodiFailure.InvalidUrl), KodiUrlNormalizer.normalize("ftp://192.168.1.50:8080"))
        assertEquals(KodiResult.Error(KodiFailure.InvalidUrl), KodiUrlNormalizer.normalize("javascript:alert(1)"))
        assertEquals(KodiResult.Error(KodiFailure.InvalidUrl), KodiUrlNormalizer.normalize("http://user:pass@192.168.1.50:8080"))
        assertEquals(KodiResult.Error(KodiFailure.InvalidUrl), KodiUrlNormalizer.normalize("http://127.0.0.1:8080?x=1"))
        assertEquals(KodiResult.Error(KodiFailure.InvalidUrl), KodiUrlNormalizer.normalize("http://127.0.0.1:99999"))
    }

    @Test
    fun `url normalizer defaults local DNS hostnames to http port 8080 and requires local network permission`() {
        val localDnsHosts = listOf("kodi.lan", "htpc.home.arpa", "kodi.home", "kodi.internal")
        for (host in localDnsHosts) {
            val expectedUrl = "http://$host:8080"
            assertEquals(
                "Expected local DNS host '$host' to default to http port 8080",
                KodiResult.Success(expectedUrl),
                KodiUrlNormalizer.normalize(host),
            )
            assertTrue(
                "Expected requiresLocalNetworkPermission to be true for $expectedUrl",
                KodiUrlNormalizer.requiresLocalNetworkPermission(expectedUrl),
            )
        }

        assertFalse(KodiUrlNormalizer.requiresLocalNetworkPermission("http://localhost:8080"))
        assertFalse(KodiUrlNormalizer.requiresLocalNetworkPermission("http://127.0.0.1:8080"))
    }

    // ── KodiBasicAuth ────────────────────────────────────────────────────────

    @Test
    fun `basic auth encodes RFC 4648 base64 vectors and omits header when credentials are blank`() {
        assertEquals("", KodiBasicAuth.encodeBase64(ByteArray(0)))
        assertEquals("Zg==", KodiBasicAuth.encodeBase64("f".toByteArray()))
        assertEquals("Zm8=", KodiBasicAuth.encodeBase64("fo".toByteArray()))
        assertEquals("Zm9v", KodiBasicAuth.encodeBase64("foo".toByteArray()))
        assertEquals("Zm9vYg==", KodiBasicAuth.encodeBase64("foob".toByteArray()))
        assertEquals("Zm9vYmE=", KodiBasicAuth.encodeBase64("fooba".toByteArray()))
        assertEquals("Zm9vYmFy", KodiBasicAuth.encodeBase64("foobar".toByteArray()))

        assertNull(KodiBasicAuth.encodeHeaderOrNull("", ""))
        assertNull(KodiBasicAuth.encodeHeaderOrNull("   ", ""))
        assertEquals("Basic a29kaTpzZWNyZXQ=", KodiBasicAuth.encodeHeaderOrNull("kodi", "secret"))
        assertEquals("Basic a29kaTo=", KodiBasicAuth.encodeHeaderOrNull("kodi", ""))
        assertEquals("Basic OnBhc3M=", KodiBasicAuth.encodeHeaderOrNull("", "pass"))
    }

    // ── Ping & Application.GetProperties ─────────────────────────────────────

    @Test
    fun `pingAndGetInfo sends Ping and Application_GetProperties with optional Basic Auth`() {
        server.enqueue(jsonResponse("""{"id":1,"jsonrpc":"2.0","result":"pong"}"""))
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": 2,
                  "jsonrpc": "2.0",
                  "result": {
                    "name": "Kodi",
                    "version": {"major": 21, "minor": 1, "tag": "stable"}
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = client.pingAndGetInfo(baseUrl, username = "kodi", password = "secret")

        val info = (result as KodiResult.Success).value
        assertEquals(KodiServerInfo(name = "Kodi", versionMajor = 21, versionMinor = 1), info)
        assertEquals("Kodi 21.1", info.displayName())

        val pingReq = server.takeRequest()
        assertEquals("POST", pingReq.method)
        assertEquals("/jsonrpc", pingReq.target)
        assertEquals("application/json", pingReq.headers["Content-Type"])
        assertEquals("NorthernReel/$TEST_APP_VERSION", pingReq.headers["User-Agent"])
        assertEquals("Basic a29kaTpzZWNyZXQ=", pingReq.headers["Authorization"])
        val pingBody = json.parseToJsonElement(pingReq.body!!.utf8()).jsonObject
        assertEquals("2.0", pingBody["jsonrpc"]?.jsonPrimitive?.content)
        assertEquals("JSONRPC.Ping", pingBody["method"]?.jsonPrimitive?.content)

        val infoReq = server.takeRequest()
        assertEquals("POST", infoReq.method)
        assertEquals("/jsonrpc", infoReq.target)
        assertEquals("Basic a29kaTpzZWNyZXQ=", infoReq.headers["Authorization"])
        val infoBody = json.parseToJsonElement(infoReq.body!!.utf8()).jsonObject
        assertEquals("Application.GetProperties", infoBody["method"]?.jsonPrimitive?.content)
        val props = infoBody["params"]!!.jsonObject["properties"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("name", "version"), props)
    }

    @Test
    fun `pingAndGetInfo omits Authorization header without credentials and rejects non-pong reply`() {
        server.enqueue(jsonResponse("""{"id":1,"jsonrpc":"2.0","result":"unexpected"}"""))

        val result = client.pingAndGetInfo(baseUrl)

        assertEquals(KodiResult.Error(KodiFailure.InvalidResponse), result)
        val req = server.takeRequest()
        assertNull(req.headers["Authorization"])
    }

    // ── VideoLibrary.GetMovies ───────────────────────────────────────────────

    @Test
    fun `fetchMovies maps metadata, encoded artwork urls, runtime ticks, and json-rpc properties`() {
        val posterRaw = "image://https%3a%2f%2fimage.tmdb.org%2fposter 1.jpg/"
        val fanartRaw = "image://https%3a%2f%2fimage.tmdb.org%2ffanart.jpg/"
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": 1,
                  "jsonrpc": "2.0",
                  "result": {
                    "limits": {"start": 0, "end": 1, "total": 1},
                    "movies": [
                      {
                        "movieid": 42,
                        "title": "Blade Runner 2049",
                        "year": 2017,
                        "runtime": 9840,
                        "mpaa": "Rated R",
                        "rating": 8.0,
                        "plot": "A young blade runner unearths a long-buried secret.",
                        "genre": ["Science Fiction", "Drama"],
                        "art": {"poster": "$posterRaw", "fanart": "$fanartRaw"},
                        "playcount": 0,
                        "uniqueid": {"imdb": "tt1856101", "tmdb": "335984"},
                        "imdbnumber": "335984",
                        "streamdetails": {
                          "video": [{"codec": "hevc", "width": 3840, "height": 2160, "hdrtype": "dolbyvision"}],
                          "audio": [{"codec": "truehd", "channels": 8, "language": "eng"}]
                        }
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val result = client.fetchMovies(sampleConfig(username = "kodi", password = "pw"), filter = MediaFilter.ALL)

        val first = (result as KodiResult.Success).value.single()
        assertEquals("42", first.id)
        assertEquals(MediaSourceKind.KODI, first.sourceKind)
        assertEquals("Blade Runner 2049", first.name)
        assertEquals(2017, first.year)
        assertEquals(98_400_000_000L, first.runtimeTicks)
        assertEquals("2h 44m", first.formattedRuntime())
        assertEquals("Rated R", first.officialRating)
        assertEquals(8.0, first.communityRating ?: 0.0, 0.0001)
        assertEquals("A young blade runner unearths a long-buried secret.", first.overview)
        assertEquals(listOf("Science Fiction", "Drama"), first.genres)
        val primaryUrl = requireNotNull(first.primaryImageUrl)
        assertEquals("$baseUrl/image/${KodiClient.urlEncode(posterRaw)}", primaryUrl)
        assertTrue(primaryUrl.contains("%20"))
        assertFalse(primaryUrl.contains("+"))
        assertEquals("$baseUrl/image/${KodiClient.urlEncode(fanartRaw)}", first.backdropImageUrl)
        assertEquals("4K Dolby Vision", first.videoBadge)
        assertEquals("TrueHD 7.1", first.audioBadge)
        assertFalse(first.played)
        assertEquals("tt1856101", first.imdbId)

        val req = server.takeRequest()
        assertEquals("/jsonrpc", req.target)
        assertEquals("Basic ${KodiBasicAuth.encodeBase64("kodi:pw".toByteArray())}", req.headers["Authorization"])
        val body = json.parseToJsonElement(req.body!!.utf8()).jsonObject
        assertEquals("VideoLibrary.GetMovies", body["method"]?.jsonPrimitive?.content)
        val params = body["params"]!!.jsonObject
        val requestedProps = params["properties"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(requestedProps.containsAll(EXPECTED_MOVIE_PROPERTIES))
        assertEquals("title", params["sort"]!!.jsonObject["method"]?.jsonPrimitive?.content)
        assertEquals("ascending", params["sort"]!!.jsonObject["order"]?.jsonPrimitive?.content)
        assertEquals(200, params["limits"]!!.jsonObject["end"]?.jsonPrimitive?.int)
        assertFalse("filter key must be omitted when unused", params.containsKey("filter"))
    }

    @Test
    fun `fetchMovies extracts 4k hdr, 1080p, dd+, 5_1, 7_1 badges and imdb fallback`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": 1,
                  "jsonrpc": "2.0",
                  "result": {
                    "movies": [
                      {
                        "movieid": 77,
                        "title": "Dune",
                        "year": 2021,
                        "runtime": 9300,
                        "mpaa": "PG-13",
                        "rating": 8.1,
                        "playcount": 2,
                        "imdbnumber": "tt1160419",
                        "streamdetails": {
                          "video": [{"codec": "hevc", "width": 3840, "height": 2160, "hdrtype": "hdr10"}],
                          "audio": [{"codec": "eac3", "channels": 6}]
                        }
                      },
                      {
                        "movieid": 88,
                        "title": "Arrival",
                        "year": 2016,
                        "runtime": 6960,
                        "rating": 0.0,
                        "playcount": 0,
                        "imdbnumber": "not-an-imdb-id",
                        "streamdetails": {
                          "video": [{"codec": "h264", "width": 1920, "height": 1080, "hdrtype": ""}],
                          "audio": [{"codec": "ac3", "channels": 6}]
                        }
                      },
                      {
                        "movieid": 99,
                        "title": "Studio Classic",
                        "year": 1982,
                        "streamdetails": {
                          "video": [{"codec": "h264", "width": 3840, "height": 2160}],
                          "audio": [{"codec": "aac", "channels": 8}]
                        }
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val movies = (client.fetchMovies(sampleConfig()) as KodiResult.Success).value
        assertEquals(3, movies.size)

        assertEquals("4K HDR", movies[0].videoBadge)
        assertEquals("DD+ 5.1", movies[0].audioBadge)
        assertTrue(movies[0].played)
        assertEquals("tt1160419", movies[0].imdbId)

        assertEquals("1080p", movies[1].videoBadge)
        assertEquals("5.1", movies[1].audioBadge)
        assertNull(movies[1].communityRating)
        assertNull(movies[1].imdbId)

        assertEquals("4K", movies[2].videoBadge)
        assertEquals("7.1", movies[2].audioBadge)
    }

    @Test
    fun `fetchMovies sends expected sort and filter payloads for recent, favorites, unwatched, and search`() {
        // RECENTLY_ADDED -> dateadded descending
        server.enqueue(jsonResponse("""{"id":1,"jsonrpc":"2.0","result":{"limits":{"start":0,"end":0,"total":0}}}"""))
        val recent = client.fetchMovies(sampleConfig(), filter = MediaFilter.RECENTLY_ADDED)
        assertEquals(KodiResult.Success(emptyList<Any>()), recent)
        val recentParams = takeJsonParams()
        assertEquals("dateadded", recentParams["sort"]!!.jsonObject["method"]?.jsonPrimitive?.content)
        assertEquals("descending", recentParams["sort"]!!.jsonObject["order"]?.jsonPrimitive?.content)

        // FAVORITES -> rating descending
        server.enqueue(jsonResponse("""{"id":2,"jsonrpc":"2.0","result":{"movies":[]}}"""))
        client.fetchMovies(sampleConfig(), filter = MediaFilter.FAVORITES)
        val favParams = takeJsonParams()
        assertEquals("rating", favParams["sort"]!!.jsonObject["method"]?.jsonPrimitive?.content)
        assertEquals("descending", favParams["sort"]!!.jsonObject["order"]?.jsonPrimitive?.content)

        // UNWATCHED -> playcount == 0 rule + client-side played exclusion safeguard
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": 3,
                  "jsonrpc": "2.0",
                  "result": {
                    "movies": [
                      {"movieid": 1, "title": "Unseen Film", "playcount": 0},
                      {"movieid": 2, "title": "Seen Film", "playcount": 1}
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )
        val unwatched = (client.fetchMovies(sampleConfig(), filter = MediaFilter.UNWATCHED) as KodiResult.Success).value
        assertEquals(listOf("1"), unwatched.map { it.id })
        val unwatchedFilter = takeJsonParams()["filter"]!!.jsonObject
        assertEquals("playcount", unwatchedFilter["field"]?.jsonPrimitive?.content)
        assertEquals("is", unwatchedFilter["operator"]?.jsonPrimitive?.content)
        assertEquals("0", unwatchedFilter["value"]?.jsonPrimitive?.content)

        // UNWATCHED + searchQuery -> compound "and" filter
        server.enqueue(jsonResponse("""{"id":4,"jsonrpc":"2.0","result":{"movies":[]}}"""))
        client.fetchMovies(sampleConfig(), filter = MediaFilter.UNWATCHED, searchQuery = "Matrix")
        val combinedRules = takeJsonParams()["filter"]!!.jsonObject["and"]!!.jsonArray
        assertEquals(2, combinedRules.size)
        assertEquals("playcount", combinedRules[0].jsonObject["field"]?.jsonPrimitive?.content)
        assertEquals("title", combinedRules[1].jsonObject["field"]?.jsonPrimitive?.content)
        assertEquals("contains", combinedRules[1].jsonObject["operator"]?.jsonPrimitive?.content)
        assertEquals("Matrix", combinedRules[1].jsonObject["value"]?.jsonPrimitive?.content)
    }

    // ── Player.Open ──────────────────────────────────────────────────────────

    @Test
    fun `openMovie posts Player_Open with integer movieid and validates positive ids`() {
        server.enqueue(jsonResponse("""{"id":1,"jsonrpc":"2.0","result":"OK"}"""))

        val result = client.openMovie(sampleConfig(username = "kodi", password = "pw"), movieId = 42)

        assertEquals(KodiResult.Success(Unit), result)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/jsonrpc", req.target)
        assertEquals("application/json", req.headers["Content-Type"])
        val body = json.parseToJsonElement(req.body!!.utf8()).jsonObject
        assertEquals("Player.Open", body["method"]?.jsonPrimitive?.content)
        val openItem = body["params"]!!.jsonObject["item"]!!.jsonObject
        assertEquals(42, openItem["movieid"]?.jsonPrimitive?.int)

        val invalidIdResult = client.openMovie(sampleConfig(), movieId = 0)
        assertTrue(invalidIdResult is KodiResult.Error && invalidIdResult.failure is KodiFailure.RpcError)
    }

    // ── Error mapping & security gates ───────────────────────────────────────

    @Test
    fun `maps rpc errors, http 401 and 500, malformed json, timeout, and unreachable hosts`() {
        server.enqueue(
            jsonResponse(
                """{"id":1,"jsonrpc":"2.0","error":{"code":-32601,"message":"Method not found."}}""",
            ),
        )
        assertEquals(
            KodiResult.Error(KodiFailure.RpcError(-32601, "Method not found.")),
            client.openMovie(sampleConfig(), movieId = 7),
        )

        server.enqueue(MockResponse.Builder().code(401).build())
        assertEquals(KodiResult.Error(KodiFailure.Unauthorized), client.fetchMovies(sampleConfig()))

        server.enqueue(MockResponse.Builder().code(403).build())
        assertEquals(KodiResult.Error(KodiFailure.Unauthorized), client.fetchMovies(sampleConfig()))

        server.enqueue(MockResponse.Builder().code(500).build())
        assertEquals(KodiResult.Error(KodiFailure.Http(500)), client.fetchMovies(sampleConfig()))

        server.enqueue(jsonResponse("not-valid-json"))
        assertEquals(KodiResult.Error(KodiFailure.InvalidResponse), client.fetchMovies(sampleConfig()))

        server.enqueue(
            MockResponse
                .Builder()
                .body("{}")
                .headersDelay(2_000, TimeUnit.MILLISECONDS)
                .build(),
        )
        assertEquals(KodiResult.Error(KodiFailure.Timeout), client.pingAndGetInfo(baseUrl))

        val deadPort = ServerSocket(0, 1, InetAddress.getByName("localhost")).use { it.localPort }
        val unreachable = client.pingAndGetInfo("http://localhost:$deadPort")
        val isUnreachable = unreachable is KodiResult.Error && unreachable.failure is KodiFailure.Unreachable
        assertTrue("Expected Unreachable, got $unreachable", isUnreachable)
    }

    @Test
    fun `public http hosts are refused and android 17 local network permission gates lan hosts`() {
        assertEquals(
            KodiResult.Error(KodiFailure.InvalidUrl),
            client.pingAndGetInfo("http://kodi.example.com:8080"),
        )

        val gatedClient =
            KodiClient(
                appVersion = TEST_APP_VERSION,
                localNetworkAllowed = { false },
                connectTimeoutMs = 500,
                readTimeoutMs = 500,
            )
        assertEquals(
            KodiResult.Error(KodiFailure.LocalNetworkRequired),
            gatedClient.pingAndGetInfo("http://192.168.1.50:8080"),
        )

        // Loopback remains reachable even when ACCESS_LOCAL_NETWORK is denied.
        server.enqueue(jsonResponse("""{"id":1,"jsonrpc":"2.0","result":"pong"}"""))
        server.enqueue(jsonResponse("""{"id":2,"jsonrpc":"2.0","result":{"name":"Kodi","version":{"major":21,"minor":0}}}"""))
        val loopbackResult = gatedClient.pingAndGetInfo(baseUrl)
        assertTrue(loopbackResult is KodiResult.Success)
    }

    @Test
    fun `fetchMoviesPage sends start and end limits, parses limits total, and walks multiple pages`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": 1,
                  "jsonrpc": "2.0",
                  "result": {
                    "limits": {"start": 0, "end": 2, "total": 5},
                    "movies": [
                      {"movieid": 1, "title": "Alien", "year": 1979},
                      {"movieid": 2, "title": "Arrival", "year": 2016}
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
                    "limits": {"start": 2, "end": 4, "total": 5},
                    "movies": [
                      {"movieid": 3, "title": "Blade Runner", "year": 1982},
                      {"movieid": 4, "title": "Dune", "year": 2021}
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
                  "id": 3,
                  "jsonrpc": "2.0",
                  "result": {
                    "limits": {"start": 4, "end": 5, "total": 5},
                    "movies": [
                      {"movieid": 5, "title": "Interstellar", "year": 2014}
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val page0 = (client.fetchMoviesPage(sampleConfig(), start = 0, limit = 2) as KodiResult.Success).value
        assertEquals(listOf("Alien", "Arrival"), page0.items.map { it.name })
        assertEquals(5, page0.totalCount)
        assertTrue(page0.hasMore)
        assertEquals("2", page0.nextCursor)
        val params0 = takeJsonParams()["limits"]!!.jsonObject
        assertEquals(0, params0["start"]?.jsonPrimitive?.int)
        assertEquals(2, params0["end"]?.jsonPrimitive?.int)

        val page1 = (client.fetchMoviesPage(sampleConfig(), start = 2, limit = 2) as KodiResult.Success).value
        assertEquals(listOf("Blade Runner", "Dune"), page1.items.map { it.name })
        assertEquals(5, page1.totalCount)
        assertTrue(page1.hasMore)
        assertEquals("4", page1.nextCursor)
        val params1 = takeJsonParams()["limits"]!!.jsonObject
        assertEquals(2, params1["start"]?.jsonPrimitive?.int)
        assertEquals(4, params1["end"]?.jsonPrimitive?.int)

        val page2 = (client.fetchMoviesPage(sampleConfig(), start = 4, limit = 2) as KodiResult.Success).value
        assertEquals(listOf("Interstellar"), page2.items.map { it.name })
        assertEquals(5, page2.totalCount)
        assertFalse(page2.hasMore)
        assertNull(page2.nextCursor)
        val params2 = takeJsonParams()["limits"]!!.jsonObject
        assertEquals(4, params2["start"]?.jsonPrimitive?.int)
        assertEquals(6, params2["end"]?.jsonPrimitive?.int)
    }

    @Test
    fun `fetchMoviesPage handles empty library response with omitted movies field`() {
        server.enqueue(jsonResponse("""{"id":1,"jsonrpc":"2.0","result":{"limits":{"start":0,"end":0,"total":0}}}"""))

        val page = (client.fetchMoviesPage(sampleConfig(), start = 0, limit = 50) as KodiResult.Success).value
        assertTrue(page.items.isEmpty())
        assertEquals(0, page.totalCount)
        assertFalse(page.hasMore)
        assertNull(page.nextCursor)
    }

    @Test
    fun `fetchMoviesPage falls back to raw movie count when limits are omitted`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": 1,
                  "jsonrpc": "2.0",
                  "result": {
                    "movies": [
                      {"movieid": 1, "title": "Unseen", "playcount": 0},
                      {"movieid": 2, "title": "Seen", "playcount": 1}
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
                    "movies": [
                      {"movieid": 3, "title": "Last Unseen", "playcount": 0}
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val page0 =
            (client.fetchMoviesPage(sampleConfig(), filter = MediaFilter.UNWATCHED, start = 0, limit = 2) as KodiResult.Success).value
        assertEquals(listOf("Unseen"), page0.items.map { it.name })
        assertNull(page0.totalCount)
        assertTrue(page0.hasMore)
        assertEquals("2", page0.nextCursor)

        val page1 =
            (client.fetchMoviesPage(sampleConfig(), filter = MediaFilter.UNWATCHED, start = 2, limit = 2) as KodiResult.Success).value
        assertEquals(listOf("Last Unseen"), page1.items.map { it.name })
        assertNull(page1.totalCount)
        assertFalse(page1.hasMore)
        assertNull(page1.nextCursor)
    }

    @Test
    fun `fetchMoviesPage terminates cleanly when nextStart would reach or exceed Int MAX_VALUE`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": 1,
                  "jsonrpc": "2.0",
                  "result": {
                    "movies": [
                      {"movieid": 1, "title": "One"},
                      {"movieid": 2, "title": "Two"}
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val page =
            (
                client.fetchMoviesPage(
                    config = sampleConfig(),
                    start = Int.MAX_VALUE - 1,
                    limit = 2,
                ) as KodiResult.Success
            ).value

        assertEquals(listOf("One", "Two"), page.items.map { it.name })
        assertFalse(page.hasMore)
        assertNull(page.nextCursor)
    }

    private fun takeJsonParams(): JsonObject {
        val req = server.takeRequest()
        return json.parseToJsonElement(req.body!!.utf8()).jsonObject["params"]!!.jsonObject
    }

    private fun sampleConfig(
        username: String = "",
        password: String = "",
    ): KodiServerConfig =
        KodiServerConfig(
            serverUrl = baseUrl,
            serverName = "Kodi 21.1",
            username = username,
            password = password,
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
        val EXPECTED_MOVIE_PROPERTIES =
            listOf(
                "title",
                "year",
                "runtime",
                "mpaa",
                "rating",
                "plot",
                "genre",
                "art",
                "playcount",
                "streamdetails",
                "dateadded",
                "uniqueid",
                "imdbnumber",
            )
    }
}
