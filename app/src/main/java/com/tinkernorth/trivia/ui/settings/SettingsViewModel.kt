// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.trivia.core.net.ServerAddress
import com.tinkernorth.trivia.core.net.normaliseServerAddress
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.di.AllowCleartext
import com.tinkernorth.trivia.source.catalog.CatalogFetch
import com.tinkernorth.trivia.source.catalog.CatalogGateway
import com.tinkernorth.trivia.source.catalog.CatalogProblem
import com.tinkernorth.trivia.source.catalog.CatalogSource
import com.tinkernorth.trivia.source.catalog.CatalogState
import com.tinkernorth.trivia.source.catalog.isSettled
import com.tinkernorth.trivia.source.sources.MediaSourceHub
import com.tinkernorth.trivia.source.store.ServerState
import com.tinkernorth.trivia.source.store.ServerStore
import com.tinkernorth.trivia.source.system.needsLocalNetworkPermission
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the SERVER section shows: the server in use, and how the last connection check went. */
data class SettingsUiState(
    val server: ServerState,
    val check: ConnectionCheck = ConnectionCheck.Idle,
)

/** Check connection: not asked yet (or asked of a server no longer in use), under way, or its answer. */
sealed interface ConnectionCheck {
    data object Idle : ConnectionCheck

    data object Checking : ConnectionCheck

    // The server sent its catalog, listing [packs] packs.
    data class Connected(
        val packs: Int,
    ) : ConnectionCheck

    data class Failed(
        val problem: CatalogProblem,
    ) : ConnectionCheck
}

/**
 * The answer a connection check reads from the catalog's [state], or null while the server has not
 * answered yet. A catalog shown because the server failed (the last good copy) is the server failing.
 */
fun connectionCheckOf(state: CatalogState): ConnectionCheck? {
    if (!state.isSettled) return null
    return when (state) {
        is CatalogState.Ready -> state.staleBecause?.let(ConnectionCheck::Failed) ?: ConnectionCheck.Connected(state.catalog.packs.size)
        is CatalogState.Failed -> ConnectionCheck.Failed(state.problem)
        CatalogState.Idle, CatalogState.Loading -> null
    }
}

/** Maps a direct [CatalogFetch] probe result to a [ConnectionCheck] status. */
fun connectionCheckForFetch(fetch: CatalogFetch): ConnectionCheck =
    when (fetch) {
        is CatalogFetch.Fresh -> ConnectionCheck.Connected(fetch.catalog.packs.size)
        is CatalogFetch.Stale -> ConnectionCheck.Failed(fetch.problem)
        is CatalogFetch.Failed -> ConnectionCheck.Failed(fetch.problem)
    }

/**
 * Settings' SERVER section: the server in use, changing it, and checking that it answers. A check asks
 * the catalog source for the catalog afresh, the way the pack list does, and waits for the answer;
 * picking another server drops a check under way, since its answer would be about the server left.
 * The rest of Settings binds its stores directly.
 */
@HiltViewModel
class SettingsViewModel private constructor(
    private val servers: ServerStore,
    private val catalog: CatalogSource,
    private val catalogGateway: CatalogGateway?,
    private val allowCleartext: Boolean,
    hubProvider: () -> MediaSourceHub?,
) : ViewModel() {
    @Inject
    constructor(
        servers: ServerStore,
        catalog: CatalogSource,
        catalogGateway: CatalogGateway,
        @AllowCleartext allowCleartext: Boolean,
        mediaSourceHub: MediaSourceHub,
    ) : this(servers, catalog, catalogGateway, allowCleartext, { mediaSourceHub })

    internal constructor(
        servers: ServerStore,
        catalog: CatalogSource,
        catalogGateway: CatalogGateway? = null,
        allowCleartext: Boolean = false,
    ) : this(servers, catalog, catalogGateway, allowCleartext, { null })

    private val mediaSourceHub: MediaSourceHub? = hubProvider()

    private val check = MutableStateFlow<ConnectionCheck>(ConnectionCheck.Idle)
    private var checking: Job? = null

    val uiState: StateFlow<SettingsUiState> =
        combine(servers.state, check, ::SettingsUiState)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SettingsUiState(servers.state.value, check.value))

    val activeSourceKind: StateFlow<MediaSourceKind?> =
        mediaSourceHub?.activeSourceKind ?: MutableStateFlow(null)

    val connectedSources: StateFlow<List<SourceSummary>> =
        mediaSourceHub?.connectedRealSources ?: MutableStateFlow(emptyList())

    val sourceSummaries: StateFlow<List<SourceSummary>> =
        mediaSourceHub?.sourceSummaries ?: MutableStateFlow(emptyList())

    init {
        // Subscribed before the constructor returns, so a switch made straight after it is not missed;
        // the first value is the server already in use.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            servers.state
                .map { it.catalogUrl }
                .distinctUntilChanged()
                .drop(1)
                .collect { forgetCheck() }
        }
    }

    /** Disconnects the currently active media source in [MediaSourceHub]. */
    fun disconnectActiveSource() {
        mediaSourceHub?.disconnect()
    }

    /** The server in use now, which the server dialog opens with. */
    val server: ServerState get() = servers.state.value

    /**
     * True when the server is elsewhere on the local network, which Android 17 and later let the app
     * reach only once the host allows it.
     */
    val serverNeedsLocalNetworkPermission: Boolean get() = needsLocalNetworkPermission(servers.state.value.catalogUrl)

    /** True when [rawAddress] points to a local-network server requiring Android 17+ permission. */
    fun addressNeedsLocalNetworkPermission(rawAddress: String): Boolean {
        val valid = normaliseServerAddress(rawAddress, allowCleartext) as? ServerAddress.Valid ?: return false
        return needsLocalNetworkPermission(valid.catalogUrl)
    }

    /**
     * Asks the server for its catalog and reports what it answered. When [rawAddress] is provided,
     * probes that candidate address directly without changing the saved server.
     */
    fun checkConnection(rawAddress: String? = null) {
        if (rawAddress == null) {
            checkSavedServer()
        } else {
            checkTypedServer(rawAddress)
        }
    }

    private fun checkSavedServer() {
        checking?.cancel()
        check.value = ConnectionCheck.Checking
        catalog.refresh()
        checking =
            viewModelScope.launch {
                check.value = catalog.state.mapNotNull(::connectionCheckOf).first()
            }
    }

    private fun checkTypedServer(rawAddress: String) {
        val gateway = catalogGateway
        if (gateway == null) {
            checkSavedServer()
            return
        }
        val valid = normaliseServerAddress(rawAddress, allowCleartext) as? ServerAddress.Valid ?: return
        checking?.cancel()
        check.value = ConnectionCheck.Checking
        checking =
            viewModelScope.launch {
                check.value = connectionCheckForFetch(gateway.fetchCatalog(valid.catalogUrl))
            }
    }

    /** Makes [input] the server when it is a usable address; see ServerStore.setAddress. */
    fun changeServer(input: String): ServerAddress = servers.setAddress(input)

    fun useDefaultServer() = servers.resetToDefault()

    /** Clears any in-flight or displayed connection check status. */
    fun clearConnectionCheck() = forgetCheck()

    private fun forgetCheck() {
        checking?.cancel()
        checking = null
        check.value = ConnectionCheck.Idle
    }

    private companion object {
        // Long enough to outlast a screen being made again, short enough to stop soon after it goes.
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
