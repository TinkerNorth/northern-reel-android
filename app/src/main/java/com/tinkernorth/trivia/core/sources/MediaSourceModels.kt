// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.sources

import android.content.Context
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovie
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovieFilter
import com.tinkernorth.trivia.core.slideshow.FeaturedMovieInfo
import kotlinx.coroutines.flow.StateFlow

/** Supported Movie Night media library sources. Storage keys are persisted and must remain stable. */
enum class MediaSourceKind(
    val storageKey: String,
) {
    JELLYFIN("jellyfin"),
    EMBY("emby"),
    PLEX("plex"),
    KODI("kodi"),
    LOCAL_MEDIA("local_media"),
    STREMIO("stremio"),
    DEMO("demo"),
    ;

    companion object {
        /** Resolves a persisted [storageKey] into a [MediaSourceKind], or null when unknown. */
        fun fromStorageKey(key: String?): MediaSourceKind? {
            val clean = key?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.storageKey.equals(clean, ignoreCase = true) }
        }
    }
}

/** True for real user-configured movie sources (excludes legacy demo showcase). */
val MediaSourceKind.isRealSource: Boolean get() = this != MediaSourceKind.DEMO

/** Unified movie library browse filters supported across media sources. */
enum class MediaFilter {
    ALL,
    RECENTLY_ADDED,
    UNWATCHED,
    FAVORITES,
}

/** Converts a unified [MediaFilter] into the Jellyfin-specific [JellyfinMovieFilter]. */
fun MediaFilter.toJellyfinFilter(): JellyfinMovieFilter =
    when (this) {
        MediaFilter.ALL -> JellyfinMovieFilter.ALL
        MediaFilter.RECENTLY_ADDED -> JellyfinMovieFilter.RECENTLY_ADDED
        MediaFilter.UNWATCHED -> JellyfinMovieFilter.UNWATCHED
        MediaFilter.FAVORITES -> JellyfinMovieFilter.FAVORITES
    }

/** Converts a [JellyfinMovieFilter] into the unified [MediaFilter]. */
fun JellyfinMovieFilter.toMediaFilter(): MediaFilter =
    when (this) {
        JellyfinMovieFilter.ALL -> MediaFilter.ALL
        JellyfinMovieFilter.RECENTLY_ADDED -> MediaFilter.RECENTLY_ADDED
        JellyfinMovieFilter.UNWATCHED -> MediaFilter.UNWATCHED
        JellyfinMovieFilter.FAVORITES -> MediaFilter.FAVORITES
    }

/** Playback target used when launching local, USB, or NAS media files. */
enum class LocalPlayerTarget(
    val storageKey: String,
    val packageName: String?,
) {
    BUILT_IN("built_in", null),
    VLC("vlc", "org.videolan.vlc"),
    MPV("mpv", "is.xyz.mpv"),
    NOVA("nova", "org.courville.nova"),
    JUST_PLAYER("just_player", "com.brouken.player"),
    MX_PLAYER("mx_player", "com.mxtech.videoplayer.ad"),
    SYSTEM_CHOOSER("chooser", null),
    ;

    companion object {
        /** Resolves a persisted [storageKey] to its [LocalPlayerTarget], defaulting to [BUILT_IN]. */
        fun fromStorageKey(key: String?): LocalPlayerTarget = entries.firstOrNull { it.storageKey == key } ?: BUILT_IN
    }
}

/** Source-agnostic movie model displayed in Movie Night browse, staging, and handoff flows. */
data class SourceMovie(
    val id: String,
    val sourceKind: MediaSourceKind,
    val name: String,
    val year: Int?,
    val runtimeTicks: Long?,
    val officialRating: String?,
    val communityRating: Double?,
    val overview: String?,
    val genres: List<String>,
    val primaryImageUrl: String?,
    val backdropImageUrl: String?,
    val videoBadge: String?,
    val audioBadge: String?,
    val played: Boolean,
    val isDemo: Boolean = false,
    val externalPlaybackUri: String? = null,
    val serverIdentifier: String? = null,
    val imdbId: String? = null,
) {
    /** Whole runtime minutes derived from 100-nanosecond ticks (10,000,000 ticks/sec), or null when unknown. */
    fun runtimeMinutes(): Int? {
        val ticks = runtimeTicks ?: return null
        if (ticks <= 0L) return null
        return (ticks / TICKS_PER_MINUTE).toInt().takeIf { it > 0 }
    }

    /** Human-readable runtime such as `"1h 56m"`, `"2h"`, or `"48m"`, or null when unknown. */
    fun formattedRuntime(): String? {
        val minutes = runtimeMinutes() ?: return null
        val hours = minutes / MINUTES_PER_HOUR
        val remaining = minutes % MINUTES_PER_HOUR
        return when {
            hours > 0 && remaining > 0 -> "${hours}h ${remaining}m"
            hours > 0 -> "${hours}h"
            else -> "${remaining}m"
        }
    }

    companion object {
        const val TICKS_PER_MINUTE: Long = 600_000_000L
        const val TICKS_PER_SECOND: Long = 10_000_000L
        const val TICKS_PER_MILLISECOND: Long = 10_000L
        private const val MINUTES_PER_HOUR = 60

        /** Converts whole [minutes] into 100-nanosecond ticks. */
        fun minutesToTicks(minutes: Int): Long = minutes.toLong() * TICKS_PER_MINUTE

        /** Converts [milliseconds] into 100-nanosecond ticks. */
        fun millisToTicks(milliseconds: Long): Long = milliseconds * TICKS_PER_MILLISECOND
    }
}

