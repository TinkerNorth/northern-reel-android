// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.music

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.tinkernorth.trivia.R
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.pow

/**
 * The music on Media3's ExoPlayer, through its stable API only. One player exists while a player
 * screen is started and none otherwise, so nothing holds a decoder or the audio while the app is in the
 * background. The player loops its track and handles audio focus itself; losing the audio to another
 * app or to the assistant, for good or for a moment, is reported so the trivia pauses with it (being
 * asked to duck under a notification is not). ExoPlayer lives on the main thread, so commands from any
 * other thread update the wanted state and the main thread converges the player on it.
 */
@Singleton
class ExoMusicGateway
    @Inject
    constructor() : MusicGateway {
        private val lock = Any()
        private val main = Handler(Looper.getMainLooper())
        private var wanted = MusicState()
        private var trackFailureListener: ((File) -> Unit)? = null
        private var focusLossListener: (() -> Unit)? = null

        // Touched on the main thread only.
        private val screens = PlayerScreens()
        private var player: ExoPlayer? = null
        private var applied: MusicState? = null
        private var bundledTrack: Uri? = null
        private var fadeRunnable: Runnable? = null

        private val listener =
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    val activePlayer = player
                    val index = activePlayer?.currentMediaItemIndex ?: 0
                    val failed = applied?.fileAt(index) ?: applied?.track ?: return
                    synchronized(lock) { trackFailureListener }?.invoke(failed)
                }

                override fun onMediaItemTransition(
                    mediaItem: MediaItem?,
                    reason: Int,
                ) {
                    val activePlayer = player ?: return
                    if (fadeRunnable != null) return
                    val state = applied ?: return
                    activePlayer.volume = state.volumeForIndex(activePlayer.currentMediaItemIndex)
                }

                override fun onPlayWhenReadyChanged(
                    playWhenReady: Boolean,
                    reason: Int,
                ) {
                    if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) reportFocusLoss()
                }

                override fun onPlaybackSuppressionReasonChanged(reason: Int) {
                    if (reason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) reportFocusLoss()
                }
            }

        override fun setTrack(file: File?) = update { it.withTrack(file) }

        override fun setPlaylist(
            files: List<File>,
            volumes: Map<File, Float>,
        ) = update { it.withPlaylist(files, volumes) }

        override fun setVolume(volume: Float) = update { it.withVolume(volume) }

        override fun play() = update(MusicState::playing)

        override fun pause() = update(MusicState::paused)

        override fun restart() = update(MusicState::restarted)

        override fun stop() = update(MusicState::stopped)

        override fun fadeOutAndStop(durationMs: Long) {
            main.post { startFadeOutOnMain(durationMs) }
        }

        override fun setFocusLossListener(listener: (() -> Unit)?) {
            synchronized(lock) { focusLossListener = listener }
        }

        override fun setTrackFailureListener(listener: (File) -> Unit) {
            synchronized(lock) { trackFailureListener = listener }
        }

        override fun attach(context: Context) {
            if (!screens.started()) return
            // The application's context: the player can outlive the screen that made it, while the next
            // screen takes over.
            val app = context.applicationContext
            bundledTrack = bundledTrackUri(app)
            val music =
                AudioAttributes
                    .Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build()
            player =
                ExoPlayer
                    .Builder(app)
                    .setAudioAttributes(music, true)
                    .build()
                    .apply {
                        repeatMode = Player.REPEAT_MODE_ALL
                        addListener(listener)
                    }
            applied = null
            converge()
        }

        override fun detach() {
            if (!screens.stopped()) return
            val wasFading = cancelFadeOnMain()
            val released = player ?: return
            val stoodIndex = released.currentMediaItemIndex.coerceAtLeast(0)
            val stoodAt = released.currentPosition
            synchronized(lock) {
                if (wasFading) {
                    wanted = wanted.stopped()
                } else if (applied?.fromTheTop == wanted.fromTheTop) {
                    // A restart or a new track still on its way to the player starts from the top, not here.
                    wanted = wanted.releasedAt(stoodAt, stoodIndex)
                }
            }
            released.removeListener(listener)
            released.release()
            player = null
            applied = null
        }

        private fun update(change: (MusicState) -> MusicState) {
            synchronized(lock) { wanted = change(wanted) }
            main.post(::converge)
        }

        private fun startFadeOutOnMain(durationMs: Long) {
            cancelFadeOnMain()
            val current = player
            if (current == null || !current.playWhenReady || current.volume <= 0f || durationMs <= 0L) {
                stop()
                return
            }
            val startVolume = current.volume
            val stepMs = (durationMs / FADE_STEPS).coerceAtLeast(1L)
            var step = 0
            val runner =
                object : Runnable {
                    override fun run() {
                        if (fadeRunnable !== this) return
                        val active = player
                        if (active == null) {
                            fadeRunnable = null
                            return
                        }
                        step += 1
                        if (step >= FADE_STEPS) {
                            fadeRunnable = null
                            active.playWhenReady = false
                            active.volume = 0f
                            synchronized(lock) { wanted = wanted.stopped() }
                            converge()
                        } else {
                            active.volume = exponentialFadeVolume(startVolume, step, FADE_STEPS)
                            main.postDelayed(this, stepMs)
                        }
                    }
                }
            fadeRunnable = runner
            main.postDelayed(runner, stepMs)
        }

        private fun cancelFadeOnMain(): Boolean {
            val active = fadeRunnable ?: return false
            main.removeCallbacks(active)
            fadeRunnable = null
            return true
        }

        private fun converge() {
            cancelFadeOnMain()
            val current = player ?: return
            val target = synchronized(lock) { wanted }
            val last = applied
            if (!target.audible) current.playWhenReady = false
            if (last == null || last.fromTheTop != target.fromTheTop) {
                val items = mediaItemsOf(target)
                val startIndex = target.trackIndex.coerceIn(0, items.lastIndex)
                current.setMediaItems(items, startIndex, target.positionMs)
                current.prepare()
            }
            current.volume = target.volumeForIndex(current.currentMediaItemIndex)
            current.playWhenReady = target.audible
            applied = target
        }

        private fun mediaItemsOf(state: MusicState): List<MediaItem> =
            if (state.playlist.isNotEmpty()) {
                state.playlist.map { MediaItem.fromUri(uriOf(it)) }
            } else {
                listOf(MediaItem.fromUri(uriOf(state.track)))
            }

        private fun uriOf(track: File?): Uri = track?.let(Uri::fromFile) ?: checkNotNull(bundledTrack)

        private fun reportFocusLoss() {
            synchronized(lock) { focusLossListener }?.invoke()
        }
    }

