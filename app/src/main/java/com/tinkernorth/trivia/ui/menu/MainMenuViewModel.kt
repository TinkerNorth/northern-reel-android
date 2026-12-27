// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.composer.MainMenuComposer
import com.tinkernorth.trivia.core.model.Catalog
import com.tinkernorth.trivia.core.model.PackEntry
import com.tinkernorth.trivia.core.net.splitUriReference
import com.tinkernorth.trivia.core.slideshow.SlideThemeChoice
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceMoviesState
import com.tinkernorth.trivia.core.sources.SourceRail
import com.tinkernorth.trivia.core.sources.SourceRailContent
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.core.sources.isRealSource
import com.tinkernorth.trivia.core.sources.toFeaturedMovieInfo
import com.tinkernorth.trivia.source.catalog.BundledPack
import com.tinkernorth.trivia.source.catalog.CatalogSource
import com.tinkernorth.trivia.source.catalog.CatalogState
import com.tinkernorth.trivia.source.session.SavedPackQuality
import com.tinkernorth.trivia.source.session.SavedPackStore
import com.tinkernorth.trivia.source.session.SessionCoordinator
import com.tinkernorth.trivia.source.sources.MediaSourceHub
import com.tinkernorth.trivia.source.store.DEFAULT_SERVER
import com.tinkernorth.trivia.source.store.DonatePillStore
import com.tinkernorth.trivia.source.store.OnboardingState
import com.tinkernorth.trivia.source.store.OnboardingStore
import com.tinkernorth.trivia.source.store.ServerState
import com.tinkernorth.trivia.source.store.ServerStore
import com.tinkernorth.trivia.source.store.SlideshowPreferences
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.source.system.needsLocalNetworkPermission
import com.tinkernorth.trivia.source.update.UpdateNotices
import com.tinkernorth.trivia.ui.packs.STARTER_ID
import com.tinkernorth.trivia.ui.packs.savedRowId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

/** One selectable trivia pack offered on the Movie Night staging screen. */
data class SelectableTriviaPack(
    val key: String,
    val entry: PackEntry,
    @param:StringRes val availabilityRes: Int,
    val playable: Boolean,
    val isBundled: Boolean = false,
)

/** Combined list of bundled, offline saved, and remote server trivia packs for Show Setup. */
data class AvailablePacksState(
    val packs: List<SelectableTriviaPack> = listOf(bundledSelectablePack()),
    val catalog: Catalog? = BundledPack.catalog,
    val catalogUrl: String = "",
    val loading: Boolean = false,
    val serverHost: String? = null,
)

/** Grouped store and hub collaborators injected into [MainMenuViewModel]. */
class MainMenuDependencies
    @Inject
    constructor(
        val mediaSourceHub: MediaSourceHub,
        val catalogSource: CatalogSource,
        val savedPackStore: SavedPackStore,
        val serverStore: ServerStore,
        val slideshowPreferences: SlideshowPreferencesStore,
        val onboardingStore: OnboardingStore,
    )

/**
 * Coordinates the Trivia-first home screen, optional connected movie libraries via
 * [MediaSourceHub], trivia pack staging, slide theme and pre-show preferences, onboarding state,
 * and kept session controls. Preserves [uiState] and the 5-argument internal constructor for
 * existing main-menu unit tests.
 */
