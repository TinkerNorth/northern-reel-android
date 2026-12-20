// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.sources

import android.content.Context
import com.tinkernorth.trivia.core.jellyfin.JellyfinFailure
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.core.sources.toJellyfinFilter
import com.tinkernorth.trivia.core.sources.toJellyfinMovie
import com.tinkernorth.trivia.core.sources.toSourceMovie
import com.tinkernorth.trivia.source.jellyfin.JellyfinConnectionState
import com.tinkernorth.trivia.source.jellyfin.JellyfinLaunchResult
import com.tinkernorth.trivia.source.jellyfin.JellyfinMoviesState
import com.tinkernorth.trivia.source.jellyfin.JellyfinRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Adapts [JellyfinRepository] into the unified [MediaSourceProvider] multibinding contract so
 * Jellyfin plugs into [MediaSourceHub] without disrupting existing Jellyfin flows or tests.
 */
@Singleton
class JellyfinSourceAdapter
    @Inject
    constructor(
        private val repository: JellyfinRepository,
        appScope: CoroutineScope,
    ) : MediaSourceProvider {
        override val kind: MediaSourceKind = MediaSourceKind.JELLYFIN

        override val connectionSummary: StateFlow<SourceSummary> =
            repository.connectionState
                .map(::summaryFor)
                .stateIn(
                    scope = appScope,
                    started = SharingStarted.Eagerly,
                    initialValue = summaryFor(repository.connectionState.value),
                )

        override suspend fun loadMovies(
            filter: MediaFilter,
            searchQuery: String?,
        ): Result<List<SourceMovie>> {
            val connected =
                repository.connectionState.value as? JellyfinConnectionState.Connected
                    ?: return Result.failure(IllegalStateException(ERROR_NOT_CONNECTED))
            return when (val state = repository.loadMovies(filter.toJellyfinFilter(), searchQuery)) {
                is JellyfinMoviesState.Ready ->
                    Result.success(
                        state.movies.map { movie ->
                            movie.toSourceMovie(
                                sourceKind = MediaSourceKind.JELLYFIN,
                                serverIdentifier = connected.config.serverId,
                            )
                        },
                    )
                is JellyfinMoviesState.Failed ->
                    Result.failure(IllegalStateException(messageForFailure(state.failure)))
                JellyfinMoviesState.Idle,
                JellyfinMoviesState.Loading,
                -> Result.failure(IllegalStateException(ERROR_NOT_CONNECTED))
            }
        }

        override fun launchMovie(
            context: Context,
            movie: SourceMovie,
            remoteAutoPlay: Boolean,
        ): SourceLaunchResult =
            when (val result = repository.launchMovie(context, movie.toJellyfinMovie(), remoteAutoPlay)) {
                JellyfinLaunchResult.LaunchedAndroidTv ->
                    SourceLaunchResult.Launched(MediaSourceKind.JELLYFIN, PLAYER_JELLYFIN_TV)
                JellyfinLaunchResult.LaunchedMobile ->
                    SourceLaunchResult.Launched(MediaSourceKind.JELLYFIN, PLAYER_JELLYFIN_MOBILE)
                is JellyfinLaunchResult.DemoPreview ->
                    SourceLaunchResult.DemoPreview(result.movieTitle)
                JellyfinLaunchResult.NotInstalled ->
                    SourceLaunchResult.AppNotInstalled(MediaSourceKind.JELLYFIN, PLAYER_JELLYFIN_TV)
                is JellyfinLaunchResult.Failed ->
                    SourceLaunchResult.Failed(MediaSourceKind.JELLYFIN, result.reason)
            }

        override fun disconnect() {
            repository.disconnect()
        }

        private companion object {
            const val PLAYER_JELLYFIN_TV = "Jellyfin for Android TV"
            const val PLAYER_JELLYFIN_MOBILE = "Jellyfin"
            const val ERROR_NOT_CONNECTED = "Jellyfin server is not connected"
        }
    }

private fun summaryFor(state: JellyfinConnectionState): SourceSummary =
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

private fun messageForFailure(failure: JellyfinFailure): String =
    when (failure) {
        JellyfinFailure.InvalidUrl -> "Invalid Jellyfin server address"
        JellyfinFailure.LocalNetworkRequired -> "Local network access is required"
        is JellyfinFailure.Unreachable -> failure.detail.ifBlank { "Unable to reach Jellyfin server" }
        JellyfinFailure.Unauthorized -> "Jellyfin authentication expired or invalid"
        JellyfinFailure.QuickConnectDisabled -> "Quick Connect is disabled on this server"
        is JellyfinFailure.Http -> "Jellyfin server returned HTTP ${failure.code}"
        JellyfinFailure.InvalidResponse -> "Unexpected response from Jellyfin server"
        JellyfinFailure.Timeout -> "Connection to Jellyfin server timed out"
    }