// android.resource://<package>/raw/sneaky_snitch_loop, built from the resource itself so the shrinker
// and lint see it used.
internal fun bundledTrackUri(context: Context): Uri =
    Uri
        .Builder()
        .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
        .authority(context.packageName)
        .appendPath(context.resources.getResourceTypeName(R.raw.sneaky_snitch_loop))
        .appendPath(context.resources.getResourceEntryName(R.raw.sneaky_snitch_loop))
        .build()

/**
 * Smooth exponential volume curve for fading [startVolume] down to silence over [totalSteps] ticks
 * (about -40 dB dynamic range before endpoint normalization to zero).
 */
internal fun exponentialFadeVolume(
    startVolume: Float,
    step: Int,
    totalSteps: Int,
): Float {
    val clampedStart = startVolume.coerceIn(0f, 1f)
    if (clampedStart <= 0f || totalSteps <= 0 || step >= totalSteps) return 0f
    if (step <= 0) return clampedStart
    val progress = step.toFloat() / totalSteps.toFloat()
    val raw = FADE_FLOOR_RATIO.pow(progress)
    val normalized = (raw - FADE_FLOOR_RATIO) / (1f - FADE_FLOOR_RATIO)
    return (clampedStart * normalized).coerceIn(0f, 1f)
}

private const val FADE_STEPS = 25
private const val FADE_FLOOR_RATIO = 0.01f
