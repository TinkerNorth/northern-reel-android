// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.addCallback
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.ui.common.BaseImmersiveActivity
import com.tinkernorth.trivia.ui.common.TvDisplayManager
import com.tinkernorth.trivia.ui.kit.TvBringIntoViewSpec
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.tvFocusableSurface
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import java.util.Locale
import javax.inject.Inject

/**
 * Full-screen 4K Media3 ExoPlayer screen for local storage, mounted USB drives, and authenticated
 * WebDAV NAS movies.
 *
 * Fits a hardware-accelerated [SurfaceView] to the stream's true pixel aspect ratio over pure OLED
 * black, paired with an auto-hiding Dish Compose TV playback OSD whose transport controls receive
 * real Android TV D-pad focus whenever visible (and recover cleanly on playback errors).
 */
@AndroidEntryPoint
class LocalMoviePlayerActivity : BaseImmersiveActivity() {
    @Inject lateinit var preferencesStore: SlideshowPreferencesStore

    private var mediaUri: String = ""
    private var mediaTitle: String = ""
    private var authHeader: String? = null

    private var savedPositionMs: Long = 0L
    private var savedPlayWhenReady: Boolean = true

    private var activePlayer by mutableStateOf<ExoPlayer?>(null)
    private var attachedSurfaceView: SurfaceView? = null
    private var videoAspectRatio by mutableFloatStateOf(DEFAULT_ASPECT_RATIO)
    private var isPlaying by mutableStateOf(false)
    private var isBuffering by mutableStateOf(true)
    private var playbackFailed by mutableStateOf(false)
    private var playbackErrorMessage by mutableStateOf<String?>(null)
    private var positionMs by mutableLongStateOf(0L)
    private var bufferedPositionMs by mutableLongStateOf(0L)
    private var durationMs by mutableLongStateOf(0L)
    private var osdVisible by mutableStateOf(true)
    private var osdInteractionNonce by mutableIntStateOf(0)

