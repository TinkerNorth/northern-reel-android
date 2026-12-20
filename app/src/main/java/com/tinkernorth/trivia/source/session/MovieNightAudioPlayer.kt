// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.session

import android.content.Context
import android.content.res.Resources
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.annotation.RawRes
import com.tinkernorth.trivia.R
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pre-show audio and announcement controller: plays the bundled "silence your phones" chime and
 * up-next chime via auto-releasing [MediaPlayer] instances, and lazily speaks calm announcements
 * through Android [TextToSpeech] with safe fallback callbacks when TTS is unavailable.
 */
@Singleton
class MovieNightAudioPlayer
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val lock = Any()
        private val activePlayers = mutableSetOf<MediaPlayer>()
        private val pendingUtterances = ArrayDeque<PendingUtterance>()
        private val activeCallbacks = mutableMapOf<String, () -> Unit>()
        private val nextUtteranceId = AtomicLong(0L)

        private var tts: TextToSpeech? = null
        private var ttsState: TtsState = TtsState.Idle

        /** Plays the cinema "silence your phones" chime, auto-releasing on completion. */
        fun playPhonesChime() {
            playRaw(R.raw.cinema_phones_chime)
        }

        /** Plays the cinema feature-presentation fanfare, auto-releasing on completion. */
        fun playFeatureFanfare() {
            playRaw(R.raw.cinema_feature_fanfare)
        }

        /**
         * Speaks [text] in a natural TV cadence. Lazily initializes [TextToSpeech], queues
         * utterances while initialization is in flight, and safely invokes [onDone] even when TTS
         * is absent or fails on the device.
         */
        fun speak(
            text: String,
            onDone: () -> Unit = {},
        ) {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) {
                deliverCallback(onDone)
                return
            }
            val utteranceId = "$UTTERANCE_PREFIX${nextUtteranceId.incrementAndGet()}"
            var immediateFallback = false
            var readyEngine: TextToSpeech? = null
            var shouldInitialize = false
            synchronized(lock) {
                when (ttsState) {
                    TtsState.Unavailable -> immediateFallback = true
                    TtsState.Ready -> {
                        activeCallbacks[utteranceId] = onDone
                        readyEngine = tts
                    }
                    TtsState.Initializing -> {
                        pendingUtterances.addLast(PendingUtterance(utteranceId, trimmed, onDone))
                    }
                    TtsState.Idle -> {
                        ttsState = TtsState.Initializing
                        pendingUtterances.addLast(PendingUtterance(utteranceId, trimmed, onDone))
                        shouldInitialize = true
                    }
                }
            }
            when {
                immediateFallback -> deliverCallback(onDone)
                readyEngine != null -> speakOnEngine(readyEngine, utteranceId, trimmed)
                shouldInitialize -> initializeTts()
            }
        }

        /** Stops and releases every active [MediaPlayer] and halts any active TTS utterance. */
        fun stopAll() {
            val playersToRelease: List<MediaPlayer>
            val engine: TextToSpeech?
            synchronized(lock) {
                playersToRelease = activePlayers.toList()
                activePlayers.clear()
                pendingUtterances.clear()
                activeCallbacks.clear()
                engine = tts
            }
            playersToRelease.forEach(::stopAndReleasePlayer)
            if (engine != null) {
                try {
                    engine.stop()
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "TTS stop failed", e)
                } catch (e: IllegalArgumentException) {
                    Log.w(TAG, "TTS stop rejected", e)
                }
            }
        }

        private fun playRaw(
            @RawRes resId: Int,
        ) {
            var player: MediaPlayer? = null
            try {
                val afd = context.resources.openRawResourceFd(resId) ?: return
                afd.use { descriptor ->
                    val created = MediaPlayer()
                    player = created
                    created.setAudioAttributes(chimeAudioAttributes())
                    created.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.length)
                    created.setOnCompletionListener(::releaseTrackedPlayer)
                    created.setOnErrorListener { mp, what, extra ->
                        Log.w(TAG, "Cinema audio playback error ($what/$extra)")
                        releaseTrackedPlayer(mp)
                        true
                    }
                    created.prepare()
                    synchronized(lock) { activePlayers += created }
                    created.start()
                }
            } catch (e: Resources.NotFoundException) {
                Log.w(TAG, "Cinema audio resource missing", e)
                player?.let(::releaseTrackedPlayer)
            } catch (e: IOException) {
                Log.w(TAG, "Cinema audio could not be read", e)
                player?.let(::releaseTrackedPlayer)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Cinema audio player entered invalid state", e)
                player?.let(::releaseTrackedPlayer)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Cinema audio player rejected source", e)
                player?.let(::releaseTrackedPlayer)
            } catch (e: SecurityException) {
                Log.w(TAG, "Cinema audio access denied", e)
                player?.let(::releaseTrackedPlayer)
            }
        }

        private fun releaseTrackedPlayer(player: MediaPlayer) {
            synchronized(lock) { activePlayers -= player }
            stopAndReleasePlayer(player)
        }

        private fun stopAndReleasePlayer(player: MediaPlayer) {
            try {
                if (player.isPlaying) player.stop()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "MediaPlayer stop ignored", e)
            } finally {
                try {
                    player.release()
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "MediaPlayer release ignored", e)
                }
            }
        }

        private fun initializeTts() {
            var constructorFinished = false
            var synchronousStatus: Int? = null
            try {
                val engine =
                    TextToSpeech(context.applicationContext) { status ->
                        val handleNow =
                            synchronized(lock) {
                                if (constructorFinished) {
                                    true
                                } else {
                                    synchronousStatus = status
                                    false
                                }
                            }
                        if (handleNow) onTtsInitialized(status)
                    }
                val deferredStatus =
                    synchronized(lock) {
                        tts = engine
                        constructorFinished = true
                        synchronousStatus
                    }
                if (deferredStatus != null) onTtsInitialized(deferredStatus)
            } catch (e: SecurityException) {
                Log.w(TAG, "TTS initialization denied", e)
                failTtsInitialization()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "TTS initialization failed", e)
                failTtsInitialization()
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "TTS initialization rejected", e)
                failTtsInitialization()
            }
        }

        private fun onTtsInitialized(status: Int) {
            if (status != TextToSpeech.SUCCESS) {
                failTtsInitialization()
                return
            }
            val engine: TextToSpeech?
            val queued: List<PendingUtterance>
            synchronized(lock) {
                engine = tts
                if (engine == null) {
                    ttsState = TtsState.Unavailable
                    queued = pendingUtterances.toList()
                    pendingUtterances.clear()
                } else {
                    configureEngine(engine)
                    ttsState = TtsState.Ready
                    queued = pendingUtterances.toList()
                    pendingUtterances.clear()
                    queued.forEach { utterance -> activeCallbacks[utterance.id] = utterance.onDone }
                }
            }
            if (engine == null) {
                queued.forEach { deliverCallback(it.onDone) }
            } else {
                queued.forEach { utterance -> speakOnEngine(engine, utterance.id, utterance.text) }
            }
        }

        private fun configureEngine(engine: TextToSpeech) {
            try {
                engine.setAudioAttributes(speechAudioAttributes())
                engine.setSpeechRate(THEATRICAL_SPEECH_RATE)
                engine.setPitch(THEATRICAL_PITCH)
                engine.setOnUtteranceProgressListener(
                    object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit

                        override fun onDone(utteranceId: String?) {
                            completeUtterance(utteranceId)
                        }

                        // Marker: UtteranceProgressListener.onError(String?) is deprecated on API 21+
                        // but remains abstract in the Android SDK, so subclasses must implement it.
                        @Suppress("OVERRIDE_DEPRECATION")
                        override fun onError(utteranceId: String?) {
                            completeUtterance(utteranceId)
                        }

                        override fun onError(
                            utteranceId: String?,
                            errorCode: Int,
                        ) {
                            completeUtterance(utteranceId)
                        }

                        override fun onStop(
                            utteranceId: String?,
                            interrupted: Boolean,
                        ) {
                            completeUtterance(utteranceId)
                        }
                    },
                )
            } catch (e: IllegalStateException) {
                Log.w(TAG, "TTS configuration failed", e)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "TTS configuration rejected", e)
            }
        }

        private fun speakOnEngine(
            engine: TextToSpeech,
            utteranceId: String,
            text: String,
        ) {
            val result =
                try {
                    engine.speak(text, TextToSpeech.QUEUE_ADD, null, utteranceId)
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "TTS speak failed", e)
                    TextToSpeech.ERROR
                } catch (e: IllegalArgumentException) {
                    Log.w(TAG, "TTS speak rejected", e)
                    TextToSpeech.ERROR
                }
            if (result == TextToSpeech.ERROR) completeUtterance(utteranceId)
        }

        private fun failTtsInitialization() {
            val engine: TextToSpeech?
            val queued: List<PendingUtterance>
            synchronized(lock) {
                ttsState = TtsState.Unavailable
                engine = tts
                tts = null
                queued = pendingUtterances.toList()
                pendingUtterances.clear()
            }
            if (engine != null) {
                try {
                    engine.shutdown()
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "TTS shutdown failed", e)
                }
            }
            queued.forEach { deliverCallback(it.onDone) }
        }

        private fun completeUtterance(utteranceId: String?) {
            if (utteranceId == null) return
            val callback = synchronized(lock) { activeCallbacks.remove(utteranceId) } ?: return
            deliverCallback(callback)
        }

        private fun deliverCallback(onDone: () -> Unit) {
            val mainLooper = Looper.getMainLooper()
            if (mainLooper == null || Looper.myLooper() == mainLooper) {
                onDone()
            } else {
                Handler(mainLooper).post(onDone)
            }
        }

        private enum class TtsState {
            Idle,
            Initializing,
            Ready,
            Unavailable,
        }

        private data class PendingUtterance(
            val id: String,
            val text: String,
            val onDone: () -> Unit,
        )
    }

private fun chimeAudioAttributes(): AudioAttributes =
    AudioAttributes
        .Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

private fun speechAudioAttributes(): AudioAttributes =
    AudioAttributes
        .Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

private const val TAG = "MovieNightAudioPlayer"
private const val UTTERANCE_PREFIX = "movie-night-"
private const val THEATRICAL_SPEECH_RATE = 1.0f
private const val THEATRICAL_PITCH = 1.0f
