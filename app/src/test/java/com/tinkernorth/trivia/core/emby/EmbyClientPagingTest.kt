// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.emby

import com.tinkernorth.trivia.core.sources.MediaFilter
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EmbyClientPagingTest {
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
    fun `fetchMoviesPage sends StartIndex, Limit, and EnableTotalRecordCount query parameters and clamps bounds`() {
        server.enqueue(jsonResponse("""{"Items":[],"TotalRecordCount":0,"StartIndex":0}"""))
        client.fetchMoviesPage(sampleConfig(), startIndex = -5, limit = 0)
        val lowTarget = server.takeRequest().target
        assertTrue(lowTarget, lowTarget.contains("StartIndex=0"))
        assertTrue(lowTarget, lowTarget.contains("Limit=1"))
        assertTrue(lowTarget, lowTarget.contains("EnableTotalRecordCount=true"))

        server.enqueue(jsonResponse("""{"Items":[],"TotalRecordCount":0,"StartIndex":12}"""))
        client.fetchMoviesPage(sampleConfig(), startIndex = 12, limit = 9_999)
        val highTarget = server.takeRequest().target
        assertTrue(highTarget, highTarget.contains("StartIndex=12"))
        assertTrue(highTarget, highTarget.contains("Limit=${EmbyClient.MAX_MOVIES_LIMIT}"))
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
                    {"Id": "e-1", "Name": "Alpha", "ProductionYear": 2020},
                    {"Id": "e-2", "Name": "Beta", "ProductionYear": 2021}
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
                    {"Id": "e-3", "Name": "Gamma", "ProductionYear": 2022},
                    {"Id": "e-4", "Name": "Delta", "ProductionYear": 2023}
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
                    {"Id": "e-5", "Name": "Epsilon", "ProductionYear": 2024}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val page0 = (client.fetchMoviesPage(sampleConfig(), startIndex = 0, limit = 2) as EmbyResult.Success).value
        assertEquals(listOf("e-1", "e-2"), page0.items.map { it.id })
        assertEquals(5, page0.totalCount)
        assertEquals("2", page0.nextCursor)
        assertTrue(page0.hasMore)

        val page1 =
            (
                client.fetchMoviesPage(
                    sampleConfig(),
                    startIndex = checkNotNull(page0.nextCursor).toInt(),
                    limit = 2,
                ) as EmbyResult.Success
            ).value
        assertEquals(listOf("e-3", "e-4"), page1.items.map { it.id })
        assertEquals(5, page1.totalCount)
        assertEquals("4", page1.nextCursor)
        assertTrue(page1.hasMore)

        val page2 =
            (
                client.fetchMoviesPage(
                    sampleConfig(),
                    startIndex = checkNotNull(page1.nextCursor).toInt(),
                    limit = 2,
                ) as EmbyResult.Success
            ).value
        assertEquals(listOf("e-5"), page2.items.map { it.id })
        assertEquals(5, page2.totalCount)
        assertNull(page2.nextCursor)
        assertFalse(page2.hasMore)
    }

    @Test
    fun `fetchMoviesPage falls back to rawCount vs limit when TotalRecordCount is absent or negative`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "Items": [
                    {"Id": "e-1", "Name": "One"},
                    {"Id": "e-2", "Name": "Two"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            jsonResponse(
                """
                {
                  "TotalRecordCount": -2,
                  "Items": [
                    {"Id": "e-3", "Name": "Three"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val fullPage = (client.fetchMoviesPage(sampleConfig(), startIndex = 0, limit = 2) as EmbyResult.Success).value
        assertNull(fullPage.totalCount)
        assertEquals("2", fullPage.nextCursor)
        assertTrue(fullPage.hasMore)

        val shortPage = (client.fetchMoviesPage(sampleConfig(), startIndex = 2, limit = 2) as EmbyResult.Success).value
        assertNull(shortPage.totalCount)
        assertNull(shortPage.nextCursor)
        assertFalse(shortPage.hasMore)
    }

    @Test
    fun `fetchMoviesPage terminates cleanly on empty page even when TotalRecordCount exceeds startIndex`() {
        server.enqueue(jsonResponse("""{"TotalRecordCount":10,"StartIndex":2,"Items":[]}"""))

        val page = (client.fetchMoviesPage(sampleConfig(), startIndex = 2, limit = 2) as EmbyResult.Success).value

        assertTrue(page.items.isEmpty())
        assertEquals(10, page.totalCount)
        assertNull(page.nextCursor)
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
                    {"Id": "e-valid", "Name": "Valid Movie"},
                    {"Id": "", "Name": "Invalid Entry"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val page = (client.fetchMoviesPage(sampleConfig(), startIndex = 2, limit = 2) as EmbyResult.Success).value

        assertEquals(listOf("e-valid"), page.items.map { it.id })
        assertEquals("4", page.nextCursor)
        assertTrue(page.hasMore)
    }

    @Test
    fun `fetchMoviesPage preserves pagination across root path 404 fallback and search filters`() {
        server.enqueue(MockResponse.Builder().code(404).build())
        server.enqueue(
            jsonResponse(
                """
                {
                  "TotalRecordCount": 5,
                  "Items": [
                    {"Id": "e-root", "Name": "Dune", "ImageTags": {"Primary": "tag1"}}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val page =
            (
                client.fetchMoviesPage(
                    config = sampleConfig(),
                    filter = MediaFilter.FAVORITES,
                    searchQuery = "Dune",
                    startIndex = 2,
                    limit = 1,
                ) as EmbyResult.Success
            ).value

        assertEquals(listOf("e-root"), page.items.map { it.id })
        assertEquals("$baseUrl/Items/e-root/Images/Primary?fillWidth=480&quality=90&tag=tag1", page.items.single().primaryImageUrl)
        assertEquals(5, page.totalCount)
        assertEquals("3", page.nextCursor)
        assertTrue(page.hasMore)

        val firstTarget = server.takeRequest().target
        assertTrue(firstTarget, firstTarget.startsWith("/emby/Users/user-1/Items?"))
        val fallbackTarget = server.takeRequest().target
        assertTrue(fallbackTarget, fallbackTarget.startsWith("/Users/user-1/Items?"))
        assertTrue(fallbackTarget, fallbackTarget.contains("IsFavorite=true"))
        assertTrue(fallbackTarget, fallbackTarget.contains("SearchTerm=Dune"))
        assertTrue(fallbackTarget, fallbackTarget.contains("StartIndex=2"))
        assertTrue(fallbackTarget, fallbackTarget.contains("Limit=1"))
        assertTrue(fallbackTarget, fallbackTarget.contains("EnableTotalRecordCount=true"))
    }

    @Test
    fun `fetchMovies delegates to page zero with EnableTotalRecordCount`() {
        server.enqueue(jsonResponse("""{"TotalRecordCount":1,"Items":[{"Id":"e-1","Name":"First"}]}"""))

        val movies = (client.fetchMovies(sampleConfig(), limit = 40) as EmbyResult.Success).value

        assertEquals(listOf("e-1"), movies.map { it.id })
        val target = server.takeRequest().target
        assertTrue(target, target.contains("StartIndex=0"))
        assertTrue(target, target.contains("Limit=40"))
        assertTrue(target, target.contains("EnableTotalRecordCount=true"))
    }

    @Test
    fun `fetchMoviesPage terminates cleanly when nextStart would reach or exceed Int MAX_VALUE`() {
        server.enqueue(
            jsonResponse(
                """
                {
                  "Items": [
                    {"Id": "e-1", "Name": "One"},
                    {"Id": "e-2", "Name": "Two"}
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
                ) as EmbyResult.Success
            ).value

        assertEquals(listOf("e-1", "e-2"), page.items.map { it.id })
        assertFalse(page.hasMore)
        assertNull(page.nextCursor)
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
