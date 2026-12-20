// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.end

import android.content.Intent
import android.os.Bundle
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.source.localmedia.LocalMediaRepository
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.session.SessionPhase
import com.tinkernorth.trivia.source.sources.MediaSourceHub
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.ui.common.BaseScreenActivity
import com.tinkernorth.trivia.ui.common.TriviaNavigator
import com.tinkernorth.trivia.ui.common.TvDisplayManager
import com.tinkernorth.trivia.ui.common.observeWhileStarted
import com.tinkernorth.trivia.ui.kit.TvBringIntoViewSpec
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Post-show and multi-source playback handoff screen: renders the TV [EndScreen] with full-bleed
 * 4K movie artwork when a feature was staged, honest outcome copy and badges, source re-launch,
 * built-in player fallback for local media, pack & music credits, and the full-width support notice
 * on untimed trivia endings.
 */
@AndroidEntryPoint
class EndActivity : BaseScreenActivity() {
    @Inject lateinit var mediaSourceHub: MediaSourceHub

    @Inject lateinit var localMediaRepository: LocalMediaRepository

    @Inject lateinit var artworkLoader: RemoteArtworkLoader

    @Inject lateinit var preferencesStore: SlideshowPreferencesStore

    private val viewModel: EndViewModel by viewModels()
    private val nav by lazy { TriviaNavigator(this) }

    private var handoff by mutableStateOf(EndHandoffInfo())

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handoff = readHandoffExtras()

        val actions =
            EndScreenActions(
                onLaunchInSource = ::launchInSource,
                onPlayInBuiltInPlayer = ::playInBuiltInPlayer,
                onOpenConnections = ::openConnections,
                onPlayAgain = ::playAgain,
                onBackToLobby = ::backToLobby,
                onSupport = nav::toDonate,
                onDismissSupport = viewModel::putOffSupportReminder,
            )

        setTvComposeContent {
            CinemaTheme {
                CompositionLocalProvider(LocalBringIntoViewSpec provides TvBringIntoViewSpec) {
                    val state by viewModel.uiState.collectAsStateWithLifecycle()
                    EndScreen(
                        state = state,
                        handoff = handoff,
                        artworkLoader = artworkLoader,
                        actions = actions,
                    )
                }
            }
        }

        onBackPressedDispatcher.addCallback(this) {
            val state = viewModel.uiState.value
            when {
                state.movieTime -> backToLobby()
                handoff.hasExtras && state.phase != SessionPhase.Finished -> finish()
                else -> nav.toMainMenu()
            }
        }