/** Converts a [JellyfinMovie] into a unified [SourceMovie]. */
fun JellyfinMovie.toSourceMovie(
    sourceKind: MediaSourceKind = if (isDemo) MediaSourceKind.DEMO else MediaSourceKind.JELLYFIN,
    externalPlaybackUri: String? = null,
    serverIdentifier: String? = null,
    imdbId: String? = null,
): SourceMovie =
    SourceMovie(
        id = id,
        sourceKind = sourceKind,
        name = name,
        year = year,
        runtimeTicks = runtimeTicks,
        officialRating = officialRating,
        communityRating = communityRating,
        overview = overview,
        genres = genres,
        primaryImageUrl = primaryImageUrl,
        backdropImageUrl = backdropImageUrl,
        videoBadge = videoBadge,
        audioBadge = audioBadge,
        played = played,
        isDemo = isDemo || sourceKind == MediaSourceKind.DEMO,
        externalPlaybackUri = externalPlaybackUri,
        serverIdentifier = serverIdentifier,
        imdbId = imdbId,
    )

/** Converts a unified [SourceMovie] into a [JellyfinMovie] for legacy Jellyfin callers and tests. */
fun SourceMovie.toJellyfinMovie(): JellyfinMovie =
    JellyfinMovie(
        id = id,
        name = name,
        year = year,
        runtimeTicks = runtimeTicks,
        officialRating = officialRating,
        communityRating = communityRating,
        overview = overview,
        genres = genres,
        primaryImageUrl = primaryImageUrl,
        backdropImageUrl = backdropImageUrl,
        videoBadge = videoBadge,
        audioBadge = audioBadge,
        played = played,
        isDemo = isDemo || sourceKind == MediaSourceKind.DEMO,
    )

/** Converts a [SourceMovie] into serializable [FeaturedMovieInfo] stored inside session snapshots. */
fun SourceMovie.toFeaturedMovieInfo(): FeaturedMovieInfo =
    FeaturedMovieInfo(
        id = id,
        title = name,
        year = year,
        runtimeLabel = formattedRuntime(),
        officialRating = officialRating,
        backdropUrl = backdropImageUrl,
        posterUrl = primaryImageUrl,
        isDemo = isDemo || sourceKind == MediaSourceKind.DEMO,
        sourceKind = sourceKind.storageKey,
        externalPlaybackUri = externalPlaybackUri,
        serverIdentifier = serverIdentifier,
        imdbId = imdbId,
    )

/** Resolves the [MediaSourceKind] carried by [FeaturedMovieInfo], falling back to Jellyfin or Demo. */
fun FeaturedMovieInfo.resolvedSourceKind(): MediaSourceKind =
    if (isDemo) {
        MediaSourceKind.DEMO
    } else {
        MediaSourceKind.fromStorageKey(sourceKind) ?: MediaSourceKind.JELLYFIN
    }

/** Summary of one registered media source's connection status and selection state. */
data class SourceSummary(
    val kind: MediaSourceKind,
    val connected: Boolean,
    val active: Boolean,
    val subtitle: String?,
    val serverName: String?,
    val movieCount: Int? = null,
)

/** Outcome of launching playback for a [SourceMovie]. */
sealed interface SourceLaunchResult {
    data class Launched(
        val kind: MediaSourceKind,
        val playerName: String,
    ) : SourceLaunchResult

    data class DemoPreview(
        val movieTitle: String,
    ) : SourceLaunchResult

    data class AppNotInstalled(
        val kind: MediaSourceKind,
        val expectedAppName: String,
    ) : SourceLaunchResult

    data class Failed(
        val kind: MediaSourceKind,
        val reason: String,
    ) : SourceLaunchResult
}

/** Typed reason for a movie library load failure so UI can offer targeted recovery. */
enum class SourceLoadFailureReason {
    LocalNetworkRequired,
    StoragePermissionRequired,
    Unauthorized,
    Other,
}