@HiltViewModel
class MainMenuViewModel internal constructor(
    composer: MainMenuComposer,
    private val coordinator: SessionCoordinator,
    private val reminder: DonatePillStore,
    private val updates: UpdateNotices,
    dependencies: MainMenuDependencies?,
    private val nowMs: () -> Long,
) : ViewModel() {
    @Inject
    constructor(
        composer: MainMenuComposer,
        coordinator: SessionCoordinator,
        reminder: DonatePillStore,
        updates: UpdateNotices,
        dependencies: MainMenuDependencies,
    ) : this(
        composer = composer,
        coordinator = coordinator,
        reminder = reminder,
        updates = updates,
        dependencies = dependencies,
        nowMs = System::currentTimeMillis,
    )

    internal constructor(
        composer: MainMenuComposer,
        coordinator: SessionCoordinator,
        reminder: DonatePillStore,
        updates: UpdateNotices,
        nowMs: () -> Long,
    ) : this(
        composer = composer,
        coordinator = coordinator,
        reminder = reminder,
        updates = updates,
        dependencies = null,
        nowMs = nowMs,
    )

    private val mediaSourceHub: MediaSourceHub? = dependencies?.mediaSourceHub
    private val catalogSource: CatalogSource? = dependencies?.catalogSource
    private val savedPackStore: SavedPackStore? = dependencies?.savedPackStore
    private val serverStore: ServerStore? = dependencies?.serverStore
    private val slideshowPreferences: SlideshowPreferencesStore? = dependencies?.slideshowPreferences
    private val onboardingStore: OnboardingStore? = dependencies?.onboardingStore

    private val clockChanged = MutableStateFlow(nowMs())
    private val mutableFilter = MutableStateFlow(MediaFilter.ALL)
    private val mutableSearchQuery = MutableStateFlow(mediaSourceHub?.searchQuery?.value.orEmpty())
    private val mutableIsSearchMode = MutableStateFlow(mediaSourceHub?.searchQuery?.value?.isNotEmpty() == true)
    private val mutableVoiceSearchError = MutableStateFlow<VoiceSearchFeedback?>(null)
    private val mutableBrowseFocusedMovieRef = MutableStateFlow<FocusedMovieRef?>(null)
    private val mutableSearchFocusedMovieRef = MutableStateFlow<FocusedMovieRef?>(null)
    private val mutableFocusedMovieRef = MutableStateFlow<FocusedMovieRef?>(null)
    private val mutablePendingFocusFirstSearchResult = MutableStateFlow(false)
    private var searchDebounceJob: Job? = null

    init {
        mediaSourceHub?.let { hub ->
            viewModelScope.launch {
                combine(
                    hub.connectedRealSources,
                    hub.browseRails,
                ) { connected, rails ->
                    connected to rails
                }.collect { (connected, rails) ->
                    if (connected.isEmpty()) {
                        if (mutableIsSearchMode.value || mutableSearchQuery.value.isNotEmpty() || hub.searchQuery.value.isNotEmpty()) {
                            exitSearch()
                        }
                        mutableBrowseFocusedMovieRef.value = null
                        mutableSearchFocusedMovieRef.value = null
                        mutableFocusedMovieRef.value = null
                        mutablePendingFocusFirstSearchResult.value = false
                        mutableVoiceSearchError.value = null
                    } else if (rails.any { it.content is SourceRailContent.Idle }) {
                        hub.ensureBrowseRailsLoaded(hub.activeFilter.value)
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<MainMenuUiState> =
        combine(composer.state, clockChanged) { state, _ -> state }
            .transformLatest { state ->
                var now = nowMs()
                emit(mainMenuUiStateOf(state, now))
                val deadline = state.kept?.movieStartsAtMs
                while (deadline != null && now < deadline) {
                    delay(deadline - now)
                    now = nowMs()
                    emit(mainMenuUiStateOf(state, now))
                }
            }.stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                mainMenuUiStateOf(composer.state.value, nowMs()),
            )

    val onboardingState: StateFlow<OnboardingState> =
        onboardingStore?.state ?: MutableStateFlow(OnboardingState())

    val activeSourceKind: StateFlow<MediaSourceKind?> =
        mediaSourceHub?.activeSourceKind ?: MutableStateFlow(null)

    val connectedSources: StateFlow<List<SourceSummary>> =
        mediaSourceHub?.connectedRealSources ?: MutableStateFlow(emptyList())

    val sourceSummaries: StateFlow<List<SourceSummary>> =
        mediaSourceHub?.sourceSummaries ?: MutableStateFlow(emptyList())

    val sourceMoviesState: StateFlow<SourceMoviesState> =
        mediaSourceHub?.moviesState ?: MutableStateFlow(SourceMoviesState.Idle)

    val browseRails: StateFlow<List<SourceRail>> =
        mediaSourceHub
            ?.browseRails
            ?.map(::orderRails)
            ?.stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                orderRails(mediaSourceHub.browseRails.value),
            ) ?: MutableStateFlow(emptyList())

    val searchRails: StateFlow<List<SourceRail>> =
        mediaSourceHub
            ?.searchRails
            ?.map(::orderRails)
            ?.stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                orderRails(mediaSourceHub.searchRails.value),
            ) ?: MutableStateFlow(emptyList())

    val searchQuery: StateFlow<String> = mutableSearchQuery.asStateFlow()

    val isSearchMode: StateFlow<Boolean> = mutableIsSearchMode.asStateFlow()

    val voiceSearchError: StateFlow<VoiceSearchFeedback?> = mutableVoiceSearchError.asStateFlow()

    val browseFocusedMovieRef: StateFlow<FocusedMovieRef?> = mutableBrowseFocusedMovieRef.asStateFlow()

    val searchFocusedMovieRef: StateFlow<FocusedMovieRef?> = mutableSearchFocusedMovieRef.asStateFlow()

    val focusedMovieRef: StateFlow<FocusedMovieRef?> = mutableFocusedMovieRef.asStateFlow()

    val pendingFocusFirstSearchResult: StateFlow<Boolean> = mutablePendingFocusFirstSearchResult.asStateFlow()

    val activeFilter: StateFlow<MediaFilter> =
        mediaSourceHub?.activeFilter ?: mutableFilter.asStateFlow()

    val slideshowPrefs: StateFlow<SlideshowPreferences> =
        slideshowPreferences?.state ?: MutableStateFlow(SlideshowPreferences())

    val availablePacks: StateFlow<AvailablePacksState> =
        if (catalogSource != null && savedPackStore != null && serverStore != null) {
            combine(
                catalogSource.state,
                serverStore.state,
                savedPackStore.available,
                savedPackStore.savedEntries,
                ::buildAvailablePacksState,
            ).stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                buildAvailablePacksState(
                    catalogSource.state.value,
                    serverStore.state.value,
                    savedPackStore.available.value,
                    savedPackStore.savedEntries.value,
                ),
            )
        } else {
            MutableStateFlow(AvailablePacksState())
        }

    /** True when the configured trivia server requires Android 17+ local network permission. */
    val triviaServerNeedsLocalNetworkPermission: Boolean
        get() {
            val catalogUrl = serverStore?.state?.value?.catalogUrl ?: return false
            return needsLocalNetworkPermission(catalogUrl)
        }

    /** True when any connected movie source failed because Android 17+ local network permission is required. */
    val activeSourceNeedsLocalNetworkPermission: Boolean
        get() {
            if (sourcesNeedingPermission(SourceLoadFailureReason.LocalNetworkRequired).isNotEmpty()) {
                return true
            }
            val failed = sourceMoviesState.value as? SourceMoviesState.Failed ?: return false
            return failed.reason == SourceLoadFailureReason.LocalNetworkRequired
        }

    fun onClockChanged() {
        clockChanged.value = nowMs()
    }

    /** Marks the first-run welcome guide as completed. */
    fun completeWelcome() {
        onboardingStore?.markWelcomeCompleted()
    }

    /** Permanently dismisses the quiet Connections notice card on the home screen. */
    fun dismissConnectionsNotice() {
        onboardingStore?.dismissConnectionsNotice()
    }

    /** Resume: a paused trivia plays on from where it stood; one not started shows its ready card. */
    fun resume() = coordinator.resume()

    /** Start over, confirmed: the kept trivia plays again from its first question. */
    fun startOver() = coordinator.startOver()

    /** Stop trivia, confirmed: the kept trivia goes, with its snapshot and its folder. */
    fun stop() = coordinator.stop()

    /** Not now on the support reminder: it stays away for a day. */
    fun putOffSupportReminder() = reminder.dismiss(nowMs())

    /** Skip this version on the update notice: that release is no longer offered. */
    fun skipUpdate() = updates.skipAvailableVersion()

    /** Loads the trivia server catalogue when idle or retries after a prior failure. */
    fun ensurePacksLoaded() {
        val source = catalogSource ?: return
        val current = source.state.value
        if (current is CatalogState.Idle || current is CatalogState.Failed) {
            source.refresh()
        }
    }

    /** Refreshes the trivia server catalog without interrupting the bundled or offline packs. */
    fun refreshPacks() {
        catalogSource?.refresh()
    }

    /** Updates the persisted slide theme choice immediately. */
    fun setSlideTheme(choice: SlideThemeChoice) {
        val store = slideshowPreferences ?: return
        if (store.state.value.slideTheme != choice) {
            store.setSlideTheme(choice)
        }
    }

    /** Persists whether the pre-show announcement runs before starting a movie. */
    fun setTransitionEnabled(enabled: Boolean) {
        val store = slideshowPreferences ?: return
        if (store.state.value.transitionEnabled != enabled) {
            store.setTransitionEnabled(enabled)
        }
    }

    /**
     * Stages and starts a Movie Night or trivia-only session with one or more [selectedEntries],
     * optional featured [movie] metadata, optional [showtimeMs] (null plays untimed), and
     * [themeChoice].
     */
    fun startMovieNight(
        movie: SourceMovie?,
        selectedEntries: List<PackEntry>,
        showtimeMs: Long?,
        themeChoice: SlideThemeChoice,
    ) {
        setSlideTheme(themeChoice)
        val entries = selectedEntries.ifEmpty { listOf(BundledPack.entry) }
        val packsState = availablePacks.value
        val catalog = resolveCatalogFor(entries, packsState)
        coordinator.startMovieNight(
            entries = entries,
            catalog = catalog,
            movieStartsAtMs = showtimeMs,
            featuredMovie = movie?.toFeaturedMovieInfo(),
        )
    }

    /** Launches [movie] immediately via [MediaSourceHub] using the host's auto-play preference. */
    suspend fun launchMovieNow(
        context: Context,
        movie: SourceMovie,
    ): SourceLaunchResult {
        currentCoroutineContext().ensureActive()
        val hub = mediaSourceHub ?: return SourceLaunchResult.Failed(movie.sourceKind, ERROR_HUB_UNAVAILABLE)
        val remoteAutoPlay = slideshowPreferences?.state?.value?.jellyfinRemoteAutoPlay ?: true
        return hub.launchMovie(context = context, movie = movie, remoteAutoPlay = remoteAutoPlay)
    }

    /** Selects [kind] as the active media source in [MediaSourceHub] and loads its movies on hub scope. */
    fun selectSource(kind: MediaSourceKind) {
        if (!kind.isRealSource) return
        val hub = mediaSourceHub ?: return
        hub.selectSource(kind)
        hub.loadBrowseRails(MediaFilter.ALL)
    }

    /** Loads movies across connected media sources on hub scope using [filter]. */
    fun loadSourceMovies(filter: MediaFilter = activeFilter.value) {
        selectBrowseFilter(filter)
    }

    /** Ensures browse rails are populated for every connected real media source. */
    fun ensureMoviesLoaded() {
        val hub = mediaSourceHub ?: return
        hub.ensureBrowseRailsLoaded(hub.activeFilter.value)
    }

    /** Switches the unified Browse filter across every connected real media source. */
    fun selectBrowseFilter(filter: MediaFilter) {
        mutableVoiceSearchError.value = null
        mutableFilter.value = filter
        mediaSourceHub?.loadBrowseRails(filter)
    }

    /** Appends the next browse page for [kind] without disturbing already loaded movies. */
    fun loadMoreBrowse(kind: MediaSourceKind) {
        mediaSourceHub?.loadMoreBrowse(kind)
    }

    /** Appends the next search page for [kind] without disturbing already loaded matches. */
    fun loadMoreSearch(kind: MediaSourceKind) {
        mediaSourceHub?.loadMoreSearch(kind)
    }

    /** Retries only [kind]'s browse rail (or its failed tail page without wiping loaded posters). */
    fun retryBrowseSource(kind: MediaSourceKind) {
        mediaSourceHub?.retryBrowseSource(kind)
    }

    /** Retries only [kind]'s search rail (or its failed tail page without wiping loaded matches). */
    fun retrySearchSource(kind: MediaSourceKind) {
        mediaSourceHub?.retrySearchSource(kind)
    }

    /** Retries every connected real source currently blocked on [reason], leaving healthy rails untouched. */
    fun retryFailedSources(reason: SourceLoadFailureReason) {
        mediaSourceHub?.retryFailedSources(reason)
    }

    /** Returns the connected real sources currently blocked on [reason] in browse or search. */
    fun sourcesNeedingPermission(reason: SourceLoadFailureReason): Set<MediaSourceKind> =
        mediaSourceHub?.sourcesNeedingPermission(reason).orEmpty()

    /** Records the currently focused movie per mode without mutating persisted active source selection. */
    fun onMovieFocused(
        movie: SourceMovie,
        inSearch: Boolean,
    ) {
        mutableVoiceSearchError.value = null
        val ref =
            FocusedMovieRef(
                sourceKind = movie.sourceKind,
                movieId = movie.id,
                inSearch = inSearch,
            )
        if (inSearch) {
            mutableSearchFocusedMovieRef.value = ref
        } else {
            mutableBrowseFocusedMovieRef.value = ref
        }
        syncFocusedMovieRef()
    }

    /** Enters multi-source Search Mode while preserving warm browse rails and Browse Hero focus. */
    fun openSearch() {
        mutableIsSearchMode.value = true
        mutableVoiceSearchError.value = null
        mutablePendingFocusFirstSearchResult.value = false
        syncFocusedMovieRef()
    }

    /** Exits Search Mode, clears active search state, and restores Browse Hero focus. */
    fun exitSearch() {
        searchDebounceJob?.cancel()
        searchDebounceJob = null
        mutableIsSearchMode.value = false
        mutableSearchQuery.value = ""
        mutableVoiceSearchError.value = null
        mutableSearchFocusedMovieRef.value = null
        mutablePendingFocusFirstSearchResult.value = false
        syncFocusedMovieRef()
        mediaSourceHub?.clearSearch()
    }

    /** Updates the live search text and schedules a debounced multi-source fan-out for 2+ chars. */
    fun onSearchQueryChanged(text: String) {
        mutableSearchQuery.value = text
        mutableVoiceSearchError.value = null
        mutablePendingFocusFirstSearchResult.value = false
        searchDebounceJob?.cancel()
        searchDebounceJob = null
        val trimmed = text.trim()
        when {
            trimmed.isEmpty() -> {
                mutableSearchFocusedMovieRef.value = null
                syncFocusedMovieRef()
                mediaSourceHub?.clearSearch()
            }
            trimmed.length >= MIN_AUTO_SEARCH_LENGTH -> {
                searchDebounceJob =
                    viewModelScope.launch {
                        delay(SEARCH_DEBOUNCE_MS)
                        mediaSourceHub?.searchMovies(trimmed)
                    }
            }
            else -> {
                if (mediaSourceHub?.searchQuery?.value?.isNotEmpty() == true) {
                    mutableSearchFocusedMovieRef.value = null
                    syncFocusedMovieRef()
                    mediaSourceHub.clearSearch()
                }
            }
        }
    }

    /** Immediately runs a multi-source search without debounce, including 1-character titles. */
    fun submitSearch(query: String = searchQuery.value) {
        searchDebounceJob?.cancel()
        searchDebounceJob = null
        mutableVoiceSearchError.value = null
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            mutableSearchQuery.value = ""
            mutableSearchFocusedMovieRef.value = null
            mutablePendingFocusFirstSearchResult.value = false
            syncFocusedMovieRef()
            mediaSourceHub?.clearSearch()
        } else {
            mutableIsSearchMode.value = true
            mutableSearchQuery.value = trimmed
            mutableSearchFocusedMovieRef.value = null
            mutablePendingFocusFirstSearchResult.value = true
            syncFocusedMovieRef()
            mediaSourceHub?.searchMovies(trimmed)
        }
    }

    /** Enters Search Mode and searches immediately for a recognized voice transcript. */
    fun onVoiceSearchResult(transcript: String) {
        val trimmed = transcript.trim()
        if (trimmed.isEmpty()) {
            mutableVoiceSearchError.value = VoiceSearchFeedback.NoMatch
            return
        }
        searchDebounceJob?.cancel()
        searchDebounceJob = null
        mutableIsSearchMode.value = true
        mutableSearchQuery.value = trimmed
        mutableVoiceSearchError.value = null
        mutableSearchFocusedMovieRef.value = null
        mutablePendingFocusFirstSearchResult.value = true
        syncFocusedMovieRef()
        mediaSourceHub?.searchMovies(trimmed)
    }

    /** Clears any pending one-shot request to move focus onto the first search result. */
    fun consumePendingSearchResultFocus() {
        mutablePendingFocusFirstSearchResult.value = false
    }

    /** Surfaces a quiet non-fatal voice search error without disrupting current navigation. */
    fun onVoiceSearchFeedback(feedback: VoiceSearchFeedback) {
        mutableVoiceSearchError.value = feedback
    }

    /** Clears any prior voice search feedback before launching a fresh voice recognition prompt. */
    fun clearVoiceSearchError() {
        mutableVoiceSearchError.value = null
    }

    /** Clears the current query and search results while staying inside Search Mode. */
    fun clearSearchQuery() {
        searchDebounceJob?.cancel()
        searchDebounceJob = null
        mutableSearchQuery.value = ""
        mutableVoiceSearchError.value = null
        mutableSearchFocusedMovieRef.value = null
        mutablePendingFocusFirstSearchResult.value = false
        syncFocusedMovieRef()
        mediaSourceHub?.clearSearch()
    }

    private fun syncFocusedMovieRef() {
        mutableFocusedMovieRef.value =
            if (mutableIsSearchMode.value) {
                mutableSearchFocusedMovieRef.value
            } else {
                mutableBrowseFocusedMovieRef.value
            }
    }

    private companion object {
        // Long enough to outlast a screen being made again, short enough to stop soon after it goes.
        const val STOP_TIMEOUT_MS = 5_000L
        const val SEARCH_DEBOUNCE_MS = 300L
        const val MIN_AUTO_SEARCH_LENGTH = 2
        const val ERROR_HUB_UNAVAILABLE = "Media source hub is unavailable"
    }
}

