// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.sources

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.trivia.core.sources.DEFAULT_MOVIE_PAGE_SIZE
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.MoviePage
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceMoviesState
import com.tinkernorth.trivia.core.sources.SourcePageError
import com.tinkernorth.trivia.core.sources.SourceRail
import com.tinkernorth.trivia.core.sources.SourceRailContent
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.core.sources.isRealSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Unified coordinator for all registered real [MediaSourceProvider] implementations. Persists the
 * host's selected active source in `media_source_hub` SharedPreferences, aggregates live
 * connection summaries and cached movie counts from every bound real source, manages independent
 * concurrent browse and search rails with incremental pagination and per-source recovery, and
 * dispatches playback launches to the matching source provider.
 */
@Singleton
class MediaSourceHub
    @Inject
    constructor(
        @ApplicationContext context: Context,
        providers: Set<@JvmSuppressWildcards MediaSourceProvider>,
        private val appScope: CoroutineScope,
    ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        private val orderedProviders: List<MediaSourceProvider> =
            providers
                .filter { it.kind.isRealSource }
                .sortedBy { MediaSourceKind.entries.indexOf(it.kind) }

        private val providersByKind: Map<MediaSourceKind, MediaSourceProvider> =
            orderedProviders.associateBy { it.kind }

        private val hubLock = Any()
        private val browseSlots: MutableMap<MediaSourceKind, RailSlot> =
            orderedProviders.associateTo(LinkedHashMap()) { it.kind to RailSlot() }
        private val searchSlots: MutableMap<MediaSourceKind, RailSlot> =
            orderedProviders.associateTo(LinkedHashMap()) { it.kind to RailSlot() }
        private val movieCounts: MutableMap<MediaSourceKind, Int> = LinkedHashMap()
        private val knownConnectedKinds: MutableSet<MediaSourceKind> =
            orderedProviders
                .filter { it.connectionSummary.value.connected }
                .mapTo(LinkedHashSet()) { it.kind }
        private var pendingConnectedKind: MediaSourceKind? = null
        private var activeSearchFilter: MediaFilter = MediaFilter.ALL

        private val mutableActiveSourceKind =
            MutableStateFlow(readPersistedSourceKind(prefs, orderedProviders))
        val activeSourceKind: StateFlow<MediaSourceKind?> = mutableActiveSourceKind.asStateFlow()

        private val mutableActiveFilter = MutableStateFlow(MediaFilter.ALL)
        val activeFilter: StateFlow<MediaFilter> = mutableActiveFilter.asStateFlow()

        private val mutableSearchQuery = MutableStateFlow("")
        val searchQuery: StateFlow<String> = mutableSearchQuery.asStateFlow()

        private val mutableSourceSummaries =
            MutableStateFlow(buildSummariesLocked(summariesOverride = null))
        val sourceSummaries: StateFlow<List<SourceSummary>> = mutableSourceSummaries.asStateFlow()

        private val mutableConnectedRealSources =
            MutableStateFlow(mutableSourceSummaries.value.filter { it.connected && it.kind.isRealSource })
        val connectedRealSources: StateFlow<List<SourceSummary>> = mutableConnectedRealSources.asStateFlow()

        private val mutableBrowseRails =
            MutableStateFlow(buildBrowseRailsLocked(mutableConnectedRealSources.value))
        val browseRails: StateFlow<List<SourceRail>> = mutableBrowseRails.asStateFlow()

        private val mutableSearchRails = MutableStateFlow<List<SourceRail>>(emptyList())
        val searchRails: StateFlow<List<SourceRail>> = mutableSearchRails.asStateFlow()

        private val mutableMoviesState = MutableStateFlow<SourceMoviesState>(SourceMoviesState.Idle)
        val moviesState: StateFlow<SourceMoviesState> = mutableMoviesState.asStateFlow()

        init {
            if (orderedProviders.isNotEmpty()) {
                val providerFlows = orderedProviders.map { it.connectionSummary }
                appScope.launch {
                    combine(providerFlows) { summaries -> summaries.toList() }
                        .collect(::handleProviderUpdate)
                }
            }
        }

        /** Returns the registered [MediaSourceProvider] for [kind], or null if none is bound. */
        fun providerFor(kind: MediaSourceKind): MediaSourceProvider? = providersByKind[kind]

        /**
         * Persists [kind] as the active media source and projects its browse rail into
         * [moviesState]. When [forceReload] is true, invalidates [kind]'s provider cache, clears
         * its cached movie count, and resets only [kind]'s browse slot to [SourceRailContent.Idle]
         * without disturbing peer sources. Non-real sources are ignored.
         */
        fun selectSource(
            kind: MediaSourceKind,
            forceReload: Boolean = false,
        ) {
            if (!kind.isRealSource) return
            synchronized(hubLock) {
                if (pendingConnectedKind != kind) {
                    pendingConnectedKind = null
                }
                persistActiveSource(kind)
                mutableActiveSourceKind.value = kind
                if (forceReload) {
                    providersByKind[kind]?.invalidateCache()
                    movieCounts.remove(kind)
                    browseSlots[kind]?.let(::resetSlotLocked)
                }
                publishSnapshotsLocked()
            }
        }

        /**
         * Activates a freshly connected or reconnected real source, invalidates its provider cache
         * and cached count, resets [activeFilter] to [MediaFilter.ALL], and starts a fresh browse
         * load for [kind] (reloading peer sources only when [activeFilter] changed from another
         * filter). When [searchQuery] is active, also starts a search load for [kind].
         */
        fun onSourceConnected(kind: MediaSourceKind) {
            if (!kind.isRealSource || kind !in providersByKind) return
            synchronized(hubLock) {
                val alreadyConnected = isConnectedLocked(kind)
                pendingConnectedKind = if (alreadyConnected) null else kind
                if (alreadyConnected) {
                    knownConnectedKinds.add(kind)
                }
                providersByKind[kind]?.invalidateCache()
                movieCounts.remove(kind)
                persistActiveSource(kind)
                mutableActiveSourceKind.value = kind
                val previousFilter = mutableActiveFilter.value
                mutableActiveFilter.value = MediaFilter.ALL
                startPageZeroLoadLocked(
                    channel = RailChannel.BROWSE,
                    kind = kind,
                    filter = MediaFilter.ALL,
                    query = null,
                    forceRefresh = true,
                )
                if (previousFilter != MediaFilter.ALL) {
                    for (provider in orderedProviders) {
                        if (provider.kind != kind && isConnectedLocked(provider.kind)) {
                            startPageZeroLoadLocked(
                                channel = RailChannel.BROWSE,
                                kind = provider.kind,
                                filter = MediaFilter.ALL,
                                query = null,
                                forceRefresh = false,
                            )
                        }
                    }
                }
                val activeSearch = mutableSearchQuery.value
                if (activeSearch.isNotEmpty()) {
                    startPageZeroLoadLocked(
                        channel = RailChannel.SEARCH,
                        kind = kind,
                        filter = activeSearchFilter,
                        query = activeSearch,
                        forceRefresh = true,
                    )
                }
                publishSnapshotsLocked()
            }
        }

        /**
         * Sets [activeFilter] to [filter] and launches parallel page-0 browse loads for every
         * connected real source, superseding prior browse jobs per source and publishing
         * [browseRails] and [moviesState] atomically.
         */
        fun loadBrowseRails(
            filter: MediaFilter = mutableActiveFilter.value,
            forceRefresh: Boolean = false,
        ) {
            synchronized(hubLock) {
                mutableActiveFilter.value = filter
                for (provider in connectedProvidersLocked()) {
                    startPageZeroLoadLocked(
                        channel = RailChannel.BROWSE,
                        kind = provider.kind,
                        filter = filter,
                        query = null,
                        forceRefresh = forceRefresh,
                    )
                }
                publishSnapshotsLocked()
            }
        }

        /**
         * Starts page-0 browse loads only for connected real sources whose browse rail is
         * [SourceRailContent.Idle] or loaded for a different filter than [filter], skipping rails
         * that are already [SourceRailContent.Ready], [SourceRailContent.Failed], or loading for
         * [filter].
         */
        fun ensureBrowseRailsLoaded(filter: MediaFilter = mutableActiveFilter.value) {
            synchronized(hubLock) {
                var changed = mutableActiveFilter.value != filter
                mutableActiveFilter.value = filter
                for (provider in connectedProvidersLocked()) {
                    val slot = browseSlots.getOrPut(provider.kind) { RailSlot() }
                    if (slotNeedsBrowseLoadLocked(slot, filter)) {
                        startPageZeroLoadLocked(
                            channel = RailChannel.BROWSE,
                            kind = provider.kind,
                            filter = filter,
                            query = null,
                            forceRefresh = false,
                        )
                        changed = true
                    }
                }
                if (changed) {
                    publishSnapshotsLocked()
                }
            }
        }

        /** Appends the next browse page for [kind] without clearing already loaded movies. */
        fun loadMoreBrowse(kind: MediaSourceKind) {
            loadMore(channel = RailChannel.BROWSE, kind = kind)
        }

        /**
         * Fans out parallel page-0 searches across all connected real sources on the isolated
         * search channel without mutating [browseRails]. Blank queries invoke [clearSearch].
         */
        fun searchMovies(
            query: String,
            filter: MediaFilter = MediaFilter.ALL,
            forceRefresh: Boolean = false,
        ) {
            val clean = query.trim()
            if (clean.isEmpty()) {
                clearSearch()
                return
            }
            synchronized(hubLock) {
                val connected = connectedProvidersLocked()
                val alreadyCovered =
                    !forceRefresh &&
                        clean == mutableSearchQuery.value &&
                        filter == activeSearchFilter &&
                        connected.all { provider -> searchSlotCoversLocked(provider.kind, clean, filter) }
                if (alreadyCovered) return
                mutableSearchQuery.value = clean
                activeSearchFilter = filter
                for (provider in connected) {
                    startPageZeroLoadLocked(
                        channel = RailChannel.SEARCH,
                        kind = provider.kind,
                        filter = filter,
                        query = clean,
                        forceRefresh = forceRefresh,
                    )
                }
                publishSnapshotsLocked()
            }
        }

        /** Appends the next search page for [kind] without clearing already loaded search results. */
        fun loadMoreSearch(kind: MediaSourceKind) {
            loadMore(channel = RailChannel.SEARCH, kind = kind)
        }

        /**
         * Cancels all in-flight search jobs, resets all search slots to [SourceRailContent.Idle],
         * clears [searchQuery] and [searchRails], and leaves [browseRails] untouched.
         */
        fun clearSearch() {
            synchronized(hubLock) {
                for (slot in searchSlots.values) {
                    resetSlotLocked(slot)
                }
                mutableSearchQuery.value = ""
                activeSearchFilter = MediaFilter.ALL
                publishSnapshotsLocked()
            }
        }

        /**
         * Retries a failed browse tail page for [kind] without clearing loaded items, or
         * invalidates [kind]'s cache and reloads page 0 for [kind] only.
         */
        fun retryBrowseSource(kind: MediaSourceKind) {
            if (!kind.isRealSource) return
            synchronized(hubLock) {
                if (retrySourceLocked(RailChannel.BROWSE, kind)) {
                    publishSnapshotsLocked()
                }
            }
        }

        /**
         * Retries a failed search tail page for [kind] without clearing loaded items, or reloads
         * page 0 for [kind] only with the active [searchQuery].
         */
        fun retrySearchSource(kind: MediaSourceKind) {
            if (!kind.isRealSource) return
            synchronized(hubLock) {
                if (retrySourceLocked(RailChannel.SEARCH, kind)) {
                    publishSnapshotsLocked()
                }
            }
        }

        /**
         * Returns every connected real source currently blocked on [reason] in either browse or
         * search (whether on page 0 or on a tail [SourcePageError]).
         */
        fun sourcesNeedingPermission(reason: SourceLoadFailureReason): Set<MediaSourceKind> =
            synchronized(hubLock) {
                val searchActive = mutableSearchQuery.value.isNotEmpty()
                orderedProviders
                    .asSequence()
                    .map { it.kind }
                    .filter { isConnectedOrPendingLocked(it) }
                    .filter { kind ->
                        val browseBlocked = browseSlots[kind]?.content?.hasFailureReason(reason) == true
                        val searchBlocked = searchActive && searchSlots[kind]?.content?.hasFailureReason(reason) == true
                        browseBlocked || searchBlocked
                    }.toCollection(LinkedHashSet())
            }

        /**
         * Retries only connected real sources whose browse or search rail is currently failed (page
         * 0 or tail [SourcePageError]) with [reason], leaving every healthy rail untouched.
         */
        fun retryFailedSources(reason: SourceLoadFailureReason) {
            synchronized(hubLock) {
                val searchActive = mutableSearchQuery.value.isNotEmpty()
                var changed = false
                for (provider in orderedProviders) {
                    val kind = provider.kind
                    if (!isConnectedOrPendingLocked(kind)) continue
                    if (browseSlots[kind]?.content?.hasFailureReason(reason) == true) {
                        changed = retrySourceLocked(RailChannel.BROWSE, kind) || changed
                    }
                    if (searchActive && searchSlots[kind]?.content?.hasFailureReason(reason) == true) {
                        changed = retrySourceLocked(RailChannel.SEARCH, kind) || changed
                    }
                }
                if (changed) {
                    publishSnapshotsLocked()
                }
            }
        }

        /**
         * Starts loading movies on [appScope]. When [searchQuery] is null or blank, loads browse
         * rails across all connected real sources for [filter]; otherwise runs a legacy scoped load
         * on the active source's browse slot.
         */
        fun refreshMovies(
            filter: MediaFilter = mutableActiveFilter.value,
            searchQuery: String? = null,
        ) {
            val cleanQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanQuery == null) {
                loadBrowseRails(filter = filter, forceRefresh = false)
                return
            }
            synchronized(hubLock) {
                val kind = mutableActiveSourceKind.value ?: return
                mutableActiveFilter.value = filter
                startPageZeroLoadLocked(
                    channel = RailChannel.BROWSE,
                    kind = kind,
                    filter = filter,
                    query = cleanQuery,
                    forceRefresh = false,
                )
                publishSnapshotsLocked()
            }
        }

        /** Ensures browse rails are loaded for [filter] across connected real sources. */
        fun ensureMoviesLoaded(filter: MediaFilter = mutableActiveFilter.value) {
            ensureBrowseRailsLoaded(filter = filter)
        }

        /**
         * Loads page 0 from the currently active [MediaSourceKind] using [filter] and optional
         * [searchQuery] on [appScope] so caller cancellation cannot strand [moviesState] in
         * [SourceMoviesState.Loading]. Returns [SourceMoviesState.Idle] when no source is active.
         */
        suspend fun loadMovies(
            filter: MediaFilter = MediaFilter.ALL,
            searchQuery: String? = null,
        ): SourceMoviesState {
            val cleanQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
            val started =
                synchronized(hubLock) {
                    val kind = mutableActiveSourceKind.value ?: return SourceMoviesState.Idle
                    mutableActiveFilter.value = filter
                    val job =
                        startPageZeroLoadLocked(
                            channel = RailChannel.BROWSE,
                            kind = kind,
                            filter = filter,
                            query = cleanQuery,
                            forceRefresh = false,
                        )
                    publishSnapshotsLocked()
                    kind to job
                }
            val (kind, job) = started
            return try {
                val content = job.await()
                projectSlotToMoviesState(kind = kind, content = content, filter = filter, query = cleanQuery)
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive) throw e
                mutableMoviesState.value
            }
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
         * Disconnects the provider for [kind] (defaults to [activeSourceKind]), cancels and resets
         * only [kind]'s browse and search slots, clears [kind]'s cached movie count, and leaves
         * peer sources' rails intact. When disconnecting the active source, promotes the next
         * connected real source and loads its browse rail only if it is [SourceRailContent.Idle].
         */
        fun disconnect(kind: MediaSourceKind? = mutableActiveSourceKind.value) {
            val target = kind ?: return
            providersByKind[target]?.disconnect()
            synchronized(hubLock) {
                if (pendingConnectedKind == target) {
                    pendingConnectedKind = null
                }
                knownConnectedKinds.remove(target)
                movieCounts.remove(target)
                browseSlots[target]?.let(::resetSlotLocked)
                searchSlots[target]?.let(::resetSlotLocked)
                if (target == mutableActiveSourceKind.value) {
                    val nextActive =
                        orderedProviders
                            .firstOrNull { it.kind != target && it.connectionSummary.value.connected }
                            ?.kind
                    mutableActiveSourceKind.value = nextActive
                    persistActiveSource(nextActive)
                    if (nextActive != null && browseSlots[nextActive]?.content is SourceRailContent.Idle) {
                        startPageZeroLoadLocked(
                            channel = RailChannel.BROWSE,
                            kind = nextActive,
                            filter = mutableActiveFilter.value,
                            query = null,
                            forceRefresh = false,
                        )
                    }
                }
                publishSnapshotsLocked()
            }
        }

        private fun handleProviderUpdate(summaries: List<SourceSummary>) {
            synchronized(hubLock) {
                val newlyConnected = reconcileConnectionChangesLocked(summaries)
                resolveActiveSourceLocked(summaries)
                startSearchForNewlyConnectedLocked(newlyConnected)
                publishSnapshotsLocked(summariesOverride = summaries)
            }
        }

        private fun reconcileConnectionChangesLocked(summaries: List<SourceSummary>): List<MediaSourceKind> {
            val newlyConnected = mutableListOf<MediaSourceKind>()
            for (summary in summaries) {
                val kind = summary.kind
                if (!kind.isRealSource) continue
                val wasConnected = kind in knownConnectedKinds
                if (summary.connected) {
                    if (pendingConnectedKind == kind) {
                        pendingConnectedKind = null
                    }
                    if (!wasConnected) {
                        knownConnectedKinds.add(kind)
                        newlyConnected.add(kind)
                    }
                } else if (kind != pendingConnectedKind && wasConnected) {
                    knownConnectedKinds.remove(kind)
                    movieCounts.remove(kind)
                    browseSlots[kind]?.let(::resetSlotLocked)
                    searchSlots[kind]?.let(::resetSlotLocked)
                }
            }
            return newlyConnected
        }

        private fun resolveActiveSourceLocked(summaries: List<SourceSummary>) {
            val activeKind = mutableActiveSourceKind.value
            val activeIsPending = activeKind != null && activeKind == pendingConnectedKind
            val activeIsConnected =
                activeKind != null &&
                    (activeIsPending || summaries.any { it.kind == activeKind && it.connected && it.kind.isRealSource })
            val resolved =
                if (activeIsConnected) {
                    activeKind
                } else {
                    summaries.firstOrNull { it.connected && it.kind.isRealSource }?.kind
                }
            if (resolved != activeKind) {
                persistActiveSource(resolved)
                mutableActiveSourceKind.value = resolved
                if (activeKind != null && resolved != null && browseSlots[resolved]?.content is SourceRailContent.Idle) {
                    startPageZeroLoadLocked(
                        channel = RailChannel.BROWSE,
                        kind = resolved,
                        filter = mutableActiveFilter.value,
                        query = null,
                        forceRefresh = false,
                    )
                }
            }
        }

        private fun startSearchForNewlyConnectedLocked(newlyConnected: List<MediaSourceKind>) {
            val activeSearch = mutableSearchQuery.value
            if (activeSearch.isEmpty()) return
            for (kind in newlyConnected) {
                if (!searchSlotCoversLocked(kind, activeSearch, activeSearchFilter)) {
                    startPageZeroLoadLocked(
                        channel = RailChannel.SEARCH,
                        kind = kind,
                        filter = activeSearchFilter,
                        query = activeSearch,
                        forceRefresh = false,
                    )
                }
            }
        }

        private fun loadMore(
            channel: RailChannel,
            kind: MediaSourceKind,
        ) {
            if (!kind.isRealSource) return
            synchronized(hubLock) {
                if (loadMoreLocked(channel, kind)) {
                    publishSnapshotsLocked()
                }
            }
        }

        private fun loadMoreLocked(
            channel: RailChannel,
            kind: MediaSourceKind,
        ): Boolean {
            val provider = activeProviderForChannelLocked(channel, kind) ?: return false
            val slot = slotsFor(channel)[kind]
            val ready = slot?.content as? SourceRailContent.Ready
            val cursor = ready?.takeIf { it.canLoadMore }?.nextCursor
            if (slot == null || ready == null || cursor == null || slot.pageJob?.isActive == true) {
                return false
            }
            val request =
                PageLoadRequest(
                    channel = channel,
                    generation = slot.generation,
                    kind = kind,
                    provider = provider,
                    filter = slot.filter,
                    query = slot.query,
                    cursor = cursor,
                    forceRefresh = false,
                )
            slot.content = ready.copy(isLoadingMore = true, loadMoreError = null)
            val job = appScope.launch { executeLoadMore(request) }
            if (slot.generation == request.generation && job.isActive) {
                slot.pageJob = job
            }
            return true
        }

        private fun retrySourceLocked(
            channel: RailChannel,
            kind: MediaSourceKind,
        ): Boolean {
            val provider = activeProviderForChannelLocked(channel, kind) ?: return false
            val slot = slotsFor(channel).getOrPut(kind) { RailSlot() }
            val ready = slot.content as? SourceRailContent.Ready
            if (ready != null && ready.loadMoreError != null) {
                return loadMoreLocked(channel, kind)
            }
            if (channel == RailChannel.BROWSE) {
                provider.invalidateCache()
                startPageZeroLoadLocked(
                    channel = RailChannel.BROWSE,
                    kind = kind,
                    filter = mutableActiveFilter.value,
                    query = null,
                    forceRefresh = true,
                )
            } else {
                startPageZeroLoadLocked(
                    channel = RailChannel.SEARCH,
                    kind = kind,
                    filter = activeSearchFilter,
                    query = mutableSearchQuery.value,
                    forceRefresh = true,
                )
            }
            return true
        }

        private fun activeProviderForChannelLocked(
            channel: RailChannel,
            kind: MediaSourceKind,
        ): MediaSourceProvider? {
            val channelActive = channel == RailChannel.BROWSE || mutableSearchQuery.value.isNotEmpty()
            return if (channelActive && isConnectedOrPendingLocked(kind)) providersByKind[kind] else null
        }

        private fun startPageZeroLoadLocked(
            channel: RailChannel,
            kind: MediaSourceKind,
            filter: MediaFilter,
            query: String?,
            forceRefresh: Boolean,
        ): Deferred<SourceRailContent> {
            val slot = slotsFor(channel).getOrPut(kind) { RailSlot() }
            slot.generation += 1L
            slot.initialJob?.cancel()
            slot.pageJob?.cancel()
            slot.initialJob = null
            slot.pageJob = null
            slot.filter = filter
            slot.query = query

            val provider = providersByKind[kind]
            if (provider == null) {
                val missing = SourceRailContent.Failed(unavailableMessage(kind))
                slot.content = missing
                return CompletableDeferred(missing)
            }

            slot.content = SourceRailContent.Loading
            val request =
                PageLoadRequest(
                    channel = channel,
                    generation = slot.generation,
                    kind = kind,
                    provider = provider,
                    filter = filter,
                    query = query,
                    cursor = null,
                    forceRefresh = forceRefresh,
                )
            val job = appScope.async { executePageZeroLoad(request) }
            if (slot.generation == request.generation && job.isActive) {
                slot.initialJob = job
            }
            return job
        }

        private suspend fun executePageZeroLoad(request: PageLoadRequest): SourceRailContent {
            val outcome =
                try {
                    loadInitialNonEmptyPage(request)
                } catch (e: CancellationException) {
                    synchronized(hubLock) {
                        val slot = slotsFor(request.channel)[request.kind]
                        if (slot != null && slot.generation == request.generation && slot.content is SourceRailContent.Loading) {
                            slot.content = SourceRailContent.Idle
                            slot.initialJob = null
                            publishSnapshotsLocked()
                        }
                    }
                    throw e
                }

            val nextContent =
                toPageZeroContent(
                    result = outcome.result,
                    fallbackTotalCount = outcome.fallbackTotalCount,
                    stalled = outcome.stalled,
                )
            synchronized(hubLock) {
                val slot = slotsFor(request.channel)[request.kind]
                if (slot != null && slot.generation == request.generation) {
                    slot.content = nextContent
                    slot.initialJob = null
                    if (nextContent is SourceRailContent.Ready) {
                        maybeRecordAuthoritativeCountLocked(
                            request = request,
                            resolvedTotal = nextContent.totalCount,
                            loadedCount = nextContent.movies.size,
                            hasMore = nextContent.hasMore,
                        )
                    }
                    publishSnapshotsLocked()
                }
            }
            return nextContent
        }

        private suspend fun loadInitialNonEmptyPage(request: PageLoadRequest): InitialPageOutcome {
            var currentResult = invokePageLoad(request, cursor = null, forceRefresh = request.forceRefresh)
            var fallbackTotalCount = currentResult.getOrNull()?.totalCount
            var lastCursor: String? = null
            var hops = 0
            while (hops < MAX_EMPTY_PAGE_ZERO_HOPS) {
                val page = currentResult.getOrNull() ?: break
                val nextCursor = page.nextCursor
                val canAdvance = page.items.isEmpty() && page.hasMore && nextCursor != null
                if (!canAdvance) break
                if (nextCursor == lastCursor) {
                    return InitialPageOutcome(
                        result = currentResult,
                        fallbackTotalCount = fallbackTotalCount,
                        stalled = true,
                    )
                }
                if (!isSlotGenerationCurrent(request)) break
                currentCoroutineContext().ensureActive()
                lastCursor = nextCursor
                hops++
                currentResult = invokePageLoad(request, cursor = nextCursor, forceRefresh = false)
                currentResult.getOrNull()?.totalCount?.let { fallbackTotalCount = it }
            }
            val finalPage = currentResult.getOrNull()
            val stalled = finalPage != null && lastCursor != null && finalPage.nextCursor == lastCursor
            return InitialPageOutcome(
                result = currentResult,
                fallbackTotalCount = fallbackTotalCount,
                stalled = stalled,
            )
        }

        private fun isSlotGenerationCurrent(request: PageLoadRequest): Boolean =
            synchronized(hubLock) {
                slotsFor(request.channel)[request.kind]?.generation == request.generation
            }

        private suspend fun executeLoadMore(request: PageLoadRequest) {
            val requestedCursor = request.cursor ?: return
            val result =
                try {
                    invokePageLoad(request, cursor = requestedCursor, forceRefresh = false)
                } catch (e: CancellationException) {
                    synchronized(hubLock) {
                        val slot = slotsFor(request.channel)[request.kind]
                        val current = slot?.content as? SourceRailContent.Ready
                        if (slot != null && slot.generation == request.generation && current != null && current.isLoadingMore) {
                            slot.content = current.copy(isLoadingMore = false)
                            slot.pageJob = null
                            publishSnapshotsLocked()
                        }
                    }
                    throw e
                }

            synchronized(hubLock) {
                val slot = slotsFor(request.channel)[request.kind] ?: return
                if (slot.generation != request.generation) return
                val current = slot.content as? SourceRailContent.Ready ?: return
                slot.pageJob = null
                slot.content = mergeTailPage(current = current, requestedCursor = requestedCursor, result = result)
                val updated = slot.content as? SourceRailContent.Ready
                if (updated != null && result.isSuccess) {
                    maybeRecordAuthoritativeCountLocked(
                        request = request,
                        resolvedTotal = updated.totalCount,
                        loadedCount = updated.movies.size,
                        hasMore = updated.hasMore,
                    )
                }
                publishSnapshotsLocked()
            }
        }

        private suspend fun invokePageLoad(
            request: PageLoadRequest,
            cursor: String?,
            forceRefresh: Boolean,
        ): Result<MoviePage> =
            runCatching {
                request.provider.loadMoviesPage(
                    filter = request.filter,
                    searchQuery = request.query,
                    cursor = cursor,
                    pageSize = DEFAULT_MOVIE_PAGE_SIZE,
                    forceRefresh = forceRefresh,
                )
            }.fold(
                onSuccess = { it },
                onFailure = { error ->
                    when (error) {
                        is CancellationException -> throw error
                        is Error -> throw error
                        else -> Result.failure(error)
                    }
                },
            )

        private fun maybeRecordAuthoritativeCountLocked(
            request: PageLoadRequest,
            resolvedTotal: Int?,
            loadedCount: Int,
            hasMore: Boolean,
        ) {
            if (request.channel != RailChannel.BROWSE || request.filter != MediaFilter.ALL || request.query != null) {
                return
            }
            if (resolvedTotal != null) {
                movieCounts[request.kind] = resolvedTotal
            } else if (!hasMore) {
                movieCounts[request.kind] = loadedCount
            }
        }

        private fun slotNeedsBrowseLoadLocked(
            slot: RailSlot,
            filter: MediaFilter,
        ): Boolean =
            when (slot.content) {
                SourceRailContent.Idle -> slot.initialJob?.isActive != true
                SourceRailContent.Loading -> slot.filter != filter || slot.query != null || slot.initialJob?.isActive != true
                is SourceRailContent.Ready,
                is SourceRailContent.Failed,
                -> slot.filter != filter || slot.query != null
            }

        private fun searchSlotCoversLocked(
            kind: MediaSourceKind,
            cleanQuery: String,
            filter: MediaFilter,
        ): Boolean {
            val slot = searchSlots[kind] ?: return false
            return slot.query == cleanQuery && slot.filter == filter && slot.content !is SourceRailContent.Idle
        }

        private fun resetSlotLocked(slot: RailSlot) {
            slot.generation += 1L
            slot.initialJob?.cancel()
            slot.pageJob?.cancel()
            slot.initialJob = null
            slot.pageJob = null
            slot.content = SourceRailContent.Idle
            slot.filter = MediaFilter.ALL
            slot.query = null
        }

        private fun slotsFor(channel: RailChannel): MutableMap<MediaSourceKind, RailSlot> =
            when (channel) {
                RailChannel.BROWSE -> browseSlots
                RailChannel.SEARCH -> searchSlots
            }

        private fun isConnectedLocked(kind: MediaSourceKind): Boolean = providersByKind[kind]?.connectionSummary?.value?.connected == true

        private fun isConnectedOrPendingLocked(kind: MediaSourceKind): Boolean = isConnectedLocked(kind) || pendingConnectedKind == kind

        private fun connectedProvidersLocked(): List<MediaSourceProvider> = orderedProviders.filter { isConnectedOrPendingLocked(it.kind) }

        private fun persistActiveSource(kind: MediaSourceKind?) {
            prefs.edit {
                if (kind != null) {
                    putString(KEY_ACTIVE_SOURCE, kind.storageKey)
                } else {
                    remove(KEY_ACTIVE_SOURCE)
                }
            }
        }

        private fun publishSnapshotsLocked(summariesOverride: List<SourceSummary>? = null) {
            val summaries = buildSummariesLocked(summariesOverride)
            val connected = summaries.filter { it.connected && it.kind.isRealSource }
            mutableSourceSummaries.value = summaries
            mutableConnectedRealSources.value = connected
            mutableBrowseRails.value = buildBrowseRailsLocked(connected)
            mutableSearchRails.value = buildSearchRailsLocked(connected)
            mutableMoviesState.value = projectMoviesStateLocked()
        }

        private fun buildSummariesLocked(summariesOverride: List<SourceSummary>?): List<SourceSummary> {
            val activeKind = mutableActiveSourceKind.value
            val raw = summariesOverride ?: orderedProviders.map { it.connectionSummary.value }
            return raw.map { summary ->
                summary.copy(
                    active = summary.kind == activeKind,
                    movieCount = if (summary.connected) movieCounts[summary.kind] else null,
                )
            }
        }

        private fun buildBrowseRailsLocked(connected: List<SourceSummary>): List<SourceRail> {
            val defaultFilter = mutableActiveFilter.value
            return connected.map { summary ->
                val slot = browseSlots[summary.kind]
                if (slot == null) {
                    SourceRail(source = summary, filter = defaultFilter, query = null, content = SourceRailContent.Idle)
                } else {
                    val railFilter = if (slot.content is SourceRailContent.Idle) defaultFilter else slot.filter
                    SourceRail(source = summary, filter = railFilter, query = slot.query, content = slot.content)
                }
            }
        }

        private fun buildSearchRailsLocked(connected: List<SourceSummary>): List<SourceRail> {
            val cleanQuery = mutableSearchQuery.value
            if (cleanQuery.isEmpty()) return emptyList()
            return connected.map { summary ->
                val slot = searchSlots[summary.kind]
                if (slot == null) {
                    SourceRail(
                        source = summary,
                        filter = activeSearchFilter,
                        query = cleanQuery,
                        content = SourceRailContent.Idle,
                    )
                } else {
                    SourceRail(
                        source = summary,
                        filter = slot.filter,
                        query = slot.query ?: cleanQuery,
                        content = slot.content,
                    )
                }
            }
        }

        private fun projectMoviesStateLocked(): SourceMoviesState {
            val activeKind = mutableActiveSourceKind.value ?: return SourceMoviesState.Idle
            val slot = browseSlots[activeKind] ?: return SourceMoviesState.Idle
            return projectSlotToMoviesState(
                kind = activeKind,
                content = slot.content,
                filter = slot.filter,
                query = slot.query,
            )
        }

        private enum class RailChannel {
            BROWSE,
            SEARCH,
        }

        private class RailSlot(
            var generation: Long = 0L,
            var initialJob: Deferred<SourceRailContent>? = null,
            var pageJob: Job? = null,
            var content: SourceRailContent = SourceRailContent.Idle,
            var filter: MediaFilter = MediaFilter.ALL,
            var query: String? = null,
        )

        private data class PageLoadRequest(
            val channel: RailChannel,
            val generation: Long,
            val kind: MediaSourceKind,
            val provider: MediaSourceProvider,
            val filter: MediaFilter,
            val query: String?,
            val cursor: String?,
            val forceRefresh: Boolean,
        )

        private data class InitialPageOutcome(
            val result: Result<MoviePage>,
            val fallbackTotalCount: Int?,
            val stalled: Boolean,
        )

        companion object {
            const val PREFS_NAME = "media_source_hub"
            const val KEY_ACTIVE_SOURCE = "active_source_kind"
            private const val MAX_EMPTY_PAGE_ZERO_HOPS = 3
        }
    }

