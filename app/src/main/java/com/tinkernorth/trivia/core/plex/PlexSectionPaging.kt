// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.plex

import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MoviePage
import java.net.HttpURLConnection
import java.net.URLDecoder
import java.net.URLEncoder

internal data class PlexSectionState(
    val sectionKey: String,
    val offset: Int,
    val exhausted: Boolean,
    val totalSize: Int?,
)

internal data class PlexSectionFetchPage(
    val rawEntries: List<ParsedPlexMovie?>,
    val totalSize: Int?,
)

internal val EMPTY_PLEX_PAGE =
    MoviePage(
        items = emptyList(),
        totalCount = null,
        nextCursor = null,
        hasMore = false,
    )

internal fun encodePlexCursor(states: List<PlexSectionState>): String {
    val body =
        states.joinToString(CURSOR_ENTRY_SEPARATOR) { state ->
            val encodedKey = URLEncoder.encode(state.sectionKey, Charsets.UTF_8.name()).replace("+", "%20")
            val exhaustedFlag = if (state.exhausted) EXHAUSTED_TRUE else EXHAUSTED_FALSE
            val totalPart = state.totalSize?.toString().orEmpty()
            "$encodedKey$CURSOR_FIELD_SEPARATOR${state.offset}$CURSOR_FIELD_SEPARATOR$exhaustedFlag$CURSOR_FIELD_SEPARATOR$totalPart"
        }
    return "$CURSOR_PREFIX$body"
}

internal fun decodePlexCursor(cursor: String): List<PlexSectionState>? {
    val body = cursor.removePrefix(CURSOR_PREFIX)
    if (!cursor.startsWith(CURSOR_PREFIX) || body.isEmpty()) return null
    val rawEntries = body.split(CURSOR_ENTRY_SEPARATOR)
    val states = ArrayList<PlexSectionState>(rawEntries.size)
    val seenKeys = HashSet<String>(rawEntries.size)
    for (entry in rawEntries) {
        val parsed = parseSectionCursorEntry(entry) ?: return null
        if (!seenKeys.add(parsed.sectionKey)) return null
        states.add(parsed)
    }
    return states
}

internal fun resolvePlexSectionStates(
    sectionKeys: List<String>,
    cursor: String?,
): List<PlexSectionState>? {
    if (sectionKeys.isEmpty()) return null
    if (cursor == null) {
        return sectionKeys.map { key ->
            PlexSectionState(sectionKey = key, offset = 0, exhausted = false, totalSize = null)
        }
    }
    val decoded = decodePlexCursor(cursor) ?: return null
    val byKey = decoded.associateBy { it.sectionKey }
    if (byKey.size != sectionKeys.size || !sectionKeys.all { it in byKey }) return null
    return sectionKeys.mapNotNull { byKey[it] }
}

internal fun fetchPlexMoviesPage(
    sectionKeys: List<String>,
    filter: MediaFilter,
    cursor: String?,
    limit: Int,
    fetchSection: (sectionKey: String, offset: Int, limit: Int) -> PlexResult<PlexSectionFetchPage>,
): PlexResult<MoviePage> {
    if (sectionKeys.isEmpty()) return PlexResult.Error(PlexFailure.NoMovieLibraries)
    val states = resolvePlexSectionStates(sectionKeys, cursor) ?: return PlexResult.Success(EMPTY_PLEX_PAGE)
    val safeLimit = limit.coerceAtLeast(1)
    return if (states.size == 1) {
        fetchSingleSectionPage(states.single(), safeLimit, fetchSection)
    } else {
        PlexMultiSectionMerger(states, filter, safeLimit, isFirstPage = cursor == null).execute(fetchSection)
    }
}

private fun fetchSingleSectionPage(
    state: PlexSectionState,
    limit: Int,
    fetchSection: (sectionKey: String, offset: Int, limit: Int) -> PlexResult<PlexSectionFetchPage>,
): PlexResult<MoviePage> {
    if (state.exhausted) {
        return PlexResult.Success(
            MoviePage(
                items = emptyList(),
                totalCount = state.totalSize,
                nextCursor = null,
                hasMore = false,
            ),
        )
    }
    return when (val result = fetchSection(state.sectionKey, state.offset, limit)) {
        is PlexResult.Error -> result
        is PlexResult.Success -> {
            val page = result.value
            val rawCount = page.rawEntries.size
            val items = page.rawEntries.mapNotNull { it?.movie }.distinctBy { it.id }
            val total = page.totalSize ?: state.totalSize
            val nextOffsetLong = state.offset.toLong() + rawCount.toLong()
            val cappedNextOffset = nextOffsetLong.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val exhausted =
                rawCount == 0 ||
                    nextOffsetLong >= Int.MAX_VALUE.toLong() ||
                    (total != null && nextOffsetLong >= total.toLong()) ||
                    (total == null && rawCount < limit)
            val nextState =
                PlexSectionState(
                    sectionKey = state.sectionKey,
                    offset = cappedNextOffset,
                    exhausted = exhausted,
                    totalSize = total,
                )
            PlexResult.Success(
                MoviePage(
                    items = items,
                    totalCount = total,
                    nextCursor = if (!exhausted) encodePlexCursor(listOf(nextState)) else null,
                    hasMore = !exhausted,
                ),
            )
        }
    }
}