    private val playerListener =
        object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val ratio =
                        (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) /
                            videoSize.height.toFloat()
                    if (ratio.isFinite() && ratio > 0f) {
                        videoAspectRatio = ratio
                    }
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                applyKeepScreenOn(playing || isBuffering)
                if (!playing && !playbackFailed) {
                    revealOsd()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                applyKeepScreenOn(isPlaying || isBuffering)
                syncTimelineFromPlayer()
                if (playbackState == Player.STATE_ENDED) {
                    isPlaying = false
                    revealOsd()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "Local movie playback error (${error.errorCodeName})", error)
                playbackErrorMessage = error.localizedMessage?.takeIf { it.isNotBlank() } ?: error.errorCodeName
                playbackFailed = true
                isBuffering = false
                isPlaying = false
                applyKeepScreenOn(false)
                revealOsd()
            }
        }

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mediaUri = intent.getStringExtra(EXTRA_MEDIA_URI)?.trim().orEmpty()
        mediaTitle = intent.getStringExtra(EXTRA_MEDIA_TITLE)?.trim().orEmpty()
        authHeader = intent.getStringExtra(EXTRA_AUTH_HEADER)?.trim()?.takeIf { it.isNotEmpty() }
        if (savedInstanceState != null) {
            savedPositionMs = savedInstanceState.getLong(STATE_POSITION_MS, 0L).coerceAtLeast(0L)
            savedPlayWhenReady = savedInstanceState.getBoolean(STATE_PLAY_WHEN_READY, true)
        }
        if (mediaUri.isEmpty()) {
            finish()
            return
        }

        onBackPressedDispatcher.addCallback(this) { finish() }

        val playbackActions =
            LocalPlaybackActions(
                onSurfaceBound = ::bindSurfaceView,
                onSurfaceReleased = ::unbindSurfaceView,
                onTogglePlayPause = ::togglePlayPause,
                onSeekBackward = { seekBy(-SEEK_STEP_MS) },
                onSeekForward = { seekBy(SEEK_STEP_MS) },
                onRetry = ::retryPlayback,
                onExit = ::finish,
                onAutoHideOsd = { osdVisible = false },
                onPollTimeline = ::syncTimelineFromPlayer,
                onRevealOsd = ::revealOsd,
            )

        setImmersiveComposeContent {
            CinemaTheme {
                CompositionLocalProvider(LocalBringIntoViewSpec provides TvBringIntoViewSpec) {
                    LocalMoviePlayerContent(
                        state =
                            LocalPlaybackState(
                                title = mediaTitle,
                                player = activePlayer,
                                videoAspectRatio = videoAspectRatio,
                                isPlaying = isPlaying,
                                isBuffering = isBuffering,
                                playbackFailed = playbackFailed,
                                errorMessage = playbackErrorMessage,
                                positionMs = positionMs,
                                bufferedPositionMs = bufferedPositionMs,
                                durationMs = durationMs,
                                osdVisible = osdVisible,
                                osdInteractionNonce = osdInteractionNonce,
                            ),
                        actions = playbackActions,
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val prefs = preferencesStore.state.value
        TvDisplayManager.configureWindow(
            activity = this,
            preferHighestResolution = prefs.preferHighestResolution,
            wideColorGamut = prefs.wideColorGamutEnabled,
        )
        applyKeepScreenOn(true)
        initializePlayer()
    }

    override fun onStop() {
        applyKeepScreenOn(false)
        releasePlayer()
        super.onStop()
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val currentPosition = activePlayer?.currentPosition?.coerceAtLeast(0L) ?: savedPositionMs
        val currentPlayWhenReady = activePlayer?.playWhenReady ?: savedPlayWhenReady
        outState.putLong(STATE_POSITION_MS, currentPosition)
        outState.putBoolean(STATE_PLAY_WHEN_READY, currentPlayWhenReady)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (playbackFailed) {
            return super.dispatchKeyEvent(event)
        }
        val code = event.keyCode
        if (code in ALWAYS_HANDLED_MEDIA_KEYS) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                handleMediaKeyDown(code)
            }
            return true
        }
        if (code in OSD_DPAD_KEYS) {
            if (!osdVisible) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    handleHiddenOsdDpadDown(code)
                }
                return true
            }
            if (event.action == KeyEvent.ACTION_DOWN) {
                osdInteractionNonce += 1
            }
            return super.dispatchKeyEvent(event)
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleMediaKeyDown(keyCode: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_SPACE,
            -> togglePlayPause()
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                activePlayer?.play()
                revealOsd()
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                activePlayer?.pause()
                revealOsd()
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> seekBy(-SEEK_STEP_MS)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seekBy(SEEK_STEP_MS)
            else -> revealOsd()
        }
    }

    private fun handleHiddenOsdDpadDown(keyCode: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            -> togglePlayPause()
            KeyEvent.KEYCODE_DPAD_LEFT -> seekBy(-SEEK_STEP_MS)
            KeyEvent.KEYCODE_DPAD_RIGHT -> seekBy(SEEK_STEP_MS)
            else -> revealOsd()
        }
    }

    private fun retryPlayback() {
        playbackErrorMessage = null
        playbackFailed = false
        releasePlayer()
        applyKeepScreenOn(true)
        initializePlayer()
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun initializePlayer() {
        if (activePlayer != null || mediaUri.isEmpty()) return
        playbackErrorMessage = null
        playbackFailed = false
        isBuffering = true
        val audioAttributes =
            AudioAttributes
                .Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
        val builder =
            ExoPlayer
                .Builder(this)
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
        val header = authHeader
        if (header != null) {
            val httpFactory =
                DefaultHttpDataSource
                    .Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setDefaultRequestProperties(mapOf(HEADER_AUTHORIZATION to header))
            val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)
            builder.setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
        }
        val player =
            builder.build().apply {
                addListener(playerListener)
                attachedSurfaceView?.let(::setVideoSurfaceView)
                setMediaItem(MediaItem.fromUri(mediaUri.toUri()), savedPositionMs)
                playWhenReady = savedPlayWhenReady
                prepare()
            }
        activePlayer = player
        revealOsd()
    }

    private fun releasePlayer() {
        val player = activePlayer ?: return
        savedPositionMs = player.currentPosition.coerceAtLeast(0L)
        savedPlayWhenReady = player.playWhenReady
        player.removeListener(playerListener)
        attachedSurfaceView?.let(player::clearVideoSurfaceView)
        player.release()
        activePlayer = null
        isPlaying = false
    }

    private fun bindSurfaceView(surfaceView: SurfaceView) {
        attachedSurfaceView = surfaceView
        activePlayer?.setVideoSurfaceView(surfaceView)
    }

    private fun unbindSurfaceView(surfaceView: SurfaceView) {
        activePlayer?.clearVideoSurfaceView(surfaceView)
        if (attachedSurfaceView === surfaceView) {
            attachedSurfaceView = null
        }
    }

    private fun togglePlayPause() {
        val player = activePlayer
        if (player == null) {
            revealOsd()
            return
        }
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0L)
            player.play()
        } else if (player.isPlaying) {
            player.pause()
        } else {
            player.play()
        }
        syncTimelineFromPlayer()
        revealOsd()
    }

    private fun seekBy(deltaMs: Long) {
        val player = activePlayer
        if (player == null) {
            revealOsd()
            return
        }
        val rawDuration = player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
        val target =
            (player.currentPosition + deltaMs)
                .coerceAtLeast(0L)
                .let { pos -> if (rawDuration != null) pos.coerceAtMost(rawDuration) else pos }
        player.seekTo(target)
        positionMs = target
        if (rawDuration != null) durationMs = rawDuration
        revealOsd()
    }

    private fun syncTimelineFromPlayer() {
        val player = activePlayer ?: return
        positionMs = player.currentPosition.coerceAtLeast(0L)
        bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L)
        val rawDuration = player.duration
        if (rawDuration != C.TIME_UNSET && rawDuration > 0L) {
            durationMs = rawDuration
        }
    }

    private fun revealOsd() {
        osdVisible = true
        osdInteractionNonce += 1
    }

    private fun applyKeepScreenOn(keepOn: Boolean) {
        if (keepOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    companion object {
        const val EXTRA_MEDIA_URI = "com.tinkernorth.trivia.extra.LOCAL_MEDIA_URI"
        const val EXTRA_MEDIA_TITLE = "com.tinkernorth.trivia.extra.LOCAL_MEDIA_TITLE"
        const val EXTRA_AUTH_HEADER = "com.tinkernorth.trivia.extra.LOCAL_MEDIA_AUTH_HEADER"

        /** Builds an explicit launch [Intent] for [LocalMoviePlayerActivity]. */
        fun createIntent(
            context: Context,
            mediaUri: String,
            title: String,
            authHeader: String? = null,
        ): Intent =
            Intent(context, LocalMoviePlayerActivity::class.java).apply {
                putExtra(EXTRA_MEDIA_URI, mediaUri)
                putExtra(EXTRA_MEDIA_TITLE, title)
                if (!authHeader.isNullOrBlank()) {
                    putExtra(EXTRA_AUTH_HEADER, authHeader)
                }
            }

        private const val TAG = "LocalMoviePlayer"
        private const val HEADER_AUTHORIZATION = "Authorization"
        private const val STATE_POSITION_MS = "local_player_position_ms"
        private const val STATE_PLAY_WHEN_READY = "local_player_play_when_ready"
        private const val DEFAULT_ASPECT_RATIO = 16f / 9f
        private const val SEEK_STEP_MS = 15_000L

        private val ALWAYS_HANDLED_MEDIA_KEYS =
            setOf(
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE,
                KeyEvent.KEYCODE_SPACE,
                KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_INFO,
            )

        private val OSD_DPAD_KEYS =
            setOf(
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
            )
    }
}

private data class LocalPlaybackState(
    val title: String,
    val player: ExoPlayer?,
    val videoAspectRatio: Float,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val playbackFailed: Boolean,
    val errorMessage: String?,
    val positionMs: Long,
    val bufferedPositionMs: Long,
    val durationMs: Long,
    val osdVisible: Boolean,
    val osdInteractionNonce: Int,
)

private data class LocalPlaybackActions(
    val onSurfaceBound: (SurfaceView) -> Unit,
    val onSurfaceReleased: (SurfaceView) -> Unit,
    val onTogglePlayPause: () -> Unit,
    val onSeekBackward: () -> Unit,
    val onSeekForward: () -> Unit,
    val onRetry: () -> Unit,
    val onExit: () -> Unit,
    val onAutoHideOsd: () -> Unit,
    val onPollTimeline: () -> Unit,
    val onRevealOsd: () -> Unit,
)

@Composable
private fun LocalMoviePlayerContent(
    state: LocalPlaybackState,
    actions: LocalPlaybackActions,
) {
    val colors = CinemaTheme.colors

    LaunchedEffect(state.player, state.isPlaying, state.osdVisible) {
        while (state.player != null && (state.isPlaying || state.osdVisible)) {
            actions.onPollTimeline()
            delay(TIMELINE_POLL_MS)
        }
    }

    LaunchedEffect(state.osdVisible, state.osdInteractionNonce, state.isPlaying, state.playbackFailed) {
        if (state.osdVisible && state.isPlaying && !state.playbackFailed) {
            delay(OSD_AUTO_HIDE_MS)
            actions.onAutoHideOsd()
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.qrDark)
                .pointerInput(Unit) {
                    detectTapGestures { actions.onRevealOsd() }
                },
        contentAlignment = Alignment.Center,
    ) {
        AspectFittedVideoSurface(
            player = state.player,
            videoAspectRatio = state.videoAspectRatio,
            onSurfaceBound = actions.onSurfaceBound,
            onSurfaceReleased = actions.onSurfaceReleased,
        )

        if (state.isBuffering && !state.playbackFailed) {
            CircularProgressIndicator(
                color = colors.primary,
                trackColor = colors.surfaceRaised,
                strokeWidth = SPINNER_STROKE,
                modifier = Modifier.size(SPINNER_SIZE),
            )
        }

        if (state.playbackFailed) {
            PlaybackErrorOverlay(
                errorMessage = state.errorMessage,
                onRetry = actions.onRetry,
                onExit = actions.onExit,
            )
        }

        AnimatedVisibility(
            visible = state.osdVisible && !state.playbackFailed,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            PlaybackOsdOverlay(
                state = state,
                actions = actions,
            )
        }
    }
}

@Composable
private fun AspectFittedVideoSurface(
    player: ExoPlayer?,
    videoAspectRatio: Float,
    onSurfaceBound: (SurfaceView) -> Unit,
    onSurfaceReleased: (SurfaceView) -> Unit,
) {
    val safeRatio = videoAspectRatio.takeIf { it.isFinite() && it > 0f } ?: (16f / 9f)
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        val containerWidth = maxWidth
        val containerHeight = maxHeight
        val containerRatio =
            if (containerHeight.value > 0f) {
                containerWidth.value / containerHeight.value
            } else {
                safeRatio
            }
        val fittedWidth = if (containerRatio > safeRatio) containerHeight * safeRatio else containerWidth
        val fittedHeight = if (containerRatio > safeRatio) containerHeight else containerWidth / safeRatio

        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    keepScreenOn = true
                    onSurfaceBound(this)
                }
            },
            update = { surfaceView ->
                if (player != null) {
                    onSurfaceBound(surfaceView)
                }
            },
            onRelease = { surfaceView ->
                onSurfaceReleased(surfaceView)
            },
            modifier = Modifier.size(width = fittedWidth, height = fittedHeight),
        )
    }
}

