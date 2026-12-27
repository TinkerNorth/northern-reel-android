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

class JellyfinClientPagingTest {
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

    @Test
    fun `fetchMoviesPage sends StartIndex, Limit, and EnableTotalRecordCount query parameters and clamps bounds`() {
        server.enqueue(jsonResponse("""{"Items":[],"TotalRecordCount":0,"StartIndex":0}"""))
        client.fetchMoviesPage(sampleConfig(), startIndex = -10, limit = 0)
        val lowTarget = server.takeRequest().target
        assertTrue(lowTarget, lowTarget.contains("StartIndex=0"))
        assertTrue(lowTarget, lowTarget.contains("Limit=1"))
        assertTrue(lowTarget, lowTarget.contains("EnableTotalRecordCount=true"))

        server.enqueue(jsonResponse("""{"Items":[],"TotalRecordCount":0,"StartIndex":25}"""))
        client.fetchMoviesPage(sampleConfig(), startIndex = 25, limit = 9_999)
        val highTarget = server.takeRequest().target
        assertTrue(highTarget, highTarget.contains("StartIndex=25"))
        assertTrue(highTarget, highTarget.contains("Limit=${JellyfinClient.MAX_MOVIES_LIMIT}"))
        assertTrue(highTarget, highTarget.contains("EnableTotalRecordCount=true"))
    }

