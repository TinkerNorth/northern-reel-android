// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.speech.RecognizerIntent
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourcePageError
import com.tinkernorth.trivia.core.sources.SourceRail
import com.tinkernorth.trivia.core.sources.SourceRailContent
import com.tinkernorth.trivia.core.sources.SourceSummary
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryUiLogicTest {
    @Test
    fun `orderRails sorts connected sources strictly by HUB_SOURCE_ORDER`() {
        val unsorted =
            listOf(
                rail(MediaSourceKind.STREMIO),
                rail(MediaSourceKind.EMBY),
                rail(MediaSourceKind.LOCAL_MEDIA),
                rail(MediaSourceKind.PLEX),
                rail(MediaSourceKind.KODI),
                rail(MediaSourceKind.JELLYFIN),
            )

        val orderedKinds = orderRails(unsorted).map { it.kind }

        assertEquals(
            listOf(
                MediaSourceKind.JELLYFIN,
                MediaSourceKind.PLEX,
                MediaSourceKind.EMBY,
                MediaSourceKind.KODI,
                MediaSourceKind.LOCAL_MEDIA,
                MediaSourceKind.STREMIO,
            ),
            orderedKinds,
        )
    }

    @Test
    fun `resolveFocusedMovie matches exact source and id when mode matches`() {
        val m1 = movie("m1", MediaSourceKind.JELLYFIN, "Dune")
        val m2 = movie("m2", MediaSourceKind.PLEX, "Arrival")
        val m3 = movie("m3", MediaSourceKind.PLEX, "Blade Runner")
        val rails =
            listOf(
                rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Ready(listOf(m1))),
                rail(MediaSourceKind.PLEX, content = SourceRailContent.Ready(listOf(m2, m3))),
            )

        val resolved =
            resolveFocusedMovie(
                rails = rails,
                focusedRef = FocusedMovieRef(MediaSourceKind.PLEX, "m3", inSearch = false),
                inSearch = false,
            )

        assertEquals(m3, resolved)
    }

    @Test
    fun `resolveFocusedMovie falls back to first movie in first ready non-empty rail`() {
        val m2 = movie("m2", MediaSourceKind.PLEX, "Arrival")
        val rails =
            listOf(
                rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Loading),
                rail(MediaSourceKind.EMBY, content = SourceRailContent.Ready(emptyList())),
                rail(MediaSourceKind.PLEX, content = SourceRailContent.Ready(listOf(m2))),
            )

        val mismatchedMode =
            resolveFocusedMovie(
                rails = rails,
                focusedRef = FocusedMovieRef(MediaSourceKind.PLEX, "m2", inSearch = true),
                inSearch = false,
            )
        val missingId =
            resolveFocusedMovie(
                rails = rails,
                focusedRef = FocusedMovieRef(MediaSourceKind.PLEX, "gone", inSearch = false),
                inSearch = false,
            )

        assertEquals(m2, mismatchedMode)
        assertEquals(m2, missingId)
    }

    @Test
    fun `resolveFocusedMovie returns null when no rail has loaded movies`() {
        val rails =
            listOf(
                rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Loading),
                rail(MediaSourceKind.PLEX, content = SourceRailContent.Failed("Offline")),
            )

        assertNull(resolveFocusedMovie(rails, focusedRef = null, inSearch = false))
    }

    @Test
    fun `summarizeTopBarLibraries returns Empty for zero sources`() {
        val summary = summarizeTopBarLibraries(emptyList(), emptyList(), emptyList())

        assertEquals(TopBarLibrarySummary.Empty, summary)
    }

    @Test
    fun `summarizeTopBarLibraries reflects single source tone from browse and search rails`() {
        val jf = summary(MediaSourceKind.JELLYFIN, serverName = "Living Room")

        assertEquals(
            TopBarLibrarySummary.Single(jf, SummaryTone.Success),
            summarizeTopBarLibraries(
                connectedSources = listOf(jf),
                browseRails = listOf(rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Loading)),
                searchRails = emptyList(),
            ),
        )
        assertEquals(
            TopBarLibrarySummary.Single(jf, SummaryTone.Warning),
            summarizeTopBarLibraries(
                connectedSources = listOf(jf),
                browseRails =
                    listOf(
                        rail(
                            MediaSourceKind.JELLYFIN,
                            content = SourceRailContent.Failed("Allow", SourceLoadFailureReason.LocalNetworkRequired),
                        ),
                    ),
                searchRails = emptyList(),
            ),
        )
        assertEquals(
            TopBarLibrarySummary.Single(jf, SummaryTone.Error),
            summarizeTopBarLibraries(
                connectedSources = listOf(jf),
                browseRails = listOf(rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Ready(emptyList()))),
                searchRails =
                    listOf(
                        rail(
                            MediaSourceKind.JELLYFIN,
                            content = SourceRailContent.Failed("Expired", SourceLoadFailureReason.Unauthorized),
                        ),
                    ),
            ),
        )
    }

    @Test
    fun `summarizeTopBarLibraries classifies multi-source trouble states cleanly`() {
        val sources =
            listOf(
                summary(MediaSourceKind.JELLYFIN),
                summary(MediaSourceKind.PLEX),
                summary(MediaSourceKind.LOCAL_MEDIA),
            )

        assertEquals(
            TopBarLibrarySummary.Multiple(3, LibraryTroubleKind.None, SummaryTone.Success),
            summarizeTopBarLibraries(
                connectedSources = sources,
                browseRails =
                    listOf(
                        rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Ready(emptyList())),
                        rail(MediaSourceKind.PLEX, content = SourceRailContent.Loading),
                    ),
                searchRails = emptyList(),
            ),
        )

        assertEquals(
            TopBarLibrarySummary.Multiple(3, LibraryTroubleKind.AccessNeeded, SummaryTone.Warning),
            summarizeTopBarLibraries(
                connectedSources = sources,
                browseRails =
                    listOf(
                        rail(
                            MediaSourceKind.JELLYFIN,
                            content = SourceRailContent.Failed("LAN", SourceLoadFailureReason.LocalNetworkRequired),
                        ),
                        rail(
                            MediaSourceKind.LOCAL_MEDIA,
                            content = SourceRailContent.Failed("Storage", SourceLoadFailureReason.StoragePermissionRequired),
                        ),
                    ),
                searchRails = emptyList(),
            ),
        )

        assertEquals(
            TopBarLibrarySummary.Multiple(3, LibraryTroubleKind.SignInNeeded, SummaryTone.Error),
            summarizeTopBarLibraries(
                connectedSources = sources,
                browseRails =
                    listOf(
                        rail(
                            MediaSourceKind.PLEX,
                            content = SourceRailContent.Failed("401", SourceLoadFailureReason.Unauthorized),
                        ),
                    ),
                searchRails = emptyList(),
            ),
        )

        assertEquals(
            TopBarLibrarySummary.Multiple(3, LibraryTroubleKind.Offline, SummaryTone.Error),
            summarizeTopBarLibraries(
                connectedSources = sources,
                browseRails =
                    listOf(
                        rail(
                            MediaSourceKind.JELLYFIN,
                            content =
                                SourceRailContent.Ready(
                                    movies = listOf(movie("1", MediaSourceKind.JELLYFIN, "Dune")),
                                    loadMoreError = SourcePageError("Timeout", SourceLoadFailureReason.Other),
                                ),
                        ),
                    ),
                searchRails = emptyList(),
            ),
        )

        assertEquals(
            TopBarLibrarySummary.Multiple(3, LibraryTroubleKind.ConnectionIssues, SummaryTone.Error),
            summarizeTopBarLibraries(
                connectedSources = sources,
                browseRails =
                    listOf(
                        rail(
                            MediaSourceKind.JELLYFIN,
                            content = SourceRailContent.Failed("LAN", SourceLoadFailureReason.LocalNetworkRequired),
                        ),
                        rail(
                            MediaSourceKind.PLEX,
                            content = SourceRailContent.Failed("Offline", SourceLoadFailureReason.Other),
                        ),
                    ),
                searchRails = emptyList(),
            ),
        )
    }

    @Test
    fun `hasAnyLocalNetworkError detects both page-zero and tail pagination local network errors`() {
        val healthy = listOf(rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Ready(emptyList())))
        val pageZero =
            listOf(
                rail(
                    MediaSourceKind.JELLYFIN,
                    content = SourceRailContent.Failed("LAN", SourceLoadFailureReason.LocalNetworkRequired),
                ),
            )
        val tailError =
            listOf(
                rail(
                    MediaSourceKind.PLEX,
                    content =
                        SourceRailContent.Ready(
                            movies = listOf(movie("p1", MediaSourceKind.PLEX, "Arrival")),
                            loadMoreError = SourcePageError("LAN", SourceLoadFailureReason.LocalNetworkRequired),
                        ),
                ),
            )
        val storageOnly =
            listOf(
                rail(
                    MediaSourceKind.LOCAL_MEDIA,
                    content = SourceRailContent.Failed("Storage", SourceLoadFailureReason.StoragePermissionRequired),
                ),
            )

        assertFalse(hasAnyLocalNetworkError(healthy))
        assertTrue(hasAnyLocalNetworkError(pageZero))
        assertTrue(hasAnyLocalNetworkError(tailError))
        assertFalse(hasAnyLocalNetworkError(storageOnly))
    }

    @Test
    fun `allRailsEmptyAndSettled is true only when every rail is Ready, empty, and has no remaining work`() {
        assertFalse(allRailsEmptyAndSettled(emptyList()))
        assertTrue(
            allRailsEmptyAndSettled(
                listOf(
                    rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Ready(emptyList())),
                    rail(MediaSourceKind.PLEX, content = SourceRailContent.Ready(emptyList())),
                ),
            ),
        )
        assertFalse(
            allRailsEmptyAndSettled(
                listOf(
                    rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Ready(emptyList())),
                    rail(MediaSourceKind.PLEX, content = SourceRailContent.Loading),
                ),
            ),
        )
        assertFalse(
            allRailsEmptyAndSettled(
                listOf(
                    rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Ready(emptyList(), hasMore = true)),
                ),
            ),
        )
        assertFalse(
            allRailsEmptyAndSettled(
                listOf(
                    rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Ready(emptyList(), isLoadingMore = true)),
                ),
            ),
        )
        assertFalse(
            allRailsEmptyAndSettled(
                listOf(
                    rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Ready(emptyList())),
                    rail(
                        MediaSourceKind.PLEX,
                        content = SourceRailContent.Ready(listOf(movie("p1", MediaSourceKind.PLEX, "Arrival"))),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `laneCountSpec maps browse, favourites, search, plus counts, loading, and failure statuses`() {
        val m1 = movie("1", MediaSourceKind.JELLYFIN, "Dune")
        val m2 = movie("2", MediaSourceKind.JELLYFIN, "Arrival")

        assertEquals(
            LaneCountSpec.StatusText(R.string.cinema_lane_loading, LaneCountTone.Muted, loading = true),
            laneCountSpec(rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Loading), isSearch = false),
        )
        assertEquals(
            LaneCountSpec.StatusText(R.string.cinema_search_searching, LaneCountTone.Muted, loading = true),
            laneCountSpec(rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Loading), isSearch = true),
        )
        assertEquals(
            LaneCountSpec.StatusText(R.string.cinema_status_access_needed, LaneCountTone.Warning),
            laneCountSpec(
                rail(
                    MediaSourceKind.JELLYFIN,
                    content = SourceRailContent.Failed("LAN", SourceLoadFailureReason.LocalNetworkRequired),
                ),
                isSearch = false,
            ),
        )
        assertEquals(
            LaneCountSpec.StatusText(R.string.cinema_status_signin_needed, LaneCountTone.Error),
            laneCountSpec(
                rail(
                    MediaSourceKind.JELLYFIN,
                    content = SourceRailContent.Failed("401", SourceLoadFailureReason.Unauthorized),
                ),
                isSearch = false,
            ),
        )
        assertEquals(
            LaneCountSpec.StatusText(R.string.cinema_status_offline, LaneCountTone.Error),
            laneCountSpec(
                rail(
                    MediaSourceKind.JELLYFIN,
                    content = SourceRailContent.Failed("Timeout", SourceLoadFailureReason.Other),
                ),
                isSearch = false,
            ),
        )
        assertEquals(
            LaneCountSpec.ExactPlural(R.plurals.cinema_movies_count, 42, loading = true),
            laneCountSpec(
                rail(
                    MediaSourceKind.JELLYFIN,
                    filter = MediaFilter.ALL,
                    content = SourceRailContent.Ready(listOf(m1, m2), totalCount = 42, hasMore = true, isLoadingMore = true),
                ),
                isSearch = false,
            ),
        )
        assertEquals(
            LaneCountSpec.ExactPlural(R.plurals.cinema_movies_count_plus, 2, loading = false),
            laneCountSpec(
                rail(
                    MediaSourceKind.STREMIO,
                    filter = MediaFilter.ALL,
                    content = SourceRailContent.Ready(listOf(m1, m2), totalCount = null, nextCursor = "2", hasMore = true),
                ),
                isSearch = false,
            ),
        )
        assertEquals(
            LaneCountSpec.ExactPlural(R.plurals.cinema_favourites_count, 5, loading = false),
            laneCountSpec(
                rail(
                    MediaSourceKind.JELLYFIN,
                    filter = MediaFilter.FAVORITES,
                    content = SourceRailContent.Ready(listOf(m1), totalCount = 5),
                ),
                isSearch = false,
            ),
        )
        assertEquals(
            LaneCountSpec.StatusText(R.string.cinema_search_no_matches, LaneCountTone.Muted, loading = false),
            laneCountSpec(
                rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Ready(emptyList())),
                isSearch = true,
            ),
        )
        assertEquals(
            LaneCountSpec.ExactPlural(R.plurals.cinema_search_matches_count, 12, loading = false),
            laneCountSpec(
                rail(MediaSourceKind.JELLYFIN, content = SourceRailContent.Ready(listOf(m1), totalCount = 12)),
                isSearch = true,
            ),
        )
        assertEquals(
            LaneCountSpec.ExactPlural(R.plurals.cinema_search_matches_count_plus, 2, loading = false),
            laneCountSpec(
                rail(
                    MediaSourceKind.STREMIO,
                    content = SourceRailContent.Ready(listOf(m1, m2), totalCount = null, nextCursor = "next", hasMore = true),
                ),
                isSearch = true,
            ),
        )
    }

    @Test
    fun `laneCountSpec uses cinema_favourites_count_plus for paged favourites with unknown total`() {
        val m1 = movie("1", MediaSourceKind.STREMIO, "Dune")
        val m2 = movie("2", MediaSourceKind.STREMIO, "Arrival")

        assertEquals(
            LaneCountSpec.ExactPlural(R.plurals.cinema_favourites_count_plus, 2, loading = false),
            laneCountSpec(
                rail(
                    MediaSourceKind.STREMIO,
                    filter = MediaFilter.FAVORITES,
                    content = SourceRailContent.Ready(listOf(m1, m2), totalCount = null, nextCursor = "2", hasMore = true),
                ),
                isSearch = false,
            ),
        )
    }

    @Test
    fun `extractVoiceTranscript maps transcripts, blank results, cancel, no match, offline, and errors`() {
        val okIntent =
            mockk<Intent> {
                every { getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) } returns arrayListOf("   ", "  Blade Runner  ")
            }
        val blankIntent =
            mockk<Intent> {
                every { getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) } returns arrayListOf("  ")
            }

        assertEquals(
            VoiceRecognitionOutcome.Transcript("Blade Runner"),
            extractVoiceTranscript(Activity.RESULT_OK, okIntent),
        )
        assertEquals(
            VoiceRecognitionOutcome.NoMatch,
            extractVoiceTranscript(Activity.RESULT_OK, blankIntent),
        )
        assertEquals(
            VoiceRecognitionOutcome.NoMatch,
            extractVoiceTranscript(Activity.RESULT_OK, null),
        )
        assertEquals(
            VoiceRecognitionOutcome.Cancelled,
            extractVoiceTranscript(Activity.RESULT_CANCELED, null),
        )
        assertEquals(
            VoiceRecognitionOutcome.Offline,
            extractVoiceTranscript(RecognizerIntent.RESULT_NETWORK_ERROR, null),
        )
        assertEquals(
            VoiceRecognitionOutcome.NoMatch,
            extractVoiceTranscript(RecognizerIntent.RESULT_NO_MATCH, null),
        )
        assertEquals(
            VoiceRecognitionOutcome.Error,
            extractVoiceTranscript(RecognizerIntent.RESULT_AUDIO_ERROR, null),
        )
    }

    @Test
    fun `voiceFeedbackTextRes distinguishes transient voice recognition errors from unavailable voice search`() {
        assertEquals(R.string.cinema_search_voice_no_match, voiceFeedbackTextRes(VoiceSearchFeedback.NoMatch))
        assertEquals(R.string.cinema_search_voice_offline, voiceFeedbackTextRes(VoiceSearchFeedback.Offline))
        assertEquals(R.string.cinema_search_voice_error, voiceFeedbackTextRes(VoiceSearchFeedback.Error))
        assertEquals(R.string.cinema_search_voice_unavailable, voiceFeedbackTextRes(VoiceSearchFeedback.Unavailable))
    }

    @Test
    fun `isVoiceSearchAvailable checks speech recognizer safely across API levels and failures`() {
        val pmWithRecognizer =
            mockk<PackageManager> {
                @Suppress("DEPRECATION")
                every { resolveActivity(any(), PackageManager.MATCH_DEFAULT_ONLY) } returns ResolveInfo()
                every { resolveActivity(any(), any<PackageManager.ResolveInfoFlags>()) } returns ResolveInfo()
            }
        val pmEmpty =
            mockk<PackageManager> {
                @Suppress("DEPRECATION")
                every { resolveActivity(any(), PackageManager.MATCH_DEFAULT_ONLY) } returns null
                every { resolveActivity(any(), any<PackageManager.ResolveInfoFlags>()) } returns null
            }
        val pmThrowing =
            mockk<PackageManager> {
                @Suppress("DEPRECATION")
                every { resolveActivity(any(), PackageManager.MATCH_DEFAULT_ONLY) } throws SecurityException("denied")
            }
        val contextOk = mockk<Context> { every { packageManager } returns pmWithRecognizer }
        val contextNone = mockk<Context> { every { packageManager } returns pmEmpty }
        val contextError = mockk<Context> { every { packageManager } returns pmThrowing }

        assertTrue(isVoiceSearchAvailable(contextOk, sdkInt = Build.VERSION_CODES.S))
        assertTrue(isVoiceSearchAvailable(contextOk, sdkInt = Build.VERSION_CODES.TIRAMISU))
        assertFalse(isVoiceSearchAvailable(contextNone, sdkInt = Build.VERSION_CODES.S))
        assertFalse(isVoiceSearchAvailable(contextNone, sdkInt = Build.VERSION_CODES.TIRAMISU))
        assertFalse(isVoiceSearchAvailable(contextError, sdkInt = Build.VERSION_CODES.S))
    }

    private fun summary(
        kind: MediaSourceKind,
        serverName: String? = null,
    ): SourceSummary =
        SourceSummary(
            kind = kind,
            connected = true,
            active = false,
            subtitle = null,
            serverName = serverName,
        )

    private fun rail(
        kind: MediaSourceKind,
        filter: MediaFilter = MediaFilter.ALL,
        query: String? = null,
        content: SourceRailContent = SourceRailContent.Idle,
    ): SourceRail =
        SourceRail(
            source = summary(kind),
            filter = filter,
            query = query,
            content = content,
        )

    private fun movie(
        id: String,
        kind: MediaSourceKind,
        name: String,
    ): SourceMovie =
        SourceMovie(
            id = id,
            sourceKind = kind,
            name = name,
            year = 2021,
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
        )
}
