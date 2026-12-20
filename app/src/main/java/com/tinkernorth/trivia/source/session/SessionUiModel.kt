// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.session

import android.content.Context
import com.tinkernorth.trivia.core.model.SlideTheme
import com.tinkernorth.trivia.core.session.LoadedSession
import com.tinkernorth.trivia.core.slideshow.FeaturedMovieInfo
import com.tinkernorth.trivia.core.slideshow.SlideshowState
import com.tinkernorth.trivia.di.AllowCleartext
import com.tinkernorth.trivia.di.IoDispatcher
import com.tinkernorth.trivia.di.MonotonicClock
import com.tinkernorth.trivia.source.theme.readBundledTheme
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Where the trivia session stands, as the player and the main menu show it. */
enum class SessionPhase {
    // No session: none was prepared, or it was stopped.
    None,

    // A kept session is being read back from its folder.
    Restoring,

    // A pack is being prepared; a session already there waits, paused, until the new one is ready.
    Preparing,

    // The pack could not be prepared; the host can retry or leave.
    Failed,
    Ready,
    Playing,
    Paused,
    Finished,
}

/**
 * The session as the player and the main menu draw it: the [slideshow] as the machine has it (the
 * slides, their durations and the clock, for progressAt), the [session] on screen, the [theme] its slides
 * show, the slide on screen, and why the last preparation failed.
 */
data class SessionUiModel(
    val phase: SessionPhase = SessionPhase.None,
    val slideshow: SlideshowState = SlideshowState(),
    val session: LoadedSession? = null,
    // The host's Settings choice of theme, else the pack's own.
    val theme: SlideTheme? = null,
    // The slide on screen, by index into the slideshow's slides; null before the first and at the end.
    val currentSlide: Int? = null,
    val failure: PreparationFailure? = null,
    val featuredMovie: FeaturedMovieInfo? = null,
)

/**
 * What a session needs from the app around it, passed as one: the monotonic clock its slides are timed
 * by, the IO dispatcher for its files, the Json and cleartext rule a kept pack is read again with, and the
 * app's own themes.
 */
@Singleton
class SessionEnvironment internal constructor(
    val nowMs: () -> Long,
    val io: CoroutineDispatcher,
    val json: Json,
    val allowCleartext: Boolean,
    val builtInTheme: (String) -> SlideTheme?,
    val wallNowMs: () -> Long = System::currentTimeMillis,
) {
    @Inject
    constructor(
        clock: MonotonicClock,
        @IoDispatcher io: CoroutineDispatcher,
        json: Json,
        @AllowCleartext allowCleartext: Boolean,
        @ApplicationContext context: Context,
    ) : this(clock::nowMs, io, json, allowCleartext, { id -> readBundledTheme(id, json, context.resources::openRawResource) })
}
