// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.jellyfin

import android.content.Context
import com.tinkernorth.trivia.core.jellyfin.DiscoveredJellyfinServer
import com.tinkernorth.trivia.core.jellyfin.JellyfinClient
import com.tinkernorth.trivia.core.jellyfin.JellyfinFailure
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovie
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovieFilter
import com.tinkernorth.trivia.core.jellyfin.JellyfinResult
import com.tinkernorth.trivia.core.jellyfin.JellyfinServerConfig
import com.tinkernorth.trivia.core.jellyfin.PublicServerInfo
import com.tinkernorth.trivia.core.jellyfin.QuickConnectState
import com.tinkernorth.trivia.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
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
class JellyfinRepository
    @Inject
    constructor(
        private val store: JellyfinStore,
        private val client: JellyfinClient,
        private val discovery: JellyfinDiscoveryGateway,
        private val launcher: JellyfinLauncher,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) {
        val connectionState: StateFlow<JellyfinConnectionState> = store.state

        private val mutableMovies = MutableStateFlow<JellyfinMoviesState>(JellyfinMoviesState.Idle)
        val movies: StateFlow<JellyfinMoviesState> = mutableMovies.asStateFlow()

        private val mutableDiscoveredServers = MutableStateFlow<List<DiscoveredJellyfinServer>>(emptyList())
        val discoveredServers: StateFlow<List<DiscoveredJellyfinServer>> = mutableDiscoveredServers.asStateFlow()

        private val mutableDiscovering = MutableStateFlow(false)
        val discovering: StateFlow<Boolean> = mutableDiscovering.asStateFlow()

        private val loadGeneration = AtomicLong(0L)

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
            loadGeneration.incrementAndGet()
            store.enableDemoMode()
            mutableMovies.value =
                JellyfinMoviesState.Ready(
                    movies = DemoMoviesCatalog.movies(),
                    filter = JellyfinMovieFilter.ALL,
                    query = null,
                )
        }

        /** Clears any stored credentials or Demo mode and resets [movies] to [JellyfinMoviesState.Idle]. */
        fun disconnect() {
            loadGeneration.incrementAndGet()
            store.disconnect()
            mutableMovies.value = JellyfinMoviesState.Idle
        }

        /** Loads movies for the active connection mode using [filter] and optional [searchQuery]. */
        suspend fun loadMovies(
            filter: JellyfinMovieFilter = JellyfinMovieFilter.ALL,
            searchQuery: String? = null,
        ): JellyfinMoviesState {
            val cleanQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
            val generation = loadGeneration.incrementAndGet()
            return when (val current = store.state.value) {
                JellyfinConnectionState.Disconnected -> {
                    JellyfinMoviesState.Idle.also { mutableMovies.value = it }
                }
                JellyfinConnectionState.DemoMode -> {
                    JellyfinMoviesState
                        .Ready(
                            movies = DemoMoviesCatalog.movies(filter = filter, searchTerm = cleanQuery),
                            filter = filter,
                            query = cleanQuery,
                        ).also { mutableMovies.value = it }
                }
                is JellyfinConnectionState.Connected -> {
                    loadRemoteMovies(current.config, filter, cleanQuery, generation)
                }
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
            mutableMovies.value = JellyfinMoviesState.Loading
            val result = withContext(io) { client.fetchMovies(config, filter = filter, searchTerm = query) }
            val nextState =
                when (result) {
                    is JellyfinResult.Success -> JellyfinMoviesState.Ready(result.value, filter, query)
                    is JellyfinResult.Error -> JellyfinMoviesState.Failed(result.failure)
                }
            if (loadGeneration.get() == generation) {
                mutableMovies.value = nextState
            }
            return nextState
        }

        private fun persistOnSuccess(result: JellyfinResult<JellyfinServerConfig>) {
            if (result is JellyfinResult.Success) {
                loadGeneration.incrementAndGet()
                store.saveConnection(result.value)
                mutableMovies.value = JellyfinMoviesState.Idle
            }
        }
    }