private fun bundledSelectablePack(): SelectableTriviaPack =
    SelectableTriviaPack(
        key = STARTER_ID,
        entry = BundledPack.entry,
        availabilityRes = R.string.pack_included,
        playable = true,
        isBundled = true,
    )

private fun buildAvailablePacksState(
    catalogState: CatalogState,
    server: ServerState = DEFAULT_SERVER,
    savedQuality: Map<String, SavedPackQuality> = emptyMap(),
    savedEntriesByCatalog: Map<String, List<PackEntry>> = emptyMap(),
): AvailablePacksState {
    val shown = (catalogState as? CatalogState.Ready)?.catalog
    val current =
        if (shown?.sourceUrl != null && shown.sourceUrl != server.catalogUrl) {
            CatalogState.Loading
        } else {
            catalogState
        }
    val host = splitUriReference(server.catalogUrl).authority
    val listedEntries = (current as? CatalogState.Ready)?.catalog?.packs.orEmpty()
    val stale = (current as? CatalogState.Ready)?.stale == true
    val listedKeys = listedEntries.mapTo(mutableSetOf()) { SavedPackStore.key(server.catalogUrl, it) }

    val savedOnly =
        savedEntriesByCatalog[server.catalogUrl]
            .orEmpty()
            .mapNotNull { entry ->
                val key = SavedPackStore.key(server.catalogUrl, entry)
                val quality = savedQuality[key]
                if (quality == null || key in listedKeys) {
                    null
                } else {
                    SelectableTriviaPack(
                        key = savedRowId(key),
                        entry = entry,
                        availabilityRes = availabilityFor(disabled = false, saved = quality, stale = false),
                        playable = true,
                    )
                }
            }

    val language = Locale.getDefault()
    val remote =
        listedEntries
            .sortedBy { languageRankOf(it.language, language) }
            .map { entry ->
                val key = SavedPackStore.key(server.catalogUrl, entry)
                val quality = savedQuality[key]
                SelectableTriviaPack(
                    key = entry.id,
                    entry = entry,
                    availabilityRes = availabilityFor(entry.disabled, quality, stale),
                    playable = !entry.disabled && (!stale || quality != null),
                )
            }

    val loading =
        current is CatalogState.Loading ||
            (current is CatalogState.Ready && current.refreshing)

    return AvailablePacksState(
        packs = savedOnly + remote + listOf(bundledSelectablePack()),
        catalog = (current as? CatalogState.Ready)?.catalog,
        catalogUrl = server.catalogUrl,
        loading = loading,
        serverHost = host,
    )
}