        observeWhileStarted(viewModel.uiState) { state ->
            // Stopped elsewhere, or never there: close unless opened with movie handoff details.
            if (state.phase == SessionPhase.None && !handoff.hasExtras) {
                finish()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handoff = readHandoffExtras()
    }

    override fun onStart() {
        super.onStart()
        val prefs = preferencesStore.state.value
        TvDisplayManager.configureWindow(
            activity = this,
            preferHighestResolution = prefs.preferHighestResolution,
            wideColorGamut = prefs.wideColorGamutEnabled,
        )
    }

    private fun readHandoffExtras(): EndHandoffInfo {
        val rawKind = intent.getStringExtra(TriviaNavigator.EXTRA_END_SOURCE_KIND)
        val parsedKind = MediaSourceKind.fromStorageKey(rawKind)
        val isDemo =
            if (intent.hasExtra(TriviaNavigator.EXTRA_END_MOVIE_IS_DEMO)) {
                intent.getBooleanExtra(TriviaNavigator.EXTRA_END_MOVIE_IS_DEMO, false)
            } else {
                parsedKind == MediaSourceKind.DEMO
            }
        val sourceKind =
            if (isDemo) {
                MediaSourceKind.DEMO
            } else {
                parsedKind ?: MediaSourceKind.JELLYFIN
            }
        return EndHandoffInfo(
            launchOutcome = intent.getStringExtra(TriviaNavigator.EXTRA_END_LAUNCH_OUTCOME),
            movieTitle = intent.getStringExtra(TriviaNavigator.EXTRA_END_MOVIE_TITLE),
            movieId = intent.getStringExtra(TriviaNavigator.EXTRA_END_MOVIE_ID),
            backdropUrl = intent.getStringExtra(TriviaNavigator.EXTRA_END_BACKDROP_URL),
            isDemo = isDemo,
            sourceKind = sourceKind,
            externalPlaybackUri = intent.getStringExtra(TriviaNavigator.EXTRA_END_EXTERNAL_URI),
            serverIdentifier = intent.getStringExtra(TriviaNavigator.EXTRA_END_SERVER_ID),
            imdbId = intent.getStringExtra(TriviaNavigator.EXTRA_END_IMDB_ID),
            playerLabel = intent.getStringExtra(TriviaNavigator.EXTRA_END_PLAYER_LABEL),
            failureReason = intent.getStringExtra(TriviaNavigator.EXTRA_FAILURE_REASON),
        )
    }

    private fun launchInSource() {
        val current = handoff
        val movieId = current.movieId?.takeIf { it.isNotBlank() } ?: return
        val autoPlay = preferencesStore.state.value.jellyfinRemoteAutoPlay
        val result =
            mediaSourceHub.launchById(
                context = this,
                sourceKind = current.sourceKind,
                movieId = movieId,
                title = current.movieTitle.orEmpty(),
                externalUri = current.externalPlaybackUri,
                serverId = current.serverIdentifier,
                imdbId = current.imdbId,
                isDemo = current.isDemo,
                remoteAutoPlay = autoPlay,
            )
        applyLaunchResult(current, result)
    }

    private fun playInBuiltInPlayer() {
        val current = handoff
        val uri = current.externalPlaybackUri?.takeIf { it.isNotBlank() } ?: return
        val movie =
            SourceMovie(
                id = current.movieId?.takeIf { it.isNotBlank() } ?: uri,
                sourceKind = MediaSourceKind.LOCAL_MEDIA,
                name = current.movieTitle.orEmpty(),
                year = null,
                runtimeTicks = null,
                officialRating = null,
                communityRating = null,
                overview = null,
                genres = emptyList(),
                primaryImageUrl = null,
                backdropImageUrl = current.backdropUrl,
                videoBadge = null,
                audioBadge = null,
                played = false,
                isDemo = false,
                externalPlaybackUri = uri,
                serverIdentifier = current.serverIdentifier,
                imdbId = current.imdbId,
            )
        val result = localMediaRepository.launchMovieWithTarget(this, movie, LocalPlayerTarget.BUILT_IN)
        applyLaunchResult(current, result)
    }

    private fun applyLaunchResult(
        current: EndHandoffInfo,
        result: SourceLaunchResult,
    ) {
        val updatedLabel =
            when (result) {
                is SourceLaunchResult.Launched -> result.playerName
                is SourceLaunchResult.AppNotInstalled -> result.expectedAppName
                is SourceLaunchResult.DemoPreview,
                is SourceLaunchResult.Failed,
                -> current.playerLabel
            }
        handoff =
            current.copy(
                launchOutcome = outcomeFrom(result),
                playerLabel = updatedLabel,
                failureReason = (result as? SourceLaunchResult.Failed)?.reason,
            )
    }

    private fun openConnections() {
        nav.toConnections(finishOnConnect = false)
    }

    private fun playAgain() {
        viewModel.playAgain()
        nav.toPlayer()
        finish()
    }

    private fun backToLobby() {
        if (viewModel.uiState.value.phase == SessionPhase.Finished) {
            viewModel.mainMenu()
        }
        nav.toMainMenu()
    }

    companion object {
        const val OUTCOME_LAUNCHED = "launched"
        const val OUTCOME_DEMO = "demo"
        const val OUTCOME_NOT_INSTALLED = "not_installed"
        const val OUTCOME_FAILED = "failed"
        const val OUTCOME_CANCELED = "canceled"
    }
}

private fun outcomeFrom(result: SourceLaunchResult): String =
    when (result) {
        is SourceLaunchResult.Launched -> EndActivity.OUTCOME_LAUNCHED
        is SourceLaunchResult.DemoPreview -> EndActivity.OUTCOME_DEMO
        is SourceLaunchResult.AppNotInstalled -> EndActivity.OUTCOME_NOT_INSTALLED
        is SourceLaunchResult.Failed -> EndActivity.OUTCOME_FAILED
    }