@Composable
private fun PlaybackOsdOverlay(
    state: LocalPlaybackState,
    actions: LocalPlaybackActions,
) {
    val colors = CinemaTheme.colors
    val space = CinemaTheme.space
    val type = CinemaTheme.type
    val playPauseFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { playPauseFocus.requestFocus() }
    }

    val showHours = state.durationMs >= MILLIS_PER_HOUR || state.positionMs >= MILLIS_PER_HOUR
    val timeLabel =
        "${formatPlaybackTimestamp(state.positionMs, showHours)} / ${formatPlaybackTimestamp(state.durationMs, showHours)}"
    val progress =
        if (state.durationMs > 0L) {
            (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
    val buffered =
        if (state.durationMs > 0L) {
            (state.bufferedPositionMs.toFloat() / state.durationMs.toFloat()).coerceIn(progress, 1f)
        } else {
            0f
        }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(colors.scrim, Color.Transparent),
                        ),
                    ).padding(
                        horizontal = space.safeHorizontal,
                        vertical = space.safeVertical,
                    ),
            verticalArrangement = Arrangement.spacedBy(space.xs),
        ) {
            TvSectionEyebrow(
                text = stringResource(R.string.local_player_now_playing),
                color = colors.muted,
            )
            if (state.title.isNotEmpty()) {
                Text(
                    text = state.title,
                    style = type.headline,
                    color = colors.onSurfaceStrong,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, colors.scrim),
                        ),
                    ).padding(
                        horizontal = space.safeHorizontal,
                        vertical = space.safeVertical,
                    ),
            verticalArrangement = Arrangement.spacedBy(space.lg),
        ) {
            PlaybackTimelineBar(
                progress = progress,
                bufferedProgress = buffered,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(space.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TransportIconButton(
                        iconRes = R.drawable.ic_replay_15,
                        contentDescriptionText = stringResource(R.string.local_player_seek_back),
                        onClick = actions.onSeekBackward,
                    )
                    TvPrimaryButton(
                        text =
                            stringResource(
                                if (state.isPlaying) R.string.local_player_pause else R.string.local_player_play,
                            ),
                        iconRes = if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play,
                        onClick = actions.onTogglePlayPause,
                        modifier = Modifier.focusRequester(playPauseFocus),
                    )
                    TransportIconButton(
                        iconRes = R.drawable.ic_forward_15,
                        contentDescriptionText = stringResource(R.string.local_player_seek_forward),
                        onClick = actions.onSeekForward,
                    )
                    TvSecondaryButton(
                        text = stringResource(R.string.action_back),
                        onClick = actions.onExit,
                    )
                }
                Text(
                    text = timeLabel,
                    style = type.mono,
                    color = colors.onSurfaceStrong,
                )
            }
        }
    }
}