private fun resolveCatalogFor(
    entries: List<PackEntry>,
    packsState: AvailablePacksState,
): Catalog? {
    if (entries.size == 1 && entries.single().url == BundledPack.entry.url) {
        return BundledPack.catalog
    }
    packsState.catalog?.let { return it }
    val sourceUrl = packsState.catalogUrl.takeIf { it.isNotBlank() }
    return Catalog(
        packs = entries,
        themes = emptyMap(),
        audio = emptyMap(),
        defaultTheme = null,
        defaultAudio = null,
        sourceUrl = sourceUrl,
        fromDisk = sourceUrl != null,
    )
}

@StringRes
private fun availabilityFor(
    disabled: Boolean,
    saved: SavedPackQuality?,
    stale: Boolean,
): Int =
    when {
        disabled -> R.string.packs_needs_newer_app
        saved == SavedPackQuality.Prepared -> R.string.pack_offline
        saved == SavedPackQuality.Questions -> R.string.pack_questions_saved
        stale -> R.string.pack_needs_connection
        else -> R.string.pack_download
    }

private fun languageRankOf(
    tag: String?,
    language: Locale,
): Int =
    when {
        tag == null -> RANK_UNKNOWN
        Locale.forLanguageTag(tag).language == language.language -> RANK_SAME
        else -> RANK_OTHER
    }

private const val RANK_SAME = 0
private const val RANK_UNKNOWN = 1
private const val RANK_OTHER = 2
