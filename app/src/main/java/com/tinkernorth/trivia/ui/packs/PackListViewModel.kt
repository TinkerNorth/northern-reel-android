// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.packs

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.model.Catalog
import com.tinkernorth.trivia.core.model.PackEntry
import com.tinkernorth.trivia.core.net.splitUriReference
import com.tinkernorth.trivia.core.slideshow.SessionStatus
import com.tinkernorth.trivia.source.catalog.BundledPack
import com.tinkernorth.trivia.source.catalog.CatalogSource
import com.tinkernorth.trivia.source.catalog.CatalogState
import com.tinkernorth.trivia.source.session.SavedPackQuality
import com.tinkernorth.trivia.source.session.SavedPackStore
import com.tinkernorth.trivia.source.session.SessionCoordinator
import com.tinkernorth.trivia.source.store.ServerState
import com.tinkernorth.trivia.source.store.ServerStore
import com.tinkernorth.trivia.source.store.SessionStore
import com.tinkernorth.trivia.source.system.needsLocalNetworkPermission
import com.tinkernorth.trivia.ui.common.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.util.Locale
import javax.inject.Inject

/**
 * The pack list's state: the current server's catalog as packListContentOf shows it, in the language
 * the app is shown in, and the replace question while one is asked. Picking a playable pack starts
 * preparing it in the session coordinator, after the host agrees when a trivia is kept for later (it
 * stays until the new one is ready); the screen then opens the player, which shows the preparation.
 * The question is state rather than a one-off event, so a screen made again asks it again.
 */
@HiltViewModel
class PackListViewModel internal constructor(
    private val catalog: CatalogSource,
    private val servers: ServerStore,
    private val sessions: SessionStore,
    private val coordinator: SessionCoordinator,
    // The language the app is shown in, read when the list is built.
    private val language: () -> Locale,
    private val saved: StateFlow<Map<String, SavedPackQuality>>,
    private val savedEntries: StateFlow<Map<String, List<PackEntry>>>,
    private val now: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    @Inject
    constructor(
        catalog: CatalogSource,
        servers: ServerStore,
        sessions: SessionStore,
        coordinator: SessionCoordinator,
        saved: SavedPackStore,
    ) : this(catalog, servers, sessions, coordinator, Locale::getDefault, saved.available, saved.savedEntries)

    private val replace = MutableStateFlow<ReplaceRequest?>(null)

    val uiState: StateFlow<PackListUiState> =
        combine(catalog.state, servers.state, saved, savedEntries, replace, ::uiStateOf)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), currentState())

    /**
     * True when the server is elsewhere on the local network, which Android 17 and later let the app
     * reach only once the host allows it.
     */
    val serverNeedsLocalNetworkPermission: Boolean get() = needsLocalNetworkPermission(servers.state.value.catalogUrl)

    /** Loads the current server's packs, unless a load is already under way. */
    fun refresh() = catalog.refresh()

    /** Only an explicit Start from the time picker can replace a show or start a download. */
    fun start(show: ShowRequest): StartResult {
        val (entry, shown) = playable(show) ?: return StartResult.Unavailable
        if (show.movieStartsAtMs <= now()) return StartResult.Expired
        val kept = sessions.state.value
        val deadline = kept?.movieStartsAtMs
        if (kept != null && (deadline == null || (deadline > now() && kept.status != SessionStatus.Finished))) {
            replace.value = ReplaceRequest(show, kept.packTitle)
            return StartResult.Confirm
        }
        coordinator.start(entry, shown, show.movieStartsAtMs)
        return StartResult.Started
    }

    fun confirmReplace(): StartResult {
        val request = replace.value ?: return StartResult.Unavailable
        replace.value = null
        val (entry, shown) = playable(request.show) ?: return StartResult.Unavailable
        if (request.show.movieStartsAtMs <= now()) return StartResult.Expired
        coordinator.start(entry, shown, request.show.movieStartsAtMs)
        return StartResult.Started
    }

    /** Keep it (or Back on the question): the trivia kept for later stays, and nothing starts. */
    fun keepCurrent() {
        replace.value = null
    }

    /** Switches to northern-reel.tinkernorth.com, whose packs then load by themselves. */
    fun useDefaultServer() = servers.resetToDefault()

    private fun playable(show: ShowRequest): Pair<PackEntry, Catalog>? {
        if (show.packId == STARTER_ID) return BundledPack.entry to BundledPack.catalog
        if (show.catalogUrl != servers.state.value.catalogUrl) return null
        val savedEntry =
            savedEntries.value[show.catalogUrl].orEmpty().firstOrNull { entry ->
                val key = SavedPackStore.key(show.catalogUrl, entry)
                savedRowId(key) == show.packId && key in saved.value
            }
        if (savedEntry != null) {
            val local = Catalog(listOf(savedEntry), emptyMap(), emptyMap(), null, null, sourceUrl = show.catalogUrl, fromDisk = true)
            return savedEntry to local
        }
        return remotePack(show)
    }

    private fun remotePack(show: ShowRequest): Pair<PackEntry, Catalog>? {
        val shown = catalog.state.value as? CatalogState.Ready ?: return null
        if (shown.catalog.sourceUrl != null && shown.catalog.sourceUrl != show.catalogUrl) return null
        val entry = shown.catalog.packs.firstOrNull { it.id == show.packId && !it.disabled } ?: return null
        if (shown.stale && SavedPackStore.key(show.catalogUrl, entry) !in saved.value) return null
        return entry to shown.catalog
    }

    private fun currentState(): PackListUiState =
        uiStateOf(catalog.state.value, servers.state.value, saved.value, savedEntries.value, replace.value)

    private fun uiStateOf(
        state: CatalogState,
        server: ServerState,
        saved: Map<String, SavedPackQuality>,
        entries: Map<String, List<PackEntry>>,
        request: ReplaceRequest?,
    ): PackListUiState {
        val language = language()
        val shown = (state as? CatalogState.Ready)?.catalog
        // A server change and the corresponding catalog invalidation arrive on separate flows.
        // Never present the old pack list under the newly chosen server's name.
        val current = if (shown?.sourceUrl != null && shown.sourceUrl != server.catalogUrl) CatalogState.Loading else state
        val content = packListContentOf(current, server.isDefault, language, server.catalogUrl, saved)
        val listed = (current as? CatalogState.Ready)?.catalog?.packs.orEmpty()
        val local = savedCards(entries[server.catalogUrl].orEmpty(), listed, server.catalogUrl, saved, language)
        // ServerStore accepts addresses without credentials, query or fragment.
        val host = requireNotNull(splitUriReference(server.catalogUrl).authority)
        val source =
            when {
                current is CatalogState.Ready && current.refreshing -> R.string.pack_source_refresh
                current is CatalogState.Ready && current.stale -> R.string.pack_source_saved
                current is CatalogState.Failed -> R.string.pack_source_failed
                content is PackListContent.Empty -> R.string.pack_source_empty
                current is CatalogState.Ready -> R.string.pack_source_live
                else -> R.string.pack_source_loading
            }
        val problem =
            when (current) {
                is CatalogState.Failed -> (content as PackListContent.Failed).message
                is CatalogState.Ready -> current.staleBecause?.let(::catalogProblemMessageOf)
                else -> null
            }
        return PackListUiState(content, starterCard(language), local, UiText.Res(source, listOf(host)), problem, request)
    }

    private companion object {
        // Long enough to outlast a screen being made again, short enough to stop soon after it goes.
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

enum class StartResult { Started, Confirm, Expired, Unavailable }
