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
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.PluralsRes
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceRail
import com.tinkernorth.trivia.core.sources.SourceRailContent
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.ui.sources.HUB_SOURCE_ORDER

/** Identifies the movie currently focused in Browse or Search so Home <-> ShowSetup restores it. */
data class FocusedMovieRef(
    val sourceKind: MediaSourceKind,
    val movieId: String,
    val inSearch: Boolean,
)

/** Aggregate fault classification surfaced in the top-bar library summary pill for 2+ libraries. */
enum class LibraryTroubleKind {
    None,
    AccessNeeded,
    Offline,
    SignInNeeded,
    ConnectionIssues,
}

/** Semantic dot tone for the top-bar library summary pill. */
enum class SummaryTone {
    Success,
    Warning,
    Error,
}

/** Non-fatal user-facing voice recognition feedback shown quietly beneath the search controls. */
enum class VoiceSearchFeedback {
    NoMatch,
    Offline,
    Error,
    Unavailable,
}

/** Computed top-bar status summary across zero, one, or multiple connected movie libraries. */
sealed interface TopBarLibrarySummary {
    data object Empty : TopBarLibrarySummary

    data class Single(
        val source: SourceSummary,
        val tone: SummaryTone,
    ) : TopBarLibrarySummary

    data class Multiple(
        val count: Int,
        val trouble: LibraryTroubleKind,
        val tone: SummaryTone,
    ) : TopBarLibrarySummary
}

/** Semantic colour tone for a source lane's trailing count or status text. */
enum class LaneCountTone {
    Muted,
    Warning,
    Error,
}

/** Pure formatting model for the trailing count or status label in a source lane header. */
sealed interface LaneCountSpec {
    val loading: Boolean

    data class ExactPlural(
        @param:PluralsRes val pluralRes: Int,
        val count: Int,
        override val loading: Boolean = false,
    ) : LaneCountSpec

    data class StatusText(
        @param:StringRes val textRes: Int,
        val tone: LaneCountTone,
        override val loading: Boolean = false,
    ) : LaneCountSpec
}

/** Parsed result returned from Android's `ACTION_RECOGNIZE_SPEECH` activity contract. */
sealed interface VoiceRecognitionOutcome {
    data class Transcript(
        val text: String,
    ) : VoiceRecognitionOutcome

    data object Cancelled : VoiceRecognitionOutcome

    data object NoMatch : VoiceRecognitionOutcome

    data object Offline : VoiceRecognitionOutcome

    data object Error : VoiceRecognitionOutcome
}

/** Orders source rails deterministically by [HUB_SOURCE_ORDER] across Home, Connections, and Settings. */
fun orderRails(rails: List<SourceRail>): List<SourceRail> =
    rails.sortedBy { rail ->
        HUB_SOURCE_ORDER.indexOf(rail.kind).takeIf { idx -> idx >= 0 } ?: Int.MAX_VALUE
    }

/**
 * Resolves the movie that drives the Hero and backdrop: prefers an exact `(sourceKind, movieId)`
 * match for the active mode ([inSearch]), falling back to the first movie in the first ready
 * non-empty rail, or null when no rail has loaded movies yet.
 */
fun resolveFocusedMovie(
    rails: List<SourceRail>,
    focusedRef: FocusedMovieRef?,
    inSearch: Boolean,
): SourceMovie? {
    if (focusedRef != null && focusedRef.inSearch == inSearch) {
        val exact =
            rails
                .firstOrNull { it.kind == focusedRef.sourceKind }
                ?.let { it.content as? SourceRailContent.Ready }
                ?.movies
                ?.firstOrNull { it.id == focusedRef.movieId }
        if (exact != null) return exact
    }
    return rails
        .asSequence()
        .mapNotNull { (it.content as? SourceRailContent.Ready)?.movies?.firstOrNull() }
        .firstOrNull()
}

