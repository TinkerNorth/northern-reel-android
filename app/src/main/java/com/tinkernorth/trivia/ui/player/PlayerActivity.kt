// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.databinding.ActivityPlayerBinding
import com.tinkernorth.trivia.databinding.ViewSlideArtboardBinding
import com.tinkernorth.trivia.databinding.ViewSlideBackgroundBinding
import com.tinkernorth.trivia.databinding.ViewSlideChromeBinding
import com.tinkernorth.trivia.di.IoDispatcher
import com.tinkernorth.trivia.di.MonotonicClock
import com.tinkernorth.trivia.source.localmedia.displayLabel
import com.tinkernorth.trivia.source.media.BitmapLoader
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.media.TypefaceLoader
import com.tinkernorth.trivia.source.music.MusicGateway
import com.tinkernorth.trivia.source.session.MovieNightAudioPlayer
import com.tinkernorth.trivia.source.session.SessionPhase
import com.tinkernorth.trivia.source.sources.MediaSourceHub
import com.tinkernorth.trivia.ui.common.BaseImmersiveActivity
import com.tinkernorth.trivia.ui.common.EndHandoffArgs
import com.tinkernorth.trivia.ui.common.HandoffMovieRef
import com.tinkernorth.trivia.ui.common.TriviaNavigator
import com.tinkernorth.trivia.ui.common.TvDisplayManager
import com.tinkernorth.trivia.ui.common.animationsDisabled
import com.tinkernorth.trivia.ui.common.observeWhileStarted
import com.tinkernorth.trivia.ui.end.EndActivity
import com.tinkernorth.trivia.ui.kit.TvBringIntoViewSpec
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import javax.inject.Inject

/**
 * The 4K trivia player and pre-show transition host: renders all 9 trivia round types at native
 * resolution with wide-colour bitmaps underneath a full-screen TV Compose HUD layer (quiet
 * showtime countdown badge, flat Dish overlays, and the calm pre-show transition into playback).
 */
@AndroidEntryPoint
class PlayerActivity : BaseImmersiveActivity() {
    @Inject lateinit var music: MusicGateway

    @Inject lateinit var bitmaps: BitmapLoader

    @Inject lateinit var typefaces: TypefaceLoader

    @Inject lateinit var clock: MonotonicClock

    @Inject @IoDispatcher
    lateinit var io: CoroutineDispatcher

    @Inject lateinit var audioPlayer: MovieNightAudioPlayer

    @Inject lateinit var mediaSourceHub: MediaSourceHub

    @Inject lateinit var artworkLoader: RemoteArtworkLoader

    private val viewModel: PlayerViewModel by viewModels()
    private val swipes by lazy { SlideSwipeTracker(ViewConfiguration.get(this).scaledPagingTouchSlop.toFloat()) }
    private lateinit var binding: ActivityPlayerBinding
    private lateinit var slides: SlideRenderer
    private lateinit var slideContentView: FrameLayout
    private var slideAccessibility: Int = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO

    private var isPreviewTransition = false
    private var debugTransitionAct: TransitionAct? = null
    private var transitionActive by mutableStateOf(false)
    private var transitionMovie by mutableStateOf<PreShowMovieSpec?>(null)
    private var lastSlideIndex: Int? = null
    private var clockReceiverRegistered = false
    private var handoffCompleted = false