    @Test
    fun `fetchMoviesPage walks multi-page library using TotalRecordCount until final page`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "TotalRecordCount": 5,
                  "StartIndex": 0,
                  "Items": [
                    {"Id": "m-1", "Name": "Alpha", "ProductionYear": 2020},
                    {"Id": "m-2", "Name": "Beta", "ProductionYear": 2021}
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            jsonResponse(
                """
                {
                  "TotalRecordCount": 5,
                  "StartIndex": 2,
                  "Items": [
                    {"Id": "m-3", "Name": "Gamma", "ProductionYear": 2022},
                    {"Id": "m-4", "Name": "Delta", "ProductionYear": 2023}
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            jsonResponse(
                """
                {
                  "TotalRecordCount": 5,
                  "StartIndex": 4,
                  "Items": [
                    {"Id": "m-5", "Name": "Epsilon", "ProductionYear": 2024}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val page0 = (client.fetchMoviesPage(sampleConfig(), startIndex = 0, limit = 2) as JellyfinResult.Success).value
        assertEquals(listOf("m-1", "m-2"), page0.movies.map { it.id })
        assertEquals(5, page0.totalRecordCount)
        assertEquals(2, page0.nextStartIndex)
        assertTrue(page0.hasMore)

        val page1 =
            (
                client.fetchMoviesPage(
                    sampleConfig(),
                    startIndex = checkNotNull(page0.nextStartIndex),
                    limit = 2,
                ) as JellyfinResult.Success
            ).value
        assertEquals(listOf("m-3", "m-4"), page1.movies.map { it.id })
        assertEquals(5, page1.totalRecordCount)
        assertEquals(4, page1.nextStartIndex)
        assertTrue(page1.hasMore)

        val page2 =
            (
                client.fetchMoviesPage(
                    sampleConfig(),
                    startIndex = checkNotNull(page1.nextStartIndex),
                    limit = 2,
                ) as JellyfinResult.Success
            ).value
        assertEquals(listOf("m-5"), page2.movies.map { it.id })
        assertEquals(5, page2.totalRecordCount)
        assertNull(page2.nextStartIndex)
        assertFalse(page2.hasMore)

        assertTrue(server.takeRequest().target.contains("StartIndex=0"))
        assertTrue(server.takeRequest().target.contains("StartIndex=2"))
        assertTrue(server.takeRequest().target.contains("StartIndex=4"))
    }

    @Test
    fun `fetchMoviesPage falls back to rawCount vs limit when TotalRecordCount is absent or negative`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "Items": [
                    {"Id": "m-1", "Name": "One"},
                    {"Id": "m-2", "Name": "Two"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            jsonResponse(
                """
                {
                  "TotalRecordCount": -1,
                  "Items": [
                    {"Id": "m-3", "Name": "Three"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val fullPage = (client.fetchMoviesPage(sampleConfig(), startIndex = 0, limit = 2) as JellyfinResult.Success).value
        assertNull(fullPage.totalRecordCount)
        assertEquals(2, fullPage.nextStartIndex)
        assertTrue(fullPage.hasMore)

        val shortPage = (client.fetchMoviesPage(sampleConfig(), startIndex = 2, limit = 2) as JellyfinResult.Success).value
        assertNull(shortPage.totalRecordCount)
        assertNull(shortPage.nextStartIndex)
        assertFalse(shortPage.hasMore)
    }

    @Test
    fun `fetchMoviesPage terminates cleanly on empty page even when TotalRecordCount exceeds startIndex`() {
        server.enqueue(jsonResponse("""{"TotalRecordCount":10,"StartIndex":2,"Items":[]}"""))

        val page = (client.fetchMoviesPage(sampleConfig(), startIndex = 2, limit = 2) as JellyfinResult.Success).value

        assertTrue(page.movies.isEmpty())
        assertEquals(10, page.totalRecordCount)
        assertNull(page.nextStartIndex)
        assertFalse(page.hasMore)
    }

    @Test
    fun `fetchMoviesPage advances raw offset past unparseable items and ignores echoed StartIndex`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "TotalRecordCount": 6,
                  "StartIndex": 0,
                  "Items": [
                    {"Id": "m-valid", "Name": "Valid Movie"},
                    {"Id": "", "Name": "Broken Entry"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            jsonResponse(
                """
                {
                  "TotalRecordCount": 6,
                  "StartIndex": 0,
                  "Items": [
                    {"Id": null, "Name": "Corrupt One"},
                    {"Id": "m-no-title", "Name": ""}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val mixedPage = (client.fetchMoviesPage(sampleConfig(), startIndex = 2, limit = 2) as JellyfinResult.Success).value
        assertEquals(listOf("m-valid"), mixedPage.movies.map { it.id })
        assertEquals(4, mixedPage.nextStartIndex)
        assertTrue(mixedPage.hasMore)

        val allInvalidPage = (client.fetchMoviesPage(sampleConfig(), startIndex = 4, limit = 2) as JellyfinResult.Success).value
        assertTrue(allInvalidPage.movies.isEmpty())
        assertNull(allInvalidPage.nextStartIndex)
        assertFalse(allInvalidPage.hasMore)
    }

    @Test
    fun `fetchMoviesPage combines filter and searchTerm with pagination parameters`() {
        server.enqueue(jsonResponse("""{"TotalRecordCount":1,"Items":[{"Id":"m-9","Name":"Star Trek"}]}"""))

        val result =
            client.fetchMoviesPage(
                config = sampleConfig(),
                filter = JellyfinMovieFilter.FAVORITES,
                searchTerm = "Star Trek",
                startIndex = 10,
                limit = 25,
            )

        assertTrue(result is JellyfinResult.Success)
        val target = server.takeRequest().target
        assertTrue(target, target.contains("IsFavorite=true"))
        assertTrue(target, target.contains("SearchTerm=Star%20Trek"))
        assertTrue(target, target.contains("StartIndex=10"))
        assertTrue(target, target.contains("Limit=25"))
        assertTrue(target, target.contains("EnableTotalRecordCount=true"))
    }

    @Test
    fun `fetchMovies delegates to page zero with EnableTotalRecordCount`() {
        server.enqueue(jsonResponse("""{"TotalRecordCount":1,"Items":[{"Id":"m-1","Name":"First"}]}"""))

        val movies = (client.fetchMovies(sampleConfig(), limit = 40) as JellyfinResult.Success).value

        assertEquals(listOf("m-1"), movies.map { it.id })
        val target = server.takeRequest().target
        assertTrue(target, target.contains("StartIndex=0"))
        assertTrue(target, target.contains("Limit=40"))
        assertTrue(target, target.contains("EnableTotalRecordCount=true"))
    }

    @Test
    fun `fetchMoviesPage terminates cleanly when nextStartIndex would reach or exceed Int MAX_VALUE`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "Items": [
                    {"Id": "m-1", "Name": "One"},
                    {"Id": "m-2", "Name": "Two"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val page =
            (
                client.fetchMoviesPage(
                    config = sampleConfig(),
                    startIndex = Int.MAX_VALUE - 1,
                    limit = 2,
                ) as JellyfinResult.Success
            ).value

        assertEquals(listOf("m-1", "m-2"), page.movies.map { it.id })
        assertFalse(page.hasMore)
        assertNull(page.nextStartIndex)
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