private fun toPageZeroContent(
    result: Result<MoviePage>,
    fallbackTotalCount: Int? = null,
    stalled: Boolean = false,
): SourceRailContent =
    result.fold(
        onSuccess = { page ->
            val uniqueMovies = page.items.distinctBy { it.id }
            val hasMore = !stalled && page.hasMore && page.nextCursor != null
            val rawTotal = page.totalCount ?: fallbackTotalCount
            val resolvedTotal =
                if (!hasMore && rawTotal == page.items.size) {
                    uniqueMovies.size
                } else {
                    rawTotal
                }
            SourceRailContent.Ready(
                movies = uniqueMovies,
                totalCount = resolvedTotal,
                nextCursor = if (hasMore) page.nextCursor else null,
                hasMore = hasMore,
                isLoadingMore = false,
                loadMoreError = null,
            )
        },
        onFailure = { error ->
            SourceRailContent.Failed(
                message = error.message?.takeIf { it.isNotBlank() } ?: DEFAULT_PAGE_ERROR,
                reason = (error as? SourceLoadException)?.reason ?: SourceLoadFailureReason.Other,
            )
        },
    )

private fun mergeTailPage(
    current: SourceRailContent.Ready,
    requestedCursor: String,
    result: Result<MoviePage>,
): SourceRailContent.Ready =
    result.fold(
        onSuccess = { page ->
            val existingIds = current.movies.mapTo(HashSet(current.movies.size)) { it.id }
            val uniqueNew = page.items.distinctBy { it.id }.filter { it.id !in existingIds }
            val mergedMovies = if (uniqueNew.isEmpty()) current.movies else current.movies + uniqueNew
            val resolvedTotal = page.totalCount ?: current.totalCount
            val stalled =
                page.nextCursor == requestedCursor ||
                    (uniqueNew.isEmpty() && resolvedTotal == null)
            val nextHasMore = !stalled && page.hasMore && page.nextCursor != null
            current.copy(
                movies = mergedMovies,
                totalCount = resolvedTotal,
                nextCursor = if (nextHasMore) page.nextCursor else null,
                hasMore = nextHasMore,
                isLoadingMore = false,
                loadMoreError = null,
            )
        },
        onFailure = { error ->
            current.copy(
                isLoadingMore = false,
                loadMoreError =
                    SourcePageError(
                        message = error.message?.takeIf { it.isNotBlank() } ?: DEFAULT_PAGE_ERROR,
                        reason = (error as? SourceLoadException)?.reason ?: SourceLoadFailureReason.Other,
                    ),
            )
        },
    )

private fun SourceRailContent.hasFailureReason(reason: SourceLoadFailureReason): Boolean =
    when (this) {
        is SourceRailContent.Failed -> this.reason == reason
        is SourceRailContent.Ready -> this.loadMoreError?.reason == reason
        SourceRailContent.Idle,
        SourceRailContent.Loading,
        -> false
    }

private fun projectSlotToMoviesState(
    kind: MediaSourceKind,
    content: SourceRailContent,
    filter: MediaFilter,
    query: String?,
): SourceMoviesState =
    when (content) {
        SourceRailContent.Idle -> SourceMoviesState.Idle
        SourceRailContent.Loading -> SourceMoviesState.Loading
        is SourceRailContent.Ready ->
            SourceMoviesState.Ready(
                sourceKind = kind,
                movies = content.movies,
                filter = filter,
                query = query,
            )
        is SourceRailContent.Failed ->
            SourceMoviesState.Failed(
                sourceKind = kind,
                message = content.message,
                reason = content.reason,
            )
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

private const val DEFAULT_PAGE_ERROR = "Unable to load movies"