private fun parseSectionCursorEntry(raw: String): PlexSectionState? {
    val parts = raw.split(CURSOR_FIELD_SEPARATOR)
    if (parts.size != CURSOR_FIELD_COUNT) return null
    val rawKey = parts[0]
    val key =
        if (rawKey.isEmpty()) {
            null
        } else {
            try {
                URLDecoder.decode(rawKey, Charsets.UTF_8.name()).takeIf { it.isNotEmpty() }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    val offset = parts[1].takeIf { it.isNotEmpty() && it.all { ch -> ch in '0'..'9' } }?.toIntOrNull()
    val exhausted =
        when (parts[2]) {
            EXHAUSTED_FALSE -> false
            EXHAUSTED_TRUE -> true
            else -> null
        }
    val totalRaw = parts[3]
    val parsedTotal = totalRaw.takeIf { it.isNotEmpty() && it.all { ch -> ch in '0'..'9' } }?.toIntOrNull()
    val totalValid = totalRaw.isEmpty() || parsedTotal != null
    if (key == null || offset == null || exhausted == null || !totalValid) return null
    return PlexSectionState(
        sectionKey = key,
        offset = offset,
        exhausted = exhausted,
        totalSize = parsedTotal,
    )
}

private fun plexMovieComparator(filter: MediaFilter): Comparator<ParsedPlexMovie> =
    when (filter) {
        MediaFilter.ALL,
        MediaFilter.UNWATCHED,
        -> compareBy<ParsedPlexMovie> { it.sortTitle.lowercase() }.thenBy { it.movie.id }
        MediaFilter.RECENTLY_ADDED ->
            compareByDescending<ParsedPlexMovie> { it.addedAt }.thenBy { it.movie.id }
        MediaFilter.FAVORITES ->
            compareByDescending<ParsedPlexMovie> { it.audienceRating ?: Double.NEGATIVE_INFINITY }
                .thenByDescending { it.movie.communityRating ?: Double.NEGATIVE_INFINITY }
                .thenBy { it.movie.id }
    }

private data class FetchedPlexSection(
    val rawEntries: List<ParsedPlexMovie?>,
    val totalSize: Int?,
    val returnedEnd: Boolean,
)

private data class SelectedCandidate(
    val sectionIndex: Int,
    val entry: ParsedPlexMovie,
)

private class PlexMultiSectionMerger(
    private val prevStates: List<PlexSectionState>,
    filter: MediaFilter,
    private val limit: Int,
    private val isFirstPage: Boolean,
) {
    private val comparator = plexMovieComparator(filter)
    private val fetchedByIndex = arrayOfNulls<FetchedPlexSection>(prevStates.size)
    private val positions = IntArray(prevStates.size)
    private val seenIds = HashSet<String>()

    fun execute(fetchSection: (sectionKey: String, offset: Int, limit: Int) -> PlexResult<PlexSectionFetchPage>): PlexResult<MoviePage> {
        if (prevStates.all { it.exhausted }) {
            return PlexResult.Success(
                MoviePage(
                    items = emptyList(),
                    totalCount = computeTotalCount(prevStates),
                    nextCursor = null,
                    hasMore = false,
                ),
            )
        }
        val failure = fetchActiveSections(fetchSection)
        if (failure != null) return failure
        val emitted = mergeEntries()
        val nextStates = buildNextStates()
        val orderedItems = emitted.sortedWith(comparator).map { it.movie }
        val totalCount = computeTotalCount(nextStates)
        val progressed = orderedItems.isNotEmpty() || nextStates != prevStates
        val hasMore = progressed && nextStates.any { !it.exhausted }
        return PlexResult.Success(
            MoviePage(
                items = orderedItems,
                totalCount = totalCount,
                nextCursor = if (hasMore) encodePlexCursor(nextStates) else null,
                hasMore = hasMore,
            ),
        )
    }

    private fun fetchActiveSections(
        fetchSection: (sectionKey: String, offset: Int, limit: Int) -> PlexResult<PlexSectionFetchPage>,
    ): PlexResult.Error? {
        var succeededCount = 0
        var firstError: PlexResult.Error? = null
        var notFoundError: PlexResult.Error? = null
        for (index in prevStates.indices) {
            val state = prevStates[index]
            if (state.exhausted) continue
            when (val result = fetchSection(state.sectionKey, state.offset, limit)) {
                is PlexResult.Success -> {
                    fetchedByIndex[index] = buildFetchedSection(state, result.value)
                    succeededCount++
                }
                is PlexResult.Error -> {
                    if (isFatalFailure(result.failure)) return result
                    if (notFoundError == null && isStaleSectionNotFound(result.failure)) {
                        notFoundError = result
                    }
                    if (firstError == null) firstError = result
                }
            }
        }
        return when {
            notFoundError != null -> notFoundError
            succeededCount == 0 -> firstError ?: PlexResult.Error(PlexFailure.NoMovieLibraries)
            else -> null
        }
    }

    private fun buildFetchedSection(
        state: PlexSectionState,
        page: PlexSectionFetchPage,
    ): FetchedPlexSection {
        val rawCount = page.rawEntries.size
        val total = page.totalSize ?: state.totalSize
        val fetchedEndLong = state.offset.toLong() + rawCount.toLong()
        val returnedEnd =
            rawCount == 0 ||
                fetchedEndLong >= Int.MAX_VALUE.toLong() ||
                (total != null && fetchedEndLong >= total.toLong()) ||
                (total == null && rawCount < limit)
        return FetchedPlexSection(
            rawEntries = page.rawEntries,
            totalSize = total,
            returnedEnd = returnedEnd,
        )
    }

    private fun mergeEntries(): List<ParsedPlexMovie> {
        val emitted = ArrayList<ParsedPlexMovie>(limit)
        while (emitted.size < limit) {
            val selected = selectNextCandidate() ?: break
            positions[selected.sectionIndex]++
            seenIds.add(selected.entry.movie.id)
            emitted.add(selected.entry)
        }
        for (index in fetchedByIndex.indices) {
            if (fetchedByIndex[index] != null) {
                nextAvailableEntry(index)
            }
        }
        return emitted
    }

    private fun selectNextCandidate(): SelectedCandidate? {
        var best: SelectedCandidate? = null
        for (index in fetchedByIndex.indices) {
            if (fetchedByIndex[index] == null) continue
            val candidate = nextAvailableEntry(index) ?: continue
            if (best == null || comparator.compare(candidate, best.entry) < 0) {
                best = SelectedCandidate(sectionIndex = index, entry = candidate)
            }
        }
        return best
    }

    private fun nextAvailableEntry(sectionIndex: Int): ParsedPlexMovie? {
        val entries = fetchedByIndex[sectionIndex]?.rawEntries ?: return null
        while (positions[sectionIndex] < entries.size) {
            val entry = entries[positions[sectionIndex]]
            if (entry != null && entry.movie.id !in seenIds) return entry
            positions[sectionIndex]++
        }
        return null
    }

    private fun buildNextStates(): List<PlexSectionState> =
        prevStates.mapIndexed { index, prev ->
            val fetched = fetchedByIndex[index]
            if (fetched == null) {
                prev
            } else {
                val consumed = positions[index]
                val nextOffsetLong = prev.offset.toLong() + consumed.toLong()
                val cappedNextOffset = nextOffsetLong.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val exhausted =
                    nextOffsetLong >= Int.MAX_VALUE.toLong() ||
                        (consumed >= fetched.rawEntries.size && fetched.returnedEnd)
                PlexSectionState(
                    sectionKey = prev.sectionKey,
                    offset = cappedNextOffset,
                    exhausted = exhausted,
                    totalSize = fetched.totalSize,
                )
            }
        }

    private fun computeTotalCount(states: List<PlexSectionState>): Int? {
        if (states.isEmpty() || states.any { it.totalSize == null }) return null
        var sum = 0L
        for (state in states) {
            sum += (state.totalSize ?: 0).toLong()
            if (sum >= Int.MAX_VALUE.toLong()) return Int.MAX_VALUE
        }
        return sum.toInt()
    }

    private fun isFatalFailure(failure: PlexFailure): Boolean =
        failure == PlexFailure.Unauthorized || failure == PlexFailure.LocalNetworkRequired

    private fun isStaleSectionNotFound(failure: PlexFailure): Boolean =
        isFirstPage && failure == PlexFailure.Http(HttpURLConnection.HTTP_NOT_FOUND)
}

private const val CURSOR_PREFIX = "v1|"
private const val CURSOR_ENTRY_SEPARATOR = ";"
private const val CURSOR_FIELD_SEPARATOR = ":"
private const val CURSOR_FIELD_COUNT = 4
private const val EXHAUSTED_FALSE = "0"
private const val EXHAUSTED_TRUE = "1"
