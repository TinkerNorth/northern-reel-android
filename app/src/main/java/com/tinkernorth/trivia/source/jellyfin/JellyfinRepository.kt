// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.jellyfin

import android.content.Context
import com.tinkernorth.trivia.core.jellyfin.DiscoveredJellyfinServer
import com.tinkernorth.trivia.core.jellyfin.JellyfinClient
import com.tinkernorth.trivia.core.jellyfin.JellyfinFailure
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovie
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovieFilter
import com.tinkernorth.trivia.core.jellyfin.JellyfinMoviesPage
import com.tinkernorth.trivia.core.jellyfin.JellyfinResult
import com.tinkernorth.trivia.core.jellyfin.JellyfinServerConfig
import com.tinkernorth.trivia.core.jellyfin.PublicServerInfo
import com.tinkernorth.trivia.core.jellyfin.QuickConnectState
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.di.IoDispatcher
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Observable state of the currently loaded movie library. */
sealed interface JellyfinMoviesState {
    data object Idle : JellyfinMoviesState

    data object Loading : JellyfinMoviesState

    data class Ready(
        val movies: List<JellyfinMovie>,
        val filter: JellyfinMovieFilter = JellyfinMovieFilter.ALL,
        val query: String? = null,
    ) : JellyfinMoviesState

    data class Failed(
        val failure: JellyfinFailure,
    ) : JellyfinMoviesState
}

/**
 * Coordinates Jellyfin server discovery, authentication (Quick Connect, username/password, API key),
 * Demo mode, movie browsing, and playback hand-off to Jellyfin Android TV.
 */
