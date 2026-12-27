// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.kodi

import android.content.Context
import com.tinkernorth.trivia.core.kodi.KodiBasicAuth
import com.tinkernorth.trivia.core.kodi.KodiClient
import com.tinkernorth.trivia.core.kodi.KodiFailure
import com.tinkernorth.trivia.core.kodi.KodiResult
import com.tinkernorth.trivia.core.kodi.KodiServerConfig
import com.tinkernorth.trivia.core.kodi.KodiServerInfo
import com.tinkernorth.trivia.core.kodi.KodiUrlNormalizer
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
 * Tier 1 Movie Night source provider for Kodi JSON-RPC 2.0 (both local Kodi running on this
 * Android TV at `http://127.0.0.1:8080` and remote HTPC / LibreELEC hosts on the LAN).
 *
 * Registers HTTP Basic Auth headers with [RemoteArtworkLoader] so authenticated `/image/...`
 * posters and 4K fanart load seamlessly, and clears them on disconnect or server switch.
 */
@Singleton
class KodiRepository
    @Inject
    constructor(
        private val store: KodiStore,
        private val client: KodiClient,
        private val launcher: KodiLauncher,
        private val artworkLoader: RemoteArtworkLoader,
        appScope: CoroutineScope,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) : MediaSourceProvider {
        override val kind: MediaSourceKind = MediaSourceKind.KODI

        val connectionState: StateFlow<KodiConnectionState> = store.state

        private val mutableConnectionSummary = MutableStateFlow(summaryFor(store.state.value))
        override val connectionSummary: StateFlow<SourceSummary> = mutableConnectionSummary.asStateFlow()

        private val artworkHeaderLock = Any()
        private var registeredArtworkPrefix: String? = null

        init {
            (store.state.value as? KodiConnectionState.Connected)?.let { connected ->
                syncArtworkHeaders(previousUrl = null, config = connected.config)
            }
            appScope.launch {
                store.state.collect { state ->
                    mutableConnectionSummary.value = summaryFor(state)
                }
            }
        }

        /** Probes [serverUrl] via `JSONRPC.Ping` and `Application.GetProperties` without persisting state. */
        suspend fun probeServer(
            serverUrl: String = KodiUrlNormalizer.DEFAULT_LOCAL_URL,
            username: String = "",
            password: String = "",
        ): KodiResult<KodiServerInfo> {
            val candidateUrl = serverUrl.trim().ifEmpty { KodiUrlNormalizer.DEFAULT_LOCAL_URL }
            return withContext(io) {
                client.pingAndGetInfo(candidateUrl, username, password)
            }
        }

        /**
         * Connects to a Kodi JSON-RPC server (defaulting to `http://127.0.0.1:8080` when blank),
         * verifies reachability and credentials, persists [KodiServerConfig], and registers Basic
         * Auth artwork headers when configured.
         */
        suspend fun connect(
            serverUrl: String = KodiUrlNormalizer.DEFAULT_LOCAL_URL,
            username: String = "",
            password: String = "",
        ): KodiResult<KodiServerConfig> {
            val candidateUrl = serverUrl.trim().ifEmpty { KodiUrlNormalizer.DEFAULT_LOCAL_URL }
            val normalizedUrl =
                when (val normalized = KodiUrlNormalizer.normalize(candidateUrl)) {
                    is KodiResult.Success -> normalized.value
                    is KodiResult.Error -> return normalized
                }
            val infoResult =
                withContext(io) {
                    client.pingAndGetInfo(normalizedUrl, username, password)
                }
            return when (infoResult) {
                is KodiResult.Error -> infoResult
                is KodiResult.Success -> {
                    val config =
                        KodiServerConfig(
                            serverUrl = normalizedUrl,
                            serverName = infoResult.value.displayName(),
                            username = username,
                            password = password,
                        )
                    val previousUrl = (store.state.value as? KodiConnectionState.Connected)?.config?.serverUrl
                    store.saveConnection(config)
                    mutableConnectionSummary.value = summaryFor(store.state.value)
                    syncArtworkHeaders(previousUrl = previousUrl, config = config)
                    KodiResult.Success(config)
                }
            }
        }

        /** One-click connection helper targeting local Kodi on this Android TV (`http://127.0.0.1:8080`). */
        suspend fun connectLocalDefault(
            username: String = "",
            password: String = "",
        ): KodiResult<KodiServerConfig> =
            connect(
                serverUrl = KodiUrlNormalizer.DEFAULT_LOCAL_URL,
                username = username,
                password = password,
            )

        override suspend fun loadMovies(
            filter: MediaFilter,
            searchQuery: String?,
        ): Result<List<SourceMovie>> =
            loadMoviesPage(
                filter = filter,
                searchQuery = searchQuery,
                cursor = null,
                pageSize = KodiClient.DEFAULT_MOVIES_LIMIT,
            ).map(MoviePage::items)

        override suspend fun loadMoviesPage(
            filter: MediaFilter,
            searchQuery: String?,
            cursor: String?,
            pageSize: Int,
            forceRefresh: Boolean,
        ): Result<MoviePage> {
            val config =
                (store.state.value as? KodiConnectionState.Connected)?.config
                    ?: return Result.failure(IllegalStateException(ERROR_NOT_CONNECTED))
            val startOffset =
                parseKodiStartOffset(cursor)
                    ?: return Result.success(EMPTY_TERMINAL_PAGE)
            val result =
                withContext(io) {
                    client.fetchMoviesPage(
                        config = config,
                        filter = filter,
                        searchQuery = searchQuery,
                        start = startOffset,
                        limit = pageSize,
                    )
                }
            return when (result) {
                is KodiResult.Success -> Result.success(result.value)
                is KodiResult.Error -> Result.failure(exceptionForFailure(result.failure))
            }
        }

        override fun launchMovie(
            context: Context,
            movie: SourceMovie,
            remoteAutoPlay: Boolean,
        ): SourceLaunchResult {
            val config = (store.state.value as? KodiConnectionState.Connected)?.config
            return launcher.launchMovie(
                context = context,
                movie = movie,
                config = config,
            )
        }

        override fun disconnect() {
            val currentUrl = (store.state.value as? KodiConnectionState.Connected)?.config?.serverUrl
            synchronized(artworkHeaderLock) {
                registeredArtworkPrefix?.let(artworkLoader::clearUrlHeaders)
                if (currentUrl != null && currentUrl != registeredArtworkPrefix) {
                    artworkLoader.clearUrlHeaders(currentUrl)
                }
                registeredArtworkPrefix = null
            }
            store.disconnect()
            mutableConnectionSummary.value = summaryFor(store.state.value)
        }

        private fun syncArtworkHeaders(
            previousUrl: String?,
            config: KodiServerConfig,
        ) {
            synchronized(artworkHeaderLock) {
                val oldPrefix = registeredArtworkPrefix ?: previousUrl
                if (oldPrefix != null && oldPrefix != config.serverUrl) {
                    artworkLoader.clearUrlHeaders(oldPrefix)
                }
                val headers = KodiBasicAuth.headersFor(config)
                if (headers.isNotEmpty()) {
                    artworkLoader.registerUrlHeaders(config.serverUrl, headers)
                    registeredArtworkPrefix = config.serverUrl
                } else {
                    artworkLoader.clearUrlHeaders(config.serverUrl)
                    registeredArtworkPrefix = null
                }
            }
        }

        private companion object {
            const val ERROR_NOT_CONNECTED = "Kodi server is not connected"
            val EMPTY_TERMINAL_PAGE =
                MoviePage(items = emptyList(), totalCount = null, nextCursor = null, hasMore = false)
        }
    }

