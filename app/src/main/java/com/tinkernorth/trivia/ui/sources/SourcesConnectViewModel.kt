// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.trivia.core.emby.DiscoveredEmbyServer
import com.tinkernorth.trivia.core.emby.EmbyPublicServerInfo
import com.tinkernorth.trivia.core.emby.EmbyResult
import com.tinkernorth.trivia.core.emby.EmbyServerConfig
import com.tinkernorth.trivia.core.jellyfin.DiscoveredJellyfinServer
import com.tinkernorth.trivia.core.jellyfin.JellyfinResult
import com.tinkernorth.trivia.core.jellyfin.JellyfinServerConfig
import com.tinkernorth.trivia.core.jellyfin.PublicServerInfo
import com.tinkernorth.trivia.core.jellyfin.QuickConnectState
import com.tinkernorth.trivia.core.kodi.KodiResult
import com.tinkernorth.trivia.core.kodi.KodiServerConfig
import com.tinkernorth.trivia.core.localmedia.LocalMediaConfig
import com.tinkernorth.trivia.core.localmedia.WebDavResult
import com.tinkernorth.trivia.core.net.ServerAddress
import com.tinkernorth.trivia.core.net.normaliseServerAddress
import com.tinkernorth.trivia.core.plex.DiscoveredPlexServer
import com.tinkernorth.trivia.core.plex.PlexPinState
import com.tinkernorth.trivia.core.plex.PlexResourceServer
import com.tinkernorth.trivia.core.plex.PlexResult
import com.tinkernorth.trivia.core.plex.PlexServerConfig
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.core.sources.isRealSource
import com.tinkernorth.trivia.core.stremio.StremioConfig
import com.tinkernorth.trivia.core.stremio.StremioResult
import com.tinkernorth.trivia.di.AllowCleartext
import com.tinkernorth.trivia.source.catalog.CatalogGateway
import com.tinkernorth.trivia.source.catalog.CatalogSource
import com.tinkernorth.trivia.source.emby.EmbyRepository
import com.tinkernorth.trivia.source.jellyfin.JellyfinRepository
import com.tinkernorth.trivia.source.kodi.KodiConnectionState
import com.tinkernorth.trivia.source.kodi.KodiRepository
import com.tinkernorth.trivia.source.localmedia.LocalMediaConnectionState
import com.tinkernorth.trivia.source.localmedia.LocalMediaRepository
import com.tinkernorth.trivia.source.plex.PlexRepository
import com.tinkernorth.trivia.source.sources.MediaSourceHub
import com.tinkernorth.trivia.source.store.ServerStore
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.source.stremio.StremioConnectionState
import com.tinkernorth.trivia.source.stremio.StremioRepository
import com.tinkernorth.trivia.source.system.needsLocalNetworkPermission
import com.tinkernorth.trivia.ui.settings.ConnectionCheck
import com.tinkernorth.trivia.ui.settings.connectionCheckForFetch
import com.tinkernorth.trivia.ui.settings.connectionCheckOf
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Grouped real media source repositories injected into [SourcesConnectViewModel]. */
class MediaSourceRepositories
    @Inject
    constructor(
        val jellyfin: JellyfinRepository,
        val emby: EmbyRepository,
        val plex: PlexRepository,
        val kodi: KodiRepository,
        val localMedia: LocalMediaRepository,
        val stremio: StremioRepository,
    )

/**
 * Coordinates the Connections screen across real movie sources (Jellyfin, Plex, Emby, Kodi,
 * Local/USB/WebDAV NAS, Stremio) and the Trivia server. Automatically selects and refreshes the
 * active source in [MediaSourceHub] whenever a connection completes.
 */