@Composable
private fun PlaybackTimelineBar(
    progress: Float,
    bufferedProgress: Float,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.pill)
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(TIMELINE_HEIGHT)
                .clip(shape)
                .background(colors.surfaceRaised, shape),
    ) {
        if (bufferedProgress > 0f) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth(bufferedProgress)
                        .fillMaxHeight()
                        .clip(shape)
                        .background(colors.outlineStrong, shape),
            )
        }
        if (progress > 0f) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .clip(shape)
                        .background(colors.primary, shape),
            )
        }
    }
}

@Composable
private fun TransportIconButton(
    @DrawableRes iconRes: Int,
    contentDescriptionText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.control)
    var isFocused by remember { mutableStateOf(false) }

    val containerColor = if (isFocused) colors.surfaceDim else colors.surface
    val iconColor = if (isFocused) colors.onSurfaceStrong else colors.onSurface
    val borderColor = if (isFocused) Color.Transparent else colors.outline

    Box(
        modifier =
            modifier
                .semantics {
                    role = Role.Button
                    contentDescription = contentDescriptionText
                }.tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    focusedScale = CinemaTheme.focus.buttonScale,
                    onFocusChanged = { isFocused = it },
                ).clip(shape)
                .background(containerColor, shape)
                .then(
                    if (borderColor != Color.Transparent) {
                        Modifier.border(TRANSPORT_BORDER_WIDTH, borderColor, shape)
                    } else {
                        Modifier
                    },
                ).defaultMinSize(minWidth = TRANSPORT_BUTTON_MIN_W, minHeight = TRANSPORT_BUTTON_MIN_H)
                .padding(horizontal = TRANSPORT_ICON_PAD_H, vertical = TRANSPORT_ICON_PAD_V),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = iconColor,
            modifier = Modifier.size(TRANSPORT_ICON_SIZE),
        )
    }
}

