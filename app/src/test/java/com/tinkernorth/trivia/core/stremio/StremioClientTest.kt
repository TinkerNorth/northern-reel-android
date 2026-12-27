// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.stremio

import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceMovie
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

class StremioClientTest {
    private val server = MockWebServer()
    private lateinit var client: StremioClient
    private lateinit var baseUrl: String
    private lateinit var manifestUrl: String

    @Before
    fun setUp() {
        server.start()
        baseUrl = server.url("/").toString().trimEnd('/')
        manifestUrl = "$baseUrl/manifest.json"
        client =
            StremioClient(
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

    // ── StremioUrlNormalizer ─────────────────────────────────────────────────

    @Test
    fun `url normalizer accepts manifest and base urls, converts stremio scheme, and strips query and fragment`() {
        val cinemeta =
            (StremioUrlNormalizer.normalize("https://v3-cinemeta.strem.io/manifest.json") as StremioResult.Success).value
        assertEquals("https://v3-cinemeta.strem.io/manifest.json", cinemeta.manifestUrl)
        assertEquals("https://v3-cinemeta.strem.io", cinemeta.addonBaseUrl)

        val fromBase =
            (StremioUrlNormalizer.normalize("https://v3-cinemeta.strem.io/") as StremioResult.Success).value
        assertEquals(cinemeta, fromBase)

        val fromStremioScheme =
            (
                StremioUrlNormalizer.normalize(
                    "stremio://addon.example.com/sort=seeders/manifest.json?ref=catalog#install",
                ) as StremioResult.Success
            ).value
        assertEquals("https://addon.example.com/sort=seeders/manifest.json", fromStremioScheme.manifestUrl)
        assertEquals("https://addon.example.com/sort=seeders", fromStremioScheme.addonBaseUrl)

        val fromUpperScheme =
            (StremioUrlNormalizer.normalize("STREMIO://addon.example.com/MANIFEST.JSON/") as StremioResult.Success).value
        assertEquals("https://addon.example.com/manifest.json", fromUpperScheme.manifestUrl)
        assertEquals("https://addon.example.com", fromUpperScheme.addonBaseUrl)

        val fromBareDomain =
            (StremioUrlNormalizer.normalize("v3-cinemeta.strem.io/manifest.json") as StremioResult.Success).value
        assertEquals("https://v3-cinemeta.strem.io/manifest.json", fromBareDomain.manifestUrl)
        assertEquals("https://v3-cinemeta.strem.io", fromBareDomain.addonBaseUrl)

        assertEquals(
            "https://v3-cinemeta.strem.io/manifest.json",
            StremioUrlNormalizer.manifestUrl("stremio://v3-cinemeta.strem.io"),
        )
        assertEquals(
            "https://v3-cinemeta.strem.io",
            StremioUrlNormalizer.addonBaseUrl("stremio://v3-cinemeta.strem.io/manifest.json"),
        )
    }

    @Test
    fun `url normalizer enforces HTTPS for public hosts and gates LAN HTTP on localNetworkAllowed`() {
        assertEquals(
            StremioResult.Error(StremioFailure.InvalidUrl),
            StremioUrlNormalizer.normalize("http://v3-cinemeta.strem.io/manifest.json"),
        )
        assertEquals(
            StremioResult.Error(StremioFailure.InvalidUrl),
            StremioUrlNormalizer.normalize("http://addon.example.com/manifest.json", localNetworkAllowed = true),
        )

        // Loopback HTTP is permitted even without LAN permission.
        val loopback =
            (
                StremioUrlNormalizer.normalize(
                    "http://127.0.0.1:7000/manifest.json",
                    localNetworkAllowed = false,
                ) as StremioResult.Success
            ).value
        assertEquals("http://127.0.0.1:7000/manifest.json", loopback.manifestUrl)
        assertEquals("http://127.0.0.1:7000", loopback.addonBaseUrl)
        assertTrue(StremioUrlNormalizer.isLoopbackUrl(loopback.manifestUrl))
        assertFalse(StremioUrlNormalizer.requiresLocalNetworkPermission(loopback.manifestUrl))

        val localhost =
            (
                StremioUrlNormalizer.normalize(
                    "localhost:7000",
                    localNetworkAllowed = false,
                ) as StremioResult.Success
            ).value
        assertEquals("http://localhost:7000/manifest.json", localhost.manifestUrl)

        val ipv6Loopback =
            (StremioUrlNormalizer.normalize("::1", localNetworkAllowed = false) as StremioResult.Success).value
        assertEquals("http://[::1]/manifest.json", ipv6Loopback.manifestUrl)

        // LAN self-hosted addons require localNetworkAllowed.
        val lanAllowed =
            (
                StremioUrlNormalizer.normalize(
                    "http://192.168.1.50:7000/custom/manifest.json",
                    localNetworkAllowed = true,
                ) as StremioResult.Success
            ).value
        assertEquals("http://192.168.1.50:7000/custom/manifest.json", lanAllowed.manifestUrl)
        assertEquals("http://192.168.1.50:7000/custom", lanAllowed.addonBaseUrl)
        assertTrue(StremioUrlNormalizer.requiresLocalNetworkPermission(lanAllowed.manifestUrl))

        assertEquals(
            StremioResult.Error(StremioFailure.LocalNetworkRequired),
            StremioUrlNormalizer.normalize("http://192.168.1.50:7000/manifest.json", localNetworkAllowed = false),
        )
        assertEquals(
            StremioResult.Error(StremioFailure.LocalNetworkRequired),
            StremioUrlNormalizer.normalize("http://stremio.local:7000", localNetworkAllowed = false),
        )
    }

    @Test
    fun `url normalizer rejects malformed, empty, credentialed, and non-addon urls`() {
        val invalidInputs =
            listOf(
                "",
                "   ",
                "ftp://addon.example.com/manifest.json",
                "javascript:alert(1)",
                "https://user:pass@addon.example.com/manifest.json",
                "https://addon.example.com:99999/manifest.json",
                "stremio:///detail/movie/tt0133093",
                "https://bad host/manifest.json",
            )
        for (input in invalidInputs) {
            assertEquals(
                "Expected InvalidUrl for '$input'",
                StremioResult.Error(StremioFailure.InvalidUrl),
                StremioUrlNormalizer.normalize(input),
            )
        }
    }

    @Test
    fun `url normalizer maps stremio scheme on local and loopback hosts to http while keeping public hosts on https`() {
        val lanAddon =
            (
                StremioUrlNormalizer.normalize(
                    "stremio://192.168.1.50:7000/manifest.json",
                    localNetworkAllowed = true,
                ) as StremioResult.Success
            ).value
        assertEquals("http://192.168.1.50:7000/manifest.json", lanAddon.manifestUrl)
        assertEquals("http://192.168.1.50:7000", lanAddon.addonBaseUrl)

        assertEquals(
            StremioResult.Error(StremioFailure.LocalNetworkRequired),
            StremioUrlNormalizer.normalize(
                "stremio://192.168.1.50:7000/manifest.json",
                localNetworkAllowed = false,
            ),
        )

        val loopbackAddon =
            (
                StremioUrlNormalizer.normalize(
                    "stremio://127.0.0.1:7000/manifest.json",
                    localNetworkAllowed = false,
                ) as StremioResult.Success
            ).value
        assertEquals("http://127.0.0.1:7000/manifest.json", loopbackAddon.manifestUrl)
        assertEquals("http://127.0.0.1:7000", loopbackAddon.addonBaseUrl)

        val publicAddon =
            (
                StremioUrlNormalizer.normalize(
                    "stremio://addon.example.com/manifest.json",
                    localNetworkAllowed = false,
                ) as StremioResult.Success
            ).value
        assertEquals("https://addon.example.com/manifest.json", publicAddon.manifestUrl)
        assertEquals("https://addon.example.com", publicAddon.addonBaseUrl)
    }

    // ── StremioDeepLinks ─────────────────────────────────────────────────────

    @Test
    fun `deep links build canonical movie detail URIs and reject unsafe identifiers`() {
        assertEquals("com.stremio.one", StremioDeepLinks.STREMIO_PACKAGE)
        assertEquals("stremio:///detail/movie/tt0133093", StremioDeepLinks.movieDetailUri("tt0133093"))
        assertEquals("stremio:///detail/movie/tmdb:157336", StremioDeepLinks.movieDetailUri("  tmdb:157336  "))
        assertTrue(StremioDeepLinks.isValidDetailUri("stremio:///detail/movie/tt0133093"))
        assertFalse(StremioDeepLinks.isValidDetailUri("https://v3-cinemeta.strem.io/tt0133093"))
        assertFalse(StremioDeepLinks.isValidDetailUri("stremio:///detail/movie/../secret"))

        val unsafeIds = listOf("", "   ", "../evil", "tt0133093/extra", "tt0133093?x=1", "tt0133093#frag", "tt 0133093", ".hidden")
        for (unsafe in unsafeIds) {
            assertNull("Expected null deep link for '$unsafe'", StremioDeepLinks.movieDetailUriOrNull(unsafe))
            var threw = false
            try {
                StremioDeepLinks.movieDetailUri(unsafe)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected IllegalArgumentException for '$unsafe'", threw)
        }
    }

    // ── fetchManifest ────────────────────────────────────────────────────────

    @Test
    fun `fetchManifest parses movie catalogs from base URL and ignores series catalogs`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": "com.linvo.cinemeta",
                  "name": "Cinemeta",
                  "description": "The official addon for movie and series catalogs",
                  "catalogs": [
                    {"type": "movie", "id": "top", "name": "Popular"},
                    {"type": "series", "id": "top", "name": "Popular Series"},
                    {"type": "movie", "id": "year", "name": "New"},
                    {"type": "movie", "id": "imdbRating", "name": "Featured"},
                    {"type": "movie", "id": "top", "name": "Duplicate"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val result = client.fetchManifest(baseUrl)

        val info = (result as StremioResult.Success).value
        assertEquals(manifestUrl, info.manifestUrl)
        assertEquals(baseUrl, info.baseUrl)
        assertEquals("com.linvo.cinemeta", info.id)
        assertEquals("Cinemeta", info.name)
        assertEquals("The official addon for movie and series catalogs", info.description)
        assertEquals(listOf("top", "year", "imdbRating"), info.movieCatalogIds)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/manifest.json", request.target)
        assertEquals("NorthernReel/$TEST_APP_VERSION", request.headers["User-Agent"])
    }

    @Test
    fun `fetchManifest follows safe redirects and maps series-only, HTTP, malformed, timeout, and unreachable errors`() {
        // 302 redirect to final manifest path
        server.enqueue(
            MockResponse
                .Builder()
                .code(302)
                .addHeader("Location", "/v3/manifest.json")
                .build(),
        )
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": "com.example.redirected",
                  "name": "Redirected Addon",
                  "catalogs": [{"type": "movie", "id": "featured"}]
                }
                """.trimIndent(),
            ),
        )
        val redirected = (client.fetchManifest(manifestUrl) as StremioResult.Success).value
        assertEquals("Redirected Addon", redirected.name)
        assertEquals(listOf("featured"), redirected.movieCatalogIds)
        assertEquals("/manifest.json", server.takeRequest().target)
        assertEquals("/v3/manifest.json", server.takeRequest().target)

        // Series-only manifest -> NoMovieCatalogs
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": "com.example.tvonly",
                  "name": "TV Only",
                  "catalogs": [{"type": "series", "id": "top"}]
                }
                """.trimIndent(),
            ),
        )
        assertEquals(StremioResult.Error(StremioFailure.NoMovieCatalogs), client.fetchManifest(manifestUrl))

        // HTTP 404
        server.enqueue(MockResponse.Builder().code(404).build())
        assertEquals(StremioResult.Error(StremioFailure.Http(404)), client.fetchManifest(manifestUrl))

        // Malformed JSON and missing required fields
        server.enqueue(jsonResponse("{not-json"))
        assertEquals(StremioResult.Error(StremioFailure.InvalidResponse), client.fetchManifest(manifestUrl))

        server.enqueue(jsonResponse("""{"id":"","name":"No Id","catalogs":[{"type":"movie","id":"top"}]}"""))
        assertEquals(StremioResult.Error(StremioFailure.InvalidResponse), client.fetchManifest(manifestUrl))

        // Timeout
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body("""{"id":"slow","name":"Slow","catalogs":[{"type":"movie","id":"top"}]}""")
                .headersDelay(1_500, TimeUnit.MILLISECONDS)
                .build(),
        )
        assertEquals(StremioResult.Error(StremioFailure.Timeout), client.fetchManifest(manifestUrl))

        // Unreachable closed port
        val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val unreachable = client.fetchManifest("http://127.0.0.1:$closedPort/manifest.json")
        assertTrue(
            "Expected Unreachable, got $unreachable",
            unreachable is StremioResult.Error && unreachable.failure is StremioFailure.Unreachable,
        )

        // Local network permission gate
        val gatedClient = StremioClient(localNetworkAllowed = { false })
        assertEquals(
            StremioResult.Error(StremioFailure.LocalNetworkRequired),
            gatedClient.fetchManifest("http://192.168.1.90:7000/manifest.json"),
        )
    }