    private val clockChanges =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) = viewModel.onClockChanged()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = setImmersiveContent(ActivityPlayerBinding::inflate)
        slideAccessibility = binding.slideCanvas.importantForAccessibility

        val artboardInflater = LayoutInflater.from(artboardContextOf(this, R.style.Theme_Trivia_Overlay))
        val layers = ViewSlideArtboardBinding.inflate(artboardInflater, binding.slideArtboard)
        slideContentView = layers.slideContent
        val background = ViewSlideBackgroundBinding.bind(binding.slideArtboard)
        val chrome = ViewSlideChromeBinding.bind(binding.slideArtboard)
        val media = SlideMedia(lifecycleScope, io, bitmaps, typefaces)
        slides = SlideRenderer(binding.slideCanvas, background, layers.slideContent, chrome, media, clock::nowMs)

        readPreviewExtras()
        bindTaps()
        bindCinemaHudOverlay()
        onBackPressedDispatcher.addCallback(this) { onBackKey() }
        if (!isPreviewTransition) {
            observeWhileStarted(viewModel.uiState, ::render)
        } else {
            binding.slideCanvas.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            applyKeepScreenOn(true)
        }
    }

    override fun onStart() {
        super.onStart()
        val prefs = viewModel.preferences.value
        TvDisplayManager.configureWindow(
            activity = this,
            preferHighestResolution = prefs.preferHighestResolution,
            wideColorGamut = prefs.wideColorGamutEnabled,
        )
        if (!isPreviewTransition) {
            music.attach(this)
            ContextCompat.registerReceiver(
                this,
                clockChanges,
                IntentFilter(Intent.ACTION_TIME_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            clockReceiverRegistered = true
            if (viewModel.onHostStarted()) TriviaNavigator(this).toMainMenu()
        }
    }

    override fun onStop() {
        audioPlayer.stopAll()
        if (!isPreviewTransition) {
            if (clockReceiverRegistered) {
                unregisterReceiver(clockChanges)
                clockReceiverRegistered = false
            }
            music.detach()
            if (!isChangingConfigurations) viewModel.onHostStopped()
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (::slideContentView.isInitialized) slideContentView.animate().cancel()
        audioPlayer.stopAll()
        super.onDestroy()
    }

    // Keys act on their first press only, before views see them, so the D-pad drives playback while
    // playing, lets PreShowTransitionScreen's real buttons handle D-pad/OK during the pre-show
    // (with Play/Pause completing immediately and Back cancelling), and navigates focus across
    // overlays when paused or confirming exit.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (transitionActive) {
            if (isFirstPress(event.action, event.repeatCount) &&
                event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            ) {
                completeTransitionAndLaunch()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        val state = viewModel.currentState()
        if (state.leave != null) {
            return super.dispatchKeyEvent(event)
        }
        val isTableKey = event.keyCode != KeyEvent.KEYCODE_BACK && isFirstPress(event.action, event.repeatCount)
        val action = if (isTableKey) playerActionFor(state, event.keyCode) else null
        if (action == null) return super.dispatchKeyEvent(event)
        perform(action)
        return true
    }

    // A sideways swipe moves between slides as the left and right keys do. Its lift-off reaches the
    // views as a cancel, or the slide under the finger would also take it for a tap and pause.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val swipe = swipes.track(event.actionMasked, event.x, event.y)
        val action = swipe?.let(::swipeActionOrNull) ?: return super.dispatchTouchEvent(event)
        perform(action)
        return dispatchAsCancel(event)
    }

    private fun swipeActionOrNull(swipe: SlideSwipe): PlayerAction? =
        if (transitionActive) null else playerActionForSwipe(viewModel.currentState(), swipe)

    private fun dispatchAsCancel(event: MotionEvent): Boolean {
        val cancel = MotionEvent.obtain(event)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        return true
    }

    private fun readPreviewExtras() {
        isPreviewTransition = intent.getBooleanExtra(TriviaNavigator.EXTRA_PREVIEW_TRANSITION, false)
        debugTransitionAct =
            when (intent.getStringExtra(EXTRA_DEBUG_TRANSITION_ACT)) {
                DEBUG_ACT_PHONES -> TransitionAct.PhonesBumper
                DEBUG_ACT_FEATURE -> TransitionAct.FeaturePresentation
                else -> null
            }
        if (isPreviewTransition) {
            val rawKind = intent.getStringExtra(TriviaNavigator.EXTRA_PREVIEW_SOURCE_KIND)
            val parsedKind = MediaSourceKind.fromStorageKey(rawKind)
            val isDemo =
                if (intent.hasExtra(TriviaNavigator.EXTRA_PREVIEW_MOVIE_IS_DEMO)) {
                    intent.getBooleanExtra(TriviaNavigator.EXTRA_PREVIEW_MOVIE_IS_DEMO, false)
                } else {
                    parsedKind == MediaSourceKind.DEMO
                }
            val sourceKind =
                if (isDemo) {
                    MediaSourceKind.DEMO
                } else {
                    parsedKind ?: MediaSourceKind.JELLYFIN
                }
            transitionMovie =
                PreShowMovieSpec(
                    id = intent.getStringExtra(TriviaNavigator.EXTRA_PREVIEW_MOVIE_ID),
                    title = intent.getStringExtra(TriviaNavigator.EXTRA_PREVIEW_MOVIE_TITLE),
                    subtitle = intent.getStringExtra(TriviaNavigator.EXTRA_PREVIEW_MOVIE_SUBTITLE),
                    backdropUrl = intent.getStringExtra(TriviaNavigator.EXTRA_PREVIEW_BACKDROP_URL),
                    posterUrl = intent.getStringExtra(TriviaNavigator.EXTRA_PREVIEW_POSTER_URL),
                    isDemo = isDemo,
                    sourceKind = sourceKind,
                    externalPlaybackUri = intent.getStringExtra(TriviaNavigator.EXTRA_PREVIEW_EXTERNAL_URI),
                    serverIdentifier = intent.getStringExtra(TriviaNavigator.EXTRA_PREVIEW_SERVER_ID),
                    imdbId = intent.getStringExtra(TriviaNavigator.EXTRA_PREVIEW_IMDB_ID),
                )
            transitionActive = true
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    private fun bindCinemaHudOverlay() {
        val hudActions =
            PlayerHudActions(
                onCancelPreparation = ::cancelPreparation,
                onRetry = viewModel::retry,
                onStart = viewModel::start,
                onResume = viewModel::resume,
                onPrevious = viewModel::previous,
                onNext = viewModel::next,
                onStartTransitionNow = ::startTransitionNow,
                onPauseForLater = ::pauseForLater,
                onStay = viewModel::stay,
                onStopShow = ::stop,
            )

        binding.cinemaHudOverlay.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.cinemaHudOverlay.setContent {
            CinemaTheme {
                CompositionLocalProvider(LocalBringIntoViewSpec provides TvBringIntoViewSpec) {
                    val state by viewModel.uiState.collectAsStateWithLifecycle()
                    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
                    if (transitionActive) {
                        val movie = transitionMovie ?: state.featuredMovie?.toPreShowMovieSpec() ?: PreShowMovieSpec()
                        val playerLabel =
                            if (isPreviewTransition || movie.id.isNullOrBlank()) {
                                null
                            } else {
                                expectedPlayerLabel(movie.sourceKind, prefs.localPlayerTarget)
                            }
                        PreShowTransitionScreen(
                            config =
                                PreShowTransitionConfig(
                                    movie = movie,
                                    chimesEnabled = prefs.chimesEnabled,
                                    voiceAnnouncementEnabled = prefs.voiceAnnouncementEnabled,
                                    isPreview = isPreviewTransition,
                                    playerLabel = playerLabel,
                                    pinnedDebugAct = debugTransitionAct,
                                ),
                            audioPlayer = audioPlayer,
                            artworkLoader = artworkLoader,
                            onComplete = ::completeTransitionAndLaunch,
                            onCancel = ::cancelTransition,
                        )
                    } else {
                        PlayerCinemaHud(
                            state = state,
                            showCountdownBadge = prefs.showCountdownBadge,
                            actions = hudActions,
                        )
                    }
                }
            }
        }
    }

    private fun onBackKey() {
        if (transitionActive) {
            cancelTransition()
            return
        }
        val state = viewModel.currentState()
        if (state.leave != null) {
            viewModel.stay()
            return
        }
        perform(playerActionFor(state, KeyEvent.KEYCODE_BACK) ?: PlayerAction.Close)
    }

    private fun perform(action: PlayerAction) {
        when (action) {
            PlayerAction.Pause -> viewModel.pause()
            PlayerAction.Resume -> viewModel.resume()
            PlayerAction.Next -> viewModel.next()
            PlayerAction.Previous -> viewModel.previous()
            PlayerAction.Start -> viewModel.start()
            is PlayerAction.Leave -> viewModel.askToLeave(action.fromPlaying)
            PlayerAction.CancelPreparation -> cancelPreparation()
            PlayerAction.Close -> finish()
        }
    }

    private fun render(state: PlayerUiState) {
        applyKeepScreenOn(state.keepScreenOn || transitionActive)
        slides.render(state)
        animateSlideTransitionIfNeeded(state)
        updateSlideAccessibility(state)
        when (state.phase) {
            SessionPhase.None -> if (!transitionActive) finish()
            SessionPhase.Finished -> handleFinished(state)
            else -> Unit
        }
    }

    private fun animateSlideTransitionIfNeeded(state: PlayerUiState) {
        val nextIndex = state.slide?.index
        val previousIndex = lastSlideIndex
        lastSlideIndex = nextIndex
        if (nextIndex == null || previousIndex == null || nextIndex == previousIndex) return
        if (state.phase != SessionPhase.Playing || animationsDisabled()) return
        slideContentView.animate().cancel()
        slideContentView.alpha = SLIDE_FADE_START_ALPHA
        slideContentView
            .animate()
            .alpha(1f)
            .setDuration(SLIDE_FADE_DURATION_MS)
            .start()
    }

    private fun updateSlideAccessibility(state: PlayerUiState) {
        val obscured = transitionActive || state.overlay != PlayerOverlay.None || state.leave != null
        binding.slideCanvas.importantForAccessibility =
            if (obscured) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else slideAccessibility
    }

    private fun handleFinished(state: PlayerUiState) {
        if (transitionActive || handoffCompleted || isFinishing) return
        val prefs = viewModel.preferences.value
        val shouldTransition =
            viewModel.manualTransitionRequested.value ||
                (state.movieStartsAtMs != null && prefs.transitionEnabled)
        if (shouldTransition) {
            transitionMovie = state.featuredMovie?.toPreShowMovieSpec() ?: PreShowMovieSpec()
            transitionActive = true
            applyKeepScreenOn(true)
            updateSlideAccessibility(state)
            return
        }
        val featured = state.featuredMovie
        if (state.movieStartsAtMs != null && featured != null) {
            launchMovieAndOpenEnd(featured.toPreShowMovieSpec())
            return
        }
        handoffCompleted = true
        TriviaNavigator(this).toEnd()
        finish()
    }

    private fun startTransitionNow() {
        viewModel.startTransitionNow()
        music.fadeOutAndStop()
    }

    private fun completeTransitionAndLaunch() {
        if (isPreviewTransition) {
            handoffCompleted = true
            audioPlayer.stopAll()
            finish()
            return
        }
        if (handoffCompleted || isFinishing) return
        audioPlayer.stopAll()
        val spec = transitionMovie ?: viewModel.currentState().featuredMovie?.toPreShowMovieSpec()
        launchMovieAndOpenEnd(spec)
    }

    private fun cancelTransition() {
        audioPlayer.stopAll()
        if (isPreviewTransition) {
            handoffCompleted = true
            finish()
            return
        }
        if (handoffCompleted || isFinishing) return
        handoffCompleted = true
        val prefs = viewModel.preferences.value
        val spec = transitionMovie ?: viewModel.currentState().featuredMovie?.toPreShowMovieSpec()
        if (spec != null && (!spec.title.isNullOrBlank() || !spec.id.isNullOrBlank())) {
            TriviaNavigator(this).toEnd(
                EndHandoffArgs(
                    launchOutcome = EndActivity.OUTCOME_CANCELED,
                    movie = spec.toHandoffMovieRef(),
                    playerLabel = expectedPlayerLabel(spec.sourceKind, prefs.localPlayerTarget),
                ),
            )
        } else {
            TriviaNavigator(this).toEnd()
        }
        finish()
    }

    private fun launchMovieAndOpenEnd(spec: PreShowMovieSpec?) {
        if (handoffCompleted || isFinishing) return
        handoffCompleted = true
        val prefs = viewModel.preferences.value
        val fallbackTitle = getString(R.string.preshow_feature_generic_title)
        val movie = spec?.toLaunchMovie(fallbackTitle)
        if (movie != null && !movie.isDemo) {
            val expectedLabel = expectedPlayerLabel(movie.sourceKind, prefs.localPlayerTarget)
            val movieRef = spec.toHandoffMovieRef()
            // Stage singleTop EndActivity on Trivia's task FIRST so the external TV app (Jellyfin,
            // Plex, Emby, Kodi, Stremio) or LocalMoviePlayerActivity launches LAST and wins the
            // foreground cleanly (staying RESUMED to load the movie and accept local auto-play).
            TriviaNavigator(this).toEnd(
                EndHandoffArgs(
                    launchOutcome = EndActivity.OUTCOME_LAUNCHED,
                    movie = movieRef,
                    playerLabel = expectedLabel,
                ),
            )
            val result = mediaSourceHub.launchMovie(this, movie, prefs.jellyfinRemoteAutoPlay)
            if (result !is SourceLaunchResult.Launched) {
                TriviaNavigator(this).toEnd(
                    EndHandoffArgs(
                        launchOutcome = launchOutcomeOf(result),
                        movie = movieRef,
                        playerLabel = playerLabelFromResult(result) ?: expectedLabel,
                        failureReason = (result as? SourceLaunchResult.Failed)?.reason,
                    ),
                )
            }
        } else {
            val result = movie?.let { mediaSourceHub.launchMovie(this, it, prefs.jellyfinRemoteAutoPlay) }
            TriviaNavigator(this).toEnd(
                EndHandoffArgs(
                    launchOutcome = result?.let(::launchOutcomeOf),
                    movie = spec?.toHandoffMovieRef() ?: HandoffMovieRef(),
                    playerLabel = result?.let(::playerLabelFromResult),
                    failureReason = (result as? SourceLaunchResult.Failed)?.reason,
                ),
            )
        }
        finish()
    }

    private fun expectedPlayerLabel(
        sourceKind: MediaSourceKind,
        localTarget: LocalPlayerTarget,
    ): String =
        when (sourceKind) {
            MediaSourceKind.JELLYFIN -> getString(R.string.sources_name_jellyfin)
            MediaSourceKind.PLEX -> getString(R.string.sources_name_plex)
            MediaSourceKind.EMBY -> getString(R.string.sources_name_emby)
            MediaSourceKind.KODI -> getString(R.string.sources_name_kodi)
            MediaSourceKind.STREMIO -> getString(R.string.sources_name_stremio)
            MediaSourceKind.LOCAL_MEDIA -> localTarget.displayLabel
            MediaSourceKind.DEMO -> getString(R.string.sources_try_demo)
        }

    private fun applyKeepScreenOn(on: Boolean) {
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // A tap on the slide pauses or plays on while staying out of the D-pad's focus order.
    private fun bindTaps() {
        binding.slideCanvas.setOnClickListener {
            if (!transitionActive) viewModel.togglePause()
        }
        binding.slideCanvas.isFocusable = false
    }

    private fun cancelPreparation() {
        viewModel.cancelPreparation()
        finish()
    }

    private fun pauseForLater() {
        viewModel.pauseForLater()
        TriviaNavigator(this).toMainMenu()
    }

    private fun stop() {
        viewModel.stop()
        TriviaNavigator(this).toMainMenu()
    }

    companion object {
        const val EXTRA_DEBUG_TRANSITION_ACT = "extra_debug_transition_act"
        const val DEBUG_ACT_PHONES = "phones"
        const val DEBUG_ACT_FEATURE = "feature"

        private const val SLIDE_FADE_START_ALPHA = 0.15f
        private const val SLIDE_FADE_DURATION_MS = 220L
    }
}

internal fun launchOutcomeOf(result: SourceLaunchResult): String =
    when (result) {
        is SourceLaunchResult.Launched -> EndActivity.OUTCOME_LAUNCHED
        is SourceLaunchResult.DemoPreview -> EndActivity.OUTCOME_DEMO
        is SourceLaunchResult.AppNotInstalled -> EndActivity.OUTCOME_NOT_INSTALLED
        is SourceLaunchResult.Failed -> EndActivity.OUTCOME_FAILED
    }

private fun playerLabelFromResult(result: SourceLaunchResult): String? =
    when (result) {
        is SourceLaunchResult.Launched -> result.playerName
        is SourceLaunchResult.AppNotInstalled -> result.expectedAppName
        is SourceLaunchResult.DemoPreview,
        is SourceLaunchResult.Failed,
        -> null
    }
