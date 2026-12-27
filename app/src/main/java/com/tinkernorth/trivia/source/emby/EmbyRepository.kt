// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.emby

import android.content.Context
import com.tinkernorth.trivia.core.emby.DiscoveredEmbyServer
import com.tinkernorth.trivia.core.emby.EmbyClient
import com.tinkernorth.trivia.core.emby.EmbyFailure
import com.tinkernorth.trivia.core.emby.EmbyPublicServerInfo
import com.tinkernorth.trivia.core.emby.EmbyResult
import com.tinkernorth.trivia.core.emby.EmbyServerConfig
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.MoviePage
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.di.IoDispatcher
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Emby Tier 1 [MediaSourceProvider] coordinating LAN UDP server discovery, server probing,
 * password and API-key authentication, authenticated artwork header registration, movie library
 * browsing, and local-device Emby Android TV playback handoff.
 */
@Singleton
class EmbyRepository
    @Inject
    constructor(
        private val store: EmbyStore,
        private val client: EmbyClient,
        private val discovery: EmbyDiscoveryGateway,
        private val launcher: EmbyLauncher,
        private val artworkLoader: RemoteArtworkLoader,
        appScope: CoroutineScope,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) : MediaSourceProvider {
        override val kind: MediaSourceKind = MediaSourceKind.EMBY

        val connectionState: StateFlow<EmbyConnectionState> = store.state

        private val mutableConnectionSummary = MutableStateFlow(summaryForEmby(store.state.value))
        override val connectionSummary: StateFlow<SourceSummary> = mutableConnectionSummary.asStateFlow()

        private val mutableDiscoveredServers = MutableStateFlow<List<DiscoveredEmbyServer>>(emptyList())
        val discoveredServers: StateFlow<List<DiscoveredEmbyServer>> = mutableDiscoveredServers.asStateFlow()

        private val mutableDiscovering = MutableStateFlow(false)
        val discovering: StateFlow<Boolean> = mutableDiscovering.asStateFlow()

        private val artworkHeaderLock = Any()
        private var registeredArtworkPrefix: String? = null

        init {
            val initialConfig = (store.state.value as? EmbyConnectionState.Connected)?.config
            syncArtworkHeaders(initialConfig)
            appScope.launch {
                store.state.collect { state ->
                    mutableConnectionSummary.value = summaryForEmby(state)
                    syncArtworkHeaders((state as? EmbyConnectionState.Connected)?.config)
                }
            }
        }

        /** Broadcasts a UDP LAN discovery scan and updates [discoveredServers] and [discovering]. */
        suspend fun discoverServers(timeoutMs: Long = DEFAULT_EMBY_DISCOVERY_TIMEOUT_MS): List<DiscoveredEmbyServer> {
            mutableDiscovering.value = true
            return try {
                val found = discovery.discover(timeoutMs)
                mutableDiscoveredServers.value = found
                found
            } finally {
                mutableDiscovering.value = false
            }
        }

        /** Probes `/emby/System/Info/Public` on [url] to validate reachability and fetch server metadata. */
        suspend fun probeServer(url: String): EmbyResult<EmbyPublicServerInfo> =
            withContext(io) {
                client.getPublicServerInfo(url)
            }

        /** Authenticates with username and password, persists credentials, and registers artwork headers. */
        suspend fun loginWithPassword(
            serverUrl: String,
            user: String,
            pass: String,
        ): EmbyResult<EmbyServerConfig> =
            withContext(io) {
                client.authenticateByName(serverUrl, user, pass, store.deviceId())
            }.also(::persistOnSuccess)

        /** Authenticates with an Emby API key, persists credentials, and registers artwork headers. */
        suspend fun loginWithApiKey(
            serverUrl: String,
            apiKey: String,
        ): EmbyResult<EmbyServerConfig> =
            withContext(io) {
                client.authenticateWithApiKey(serverUrl, apiKey, store.deviceId())
            }.also(::persistOnSuccess)

        override suspend fun loadMovies(
            filter: MediaFilter,
            searchQuery: String?,
        ): Result<List<SourceMovie>> =
            loadMoviesPage(
                filter = filter,
                searchQuery = searchQuery,
                cursor = null,
                pageSize = EmbyClient.DEFAULT_MOVIES_LIMIT,
            ).map { it.items }

        override suspend fun loadMoviesPage(
            filter: MediaFilter,
            searchQuery: String?,
            cursor: String?,
            pageSize: Int,
            forceRefresh: Boolean,
        ): Result<MoviePage> {
            val connected =
                store.state.value as? EmbyConnectionState.Connected
                    ?: return Result.failure(IllegalStateException(ERROR_NOT_CONNECTED))
            val startIndex = parseEmbyStartIndex(cursor) ?: return Result.success(EMPTY_TERMINAL_PAGE)
            val cleanQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
            return when (
                val result =
                    withContext(io) {
                        client.fetchMoviesPage(
                            config = connected.config,
                            filter = filter,
                            searchQuery = cleanQuery,
                            startIndex = startIndex,
                            limit = pageSize,
                        )
                    }
            ) {
                is EmbyResult.Success -> Result.success(result.value)
                is EmbyResult.Error -> Result.failure(exceptionForEmbyFailure(result.failure))
            }
        }

        override fun launchMovie(
            context: Context,
            movie: SourceMovie,
            remoteAutoPlay: Boolean,
        ): SourceLaunchResult {
            val config = (store.state.value as? EmbyConnectionState.Connected)?.config
            return launcher.launchMovie(
                context = context,
                movie = movie,
                config = config,
                remoteAutoPlay = remoteAutoPlay,
            )
        }

        override fun disconnect() {
            syncArtworkHeaders(null)
            store.disconnect()
            mutableConnectionSummary.value = summaryForEmby(EmbyConnectionState.Disconnected)
        }

        private fun persistOnSuccess(result: EmbyResult<EmbyServerConfig>) {
            if (result is EmbyResult.Success) {
                store.saveConnection(result.value)
                mutableConnectionSummary.value = summaryForEmby(EmbyConnectionState.Connected(result.value))
                syncArtworkHeaders(result.value)
            }
        }

        private fun syncArtworkHeaders(config: EmbyServerConfig?) {
            synchronized(artworkHeaderLock) {
                val previous = registeredArtworkPrefix
                val nextPrefix = config?.serverUrl?.trim()?.takeIf { it.isNotEmpty() }
                if (previous != null && previous != nextPrefix) {
                    artworkLoader.clearUrlHeaders(previous)
                }
                if (nextPrefix != null && config.accessToken.isNotBlank()) {
                    artworkLoader.registerUrlHeaders(
                        urlPrefix = nextPrefix,
                        headers = mapOf(EmbyClient.HEADER_EMBY_TOKEN to config.accessToken),
                    )
                    registeredArtworkPrefix = nextPrefix
                } else {
                    if (previous != null) {
                        artworkLoader.clearUrlHeaders(previous)
                    }
                    registeredArtworkPrefix = null
                }
            }
        }

        private companion object {
            const val ERROR_NOT_CONNECTED = "Emby server is not connected"
            val EMPTY_TERMINAL_PAGE =
                MoviePage(
                    items = emptyList(),
                    totalCount = null,
                    nextCursor = null,
                    hasMore = false,
                )
        }
    }