    @Test
    fun `fetchManifest skips movie catalogs with required extras and returns NoMovieCatalogs when none are browseable`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": "com.example.searchfirst",
                  "name": "Search First Addon",
                  "catalogs": [
                    {
                      "type": "movie",
                      "id": "search-extra",
                      "name": "Search",
                      "extra": [{"name": "search", "isRequired": true}]
                    },
                    {
                      "type": "movie",
                      "id": "search-legacy",
                      "name": "Legacy Search",
                      "extraRequired": ["search"]
                    },
                    {
                      "type": "movie",
                      "id": "popular",
                      "name": "Popular Movies",
                      "extra": [{"name": "search", "isRequired": false}, {"name": "skip"}]
                    },
                    {
                      "type": "movie",
                      "id": "featured",
                      "name": "Featured",
                      "extraRequired": []
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val browseable = (client.fetchManifest(manifestUrl) as StremioResult.Success).value
        assertEquals(listOf("popular", "featured"), browseable.movieCatalogIds)

        server.enqueue(
            jsonResponse(
                """
                {
                  "id": "com.example.searchonly",
                  "name": "Search Only Addon",
                  "catalogs": [
                    {
                      "type": "movie",
                      "id": "search-only-v2",
                      "extra": [{"name": "search", "isRequired": true}]
                    },
                    {
                      "type": "movie",
                      "id": "search-only-legacy",
                      "extraRequired": ["search"]
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        assertEquals(StremioResult.Error(StremioFailure.NoMovieCatalogs), client.fetchManifest(manifestUrl))
    }

    @Test
    fun `fetchManifest records post-redirect baseUrl and manifestUrl across path and host redirects`() {
        server.enqueue(
            MockResponse
                .Builder()
                .code(301)
                .addHeader("Location", "/v3/manifest.json")
                .build(),
        )
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": "com.example.movedpath",
                  "name": "Moved Path Addon",
                  "catalogs": [{"type": "movie", "id": "top"}]
                }
                """.trimIndent(),
            ),
        )

        val pathRedirected = (client.fetchManifest(manifestUrl) as StremioResult.Success).value
        assertEquals("$baseUrl/v3", pathRedirected.baseUrl)
        assertEquals("$baseUrl/v3/manifest.json", pathRedirected.manifestUrl)

        val targetServer = MockWebServer()
        targetServer.start()
        try {
            val targetBaseUrl = targetServer.url("/addon").toString().trimEnd('/')
            val targetManifestUrl = "$targetBaseUrl/manifest.json"
            server.enqueue(
                MockResponse
                    .Builder()
                    .code(301)
                    .addHeader("Location", targetManifestUrl)
                    .build(),
            )
            targetServer.enqueue(
                jsonResponse(
                    """
                    {
                      "id": "com.example.movedhost",
                      "name": "Moved Host Addon",
                      "catalogs": [{"type": "movie", "id": "featured"}]
                    }
                    """.trimIndent(),
                ),
            )

            val hostRedirected = (client.fetchManifest(manifestUrl) as StremioResult.Success).value
            assertEquals(targetBaseUrl, hostRedirected.baseUrl)
            assertEquals(targetManifestUrl, hostRedirected.manifestUrl)
        } finally {
            targetServer.close()
        }
    }

    // ── fetchMovies: DTO mapping, runtime, year, metahub artwork ─────────────

    @Test
    fun `fetchMovies maps runtimes, releaseInfo years, genres, metahub artwork fallback, and deep links`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "metas": [
                    {
                      "id": "tt0133093",
                      "type": "movie",
                      "name": "The Matrix",
                      "releaseInfo": "1999–2003",
                      "runtime": "116 min",
                      "imdbRating": "8.7",
                      "description": "A hacker learns the truth about reality.",
                      "genres": ["Action", "Sci-Fi"]
                    },
                    {
                      "id": "custom-id-2",
                      "imdb_id": "tt15239678",
                      "type": "movie",
                      "name": "Dune: Part Two",
                      "releaseInfo": "2024",
                      "runtime": "2h 18m",
                      "imdbRating": 8.6,
                      "description": "Paul Atreides unites with the Fremen.",
                      "genre": ["Adventure", "Sci-Fi"],
                      "poster": "https://cdn.example.com/dune-poster.jpg",
                      "background": "https://cdn.example.com/dune-bg.jpg"
                    },
                    {
                      "id": "tmdb:42",
                      "type": "movie",
                      "name": "Custom Addon Film",
                      "year": 2021,
                      "runtime": "2h",
                      "imdbRating": "N/A",
                      "genres": ["Drama"]
                    },
                    {
                      "id": "tt0903747",
                      "type": "series",
                      "name": "Breaking Bad",
                      "releaseInfo": "2008–2013"
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val config = StremioConfig(addonManifestUrl = manifestUrl, addonName = "Cinemeta", catalogId = "top")
        val movies = (client.fetchMovies(config, filter = MediaFilter.ALL) as StremioResult.Success).value

        assertEquals(3, movies.size)
        assertEquals("/catalog/movie/top.json", server.takeRequest().target)

        // 1. IMDb ID inferred from id, "116 min" runtime, en-dash releaseInfo, Metahub fallback artwork
        val matrix = movies[0]
        assertEquals("tt0133093", matrix.id)
        assertEquals("tt0133093", matrix.imdbId)
        assertEquals(MediaSourceKind.STREMIO, matrix.sourceKind)
        assertEquals("The Matrix", matrix.name)
        assertEquals(1999, matrix.year)
        assertEquals(SourceMovie.minutesToTicks(116), matrix.runtimeTicks)
        assertEquals("1h 56m", matrix.formattedRuntime())
        assertEquals(8.7, matrix.communityRating!!, 0.001)
        assertEquals("A hacker learns the truth about reality.", matrix.overview)
        assertEquals(listOf("Action", "Sci-Fi"), matrix.genres)
        assertEquals("https://images.metahub.space/poster/medium/tt0133093/img", matrix.primaryImageUrl)
        assertEquals("https://images.metahub.space/background/medium/tt0133093/img", matrix.backdropImageUrl)
        assertEquals("stremio:///detail/movie/tt0133093", matrix.externalPlaybackUri)

        // 2. imdb_id preferred over id, "2h 18m" runtime, numeric imdbRating, legacy genre field, explicit artwork
        val dune = movies[1]
        assertEquals("tt15239678", dune.id)
        assertEquals("tt15239678", dune.imdbId)
        assertEquals(2024, dune.year)
        assertEquals(SourceMovie.minutesToTicks(138), dune.runtimeTicks)
        assertEquals("2h 18m", dune.formattedRuntime())
        assertEquals(8.6, dune.communityRating!!, 0.001)
        assertEquals(listOf("Adventure", "Sci-Fi"), dune.genres)
        assertEquals("https://cdn.example.com/dune-poster.jpg", dune.primaryImageUrl)
        assertEquals("https://cdn.example.com/dune-bg.jpg", dune.backdropImageUrl)
        assertEquals("stremio:///detail/movie/tt15239678", dune.externalPlaybackUri)

        // 3. Non-IMDb custom addon ID: no metahub fallback, numeric year fallback, "2h" runtime, N/A rating -> null
        val custom = movies[2]
        assertEquals("tmdb:42", custom.id)
        assertNull(custom.imdbId)
        assertEquals(2021, custom.year)
        assertEquals(SourceMovie.minutesToTicks(120), custom.runtimeTicks)
        assertEquals("2h", custom.formattedRuntime())
        assertNull(custom.communityRating)
        assertNull(custom.primaryImageUrl)
        assertNull(custom.backdropImageUrl)
        assertEquals("stremio:///detail/movie/tmdb:42", custom.externalPlaybackUri)
    }

    // ── fetchMovies: Filters & Fallbacks ─────────────────────────────────────

    @Test
    fun `fetchMovies routes RECENTLY_ADDED and FAVORITES to dedicated catalogs and falls back to sorted base catalog`() {
        val cinemetaConfig =
            StremioConfig(
                addonManifestUrl = manifestUrl,
                addonName = "Cinemeta",
                catalogId = "top",
                availableMovieCatalogIds = listOf("top", "year", "imdbRating"),
            )

        // RECENTLY_ADDED hits /catalog/movie/year.json when available
        server.enqueue(
            jsonResponse(
                """
                {"metas":[{"id":"tt3000001","type":"movie","name":"Brand New","releaseInfo":"2026"}]}
                """.trimIndent(),
            ),
        )
        val recent = (client.fetchMovies(cinemetaConfig, filter = MediaFilter.RECENTLY_ADDED) as StremioResult.Success).value
        assertEquals(listOf("Brand New"), recent.map { it.name })
        assertEquals("/catalog/movie/year.json", server.takeRequest().target)

        // RECENTLY_ADDED falls back to /catalog/movie/top.json sorted desc by year when /year.json returns 404
        server.enqueue(MockResponse.Builder().code(404).build())
        server.enqueue(
            jsonResponse(
                """
                {
                  "metas": [
                    {"id":"tt0000001","type":"movie","name":"Old Classic","releaseInfo":"1979"},
                    {"id":"tt0000002","type":"movie","name":"Newest Film","releaseInfo":"2025"},
                    {"id":"tt0000003","type":"movie","name":"Mid Era","releaseInfo":"2010"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        val recentFallback =
            (client.fetchMovies(cinemetaConfig, filter = MediaFilter.RECENTLY_ADDED) as StremioResult.Success).value
        assertEquals(listOf("Newest Film", "Mid Era", "Old Classic"), recentFallback.map { it.name })
        assertEquals("/catalog/movie/year.json", server.takeRequest().target)
        assertEquals("/catalog/movie/top.json", server.takeRequest().target)

        // FAVORITES hits /catalog/movie/imdbRating.json when available
        server.enqueue(
            jsonResponse(
                """
                {"metas":[{"id":"tt0111161","type":"movie","name":"The Shawshank Redemption","imdbRating":"9.3"}]}
                """.trimIndent(),
            ),
        )
        val favorites = (client.fetchMovies(cinemetaConfig, filter = MediaFilter.FAVORITES) as StremioResult.Success).value
        assertEquals(listOf("The Shawshank Redemption"), favorites.map { it.name })
        assertEquals("/catalog/movie/imdbRating.json", server.takeRequest().target)

        // Custom addon without year/imdbRating catalogs skips straight to base catalog and sorts by rating
        val customConfig =
            StremioConfig(
                addonManifestUrl = manifestUrl,
                addonName = "Indie Vault",
                catalogId = "indie",
                availableMovieCatalogIds = listOf("indie"),
            )
        server.enqueue(
            jsonResponse(
                """
                {
                  "metas": [
                    {"id":"tt1000001","type":"movie","name":"Decent","imdbRating":"7.1"},
                    {"id":"tt1000002","type":"movie","name":"Masterpiece","imdbRating":"9.1"},
                    {"id":"tt1000003","type":"movie","name":"Unrated"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        val customFavorites =
            (client.fetchMovies(customConfig, filter = MediaFilter.FAVORITES) as StremioResult.Success).value
        assertEquals(listOf("Masterpiece", "Decent", "Unrated"), customFavorites.map { it.name })
        assertEquals("/catalog/movie/indie.json", server.takeRequest().target)

        // UNWATCHED uses base catalog and respects limit
        server.enqueue(
            jsonResponse(
                """
                {
                  "metas": [
                    {"id":"tt2000001","type":"movie","name":"One"},
                    {"id":"tt2000002","type":"movie","name":"Two"},
                    {"id":"tt2000003","type":"movie","name":"Three"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        val unwatched =
            (client.fetchMovies(customConfig, filter = MediaFilter.UNWATCHED, limit = 2) as StremioResult.Success).value
        assertEquals(listOf("One", "Two"), unwatched.map { it.name })
        assertEquals("/catalog/movie/indie.json", server.takeRequest().target)
    }

    // ── fetchMovies: Search & Fallback ───────────────────────────────────────

    @Test
    fun `fetchMovies encodes search queries and falls back to client-side filtering on 404 or empty search`() {
        val config = StremioConfig(addonManifestUrl = manifestUrl, addonName = "Cinemeta", catalogId = "top")

        // Server-side search succeeds
        server.enqueue(
            jsonResponse(
                """
                {"metas":[{"id":"tt0133093","type":"movie","name":"The Matrix","releaseInfo":"1999"}]}
                """.trimIndent(),
            ),
        )
        val directSearch = (client.fetchMovies(config, searchQuery = "The Matrix") as StremioResult.Success).value
        assertEquals(listOf("The Matrix"), directSearch.map { it.name })
        assertEquals("/catalog/movie/top/search=The%20Matrix.json", server.takeRequest().target)

        // Search returns 404 -> falls back to base catalog + client-side filter
        server.enqueue(MockResponse.Builder().code(404).build())
        server.enqueue(
            jsonResponse(
                """
                {
                  "metas": [
                    {"id":"tt0133093","type":"movie","name":"The Matrix","genres":["Sci-Fi"]},
                    {"id":"tt0816692","type":"movie","name":"Interstellar","genres":["Sci-Fi","Drama"]},
                    {"id":"tt0068646","type":"movie","name":"The Godfather","genres":["Crime"]}
                  ]
                }
                """.trimIndent(),
            ),
        )
        val fallbackOn404 = (client.fetchMovies(config, searchQuery = "interstellar") as StremioResult.Success).value
        assertEquals(listOf("Interstellar"), fallbackOn404.map { it.name })
        assertEquals("/catalog/movie/top/search=interstellar.json", server.takeRequest().target)
        assertEquals("/catalog/movie/top.json", server.takeRequest().target)

        // Search returns empty metas -> falls back to base catalog + client-side filter
        server.enqueue(jsonResponse("""{"metas":[]}"""))
        server.enqueue(
            jsonResponse(
                """
                {
                  "metas": [
                    {"id":"tt0133093","type":"movie","name":"The Matrix","genres":["Sci-Fi"]},
                    {"id":"tt0068646","type":"movie","name":"The Godfather","genres":["Crime"]}
                  ]
                }
                """.trimIndent(),
            ),
        )
        val fallbackOnEmpty = (client.fetchMovies(config, searchQuery = "Crime") as StremioResult.Success).value
        assertEquals(listOf("The Godfather"), fallbackOnEmpty.map { it.name })
        assertEquals("/catalog/movie/top/search=Crime.json", server.takeRequest().target)
        assertEquals("/catalog/movie/top.json", server.takeRequest().target)
    }

    @Test
    fun `fetchMovies maps HTTP, invalid JSON, missing metas, and invalid catalog ID errors`() {
        val config = StremioConfig(addonManifestUrl = manifestUrl, addonName = "Cinemeta", catalogId = "top")

        server.enqueue(MockResponse.Builder().code(503).build())
        assertEquals(StremioResult.Error(StremioFailure.Http(503)), client.fetchMovies(config))

        server.enqueue(jsonResponse("not-valid-json"))
        assertEquals(StremioResult.Error(StremioFailure.InvalidResponse), client.fetchMovies(config))

        server.enqueue(jsonResponse("""{"unexpected":true}"""))
        assertEquals(StremioResult.Error(StremioFailure.InvalidResponse), client.fetchMovies(config))

        val badCatalog = config.copy(catalogId = "../escape")
        assertEquals(StremioResult.Error(StremioFailure.InvalidUrl), client.fetchMovies(badCatalog))
    }

    @Test
    fun `fetchManifest parses extra and legacy extraSupported capabilities including search-only catalogs`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "id": "com.example.rich",
                  "name": "Rich Addon",
                  "catalogs": [
                    {
                      "type": "movie",
                      "id": "search-movies",
                      "extra": [
                        {"name": "Search", "isRequired": true},
                        {"name": "Skip"}
                      ]
                    },
                    {
                      "type": "movie",
                      "id": "legacy-top",
                      "extraSupported": ["skip", "search"]
                    },
                    {
                      "type": "movie",
                      "id": "genre-locked",
                      "extraRequired": ["genre"],
                      "extraSupported": ["skip", "search"]
                    },
                    {
                      "type": "movie",
                      "id": "flat-list"
                    },
                    {
                      "type": "series",
                      "id": "series-top",
                      "extra": [{"name": "skip"}]
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val info = (client.fetchManifest(manifestUrl) as StremioResult.Success).value
        assertEquals(listOf("legacy-top", "flat-list"), info.movieCatalogIds)
        assertEquals(
            listOf(
                StremioCatalogCapability(
                    id = "search-movies",
                    supportsSkip = true,
                    supportsSearch = true,
                    searchOnly = true,
                ),
                StremioCatalogCapability(
                    id = "legacy-top",
                    supportsSkip = true,
                    supportsSearch = true,
                    searchOnly = false,
                ),
                StremioCatalogCapability(
                    id = "flat-list",
                    supportsSkip = false,
                    supportsSearch = false,
                    searchOnly = false,
                ),
            ),
            info.catalogCapabilities,
        )
    }

    @Test
    fun `fetchMoviesPage paginates skip-capable catalogs with chunk-aligned raw offsets and treats 404 on skip as end`() {
        val config =
            StremioConfig(
                addonManifestUrl = manifestUrl,
                addonName = "Custom Paged",
                catalogId = "top",
                availableMovieCatalogIds = listOf("top"),
                catalogCapabilities =
                    listOf(
                        StremioCatalogCapability(
                            id = "top",
                            supportsSkip = true,
                            supportsSearch = true,
                            searchOnly = false,
                        ),
                    ),
            )

        server.enqueue(
            jsonResponse(
                """
                {
                  "metas": [
                    {"id": "tt0000001", "type": "movie", "name": "One"},
                    {"id": "tt0000002", "type": "series", "name": "Filtered Series"},
                    {"id": "tt0000003", "type": "movie", "name": "Two"},
                    {"id": "tt0000004", "type": "movie", "name": "Three"}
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
                    {"id": "tt0000005", "type": "movie", "name": "Four"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(MockResponse.Builder().code(404).build())

        val page0 = (client.fetchMoviesPage(config, filter = MediaFilter.ALL, cursor = null, limit = 2) as StremioResult.Success).value
        assertEquals(listOf("One", "Two", "Three"), page0.items.map { it.name })
        assertNull(page0.totalCount)
        assertTrue(page0.hasMore)
        assertEquals("v1|top|browse|4", page0.nextCursor)
        assertEquals("/catalog/movie/top.json", server.takeRequest().target)

        val page1 =
            (client.fetchMoviesPage(config, filter = MediaFilter.ALL, cursor = page0.nextCursor, limit = 2) as StremioResult.Success).value
        assertEquals(listOf("Four"), page1.items.map { it.name })
        assertNull(page1.totalCount)
        assertTrue(page1.hasMore)
        assertEquals("v1|top|browse|5", page1.nextCursor)
        assertEquals("/catalog/movie/top/skip=4.json", server.takeRequest().target)

        val page2 =
            (client.fetchMoviesPage(config, filter = MediaFilter.ALL, cursor = page1.nextCursor, limit = 2) as StremioResult.Success).value
        assertTrue(page2.items.isEmpty())
        assertNull(page2.totalCount)
        assertFalse(page2.hasMore)
        assertNull(page2.nextCursor)
        assertEquals("/catalog/movie/top/skip=5.json", server.takeRequest().target)

        val requestsBeforeInvalid = server.requestCount
        for (badCursor in listOf("", "garbage", "v2|top|browse|4", "v1|top|browse|-1", "v1|top|search|4")) {
            val terminal = (client.fetchMoviesPage(config, filter = MediaFilter.ALL, cursor = badCursor) as StremioResult.Success).value
            assertTrue(terminal.items.isEmpty())
            assertFalse(terminal.hasMore)
            assertNull(terminal.nextCursor)
        }
        assertEquals(requestsBeforeInvalid, server.requestCount)
    }

    @Test
    fun `fetchMoviesPage uses dedicated search-only catalog and avoids wasted 404 when search is unsupported`() {
        val searchOnlyConfig =
            StremioConfig(
                addonManifestUrl = manifestUrl,
                addonName = "Split Catalog Addon",
                catalogId = "browse",
                availableMovieCatalogIds = listOf("browse"),
                catalogCapabilities =
                    listOf(
                        StremioCatalogCapability(id = "browse", supportsSkip = true, supportsSearch = false, searchOnly = false),
                        StremioCatalogCapability(id = "finder", supportsSkip = true, supportsSearch = true, searchOnly = true),
                    ),
            )
        server.enqueue(
            jsonResponse(
                """
                {
                  "metas": [
                    {"id": "tt0133093", "type": "movie", "name": "The Matrix"},
                    {"id": "tt0234215", "type": "movie", "name": "The Matrix Reloaded"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(MockResponse.Builder().code(404).build())

        val searchPage0 = (client.fetchMoviesPage(searchOnlyConfig, searchQuery = "Matrix") as StremioResult.Success).value
        assertEquals(listOf("The Matrix", "The Matrix Reloaded"), searchPage0.items.map { it.name })
        assertNull(searchPage0.totalCount)
        assertTrue(searchPage0.hasMore)
        assertEquals("v1|finder|search|2", searchPage0.nextCursor)
        assertEquals("/catalog/movie/finder/search=Matrix.json", server.takeRequest().target)

        val searchPage1Result =
            client.fetchMoviesPage(
                config = searchOnlyConfig,
                searchQuery = "Matrix",
                cursor = searchPage0.nextCursor,
            )
        val searchPage1 = (searchPage1Result as StremioResult.Success).value
        assertTrue(searchPage1.items.isEmpty())
        assertFalse(searchPage1.hasMore)
        assertNull(searchPage1.nextCursor)
        assertEquals("/catalog/movie/finder/search=Matrix&skip=2.json", server.takeRequest().target)

        val noSearchConfig =
            StremioConfig(
                addonManifestUrl = manifestUrl,
                addonName = "Indie Vault",
                catalogId = "indie",
                availableMovieCatalogIds = listOf("indie"),
                catalogCapabilities =
                    listOf(
                        StremioCatalogCapability(id = "indie", supportsSkip = false, supportsSearch = false, searchOnly = false),
                    ),
            )
        server.enqueue(
            jsonResponse(
                """
                {
                  "metas": [
                    {"id": "tt0133093", "type": "movie", "name": "The Matrix"},
                    {"id": "tt0816692", "type": "movie", "name": "Interstellar"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val directClientSearch = (client.fetchMoviesPage(noSearchConfig, searchQuery = "interstellar") as StremioResult.Success).value
        assertEquals(listOf("Interstellar"), directClientSearch.items.map { it.name })
        assertEquals(1, directClientSearch.totalCount)
        assertFalse(directClientSearch.hasMore)
        assertNull(directClientSearch.nextCursor)
        assertEquals("/catalog/movie/indie.json", server.takeRequest().target)
    }

    @Test
    fun `fetchMoviesPage falls back to Cinemeta defaults and conservative legacy behavior when capabilities are empty`() {
        val cinemetaConfig =
            StremioConfig(
                addonManifestUrl = manifestUrl,
                addonName = "Cinemeta",
                catalogId = "top",
                catalogCapabilities = emptyList(),
            )
        server.enqueue(jsonResponse("""{"metas":[{"id":"tt0133093","type":"movie","name":"The Matrix"}]}"""))
        val browsePage = (client.fetchMoviesPage(cinemetaConfig, filter = MediaFilter.ALL) as StremioResult.Success).value
        assertTrue(browsePage.hasMore)
        assertEquals("v1|top|browse|1", browsePage.nextCursor)
        assertEquals("/catalog/movie/top.json", server.takeRequest().target)

        server.enqueue(jsonResponse("""{"metas":[{"id":"tt1160419","type":"movie","name":"Dune"}]}"""))
        val cinemetaSearch = (client.fetchMoviesPage(cinemetaConfig, searchQuery = "Dune") as StremioResult.Success).value
        assertEquals(listOf("Dune"), cinemetaSearch.items.map { it.name })
        assertFalse(cinemetaSearch.hasMore)
        assertNull(cinemetaSearch.nextCursor)
        assertEquals("/catalog/movie/top/search=Dune.json", server.takeRequest().target)

        val legacyCustomConfig =
            StremioConfig(
                addonManifestUrl = manifestUrl,
                addonName = "Legacy Custom",
                catalogId = "movies",
                availableMovieCatalogIds = listOf("movies"),
                catalogCapabilities = emptyList(),
            )
        server.enqueue(jsonResponse("""{"metas":[{"id":"tt0078748","type":"movie","name":"Alien"}]}"""))
        val legacyBrowse = (client.fetchMoviesPage(legacyCustomConfig, filter = MediaFilter.ALL) as StremioResult.Success).value
        assertEquals(listOf("Alien"), legacyBrowse.items.map { it.name })
        assertFalse(legacyBrowse.hasMore)
        assertNull(legacyBrowse.nextCursor)
        assertEquals("/catalog/movie/movies.json", server.takeRequest().target)

        server.enqueue(MockResponse.Builder().code(404).build())
        server.enqueue(
            jsonResponse(
                """
                {
                  "metas": [
                    {"id":"tt0078748","type":"movie","name":"Alien"},
                    {"id":"tt0133093","type":"movie","name":"The Matrix"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        val legacySearch = (client.fetchMoviesPage(legacyCustomConfig, searchQuery = "Alien") as StremioResult.Success).value
        assertEquals(listOf("Alien"), legacySearch.items.map { it.name })
        assertEquals(1, legacySearch.totalCount)
        assertFalse(legacySearch.hasMore)
        assertNull(legacySearch.nextCursor)
        assertEquals("/catalog/movie/movies/search=Alien.json", server.takeRequest().target)
        assertEquals("/catalog/movie/movies.json", server.takeRequest().target)
    }

    @Test
    fun `fetchMoviesPage caps skip advance at MAX_MOVIES_LIMIT when raw metas exceed 500`() {
        val config =
            StremioConfig(
                addonManifestUrl = manifestUrl,
                addonName = "Large Addon",
                catalogId = "top",
                availableMovieCatalogIds = listOf("top"),
                catalogCapabilities =
                    listOf(
                        StremioCatalogCapability(
                            id = "top",
                            supportsSkip = true,
                            supportsSearch = true,
                            searchOnly = false,
                        ),
                    ),
            )
        val rawMetas =
            (1..520).joinToString(",") { index ->
                """{"id":"tt${index.toString().padStart(7, '0')}","type":"movie","name":"Movie $index"}"""
            }
        server.enqueue(jsonResponse("""{"metas":[$rawMetas]}"""))

        val page = (client.fetchMoviesPage(config, filter = MediaFilter.ALL, cursor = null) as StremioResult.Success).value
        assertEquals(StremioClient.MAX_MOVIES_LIMIT, page.items.size)
        assertTrue(page.hasMore)
        assertEquals("v1|top|browse|${StremioClient.MAX_MOVIES_LIMIT}", page.nextCursor)
    }

    private fun jsonResponse(body: String): MockResponse =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()

    private companion object {
        const val TEST_APP_VERSION = "1.0.0-test"
    }
}