@Singleton
class JellyfinRepository internal constructor(
    private val store: JellyfinStore,
    private val client: JellyfinClient,
    private val discovery: JellyfinDiscoveryGateway,
    private val launcher: JellyfinLauncher,
    private val io: CoroutineDispatcher,
    private val artworkLoader: RemoteArtworkLoader? = null,
) {
    @Inject
    constructor(
        store: JellyfinStore,
        client: JellyfinClient,
        discovery: JellyfinDiscoveryGateway,
        launcher: JellyfinLauncher,
        artworkLoader: RemoteArtworkLoader,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(store, client, discovery, launcher, io, artworkLoader)

    val connectionState: StateFlow<JellyfinConnectionState> = store.state

    private val mutableConnectionSummary = MutableStateFlow(summaryForJellyfin(store.state.value))
    internal val connectionSummary: StateFlow<SourceSummary> = mutableConnectionSummary.asStateFlow()

    private val mutableMovies = MutableStateFlow<JellyfinMoviesState>(JellyfinMoviesState.Idle)
    val movies: StateFlow<JellyfinMoviesState> = mutableMovies.asStateFlow()

    private val mutableDiscoveredServers = MutableStateFlow<List<DiscoveredJellyfinServer>>(emptyList())
    val discoveredServers: StateFlow<List<DiscoveredJellyfinServer>> = mutableDiscoveredServers.asStateFlow()

    private val mutableDiscovering = MutableStateFlow(false)
    val discovering: StateFlow<Boolean> = mutableDiscovering.asStateFlow()

    private val moviesLock = Any()
    private var loadGeneration = 0L
    private val artworkHeaderLock = Any()
    private var registeredArtworkPrefix: String? = null

    init {
        val initialConfig = (store.state.value as? JellyfinConnectionState.Connected)?.config
        syncArtworkHeaders(initialConfig)
    }

    /** Broadcasts a UDP LAN discovery scan and updates [discoveredServers] and [discovering]. */
    suspend fun discoverServers(timeoutMs: Long = DEFAULT_DISCOVERY_TIMEOUT_MS): List<DiscoveredJellyfinServer> {
        mutableDiscovering.value = true
        return try {
            val found = discovery.discover(timeoutMs)
            mutableDiscoveredServers.value = found
            found
        } finally {
            mutableDiscovering.value = false
        }
    }

    /** Probes `/System/Info/Public` on [url] to validate reachability and fetch the server name. */
    suspend fun probeServer(url: String): JellyfinResult<PublicServerInfo> =
        withContext(io) {
            client.getPublicServerInfo(url)
        }

    /** Verifies Quick Connect is enabled on [serverUrl] and initiates a pairing code. */
    suspend fun startQuickConnect(serverUrl: String): JellyfinResult<QuickConnectState> =
        withContext(io) {
            when (val enabled = client.isQuickConnectEnabled(serverUrl)) {
                is JellyfinResult.Error -> enabled
                is JellyfinResult.Success -> {
                    if (!enabled.value) {
                        JellyfinResult.Error(JellyfinFailure.QuickConnectDisabled)
                    } else {
                        client.initiateQuickConnect(serverUrl, store.deviceId())
                    }
                }
            }
        }

    /** Performs a single poll of the Quick Connect pairing session identified by [secret]. */
    suspend fun pollQuickConnectOnce(
        serverUrl: String,
        secret: String,
    ): JellyfinResult<QuickConnectState> =
        withContext(io) {
            client.pollQuickConnect(serverUrl, secret, store.deviceId())
        }

    /** Completes an approved Quick Connect login and persists the resulting connection. */
    suspend fun completeQuickConnect(
        serverUrl: String,
        secret: String,
    ): JellyfinResult<JellyfinServerConfig> =
        withContext(io) {
            client.authenticateWithQuickConnect(serverUrl, secret, store.deviceId())
        }.also(::persistOnSuccess)

    /** Authenticates with username and password and persists the resulting connection. */
    suspend fun loginWithPassword(
        serverUrl: String,
        user: String,
        pass: String,
    ): JellyfinResult<JellyfinServerConfig> =
        withContext(io) {
            client.authenticateByName(serverUrl, user, pass, store.deviceId())
        }.also(::persistOnSuccess)

    /** Authenticates with a Jellyfin API key and persists the resulting connection. */
    suspend fun loginWithApiKey(
        serverUrl: String,
        apiKey: String,
    ): JellyfinResult<JellyfinServerConfig> =
        withContext(io) {
            client.authenticateWithApiKey(serverUrl, apiKey, store.deviceId())
        }.also(::persistOnSuccess)

    /** Activates Demo mode and immediately populates [movies] with the bundled CC0 demo library. */
    fun useDemoLibrary() {
        syncArtworkHeaders(null)
        store.enableDemoMode()
        mutableConnectionSummary.value = summaryForJellyfin(JellyfinConnectionState.DemoMode)
        synchronized(moviesLock) {
            loadGeneration++
            mutableMovies.value =
                JellyfinMoviesState.Ready(
                    movies = DemoMoviesCatalog.movies(),
                    filter = JellyfinMovieFilter.ALL,
                    query = null,
                )
        }
    }

    /** Clears any stored credentials or Demo mode and resets [movies] to [JellyfinMoviesState.Idle]. */
    fun disconnect() {
        syncArtworkHeaders(null)
        store.disconnect()
        mutableConnectionSummary.value = summaryForJellyfin(JellyfinConnectionState.Disconnected)
        synchronized(moviesLock) {
            loadGeneration++
            mutableMovies.value = JellyfinMoviesState.Idle
        }
    }

    /** Synchronizes the derived [connectionSummary] and artwork headers from an external [JellyfinStore] state update. */
    internal fun syncSummary(state: JellyfinConnectionState) {
        mutableConnectionSummary.value = summaryForJellyfin(state)
        val config = (state as? JellyfinConnectionState.Connected)?.config
        syncArtworkHeaders(config)
    }

    /**
     * Fetches one page of movies from the connected Jellyfin server without mutating [movies] or
     * cancelling concurrent browse, search, or load-more requests.
     */
    suspend fun fetchMoviesPage(
        filter: JellyfinMovieFilter = JellyfinMovieFilter.ALL,
        searchQuery: String? = null,
        startIndex: Int = 0,
        limit: Int = JellyfinClient.DEFAULT_MOVIES_LIMIT,
    ): JellyfinResult<JellyfinMoviesPage> {
        val config =
            (store.state.value as? JellyfinConnectionState.Connected)?.config
                ?: return JellyfinResult.Error(JellyfinFailure.Unreachable(ERROR_NOT_CONNECTED))
        return fetchMoviesPage(
            config = config,
            filter = filter,
            searchQuery = searchQuery,
            startIndex = startIndex,
            limit = limit,
        )
    }

    internal suspend fun fetchMoviesPage(
        config: JellyfinServerConfig,
        filter: JellyfinMovieFilter = JellyfinMovieFilter.ALL,
        searchQuery: String? = null,
        startIndex: Int = 0,
        limit: Int = JellyfinClient.DEFAULT_MOVIES_LIMIT,
    ): JellyfinResult<JellyfinMoviesPage> {
        val cleanQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
        return withContext(io) {
            client.fetchMoviesPage(
                config = config,
                filter = filter,
                searchTerm = cleanQuery,
                startIndex = startIndex,
                limit = limit,
            )
        }
    }

    /** Loads movies for the active connection mode using [filter] and optional [searchQuery]. */
    suspend fun loadMovies(
        filter: JellyfinMovieFilter = JellyfinMovieFilter.ALL,
        searchQuery: String? = null,
    ): JellyfinMoviesState {
        val cleanQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
        val generation = synchronized(moviesLock) { ++loadGeneration }
        return when (val current = store.state.value) {
            JellyfinConnectionState.Disconnected ->
                publishIfCurrent(generation, JellyfinMoviesState.Idle)
            JellyfinConnectionState.DemoMode ->
                publishIfCurrent(
                    generation,
                    JellyfinMoviesState.Ready(
                        movies = DemoMoviesCatalog.movies(filter = filter, searchTerm = cleanQuery),
                        filter = filter,
                        query = cleanQuery,
                    ),
                )
            is JellyfinConnectionState.Connected ->
                loadRemoteMovies(current.config, filter, cleanQuery, generation)
        }
    }

    /** Launches playback of [movie] using the current connection configuration when connected. */
    fun launchMovie(
        context: Context,
        movie: JellyfinMovie,
        remoteAutoPlay: Boolean = true,
    ): JellyfinLaunchResult {
        val config = (store.state.value as? JellyfinConnectionState.Connected)?.config
        return launcher.launchMovie(
            context = context,
            movie = movie,
            config = config,
            remoteAutoPlay = remoteAutoPlay,
        )
    }

    private suspend fun loadRemoteMovies(
        config: JellyfinServerConfig,
        filter: JellyfinMovieFilter,
        query: String?,
        generation: Long,
    ): JellyfinMoviesState {
        synchronized(moviesLock) {
            if (loadGeneration == generation) {
                mutableMovies.value = JellyfinMoviesState.Loading
            }
        }
        val result =
            try {
                withContext(io) { client.fetchMovies(config, filter = filter, searchTerm = query) }
            } catch (cancelled: CancellationException) {
                synchronized(moviesLock) {
                    if (loadGeneration == generation && mutableMovies.value == JellyfinMoviesState.Loading) {
                        mutableMovies.value = JellyfinMoviesState.Idle
                    }
                }
                throw cancelled
            }
        val nextState =
            when (result) {
                is JellyfinResult.Success -> JellyfinMoviesState.Ready(result.value, filter, query)
                is JellyfinResult.Error -> JellyfinMoviesState.Failed(result.failure)
            }
        return publishIfCurrent(generation, nextState)
    }

    private fun publishIfCurrent(
        generation: Long,
        nextState: JellyfinMoviesState,
    ): JellyfinMoviesState {
        synchronized(moviesLock) {
            if (loadGeneration == generation) {
                mutableMovies.value = nextState
            }
        }
        return nextState
    }

    private fun persistOnSuccess(result: JellyfinResult<JellyfinServerConfig>) {
        if (result is JellyfinResult.Success) {
            store.saveConnection(result.value)
            mutableConnectionSummary.value = summaryForJellyfin(JellyfinConnectionState.Connected(result.value))
            syncArtworkHeaders(result.value)
            synchronized(moviesLock) {
                loadGeneration++
                mutableMovies.value = JellyfinMoviesState.Idle
            }
        }
    }

    private fun syncArtworkHeaders(config: JellyfinServerConfig?) {
        val loader = artworkLoader ?: return
        synchronized(artworkHeaderLock) {
            val previous = registeredArtworkPrefix
            val nextPrefix = config?.serverUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (previous != null && previous != nextPrefix) {
                loader.clearUrlHeaders(previous)
            }
            if (nextPrefix != null && config.accessToken.isNotBlank()) {
                loader.registerUrlHeaders(
                    urlPrefix = nextPrefix,
                    headers = mapOf(JellyfinClient.HEADER_AUTHORIZATION to client.authorizationHeaderFor(config)),
                )
                registeredArtworkPrefix = nextPrefix
            } else {
                if (previous != null) {
                    loader.clearUrlHeaders(previous)
                }
                registeredArtworkPrefix = null
            }
        }
    }

    private companion object {
        const val ERROR_NOT_CONNECTED = "Jellyfin server is not connected"
    }
}

internal fun summaryForJellyfin(state: JellyfinConnectionState): SourceSummary =
    when (state) {
        is JellyfinConnectionState.Connected ->
            SourceSummary(
                kind = MediaSourceKind.JELLYFIN,
                connected = true,
                active = false,
                subtitle = state.config.userName.takeIf { it.isNotBlank() } ?: state.config.serverUrl,
                serverName = state.config.serverName,
            )
        JellyfinConnectionState.Disconnected,
        JellyfinConnectionState.DemoMode,
        ->
            SourceSummary(
                kind = MediaSourceKind.JELLYFIN,
                connected = false,
                active = false,
                subtitle = null,
                serverName = null,
            )
    }