/** Summarizes connected libraries and active rail health into the non-interactive top-bar pill. */
fun summarizeTopBarLibraries(
    connectedSources: List<SourceSummary>,
    browseRails: List<SourceRail>,
    searchRails: List<SourceRail>,
): TopBarLibrarySummary {
    if (connectedSources.isEmpty()) return TopBarLibrarySummary.Empty

    val connectedKinds = connectedSources.mapTo(HashSet(connectedSources.size)) { it.kind }
    val activeReasons =
        (browseRails.asSequence() + searchRails.asSequence())
            .filter { it.kind in connectedKinds }
            .mapNotNull { RailSpecHelpers.failureReasonOf(it.content) }
            .toList()

    if (connectedSources.size == 1) {
        val source = connectedSources.single()
        val tone =
            when {
                activeReasons.any {
                    it == SourceLoadFailureReason.Unauthorized || it == SourceLoadFailureReason.Other
                } -> SummaryTone.Error
                activeReasons.any {
                    it == SourceLoadFailureReason.LocalNetworkRequired ||
                        it == SourceLoadFailureReason.StoragePermissionRequired
                } -> SummaryTone.Warning
                else -> SummaryTone.Success
            }
        return TopBarLibrarySummary.Single(source = source, tone = tone)
    }

    val hasPermission =
        activeReasons.any {
            it == SourceLoadFailureReason.LocalNetworkRequired ||
                it == SourceLoadFailureReason.StoragePermissionRequired
        }
    val hasAuth = activeReasons.any { it == SourceLoadFailureReason.Unauthorized }
    val hasOffline = activeReasons.any { it == SourceLoadFailureReason.Other }
    val faultBuckets = listOf(hasPermission, hasAuth, hasOffline).count { it }

    val (trouble, tone) =
        when {
            faultBuckets == 0 -> LibraryTroubleKind.None to SummaryTone.Success
            faultBuckets >= 2 -> LibraryTroubleKind.ConnectionIssues to SummaryTone.Error
            hasPermission -> LibraryTroubleKind.AccessNeeded to SummaryTone.Warning
            hasAuth -> LibraryTroubleKind.SignInNeeded to SummaryTone.Error
            else -> LibraryTroubleKind.Offline to SummaryTone.Error
        }
    return TopBarLibrarySummary.Multiple(count = connectedSources.size, trouble = trouble, tone = tone)
}

/**
 * True when any rail in [rails] is blocked on Android 17+ local network access, either on its
 * initial page load or on a tail pagination error.
 */
fun hasAnyLocalNetworkError(rails: List<SourceRail>): Boolean =
    rails.any { RailSpecHelpers.failureReasonOf(it.content) == SourceLoadFailureReason.LocalNetworkRequired }

/**
 * True when [rails] is non-empty and every rail has settled into [SourceRailContent.Ready] with
 * zero movies, no further pages, and no in-flight pagination load.
 */
fun allRailsEmptyAndSettled(rails: List<SourceRail>): Boolean =
    rails.isNotEmpty() &&
        rails.all { rail ->
            val ready = rail.content as? SourceRailContent.Ready
            ready != null && ready.movies.isEmpty() && !ready.hasMore && !ready.isLoadingMore
        }

/** Computes the exact plural or status string specification for a source lane's trailing header readout. */
fun laneCountSpec(
    rail: SourceRail,
    isSearch: Boolean,
): LaneCountSpec =
    when (val content = rail.content) {
        SourceRailContent.Idle,
        SourceRailContent.Loading,
        ->
            LaneCountSpec.StatusText(
                textRes = if (isSearch) R.string.cinema_search_searching else R.string.cinema_lane_loading,
                tone = LaneCountTone.Muted,
                loading = true,
            )
        is SourceRailContent.Failed ->
            when (content.reason) {
                SourceLoadFailureReason.LocalNetworkRequired,
                SourceLoadFailureReason.StoragePermissionRequired,
                -> LaneCountSpec.StatusText(R.string.cinema_status_access_needed, LaneCountTone.Warning)
                SourceLoadFailureReason.Unauthorized ->
                    LaneCountSpec.StatusText(R.string.cinema_status_signin_needed, LaneCountTone.Error)
                SourceLoadFailureReason.Other ->
                    LaneCountSpec.StatusText(R.string.cinema_status_offline, LaneCountTone.Error)
            }
        is SourceRailContent.Ready -> RailSpecHelpers.readyLaneCountSpec(rail.filter, content, isSearch)
    }

/** Returns true when a speech recognizer activity is available to handle `ACTION_RECOGNIZE_SPEECH`. */
fun isVoiceSearchAvailable(
    context: Context,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean =
    runCatching {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        SpeechIntentResolver.resolve(context.packageManager, intent, sdkInt) != null
    }.getOrDefault(false)

/** Builds the standard free-form Android speech recognition intent for movie title voice search. */
fun buildVoiceSearchIntent(
    prompt: String,
    languageTag: String,
): Intent =
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        if (languageTag.isNotBlank()) {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
        }
        putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }

/** Parses the activity result from [buildVoiceSearchIntent] into a typed [VoiceRecognitionOutcome]. */
fun extractVoiceTranscript(
    resultCode: Int,
    data: Intent?,
): VoiceRecognitionOutcome =
    when (resultCode) {
        Activity.RESULT_OK -> {
            val transcript =
                data
                    ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull { it.isNotBlank() }
                    ?.trim()
            if (transcript != null) {
                VoiceRecognitionOutcome.Transcript(transcript)
            } else {
                VoiceRecognitionOutcome.NoMatch
            }
        }
        Activity.RESULT_CANCELED -> VoiceRecognitionOutcome.Cancelled
        RecognizerIntent.RESULT_NETWORK_ERROR -> VoiceRecognitionOutcome.Offline
        RecognizerIntent.RESULT_NO_MATCH -> VoiceRecognitionOutcome.NoMatch
        else -> VoiceRecognitionOutcome.Error
    }

private object RailSpecHelpers {
    fun failureReasonOf(content: SourceRailContent): SourceLoadFailureReason? =
        when (content) {
            is SourceRailContent.Failed -> content.reason
            is SourceRailContent.Ready -> content.loadMoreError?.reason
            SourceRailContent.Idle,
            SourceRailContent.Loading,
            -> null
        }

    fun readyLaneCountSpec(
        filter: MediaFilter,
        content: SourceRailContent.Ready,
        isSearch: Boolean,
    ): LaneCountSpec =
        if (isSearch) {
            when {
                content.movies.isEmpty() ->
                    LaneCountSpec.StatusText(
                        textRes = R.string.cinema_search_no_matches,
                        tone = LaneCountTone.Muted,
                        loading = content.isLoadingMore,
                    )
                content.totalCount != null ->
                    LaneCountSpec.ExactPlural(
                        pluralRes = R.plurals.cinema_search_matches_count,
                        count = content.totalCount,
                        loading = content.isLoadingMore,
                    )
                content.hasMore ->
                    LaneCountSpec.ExactPlural(
                        pluralRes = R.plurals.cinema_search_matches_count_plus,
                        count = content.movies.size,
                        loading = content.isLoadingMore,
                    )
                else ->
                    LaneCountSpec.ExactPlural(
                        pluralRes = R.plurals.cinema_search_matches_count,
                        count = content.movies.size,
                        loading = content.isLoadingMore,
                    )
            }
        } else if (filter == MediaFilter.FAVORITES) {
            when {
                content.totalCount != null ->
                    LaneCountSpec.ExactPlural(
                        pluralRes = R.plurals.cinema_favourites_count,
                        count = content.totalCount,
                        loading = content.isLoadingMore,
                    )
                content.hasMore ->
                    LaneCountSpec.ExactPlural(
                        pluralRes = R.plurals.cinema_favourites_count_plus,
                        count = content.movies.size,
                        loading = content.isLoadingMore,
                    )
                else ->
                    LaneCountSpec.ExactPlural(
                        pluralRes = R.plurals.cinema_favourites_count,
                        count = content.movies.size,
                        loading = content.isLoadingMore,
                    )
            }
        } else {
            when {
                content.totalCount != null ->
                    LaneCountSpec.ExactPlural(
                        pluralRes = R.plurals.cinema_movies_count,
                        count = content.totalCount,
                        loading = content.isLoadingMore,
                    )
                content.hasMore ->
                    LaneCountSpec.ExactPlural(
                        pluralRes = R.plurals.cinema_movies_count_plus,
                        count = content.movies.size,
                        loading = content.isLoadingMore,
                    )
                else ->
                    LaneCountSpec.ExactPlural(
                        pluralRes = R.plurals.cinema_movies_count,
                        count = content.movies.size,
                        loading = content.isLoadingMore,
                    )
            }
        }
}

private object SpeechIntentResolver {
    fun resolve(
        packageManager: PackageManager,
        intent: Intent,
        sdkInt: Int,
    ): ResolveInfo? =
        if (isTiramisuOrNewer(sdkInt)) {
            resolveApi33(packageManager, intent)
        } else {
            resolveLegacy(packageManager, intent)
        }

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    private fun isTiramisuOrNewer(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun resolveApi33(
        packageManager: PackageManager,
        intent: Intent,
    ): ResolveInfo? =
        packageManager.resolveActivity(
            intent,
            PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
        )

    @Suppress("DEPRECATION") // PackageManager.resolveActivity(Intent, Int) is the only overload below API 33.
    private fun resolveLegacy(
        packageManager: PackageManager,
        intent: Intent,
    ): ResolveInfo? = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
}
