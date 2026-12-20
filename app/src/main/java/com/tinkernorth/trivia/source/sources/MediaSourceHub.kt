// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.sources

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceMoviesState
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.core.sources.isRealSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Unified coordinator for all registered real [MediaSourceProvider] implementations. Persists the
 * host's selected active source in `media_source_hub` SharedPreferences, aggregates live
 * connection summaries and cached movie counts from every bound real source, loads movies from the
 * active source with generation-guarded concurrency, and dispatches playback launches to the
 * matching source provider.
 */
@Singleton
class MediaSourceHub
    @Inject
    constructor(
        @ApplicationContext context: Context,
        providers: Set<@JvmSuppressWildcards MediaSourceProvider>,
        appScope: CoroutineScope,
    ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        private val orderedProviders: List<MediaSourceProvider> =
            providers
                .filter { it.kind.isRealSource }
                .sortedBy { MediaSourceKind.entries.indexOf(it.kind) }

        private val providersByKind: Map<MediaSourceKind, MediaSourceProvider> =
            orderedProviders.associateBy { it.kind }

        private val loadGeneration = AtomicLong(0L)
        private val lastKnownMovieCounts = MutableStateFlow<Map<MediaSourceKind, Int>>(emptyMap())

        private val mutableActiveSourceKind =
            MutableStateFlow(readPersistedSourceKind(prefs, orderedProviders))
        val activeSourceKind: StateFlow<MediaSourceKind?> = mutableActiveSourceKind.asStateFlow()

        private val mutableSourceSummaries =
            MutableStateFlow(buildSummaries(mutableActiveSourceKind.value, lastKnownMovieCounts.value))
        val sourceSummaries: StateFlow<List<SourceSummary>> = mutableSourceSummaries.asStateFlow()

        private val mutableConnectedRealSources =
            MutableStateFlow(mutableSourceSummaries.value.filter { it.connected && it.kind.isRealSource })
        val connectedRealSources: StateFlow<List<SourceSummary>> = mutableConnectedRealSources.asStateFlow()

        private val mutableMoviesState = MutableStateFlow<SourceMoviesState>(SourceMoviesState.Idle)
        val moviesState: StateFlow<SourceMoviesState> = mutableMoviesState.asStateFlow()

        init {
            if (orderedProviders.isNotEmpty()) {
                val providerFlows = orderedProviders.map { it.connectionSummary }
                appScope.launch {
                    combine(
                        mutableActiveSourceKind,
                        lastKnownMovieCounts,
                        combine(providerFlows) { summaries -> summaries.toList() },
                    ) { activeKind, counts, summaries ->
                        Triple(activeKind, counts, summaries)
                    }.collect { (activeKind, counts, summaries) ->
                        val activeIsConnected =
                            activeKind != null &&
                                summaries.any { it.kind == activeKind && it.connected && it.kind.isRealSource }
                        val effectiveActive =
                            if (activeIsConnected) {
                                activeKind
                            } else {
                                summaries.firstOrNull { it.connected && it.kind.isRealSource }?.kind
                            }
                        if (effectiveActive != activeKind) {
                            prefs.edit {
                                if (effectiveActive != null) {
                                    putString(KEY_ACTIVE_SOURCE, effectiveActive.storageKey)
                                } else {
                                    remove(KEY_ACTIVE_SOURCE)
                                }
                            }
                            mutableActiveSourceKind.value = effectiveActive
                        }
                        val updated =
                            summaries.map { summary ->
                                summary.copy(
                                    active = summary.kind == effectiveActive,
                                    movieCount = if (summary.connected) counts[summary.kind] else null,
                                )
                            }
                        mutableSourceSummaries.value = updated
                        mutableConnectedRealSources.value = updated.filter { it.connected && it.kind.isRealSource }
                    }
                }
            }
        }

        /** Returns the registered [MediaSourceProvider] for [kind], or null if none is bound. */
        fun providerFor(kind: MediaSourceKind): MediaSourceProvider? = providersByKind[kind]

        /**
         * Persists [kind] as the active media source, updates [activeSourceKind] and
         * [sourceSummaries] immediately, and resets [moviesState] to [SourceMoviesState.Idle] when
         * switching away from a different source. Non-real sources are ignored.
         */
        fun selectSource(kind: MediaSourceKind) {
            if (!kind.isRealSource) return
            prefs.edit { putString(KEY_ACTIVE_SOURCE, kind.storageKey) }
            val previous = mutableActiveSourceKind.value
            mutableActiveSourceKind.value = kind
            if (previous != kind) {
                loadGeneration.incrementAndGet()
                mutableMoviesState.value = SourceMoviesState.Idle
            }
            refreshSummaries()
        }

        /**
         * Loads movies from the currently active [MediaSourceKind] using [filter] and optional
         * [searchQuery]. Stale completions after a newer load or source switch are discarded.
         * Returns [SourceMoviesState.Idle] when no movie source is connected.
         */
        suspend fun loadMovies(
            filter: MediaFilter = MediaFilter.ALL,
            searchQuery: String? = null,
        ): SourceMoviesState {
            val kind = mutableActiveSourceKind.value
            if (kind == null) {
                loadGeneration.incrementAndGet()
                mutableMoviesState.value = SourceMoviesState.Idle
                return SourceMoviesState.Idle
            }
            val cleanQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
            val generation = loadGeneration.incrementAndGet()
            val provider = providersByKind[kind]
            if (provider == null) {
                val missing = SourceMoviesState.Failed(kind, unavailableMessage(kind))
                publishIfCurrent(generation, missing)
                return missing
            }
            mutableMoviesState.value = SourceMoviesState.Loading
            val result = provider.loadMovies(filter = filter, searchQuery = cleanQuery)
            val nextState =
                result.fold(
                    onSuccess = { movies ->
                        SourceMoviesState.Ready(
                            sourceKind = kind,
                            movies = movies,
                            filter = filter,
                            query = cleanQuery,
                        )
                    },
                    onFailure = { error ->
                        SourceMoviesState.Failed(
                            sourceKind = kind,
                            message = error.message?.takeIf { it.isNotBlank() } ?: DEFAULT_LOAD_ERROR,
                        )
                    },
                )
            val published = publishIfCurrent(generation, nextState)
            if (published && nextState is SourceMoviesState.Ready && filter == MediaFilter.ALL && cleanQuery == null) {
                lastKnownMovieCounts.value = lastKnownMovieCounts.value + (kind to nextState.movies.size)
                refreshSummaries()
            }
            return nextState
        }

        /** Launches playback for [movie] via the provider matching its [SourceMovie.sourceKind]. */
        fun launchMovie(
            context: Context,
            movie: SourceMovie,
            remoteAutoPlay: Boolean = true,
        ): SourceLaunchResult {
            val targetKind = if (movie.isDemo) MediaSourceKind.DEMO else movie.sourceKind
            val provider = providersByKind[targetKind]
            if (targetKind == MediaSourceKind.DEMO && provider == null) {
                return SourceLaunchResult.DemoPreview(movie.name)
            }
            return provider?.launchMovie(context, movie, remoteAutoPlay)
                ?: SourceLaunchResult.Failed(targetKind, unavailableMessage(targetKind))
        }

        /**
         * Launches a movie reconstructed from persisted session/handoff identifiers (such as
         * `FeaturedMovieInfo` or `EndActivity` extras) via the provider for [sourceKind].
         */
        fun launchById(
            context: Context,
            sourceKind: MediaSourceKind,
            movieId: String,
            title: String,
            externalUri: String? = null,
            serverId: String? = null,
            imdbId: String? = null,
            isDemo: Boolean = false,
            remoteAutoPlay: Boolean = true,
        ): SourceLaunchResult {
            val effectiveDemo = isDemo || sourceKind == MediaSourceKind.DEMO
            val effectiveKind = if (effectiveDemo) MediaSourceKind.DEMO else sourceKind
            val movie =
                SourceMovie(
                    id = movieId,
                    sourceKind = effectiveKind,
                    name = title,
                    year = null,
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
                    isDemo = effectiveDemo,
                    externalPlaybackUri = externalUri,
                    serverIdentifier = serverId,
                    imdbId = imdbId,
                )
            return launchMovie(context = context, movie = movie, remoteAutoPlay = remoteAutoPlay)
        }

        /**
         * Disconnects the provider for [kind] (defaults to the currently active source), clears
         * its cached movie count, and promotes the next connected real source when the active
         * source disconnects (or clears the active source to null when none remain connected).
         */
        fun disconnect(kind: MediaSourceKind? = mutableActiveSourceKind.value) {
            val target = kind ?: return
            providersByKind[target]?.disconnect()
            lastKnownMovieCounts.value = lastKnownMovieCounts.value - target
            if (target == mutableActiveSourceKind.value) {
                loadGeneration.incrementAndGet()
                mutableMoviesState.value = SourceMoviesState.Idle
                val nextActive =
                    orderedProviders
                        .firstOrNull { it.kind != target && it.connectionSummary.value.connected }
                        ?.kind
                mutableActiveSourceKind.value = nextActive
                prefs.edit {
                    if (nextActive != null) {
                        putString(KEY_ACTIVE_SOURCE, nextActive.storageKey)
                    } else {
                        remove(KEY_ACTIVE_SOURCE)
                    }
                }
            }
            refreshSummaries()
        }

        private fun refreshSummaries() {
            val updated = buildSummaries(mutableActiveSourceKind.value, lastKnownMovieCounts.value)
            mutableSourceSummaries.value = updated
            mutableConnectedRealSources.value = updated.filter { it.connected && it.kind.isRealSource }
        }

        private fun buildSummaries(
            activeKind: MediaSourceKind?,
            counts: Map<MediaSourceKind, Int>,
        ): List<SourceSummary> =
            orderedProviders.map { provider ->
                val summary = provider.connectionSummary.value
                summary.copy(
                    active = provider.kind == activeKind,
                    movieCount = if (summary.connected) counts[provider.kind] else null,
                )
            }

        private fun publishIfCurrent(
            generation: Long,
            state: SourceMoviesState,
        ): Boolean {
            if (loadGeneration.get() != generation) return false
            mutableMoviesState.value = state
            return true
        }

        companion object {
            const val PREFS_NAME = "media_source_hub"
            const val KEY_ACTIVE_SOURCE = "active_source_kind"

            private const val DEFAULT_LOAD_ERROR = "Unable to load movies"
        }
    }

private fun readPersistedSourceKind(
    prefs: SharedPreferences,
    orderedProviders: List<MediaSourceProvider>,
): MediaSourceKind? {
    val raw =
        try {
            prefs.getString(MediaSourceHub.KEY_ACTIVE_SOURCE, null)
        } catch (_: ClassCastException) {
            null
        }
    val persisted = MediaSourceKind.fromStorageKey(raw)?.takeIf { it.isRealSource }
    val persistedConnected =
        persisted != null && orderedProviders.any { it.kind == persisted && it.connectionSummary.value.connected }
    if (persistedConnected) return persisted

    val fallback = orderedProviders.firstOrNull { it.connectionSummary.value.connected }?.kind
    if (fallback != null) {
        if (raw != fallback.storageKey) {
            prefs.edit { putString(MediaSourceHub.KEY_ACTIVE_SOURCE, fallback.storageKey) }
        }
    } else if (prefs.contains(MediaSourceHub.KEY_ACTIVE_SOURCE)) {
        prefs.edit { remove(MediaSourceHub.KEY_ACTIVE_SOURCE) }
    }
    return fallback
}

private fun unavailableMessage(kind: MediaSourceKind): String = "Media source '${kind.storageKey}' is not available"
