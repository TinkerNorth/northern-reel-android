// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.music

import android.content.Context
import com.tinkernorth.trivia.core.slideshow.MusicLevel
import java.io.File

/**
 * The music that loops while a pack plays. The session coordinator says what the music should be doing;
 * the gateway remembers it, so the player the player screen makes when it starts (again) picks up from
 * there. Every command is safe from any thread.
 */
@Suppress("TooManyFunctions")
interface MusicGateway {
    /** The track to loop: the session's own downloaded [file], or the app's bundled track when null. */
    fun setTrack(file: File?)

    /**
     * Ordered playlist of downloaded tracks to play sequentially and repeat once finished; an empty
     * list plays the app's bundled track. Per-file volumes override [setVolume] for each track's gain.
     */
    fun setPlaylist(
        files: List<File>,
        volumes: Map<File, Float> = emptyMap(),
    ) {
        val first = files.firstOrNull()
        setTrack(first)
        first?.let(volumes::get)?.let(::setVolume)
    }

    /** The player's volume, from 0 to 1; at 0 nothing plays, so the music never takes the audio from another app. */
    fun setVolume(volume: Float)

    fun play()

    fun pause()

    /** The track from the top, playing. */
    fun restart()

    /** Stops, back at the top, so the next play starts there. */
    fun stop()

    /** Smoothly fades out audio over [durationMs] before stopping back at the top. */
    fun fadeOutAndStop(durationMs: Long = 2_500L) {
        stop()
    }

    /** [listener] hears when another app or the assistant takes the audio away; null stops it hearing. */
    fun setFocusLossListener(listener: (() -> Unit)?)

    fun setTrackFailureListener(listener: (File) -> Unit)

    /**
     * A player screen in [context] started: the first makes the one player, already doing what the music
     * should be. Two screens can overlap for a moment (a new one starts before the old one stops), so the
     * calls are counted rather than paired with a screen.
     */
    fun attach(context: Context)

    /** A player screen stopped: the last releases the player; what the music should be doing is kept for the next attach. */
    fun detach()
}

/** Counts the player screens started at once: the player is made with the first and released with the last. */
class PlayerScreens {
    private var started = 0

    /** A screen started; true when it is the first, which makes the player. */
    fun started(): Boolean {
        started += 1
        return started == 1
    }

    /** A screen stopped; true when it was the last, which releases the player. A stop with none started counts for nothing. */
    fun stopped(): Boolean {
        if (started == 0) return false
        started -= 1
        return started == 0
    }
}

/**
 * What the music should be doing, which a player converges on. [fromTheTop] counts the times it was sent
 * back to the start, so a player can tell a restart of the same track from carrying on; [positionMs] is
 * where a released player stood, so the next one carries on from there.
 */
data class MusicState(
    // The session's own track, or null for the app's bundled one.
    val track: File? = null,
    val playing: Boolean = false,
    val volume: Float = MusicLevel.Medium.volume,
    val fromTheTop: Int = 0,
    val positionMs: Long = 0,
    // Ordered multi-track playlist; empty falls back to [track] (or the bundled track when null).
    val playlist: List<File> = listOfNotNull(track),
    val trackVolumes: Map<File, Float> = emptyMap(),
    val trackIndex: Int = 0,
) {
    /** The volume applied to the currently playing track index. */
    fun volumeForIndex(index: Int): Float = (playlist.getOrNull(index)?.let(trackVolumes::get) ?: volume).coerceIn(0f, 1f)

    /** The file at playlist [index], or [track] when playing a single track / bundled audio. */
    fun fileAt(index: Int): File? = if (playlist.isNotEmpty()) playlist.getOrNull(index) else track

    /** Whether a player should be making sound: playing, and not turned all the way down. */
    val audible: Boolean get() = playing && volumeForIndex(trackIndex) > 0f

    fun playing(): MusicState = copy(playing = true)

    fun paused(): MusicState = copy(playing = false)

    fun restarted(): MusicState = copy(playing = true, fromTheTop = fromTheTop + 1, trackIndex = 0, positionMs = 0)

    fun stopped(): MusicState = copy(playing = false, fromTheTop = fromTheTop + 1, trackIndex = 0, positionMs = 0)

    /** Another track starts from its top; the same one carries on. */
    fun withTrack(file: File?): MusicState {
        val nextList = listOfNotNull(file)
        return if (file == track && nextList == playlist) {
            this
        } else {
            copy(
                track = file,
                playlist = nextList,
                trackVolumes = emptyMap(),
                fromTheTop = fromTheTop + 1,
                trackIndex = 0,
                positionMs = 0,
            )
        }
    }

    /** Replaces the playlist when its track order changed; updates per-track volumes in place otherwise. */
    fun withPlaylist(
        files: List<File>,
        volumes: Map<File, Float> = emptyMap(),
        fallbackVolume: Float? = null,
    ): MusicState {
        val clamped = volumes.mapValues { (_, v) -> v.coerceIn(0f, 1f) }
        val nextVolume = (fallbackVolume ?: files.firstOrNull()?.let(clamped::get) ?: volume).coerceIn(0f, 1f)
        return if (files == playlist) {
            copy(volume = nextVolume, trackVolumes = clamped)
        } else {
            copy(
                track = files.firstOrNull(),
                playlist = files,
                volume = nextVolume,
                trackVolumes = clamped,
                fromTheTop = fromTheTop + 1,
                trackIndex = 0,
                positionMs = 0,
            )
        }
    }

    fun withVolume(level: Float): MusicState = copy(volume = level.coerceIn(0f, 1f), trackVolumes = emptyMap())

    /** Where a player that was converged on [this] stood when it was released. */
    fun releasedAt(
        positionMs: Long,
        trackIndex: Int = this.trackIndex,
    ): MusicState =
        copy(
            positionMs = positionMs.coerceAtLeast(0),
            trackIndex = trackIndex.coerceAtLeast(0),
        )
}