/** Failure exception carrying a typed [reason] across [MediaSourceProvider.loadMovies] boundaries. */
class SourceLoadException(
    message: String,
    val reason: SourceLoadFailureReason = SourceLoadFailureReason.Other,
) : IllegalStateException(message)

/** Default page size requested by incremental movie library rails across connected sources. */
const val DEFAULT_MOVIE_PAGE_SIZE: Int = 50

/** One incremental page of movies returned by [MediaSourceProvider.loadMoviesPage]. */
data class MoviePage(
    val items: List<SourceMovie>,
    val totalCount: Int? = null,
    val nextCursor: String? = null,
    val hasMore: Boolean = nextCursor != null,
) {
    /** True when another page can be fetched using [nextCursor]. */
    val canLoadMore: Boolean get() = hasMore && nextCursor != null
}

/** Non-destructive failure attached to the tail of a [SourceRailContent.Ready] rail when a later page fails. */
data class SourcePageError(
    val message: String,
    val reason: SourceLoadFailureReason = SourceLoadFailureReason.Other,
)

/** Per-source rail state supporting independent loading, ready pages, tail pagination, and failures. */
sealed interface SourceRailContent {
    data object Idle : SourceRailContent

    data object Loading : SourceRailContent

    data class Ready(
        val movies: List<SourceMovie>,
        val totalCount: Int? = null,
        val nextCursor: String? = null,
        val hasMore: Boolean = nextCursor != null,
        val isLoadingMore: Boolean = false,
        val loadMoreError: SourcePageError? = null,
    ) : SourceRailContent {
        /** True when another page can be requested without duplicating an in-flight tail fetch. */
        val canLoadMore: Boolean get() = hasMore && nextCursor != null && !isLoadingMore
    }

    data class Failed(
        val message: String,
        val reason: SourceLoadFailureReason = SourceLoadFailureReason.Other,
    ) : SourceRailContent
}

/** One horizontal movie lane owned by a single connected real source for Browse, Favourites, or Search. */
data class SourceRail(
    val source: SourceSummary,
    val filter: MediaFilter,
    val query: String? = null,
    val content: SourceRailContent = SourceRailContent.Idle,
) {
    val kind: MediaSourceKind get() = source.kind
}

/** Observable movie library loading state published by the unified media source hub. */
sealed interface SourceMoviesState {
    data object Idle : SourceMoviesState

    data object Loading : SourceMoviesState

    data class Ready(
        val sourceKind: MediaSourceKind,
        val movies: List<SourceMovie>,
        val filter: MediaFilter = MediaFilter.ALL,
        val query: String? = null,
    ) : SourceMoviesState

    data class Failed(
        val sourceKind: MediaSourceKind,
        val message: String,
        val reason: SourceLoadFailureReason = SourceLoadFailureReason.Other,
    ) : SourceMoviesState
}

/**
 * Contract implemented by each Movie Night media source (Jellyfin, Emby, Plex, Kodi, Local/USB/NAS,
 * Stremio, Demo Cinema) and bound into the application Hilt `@IntoSet` multibinding.
 */
interface MediaSourceProvider {
    val kind: MediaSourceKind
    val connectionSummary: StateFlow<SourceSummary>

    suspend fun loadMovies(
        filter: MediaFilter = MediaFilter.ALL,
        searchQuery: String? = null,
    ): Result<List<SourceMovie>>

    /**
     * Loads one page for [filter] and optional [searchQuery]. Pass `cursor = null` for the first
     * page, or the previous [MoviePage.nextCursor] for subsequent pages. Set [forceRefresh] on
     * `cursor == null` to bypass any in-memory scan cache held by the provider.
     */
    suspend fun loadMoviesPage(
        filter: MediaFilter = MediaFilter.ALL,
        searchQuery: String? = null,
        cursor: String? = null,
        pageSize: Int = DEFAULT_MOVIE_PAGE_SIZE,
        forceRefresh: Boolean = false,
    ): Result<MoviePage> =
        if (cursor != null) {
            Result.success(MoviePage(items = emptyList(), totalCount = null, nextCursor = null, hasMore = false))
        } else {
            loadMovies(filter = filter, searchQuery = searchQuery).map { movies ->
                MoviePage(items = movies, totalCount = movies.size, nextCursor = null, hasMore = false)
            }
        }

    /** Clears any in-memory catalog scan cache held by this provider. */
    fun invalidateCache() = Unit

    fun launchMovie(
        context: Context,
        movie: SourceMovie,
        remoteAutoPlay: Boolean,
    ): SourceLaunchResult

    fun disconnect()
}
