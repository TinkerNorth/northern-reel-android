// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.plex

import com.tinkernorth.trivia.core.sources.MediaFilter
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlexClientPagingTest {
    private val mediaServer = MockWebServer()
    private lateinit var serverBaseUrl: String
    private lateinit var client: PlexClient

    @Before
    fun setUp() {
        mediaServer.start()
        serverBaseUrl = mediaServer.url("/").toString().trimEnd('/')
        client =
            PlexClient(
                appVersion = TEST_APP_VERSION,
                localNetworkAllowed = { true },
                connectTimeoutMs = 2_000,
                readTimeoutMs = 500,
            )
    }

    @After
    fun tearDown() {
        mediaServer.close()
    }

    @Test
    fun `single-section fetchMoviesPage sends container start and size and walks pages using totalSize`() {
        mediaServer.enqueue(
            jsonResponse(
                containerJson(
                    totalSize = 5,
                    offset = 0,
                    items = listOf(movieJson("1", "Alpha"), movieJson("2", "Beta")),
                ),
            ),
        )
        mediaServer.enqueue(
            jsonResponse(
                containerJson(
                    totalSize = 5,
                    offset = 2,
                    items = listOf(movieJson("3", "Gamma"), movieJson("4", "Delta")),
                ),
            ),
        )
        mediaServer.enqueue(
            jsonResponse(
                containerJson(
                    totalSize = 5,
                    offset = 4,
                    items = listOf(movieJson("5", "Epsilon")),
                ),
            ),
        )

        val config = sampleConfig(listOf("1"))

        val page0 = (client.fetchMoviesPage(config, MediaFilter.ALL, cursor = null, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("1", "2"), page0.items.map { it.id })
        assertEquals(5, page0.totalCount)
        assertTrue(page0.hasMore)

        val page1 = (client.fetchMoviesPage(config, MediaFilter.ALL, cursor = page0.nextCursor, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("3", "4"), page1.items.map { it.id })
        assertEquals(5, page1.totalCount)
        assertTrue(page1.hasMore)

        val page2 = (client.fetchMoviesPage(config, MediaFilter.ALL, cursor = page1.nextCursor, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("5"), page2.items.map { it.id })
        assertEquals(5, page2.totalCount)
        assertNull(page2.nextCursor)
        assertFalse(page2.hasMore)

        val req0 = mediaServer.takeRequest().target
        assertTrue(req0, req0.contains("X-Plex-Container-Start=0&X-Plex-Container-Size=2"))
        val req1 = mediaServer.takeRequest().target
        assertTrue(req1, req1.contains("X-Plex-Container-Start=2&X-Plex-Container-Size=2"))
        val req2 = mediaServer.takeRequest().target
        assertTrue(req2, req2.contains("X-Plex-Container-Start=4&X-Plex-Container-Size=2"))
    }

    @Test
    fun `single-section fetchMoviesPage falls back when totalSize is absent and advances past unparseable items`() {
        mediaServer.enqueue(
            jsonResponse(
                containerJson(
                    totalSize = null,
                    offset = 0,
                    items = listOf(movieJson("1", "Valid"), """{"ratingKey":"","title":"Broken"}"""),
                ),
            ),
        )
        mediaServer.enqueue(
            jsonResponse(
                containerJson(
                    totalSize = null,
                    offset = 2,
                    items = listOf(movieJson("3", "Last")),
                ),
            ),
        )

        val config = sampleConfig(listOf("1"))

        val page0 = (client.fetchMoviesPage(config, cursor = null, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("1"), page0.items.map { it.id })
        assertNull(page0.totalCount)
        assertTrue(page0.hasMore)

        val page1 = (client.fetchMoviesPage(config, cursor = page0.nextCursor, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("3"), page1.items.map { it.id })
        assertNull(page1.totalCount)
        assertNull(page1.nextCursor)
        assertFalse(page1.hasMore)

        assertTrue(mediaServer.takeRequest().target.contains("X-Plex-Container-Start=0"))
        assertTrue(mediaServer.takeRequest().target.contains("X-Plex-Container-Start=2"))
    }

    @Test
    fun `single-section fetchMoviesPage terminates cleanly on empty response`() {
        mediaServer.enqueue(jsonResponse(containerJson(totalSize = 10, offset = 0, items = emptyList())))

        val page = (client.fetchMoviesPage(sampleConfig(listOf("1")), limit = 2) as PlexResult.Success).value

        assertTrue(page.items.isEmpty())
        assertEquals(10, page.totalCount)
        assertNull(page.nextCursor)
        assertFalse(page.hasMore)
    }

    @Test
    fun `multi-section ALL pagination k-way merges alphabetically, sums totalCount, and stops querying exhausted sections`() {
        val section1Movies = listOf(movieJson("2", "Beta"), movieJson("4", "Delta"))
        val section3Movies =
            listOf(
                movieJson("1", "Alpha"),
                movieJson("3", "Charlie"),
                movieJson("5", "Echo"),
                movieJson("6", "Foxtrot"),
            )
        val queriedTargets = mutableListOf<String>()
        mediaServer.dispatcher =
            slicedSectionsDispatcher(
                sections = mapOf("1" to section1Movies, "3" to section3Movies),
                recordedTargets = queriedTargets,
            )

        val config = sampleConfig(listOf("1", "3"))

        val page0 = (client.fetchMoviesPage(config, MediaFilter.ALL, cursor = null, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("1", "2"), page0.items.map { it.id })
        assertEquals(6, page0.totalCount)
        assertTrue(page0.hasMore)

        val page1 = (client.fetchMoviesPage(config, MediaFilter.ALL, cursor = page0.nextCursor, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("3", "4"), page1.items.map { it.id })
        assertEquals(6, page1.totalCount)
        assertTrue(page1.hasMore)

        val queriesBeforeFinalPage = queriedTargets.size
        val page2 = (client.fetchMoviesPage(config, MediaFilter.ALL, cursor = page1.nextCursor, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("5", "6"), page2.items.map { it.id })
        assertEquals(6, page2.totalCount)
        assertNull(page2.nextCursor)
        assertFalse(page2.hasMore)

        val finalPageTargets = queriedTargets.drop(queriesBeforeFinalPage)
        assertEquals(1, finalPageTargets.size)
        assertTrue(finalPageTargets.single(), finalPageTargets.single().startsWith("/library/sections/3/all?"))
        assertTrue(finalPageTargets.single(), finalPageTargets.single().contains("X-Plex-Container-Start=2"))
    }

    @Test
    fun `multi-section merge deduplicates shared ratingKeys across sections without repeating on next page`() {
        val section1Movies = listOf(movieJson("1", "Alpha"), movieJson("2", "Beta"))
        val section3Movies = listOf(movieJson("1", "Alpha"), movieJson("2", "Beta"), movieJson("3", "Charlie"))
        mediaServer.dispatcher =
            slicedSectionsDispatcher(sections = mapOf("1" to section1Movies, "3" to section3Movies))

        val config = sampleConfig(listOf("1", "3"))

        val page0 = (client.fetchMoviesPage(config, MediaFilter.ALL, cursor = null, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("1", "2"), page0.items.map { it.id })
        assertTrue(page0.hasMore)

        val page1 = (client.fetchMoviesPage(config, MediaFilter.ALL, cursor = page0.nextCursor, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("3"), page1.items.map { it.id })
        assertNull(page1.nextCursor)
        assertFalse(page1.hasMore)
    }

    @Test
    fun `multi-section RECENTLY_ADDED pagination merges in descending addedAt order across pages`() {
        val section1Movies =
            listOf(
                movieJson("10", "Newest A", addedAt = 500),
                movieJson("12", "Mid A", addedAt = 300),
            )
        val section3Movies =
            listOf(
                movieJson("11", "Second B", addedAt = 400),
                movieJson("13", "Oldest B", addedAt = 200),
            )
        mediaServer.dispatcher =
            slicedSectionsDispatcher(sections = mapOf("1" to section1Movies, "3" to section3Movies))

        val config = sampleConfig(listOf("1", "3"))

        val page0 = (client.fetchMoviesPage(config, MediaFilter.RECENTLY_ADDED, cursor = null, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("10", "11"), page0.items.map { it.id })
        assertEquals(4, page0.totalCount)
        assertTrue(page0.hasMore)

        val page1 =
            (client.fetchMoviesPage(config, MediaFilter.RECENTLY_ADDED, cursor = page0.nextCursor, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("12", "13"), page1.items.map { it.id })
        assertEquals(4, page1.totalCount)
        assertNull(page1.nextCursor)
        assertFalse(page1.hasMore)
    }

    @Test
    fun `multi-section FAVORITES pagination merges by audienceRating desc with communityRating tie-breaker`() {
        val section1Movies =
            listOf(
                movieJson("20", "Audience Top", audienceRating = 8.8, rating = 7.0),
                movieJson("22", "Critic High Only", audienceRating = null, rating = 9.5),
            )
        val section3Movies =
            listOf(
                movieJson("21", "Audience Mid", audienceRating = 7.5, rating = 6.0),
                movieJson("23", "Critic Low Only", audienceRating = null, rating = 6.2),
            )
        mediaServer.dispatcher =
            slicedSectionsDispatcher(sections = mapOf("1" to section1Movies, "3" to section3Movies))

        val config = sampleConfig(listOf("1", "3"))

        val page0 = (client.fetchMoviesPage(config, MediaFilter.FAVORITES, cursor = null, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("20", "21"), page0.items.map { it.id })
        assertTrue(page0.hasMore)

        val page1 =
            (client.fetchMoviesPage(config, MediaFilter.FAVORITES, cursor = page0.nextCursor, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("22", "23"), page1.items.map { it.id })
        assertNull(page1.nextCursor)
        assertFalse(page1.hasMore)
    }

    @Test
    fun `multi-section pagination recovers from partial transient section failure on later page`() {
        val section1Movies = listOf(movieJson("1", "Alpha"), movieJson("3", "Charlie"), movieJson("5", "Echo"))
        val section3Movies = listOf(movieJson("2", "Beta"), movieJson("4", "Delta"))
        var section3Attempts = 0

        mediaServer.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val sectionKey = extractSectionKey(request.target)
                    val start = extractQueryInt(request.target, "X-Plex-Container-Start") ?: 0
                    val size = extractQueryInt(request.target, "X-Plex-Container-Size") ?: 50
                    if (sectionKey == "3") {
                        section3Attempts++
                        if (section3Attempts == 1) {
                            return MockResponse.Builder().code(503).build()
                        }
                    }
                    val all = if (sectionKey == "1") section1Movies else section3Movies
                    val slice = all.drop(start).take(size)
                    return jsonResponse(containerJson(totalSize = all.size, offset = start, items = slice))
                }
            }

        val config = sampleConfig(listOf("1", "3"))

        val page0 = (client.fetchMoviesPage(config, MediaFilter.ALL, cursor = null, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("1", "3"), page0.items.map { it.id })
        assertNull(page0.totalCount)
        assertTrue(page0.hasMore)

        val page1 = (client.fetchMoviesPage(config, MediaFilter.ALL, cursor = page0.nextCursor, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("2", "4"), page1.items.map { it.id })
        assertEquals(5, page1.totalCount)
        assertTrue(page1.hasMore)

        val page2 = (client.fetchMoviesPage(config, MediaFilter.ALL, cursor = page1.nextCursor, limit = 2) as PlexResult.Success).value
        assertEquals(listOf("5"), page2.items.map { it.id })
        assertEquals(5, page2.totalCount)
        assertNull(page2.nextCursor)
        assertFalse(page2.hasMore)
    }

    @Test
    fun `multi-section pagination fails when all active sections fail transiently`() {
        mediaServer.enqueue(MockResponse.Builder().code(503).build())
        mediaServer.enqueue(MockResponse.Builder().code(500).build())

        val result = client.fetchMoviesPage(sampleConfig(listOf("1", "3")), limit = 2)

        assertEquals(PlexResult.Error(PlexFailure.Http(503)), result)
    }

    @Test
    fun `multi-section pagination fails immediately on Unauthorized and LocalNetworkRequired`() {
        mediaServer.enqueue(jsonResponse(containerJson(totalSize = 1, offset = 0, items = listOf(movieJson("1", "Alpha")))))
        mediaServer.enqueue(MockResponse.Builder().code(401).build())

        val unauthorized = client.fetchMoviesPage(sampleConfig(listOf("1", "3")), limit = 2)
        assertEquals(PlexResult.Error(PlexFailure.Unauthorized), unauthorized)

        val gatedClient =
            PlexClient(
                appVersion = TEST_APP_VERSION,
                localNetworkAllowed = { false },
                connectTimeoutMs = 500,
                readTimeoutMs = 500,
            )
        val lanConfig = sampleConfig(listOf("1", "3"), serverUrl = "http://192.168.1.50:32400")
        assertEquals(PlexResult.Error(PlexFailure.LocalNetworkRequired), gatedClient.fetchMoviesPage(lanConfig, limit = 2))
    }

    @Test
    fun `fetchMoviesPage rejects malformed cursor with empty terminal page without calling server`() {
        val config = sampleConfig(listOf("1", "3"))

        val result = client.fetchMoviesPage(config, cursor = "corrupt-cursor", limit = 2)

        val page = (result as PlexResult.Success).value
        assertTrue(page.items.isEmpty())
        assertNull(page.totalCount)
        assertNull(page.nextCursor)
        assertFalse(page.hasMore)
        assertEquals(0, mediaServer.requestCount)
    }

    private fun slicedSectionsDispatcher(
        sections: Map<String, List<String>>,
        recordedTargets: MutableList<String>? = null,
    ): Dispatcher =
        object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recordedTargets?.add(request.target)
                val sectionKey = extractSectionKey(request.target)
                val start = extractQueryInt(request.target, "X-Plex-Container-Start") ?: 0
                val size = extractQueryInt(request.target, "X-Plex-Container-Size") ?: 50
                val all = sections[sectionKey].orEmpty()
                val slice = all.drop(start).take(size)
                return jsonResponse(containerJson(totalSize = all.size, offset = start, items = slice))
            }
        }

    private fun extractSectionKey(target: String): String = target.substringAfter("/library/sections/").substringBefore("/all")

    private fun extractQueryInt(
        target: String,
        name: String,
    ): Int? {
        val query = target.substringAfter("?", missingDelimiterValue = "")
        val pair = query.split("&").firstOrNull { it.startsWith("$name=") } ?: return null
        return pair.substringAfter("=").toIntOrNull()
    }

    private fun containerJson(
        totalSize: Int?,
        offset: Int,
        items: List<String>,
    ): String {
        val totalField = if (totalSize != null) """"totalSize": $totalSize,""" else ""
        return """{"MediaContainer":{$totalField"size":${items.size},"offset":$offset,"Metadata":[${items.joinToString(",")}]}}"""
    }

    private fun movieJson(
        id: String,
        title: String,
        addedAt: Long = 1_700_000_000L,
        audienceRating: Double? = null,
        rating: Double? = null,
    ): String {
        val audienceField = if (audienceRating != null) ""","audienceRating":$audienceRating""" else ""
        val ratingField = if (rating != null) ""","rating":$rating""" else ""
        return """{"ratingKey":"$id","title":"$title","titleSort":"$title","addedAt":$addedAt$audienceField$ratingField}"""
    }

    private fun sampleConfig(
        movieSectionKeys: List<String>,
        serverUrl: String = serverBaseUrl,
    ): PlexServerConfig =
        PlexServerConfig(
            serverUrl = serverUrl,
            serverName = "Home Plex",
            machineIdentifier = "plex-machine-42",
            authToken = "plex-tok-99",
            clientIdentifier = TEST_CLIENT_ID,
            movieSectionKeys = movieSectionKeys,
        )

    private fun jsonResponse(body: String): MockResponse =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()

    private companion object {
        const val TEST_APP_VERSION = "2.1.0"
        const val TEST_CLIENT_ID = "northern-reel-test-client"
    }
}
