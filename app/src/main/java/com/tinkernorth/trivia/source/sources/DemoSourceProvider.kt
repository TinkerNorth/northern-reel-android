// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.sources

import android.content.Context
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.core.sources.toJellyfinFilter
import com.tinkernorth.trivia.core.sources.toSourceMovie
import com.tinkernorth.trivia.source.jellyfin.DemoMoviesCatalog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bundled CC0 Demo Cinema [MediaSourceProvider] that is always available without configuring an
 * external server.
 */
@Singleton
class DemoSourceProvider
    @Inject
    constructor() : MediaSourceProvider {
        override val kind: MediaSourceKind = MediaSourceKind.DEMO

        override val connectionSummary: StateFlow<SourceSummary> =
            MutableStateFlow(
                SourceSummary(
                    kind = MediaSourceKind.DEMO,
                    connected = true,
                    active = false,
                    subtitle = DEMO_SUBTITLE,
                    serverName = DEMO_SERVER_NAME,
                ),
            ).asStateFlow()

        override suspend fun loadMovies(
            filter: MediaFilter,
            searchQuery: String?,
        ): Result<List<SourceMovie>> =
            Result.success(
                DemoMoviesCatalog
                    .movies(filter = filter.toJellyfinFilter(), searchTerm = searchQuery)
                    .map { movie -> movie.toSourceMovie(sourceKind = MediaSourceKind.DEMO) },
            )

        override fun launchMovie(
            context: Context,
            movie: SourceMovie,
            remoteAutoPlay: Boolean,
        ): SourceLaunchResult = SourceLaunchResult.DemoPreview(movie.name)

        override fun disconnect() = Unit

        private companion object {
            const val DEMO_SERVER_NAME = "Demo Cinema"
            const val DEMO_SUBTITLE = "6 bundled showcase films"
        }
    }