@Composable
private fun PlaybackErrorOverlay(
    errorMessage: String?,
    onRetry: () -> Unit,
    onExit: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val retryFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { retryFocus.requestFocus() }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.scrim)
                .padding(
                    horizontal = CinemaTheme.space.safeHorizontal,
                    vertical = CinemaTheme.space.safeVertical,
                ),
        contentAlignment = Alignment.Center,
    ) {
        TvPanel(
            elevated = true,
            modifier = Modifier.widthIn(max = ERROR_PANEL_MAX_WIDTH),
        ) {
            Text(
                text = stringResource(R.string.local_player_error_title),
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
            )
            Text(
                text = errorMessage?.takeIf { it.isNotBlank() } ?: stringResource(R.string.local_player_error_generic),
                style = CinemaTheme.type.body,
                color = colors.muted,
            )
            Row(
                modifier = Modifier.padding(top = CinemaTheme.space.sm),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvPrimaryButton(
                    text = stringResource(R.string.local_player_retry),
                    onClick = onRetry,
                    modifier = Modifier.focusRequester(retryFocus),
                )
                TvSecondaryButton(
                    text = stringResource(R.string.action_back),
                    onClick = onExit,
                )
            }
        }
    }
}

internal fun formatPlaybackTimestamp(
    millis: Long,
    includeHours: Boolean,
): String {
    val totalSeconds = (millis.coerceAtLeast(0L)) / MILLIS_PER_SECOND
    val hours = totalSeconds / SECONDS_PER_HOUR
    val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return if (includeHours || hours > 0L) {
        String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

private val SPINNER_SIZE = 56.dp
private val SPINNER_STROKE = 4.dp
private val TIMELINE_HEIGHT = 6.dp
private val TRANSPORT_BORDER_WIDTH = 1.dp
private val TRANSPORT_BUTTON_MIN_W = 56.dp
private val TRANSPORT_BUTTON_MIN_H = 52.dp
private val TRANSPORT_ICON_PAD_H = 16.dp
private val TRANSPORT_ICON_PAD_V = 12.dp
private val TRANSPORT_ICON_SIZE = 24.dp
private val ERROR_PANEL_MAX_WIDTH = 560.dp

private const val OSD_AUTO_HIDE_MS = 4_000L
private const val TIMELINE_POLL_MS = 250L
private const val MILLIS_PER_SECOND = 1_000L
private const val MILLIS_PER_HOUR = 3_600_000L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