@HiltViewModel
class SourcesConnectViewModel
    @Inject
    constructor(
        private val hub: MediaSourceHub,
        private val repositories: MediaSourceRepositories,
        private val slideshowPreferences: SlideshowPreferencesStore,
        private val servers: ServerStore,
        private val catalog: CatalogSource,
        private val catalogGateway: CatalogGateway,
        @param:AllowCleartext private val allowCleartext: Boolean,
    ) : ViewModel() {
        private val jellyfin: JellyfinRepository get() = repositories.jellyfin
        private val emby: EmbyRepository get() = repositories.emby
        private val plex: PlexRepository get() = repositories.plex
        private val kodi: KodiRepository get() = repositories.kodi
        private val localMedia: LocalMediaRepository get() = repositories.localMedia
        private val stremio: StremioRepository get() = repositories.stremio

        private val mutableTriviaServerStatus = MutableStateFlow<ConnectionCheck>(ConnectionCheck.Idle)
        private var triviaCheckJob: Job? = null

        val sourceSummaries: StateFlow<List<SourceSummary>> = hub.sourceSummaries

        val activeSourceKind: StateFlow<MediaSourceKind?> = hub.activeSourceKind

        val connectedSources: StateFlow<List<SourceSummary>> = hub.connectedRealSources

        val availableSources: StateFlow<List<SourceSummary>> =
            hub.sourceSummaries
                .map { summaries -> summaries.filter { !it.connected && it.kind.isRealSource } }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                    initialValue = hub.sourceSummaries.value.filter { !it.connected && it.kind.isRealSource },
                )

        val triviaServerUrl: StateFlow<String> =
            servers.state
                .map { it.address }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                    initialValue = servers.state.value.address,
                )

        val isDefaultTriviaServer: StateFlow<Boolean> =
            servers.state
                .map { it.isDefault }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                    initialValue = servers.state.value.isDefault,
                )

        val triviaServerStatus: StateFlow<ConnectionCheck> = mutableTriviaServerStatus.asStateFlow()

        /** True when the configured trivia server requires Android 17+ local network permission. */
        val triviaServerNeedsLocalNetworkPermission: Boolean
            get() = needsLocalNetworkPermission(servers.state.value.catalogUrl)

        val localPlayerTarget: StateFlow<LocalPlayerTarget> =
            slideshowPreferences.state
                .map { it.localPlayerTarget }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                    initialValue = slideshowPreferences.state.value.localPlayerTarget,
                )

        val jellyfinDiscoveredServers: StateFlow<List<DiscoveredJellyfinServer>> = jellyfin.discoveredServers
        val jellyfinDiscovering: StateFlow<Boolean> = jellyfin.discovering

        val embyDiscoveredServers: StateFlow<List<DiscoveredEmbyServer>> = emby.discoveredServers
        val embyDiscovering: StateFlow<Boolean> = emby.discovering

        val plexDiscoveredServers: StateFlow<List<DiscoveredPlexServer>> = plex.discoveredServers
        val plexDiscovering: StateFlow<Boolean> = plex.discovering

        val kodiConnectionState: StateFlow<KodiConnectionState> = kodi.connectionState
        val localMediaConnectionState: StateFlow<LocalMediaConnectionState> = localMedia.connectionState
        val stremioConnectionState: StateFlow<StremioConnectionState> = stremio.connectionState

        init {
            viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                servers.state
                    .map { it.catalogUrl }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { forgetTriviaCheck() }
            }
        }

        /** Switches the active source in [MediaSourceHub] and triggers a fresh library load on hub scope. */
        fun selectActiveSource(kind: MediaSourceKind) {
            if (!kind.isRealSource) return
            hub.selectSource(kind)
            hub.refreshMovies(MediaFilter.ALL)
        }

        private fun activateConnectedSource(kind: MediaSourceKind) {
            hub.onSourceConnected(kind)
        }

        /** Disconnects the provider backing [kind] and clears any cached library state if active. */
        fun disconnectSource(kind: MediaSourceKind) {
            hub.disconnect(kind)
        }

        // --- Trivia server ---

        /** True when [rawAddress] points to a local-network trivia server requiring Android 17+ permission. */
        fun triviaAddressNeedsLocalNetworkPermission(rawAddress: String): Boolean {
            val valid = normaliseServerAddress(rawAddress, allowCleartext) as? ServerAddress.Valid ?: return false
            return needsLocalNetworkPermission(valid.catalogUrl)
        }

        /**
         * Requests a fresh catalogue check. When [rawAddress] is provided, probes that candidate
         * address directly without changing the saved server.
         */
        fun checkTriviaServer(rawAddress: String? = null) {
            if (rawAddress == null) {
                checkSavedTriviaServer()
            } else {
                checkTypedTriviaServer(rawAddress)
            }
        }

        private fun checkSavedTriviaServer() {
            triviaCheckJob?.cancel()
            mutableTriviaServerStatus.value = ConnectionCheck.Checking
            catalog.refresh()
            triviaCheckJob =
                viewModelScope.launch {
                    mutableTriviaServerStatus.value = catalog.state.mapNotNull(::connectionCheckOf).first()
                }
        }

        private fun checkTypedTriviaServer(rawAddress: String) {
            val valid = normaliseServerAddress(rawAddress, allowCleartext) as? ServerAddress.Valid ?: return
            triviaCheckJob?.cancel()
            mutableTriviaServerStatus.value = ConnectionCheck.Checking
            triviaCheckJob =
                viewModelScope.launch {
                    mutableTriviaServerStatus.value = connectionCheckForFetch(catalogGateway.fetchCatalog(valid.catalogUrl))
                }
        }

        /** Updates the trivia server address when [raw] is valid, returning the validation result. */
        fun setTriviaServer(raw: String): ServerAddress = servers.setAddress(raw)

        /** Resets the trivia server back to the default TinkerNorth catalogue. */
        fun resetTriviaServer() = servers.resetToDefault()

        /** Clears any in-flight or displayed trivia server check status. */
        fun clearTriviaServerCheck() = forgetTriviaCheck()

        private fun forgetTriviaCheck() {
            triviaCheckJob?.cancel()
            triviaCheckJob = null
            mutableTriviaServerStatus.value = ConnectionCheck.Idle
        }

        // --- Jellyfin ---

        /** Broadcasts a UDP LAN discovery scan for Jellyfin servers. */
        fun discoverJellyfin() {
            viewModelScope.launch { jellyfin.discoverServers() }
        }

        /** Probes `/System/Info/Public` on a candidate Jellyfin server [url]. */
        suspend fun probeJellyfin(url: String): JellyfinResult<PublicServerInfo> = jellyfin.probeServer(url)

        /** Initiates a Quick Connect pairing session on [serverUrl]. */
        suspend fun startQuickConnect(serverUrl: String): JellyfinResult<QuickConnectState> = jellyfin.startQuickConnect(serverUrl)

        /** Performs a single poll of a Quick Connect session identified by [secret]. */
        suspend fun pollQuickConnect(
            serverUrl: String,
            secret: String,
        ): JellyfinResult<QuickConnectState> = jellyfin.pollQuickConnectOnce(serverUrl, secret)

        /** Completes Quick Connect sign-in and selects Jellyfin as the active source on success. */
        suspend fun completeQuickConnect(
            serverUrl: String,
            secret: String,
        ): JellyfinResult<JellyfinServerConfig> =
            jellyfin.completeQuickConnect(serverUrl, secret).also { result ->
                if (result is JellyfinResult.Success) {
                    activateConnectedSource(MediaSourceKind.JELLYFIN)
                }
            }

        /** Signs in to Jellyfin with username and password and activates Jellyfin on success. */
        suspend fun loginJellyfinPassword(
            serverUrl: String,
            user: String,
            pass: String,
        ): JellyfinResult<JellyfinServerConfig> =
            jellyfin.loginWithPassword(serverUrl, user, pass).also { result ->
                if (result is JellyfinResult.Success) {
                    activateConnectedSource(MediaSourceKind.JELLYFIN)
                }
            }

        /** Signs in to Jellyfin with an API key and activates Jellyfin on success. */
        suspend fun loginJellyfinApiKey(
            serverUrl: String,
            apiKey: String,
        ): JellyfinResult<JellyfinServerConfig> =
            jellyfin.loginWithApiKey(serverUrl, apiKey).also { result ->
                if (result is JellyfinResult.Success) {
                    activateConnectedSource(MediaSourceKind.JELLYFIN)
                }
            }

        // --- Plex ---

        /** Broadcasts a Plex GDM UDP LAN scan for local Plex Media Servers. */
        fun discoverPlexLocal() {
            viewModelScope.launch { plex.discoverLocalServers() }
        }

        /** Creates a 4-character plex.tv PIN session for `https://plex.tv/link`. */
        suspend fun startPlexPin(): PlexResult<PlexPinState> = plex.startPinSignIn()

        /** Polls [pinId] and returns the account's discovered Plex servers once authorised. */
        suspend fun pollPlexPinAndServers(pinId: Long): PlexResult<List<PlexResourceServer>?> = plex.pollPinAndDiscoverServers(pinId)

        /** Connects to an account-discovered [server] and activates Plex on success. */
        suspend fun connectPlexResource(server: PlexResourceServer): PlexResult<PlexServerConfig> =
            plex.connectResourceServer(server).also { result ->
                if (result is PlexResult.Success) {
                    activateConnectedSource(MediaSourceKind.PLEX)
                }
            }

        /** Connects manually using a Plex server [url] and `X-Plex-Token`, activating Plex on success. */
        suspend fun connectPlexManual(
            url: String,
            token: String,
        ): PlexResult<PlexServerConfig> =
            plex.connectManualServer(url, token).also { result ->
                if (result is PlexResult.Success) {
                    activateConnectedSource(MediaSourceKind.PLEX)
                }
            }

        // --- Emby ---

        /** Broadcasts a UDP LAN discovery scan for Emby servers. */
        fun discoverEmby() {
            viewModelScope.launch { emby.discoverServers() }
        }

        /** Probes `/emby/System/Info/Public` on [url]. */
        suspend fun probeEmby(url: String): EmbyResult<EmbyPublicServerInfo> = emby.probeServer(url)

        /** Signs in to Emby with username and password and activates Emby on success. */
        suspend fun loginEmbyPassword(
            url: String,
            user: String,
            pass: String,
        ): EmbyResult<EmbyServerConfig> =
            emby.loginWithPassword(url, user, pass).also { result ->
                if (result is EmbyResult.Success) {
                    activateConnectedSource(MediaSourceKind.EMBY)
                }
            }

        /** Signs in to Emby with an API key and activates Emby on success. */
        suspend fun loginEmbyApiKey(
            url: String,
            apiKey: String,
        ): EmbyResult<EmbyServerConfig> =
            emby.loginWithApiKey(url, apiKey).also { result ->
                if (result is EmbyResult.Success) {
                    activateConnectedSource(MediaSourceKind.EMBY)
                }
            }

        // --- Kodi ---

        /** One-click connection to Kodi running locally on this Android TV (`http://127.0.0.1:8080`). */
        suspend fun connectKodiLocal(): KodiResult<KodiServerConfig> =
            kodi.connectLocalDefault().also { result ->
                if (result is KodiResult.Success) {
                    activateConnectedSource(MediaSourceKind.KODI)
                }
            }

        /** Connects to a Kodi JSON-RPC host at [url] with optional Basic Auth credentials. */
        suspend fun connectKodi(
            url: String,
            user: String = "",
            pass: String = "",
        ): KodiResult<KodiServerConfig> =
            kodi.connect(serverUrl = url, username = user, password = pass).also { result ->
                if (result is KodiResult.Success) {
                    activateConnectedSource(MediaSourceKind.KODI)
                }
            }

        // --- Local, USB & WebDAV NAS ---

        /** Enables local TV storage and mounted USB movie scanning and activates Local Media. */
        fun enableLocalDevice() {
            localMedia.enableDeviceLibrary()
            activateConnectedSource(MediaSourceKind.LOCAL_MEDIA)
        }

        /** Probes and saves a WebDAV NAS folder at [url] and activates Local Media on success. */
        suspend fun connectWebDav(
            url: String,
            user: String = "",
            pass: String = "",
        ): WebDavResult<LocalMediaConfig> =
            localMedia.connectWebDav(url = url, username = user, password = pass).also { result ->
                if (result is WebDavResult.Success) {
                    activateConnectedSource(MediaSourceKind.LOCAL_MEDIA)
                }
            }

        /** Persists the host's chosen [LocalPlayerTarget] for local, USB, and NAS playback. */
        fun setLocalPlayerTarget(target: LocalPlayerTarget) {
            slideshowPreferences.setLocalPlayerTarget(target)
        }

        /** Returns external video players currently installed on this TV. */
        fun installedExternalPlayers(context: Context): List<LocalPlayerTarget> = localMedia.installedExternalPlayers(context)

        // --- Stremio ---

        /** Connects to Stremio's built-in Cinemeta catalog and activates Stremio immediately. */
        fun connectStremioCinemeta(): StremioConfig =
            stremio.connectCinemeta().also {
                activateConnectedSource(MediaSourceKind.STREMIO)
            }

        /** Connects to a custom Stremio addon manifest URL and activates Stremio on success. */
        suspend fun connectStremioAddon(manifestUrl: String): StremioResult<StremioConfig> =
            stremio.connectAddon(manifestUrl).also { result ->
                if (result is StremioResult.Success) {
                    activateConnectedSource(MediaSourceKind.STREMIO)
                }
            }

        /** Returns true when Stremio (`com.stremio.one`) is installed on this Android TV. */
        fun isStremioInstalled(context: Context): Boolean = stremio.isStremioInstalled(context)

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
