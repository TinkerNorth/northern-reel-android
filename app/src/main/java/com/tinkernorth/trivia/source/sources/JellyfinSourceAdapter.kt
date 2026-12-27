// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.sources

import android.content.Context
import com.tinkernorth.trivia.core.jellyfin.JellyfinClient
import com.tinkernorth.trivia.core.jellyfin.JellyfinFailure
import com.tinkernorth.trivia.core.jellyfin.JellyfinResult
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.MoviePage
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.core.sources.toJellyfinFilter
import com.tinkernorth.trivia.core.sources.toJellyfinMovie
import com.tinkernorth.trivia.core.sources.toSourceMovie
import com.tinkernorth.trivia.source.jellyfin.JellyfinConnectionState
import com.tinkernorth.trivia.source.jellyfin.JellyfinLaunchResult
import com.tinkernorth.trivia.source.jellyfin.JellyfinRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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

        override val connectionSummary: StateFlow<SourceSummary> = repository.connectionSummary

        init {
            appScope.launch {
                repository.connectionState.collect(repository::syncSummary)
            }
        }

        override suspend fun loadMovies(
            filter: MediaFilter,
            searchQuery: String?,
        ): Result<List<SourceMovie>> =
            loadMoviesPage(
                filter = filter,
                searchQuery = searchQuery,
                cursor = null,
                pageSize = JellyfinClient.DEFAULT_MOVIES_LIMIT,
            ).map { it.items }

        override suspend fun loadMoviesPage(
            filter: MediaFilter,
            searchQuery: String?,
            cursor: String?,
            pageSize: Int,
            forceRefresh: Boolean,
        ): Result<MoviePage> {
            val config =
                (repository.connectionState.value as? JellyfinConnectionState.Connected)?.config
                    ?: return Result.failure(IllegalStateException(ERROR_NOT_CONNECTED))
            val startIndex = parseJellyfinStartIndex(cursor) ?: return Result.success(EMPTY_TERMINAL_PAGE)
            return when (
                val result =
                    repository.fetchMoviesPage(
                        config = config,
                        filter = filter.toJellyfinFilter(),
                        searchQuery = searchQuery,
                        startIndex = startIndex,
                        limit = pageSize,
                    )
            ) {
                is JellyfinResult.Success -> {
                    val page = result.value
                    Result.success(
                        MoviePage(
                            items =
                                page.movies.map { movie ->
                                    movie.toSourceMovie(
                                        sourceKind = MediaSourceKind.JELLYFIN,
                                        serverIdentifier = config.serverId,
                                    )
                                },
                            totalCount = page.totalRecordCount,
                            nextCursor = page.nextStartIndex?.toString(),
                            hasMore = page.hasMore,
                        ),
                    )
                }
                is JellyfinResult.Error -> Result.failure(exceptionForFailure(result.failure))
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
            val EMPTY_TERMINAL_PAGE =
                MoviePage(
                    items = emptyList(),
                    totalCount = null,
                    nextCursor = null,
                    hasMore = false,
                )
        }
    }

private fun parseJellyfinStartIndex(cursor: String?): Int? {
    if (cursor == null) return 0
    if (cursor.isEmpty() || !cursor.all { it in '0'..'9' }) return null
    return cursor.toIntOrNull()
}

private fun exceptionForFailure(failure: JellyfinFailure): Throwable {
    val message = messageForFailure(failure)
    val reason =
        when (failure) {
            JellyfinFailure.LocalNetworkRequired -> SourceLoadFailureReason.LocalNetworkRequired
            JellyfinFailure.Unauthorized -> SourceLoadFailureReason.Unauthorized
            else -> SourceLoadFailureReason.Other
        }
    return SourceLoadException(message, reason)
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
