// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.plex

import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceMovie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexSectionPagingTest {
    @Test
    fun `cursor codec round-trips section keys containing delimiters, offsets, exhausted flags, and optional totals`() {
        val original =
            listOf(
                PlexSectionState(sectionKey = "sec:1;a|b+c 4k", offset = 25, exhausted = false, totalSize = 120),
                PlexSectionState(sectionKey = "3", offset = 10, exhausted = true, totalSize = null),
            )

        val encoded = encodePlexCursor(original)

        assertTrue(encoded, encoded.startsWith("v1|"))
        assertEquals(original, decodePlexCursor(encoded))
        assertEquals(
            original,
            resolvePlexSectionStates(
                sectionKeys = listOf("sec:1;a|b+c 4k", "3"),
                cursor = encoded,
            ),
        )
    }

    @Test
    fun `cursor codec rejects malformed versions, fields, numbers, flags, duplicates, and mismatched sections`() {
        val invalidCursors =
            listOf(
                "",
                "v2|1:0:0:",
                "v1|",
                "v1|1:0:0",
                "v1|1:0:0:10:extra",
                "v1|:0:0:",
                "v1|1:-1:0:",
                "v1|1:abc:0:",
                "v1|1:0:2:",
                "v1|1:0:true:",
                "v1|1:0:0:-5",
                "v1|1:0:0:xyz",
                "v1|1:0:0:;1:2:0:",
                "v1|%ZZ:0:0:",
            )

        for (bad in invalidCursors) {
            assertNull("Expected null for cursor '$bad'", decodePlexCursor(bad))
        }

        val validSingleCursor = encodePlexCursor(listOf(PlexSectionState("1", offset = 5, exhausted = false, totalSize = 10)))
        assertNull(resolvePlexSectionStates(sectionKeys = listOf("1", "3"), cursor = validSingleCursor))
        assertNull(resolvePlexSectionStates(sectionKeys = listOf("2"), cursor = validSingleCursor))
    }

    @Test
    fun `fetchPlexMoviesPage returns empty terminal page when all sections in cursor are already exhausted`() {
        val exhaustedCursor =
            encodePlexCursor(
                listOf(
                    PlexSectionState("1", offset = 4, exhausted = true, totalSize = 4),
                    PlexSectionState("3", offset = 6, exhausted = true, totalSize = 6),
                ),
            )
        var fetchCalls = 0

        val result =
            fetchPlexMoviesPage(
                sectionKeys = listOf("1", "3"),
                filter = MediaFilter.ALL,
                cursor = exhaustedCursor,
                limit = 10,
                fetchSection = { _, _, _ ->
                    fetchCalls++
                    PlexResult.Success(PlexSectionFetchPage(emptyList(), totalSize = 0))
                },
            )

        val page = (result as PlexResult.Success).value
        assertEquals(0, fetchCalls)
        assertTrue(page.items.isEmpty())
        assertEquals(10, page.totalCount)
        assertNull(page.nextCursor)
        assertFalse(page.hasMore)
    }

    @Test
    fun `fetchPlexMoviesPage returns empty terminal page when single section in cursor is already exhausted`() {
        val exhaustedCursor = encodePlexCursor(listOf(PlexSectionState("1", offset = 5, exhausted = true, totalSize = 5)))
        var fetchCalls = 0

        val result =
            fetchPlexMoviesPage(
                sectionKeys = listOf("1"),
                filter = MediaFilter.ALL,
                cursor = exhaustedCursor,
                limit = 10,
                fetchSection = { _, _, _ ->
                    fetchCalls++
                    PlexResult.Success(PlexSectionFetchPage(emptyList(), totalSize = 5))
                },
            )

        val page = (result as PlexResult.Success).value
        assertEquals(0, fetchCalls)
        assertTrue(page.items.isEmpty())
        assertEquals(5, page.totalCount)
        assertNull(page.nextCursor)
        assertFalse(page.hasMore)
    }

    @Test
    fun `fetchPlexMoviesPage advances past unparseable entries even when sibling section fails transiently`() {
        val initialCursor =
            encodePlexCursor(
                listOf(
                    PlexSectionState("1", offset = 0, exhausted = false, totalSize = 10),
                    PlexSectionState("3", offset = 0, exhausted = false, totalSize = 10),
                ),
            )

        val result =
            fetchPlexMoviesPage(
                sectionKeys = listOf("1", "3"),
                filter = MediaFilter.ALL,
                cursor = initialCursor,
                limit = 2,
                fetchSection = { key, _, _ ->
                    if (key == "1") {
                        PlexResult.Success(PlexSectionFetchPage(listOf(null, null), totalSize = 10))
                    } else {
                        PlexResult.Error(PlexFailure.Http(503))
                    }
                },
            )

        val page = (result as PlexResult.Success).value
        assertTrue(page.items.isEmpty())
        assertTrue(page.hasMore)
        val decoded = checkNotNull(decodePlexCursor(checkNotNull(page.nextCursor)))
        assertEquals(2, decoded.first { it.sectionKey == "1" }.offset)
        assertEquals(0, decoded.first { it.sectionKey == "3" }.offset)
    }

    @Test
    fun `fetchPlexMoviesPage guards offset and totalCount additions against Int overflow`() {
        val nearMaxSingleCursor =
            encodePlexCursor(listOf(PlexSectionState("1", offset = Int.MAX_VALUE - 1, exhausted = false, totalSize = null)))
        val singleResult =
            fetchPlexMoviesPage(
                sectionKeys = listOf("1"),
                filter = MediaFilter.ALL,
                cursor = nearMaxSingleCursor,
                limit = 2,
                fetchSection = { _, _, _ ->
                    PlexResult.Success(
                        PlexSectionFetchPage(
                            rawEntries = listOf(parsedMovie("m1", "Alpha"), parsedMovie("m2", "Beta")),
                            totalSize = null,
                        ),
                    )
                },
            )
        val singlePage = (singleResult as PlexResult.Success).value
        assertEquals(listOf("m1", "m2"), singlePage.items.map { it.id })
        assertFalse(singlePage.hasMore)
        assertNull(singlePage.nextCursor)

        val nearMaxMultiCursor =
            encodePlexCursor(
                listOf(
                    PlexSectionState("1", offset = Int.MAX_VALUE - 1, exhausted = false, totalSize = null),
                    PlexSectionState("3", offset = Int.MAX_VALUE - 1, exhausted = false, totalSize = null),
                ),
            )
        val multiResult =
            fetchPlexMoviesPage(
                sectionKeys = listOf("1", "3"),
                filter = MediaFilter.ALL,
                cursor = nearMaxMultiCursor,
                limit = 2,
                fetchSection = { key, _, _ ->
                    if (key == "1") {
                        PlexResult.Success(
                            PlexSectionFetchPage(
                                rawEntries = listOf(parsedMovie("a1", "Alpha")),
                                totalSize = 1_500_000_000,
                            ),
                        )
                    } else {
                        PlexResult.Success(
                            PlexSectionFetchPage(
                                rawEntries = listOf(parsedMovie("b1", "Beta")),
                                totalSize = 1_500_000_000,
                            ),
                        )
                    }
                },
            )
        val multiPage = (multiResult as PlexResult.Success).value
        assertEquals(listOf("a1", "b1"), multiPage.items.map { it.id })
        assertEquals(Int.MAX_VALUE, multiPage.totalCount)
        assertFalse(multiPage.hasMore)
        assertNull(multiPage.nextCursor)
    }

    private fun parsedMovie(
        id: String,
        title: String,
    ): ParsedPlexMovie =
        ParsedPlexMovie(
            movie =
                SourceMovie(
                    id = id,
                    sourceKind = MediaSourceKind.PLEX,
                    name = title,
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
                ),
            sortTitle = title,
            addedAt = 1_700_000_000L,
            audienceRating = null,
        )
}