private fun parseEmbyStartIndex(cursor: String?): Int? {
    if (cursor == null) return 0
    if (cursor.isEmpty() || !cursor.all { it in '0'..'9' }) return null
    return cursor.toIntOrNull()
}

private fun summaryForEmby(state: EmbyConnectionState): SourceSummary =
    when (state) {
        is EmbyConnectionState.Connected ->
            SourceSummary(
                kind = MediaSourceKind.EMBY,
                connected = true,
                active = false,
                subtitle = state.config.userName.takeIf { it.isNotBlank() } ?: state.config.serverUrl,
                serverName = state.config.serverName,
            )
        EmbyConnectionState.Disconnected ->
            SourceSummary(
                kind = MediaSourceKind.EMBY,
                connected = false,
                active = false,
                subtitle = null,
                serverName = null,
            )
    }

private fun exceptionForEmbyFailure(failure: EmbyFailure): Throwable {
    val message = messageForEmbyFailure(failure)
    val reason =
        when (failure) {
            EmbyFailure.LocalNetworkRequired -> SourceLoadFailureReason.LocalNetworkRequired
            EmbyFailure.Unauthorized -> SourceLoadFailureReason.Unauthorized
            else -> SourceLoadFailureReason.Other
        }
    return SourceLoadException(message, reason)
}

private fun messageForEmbyFailure(failure: EmbyFailure): String =
    when (failure) {
        EmbyFailure.InvalidUrl -> "Invalid Emby server address"
        EmbyFailure.LocalNetworkRequired -> "Local network access is required"
        is EmbyFailure.Unreachable -> failure.detail.ifBlank { "Unable to reach Emby server" }
        EmbyFailure.Unauthorized -> "Emby authentication expired or invalid"
        is EmbyFailure.Http -> "Emby server returned HTTP ${failure.code}"
        EmbyFailure.InvalidResponse -> "Unexpected response from Emby server"
        EmbyFailure.Timeout -> "Connection to Emby server timed out"
    }