private fun parseKodiStartOffset(cursor: String?): Int? {
    if (cursor == null) return 0
    if (cursor.isEmpty() || !cursor.all { it in '0'..'9' }) return null
    return cursor.toIntOrNull()
}

private fun summaryFor(state: KodiConnectionState): SourceSummary =
    when (state) {
        is KodiConnectionState.Connected ->
            SourceSummary(
                kind = MediaSourceKind.KODI,
                connected = true,
                active = false,
                subtitle =
                    state.config.serverUrl
                        .removePrefix("http://")
                        .removePrefix("https://"),
                serverName = state.config.serverName,
            )
        KodiConnectionState.Disconnected ->
            SourceSummary(
                kind = MediaSourceKind.KODI,
                connected = false,
                active = false,
                subtitle = null,
                serverName = null,
            )
    }

private fun exceptionForFailure(failure: KodiFailure): SourceLoadException =
    SourceLoadException(
        message = messageForFailure(failure),
        reason = failureReasonFor(failure),
    )

private fun failureReasonFor(failure: KodiFailure): SourceLoadFailureReason =
    when (failure) {
        KodiFailure.LocalNetworkRequired -> SourceLoadFailureReason.LocalNetworkRequired
        KodiFailure.Unauthorized -> SourceLoadFailureReason.Unauthorized
        KodiFailure.InvalidUrl,
        is KodiFailure.Unreachable,
        is KodiFailure.Http,
        is KodiFailure.RpcError,
        KodiFailure.InvalidResponse,
        KodiFailure.Timeout,
        -> SourceLoadFailureReason.Other
    }

private fun messageForFailure(failure: KodiFailure): String =
    when (failure) {
        KodiFailure.InvalidUrl -> "Invalid Kodi server address"
        KodiFailure.LocalNetworkRequired -> "Local network access is required"
        is KodiFailure.Unreachable -> failure.detail.ifBlank { "Unable to reach Kodi server" }
        KodiFailure.Unauthorized -> "Kodi username or password was rejected"
        is KodiFailure.Http -> "Kodi server returned HTTP ${failure.code}"
        is KodiFailure.RpcError -> failure.message.ifBlank { "Kodi JSON-RPC error (${failure.code})" }
        KodiFailure.InvalidResponse -> "Unexpected response from Kodi server"
        KodiFailure.Timeout -> "Connection to Kodi server timed out"
    }
