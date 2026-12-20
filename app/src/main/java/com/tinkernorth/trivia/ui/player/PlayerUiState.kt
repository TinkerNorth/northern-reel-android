// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.model.TINKERNORTH_SLIDE_THEME
import com.tinkernorth.trivia.core.slideshow.FeaturedMovieInfo
import com.tinkernorth.trivia.core.slideshow.SlideKind
import com.tinkernorth.trivia.core.slideshow.SlideshowState
import com.tinkernorth.trivia.core.slideshow.questionCount
import com.tinkernorth.trivia.core.slideshow.questionIndexOfSlide
import com.tinkernorth.trivia.core.slideshow.remainingTotalMs
import com.tinkernorth.trivia.core.slideshow.totalMs
import com.tinkernorth.trivia.source.session.PreparationProgress
import com.tinkernorth.trivia.source.session.SessionPhase
import com.tinkernorth.trivia.source.session.SessionUiModel
import com.tinkernorth.trivia.ui.common.UiText
import com.tinkernorth.trivia.ui.common.dotJoined

/**
 * Everything the player screen draws: the session's [phase], the [look] the artboard is drawn in, the
 * [slide] on screen (null for the theme's background alone), the show's clock for the countdown bar
 * while a slide shows, the [overlay] over the artboard, the leave dialog while it is up, and whether
 * the screen stays on.
 */
data class PlayerUiState(
    val phase: SessionPhase = SessionPhase.None,
    val look: SlideLook = SlideLook(TINKERNORTH_SLIDE_THEME),
    val slide: SlideModel? = null,
    val countdown: SlideshowState? = null,
    val overlay: PlayerOverlay = PlayerOverlay.None,
    val leave: LeaveRequest? = null,
    val keepScreenOn: Boolean = false,
    val movieStartsAtMs: Long? = null,
    val featuredMovie: FeaturedMovieInfo? = null,
)

/**
 * The leave dialog is up. It is state rather than a one-off event so a screen made again shows it
 * again. [fromPlaying]: the show was playing when the host asked, so it waits paused under the dialog
 * with the pause overlay down, and plays on if the host stays.
 */
data class LeaveRequest(
    val fromPlaying: Boolean,
)

/** What covers the artboard, if anything; each case is one overlay layout. */
sealed interface PlayerOverlay {
    data object None : PlayerOverlay

    // "Getting the show ready…": what the preparation is doing, and [done] of [total] files when it counts.
    data class Preparing(
        val step: UiText,
        val count: UiText? = null,
        val done: Int = 0,
        val total: Int = 0,
    ) : PlayerOverlay

    data class Failed(
        val message: UiText,
        val canRetry: Boolean,
        val title: UiText = UiText.Res(R.string.player_failed_title),
    ) : PlayerOverlay

    // The ready card: "<pack> · 60 questions · About 60 minutes", then the ready line.
    data class Ready(
        val summary: UiText,
        val line: UiText,
    ) : PlayerOverlay

    // The pause overlay: the pack, where the show stands, and who made the pack and the music.
    data class Paused(
        val packTitle: String,
        val status: UiText,
        val credits: String? = null,
        val music: UiText? = null,
    ) : PlayerOverlay
}

/**
 * The player screen for the coordinator's [model], the preparation's [progress], the time [nowMs] on
 * the clock the show runs by, and the [leave] dialog if it is up.
 */
fun playerUiStateOf(
    model: SessionUiModel,
    progress: PreparationProgress,
    nowMs: Long,
    leave: LeaveRequest? = null,
): PlayerUiState {
    val session = model.session
    val theme = model.theme ?: TINKERNORTH_SLIDE_THEME
    val slideIndex = model.currentSlide?.takeIf { model.phase == SessionPhase.Playing || model.phase == SessionPhase.Paused }
    val slide = slideIndex?.let { index -> session?.let { slideModelOf(it, model.slideshow.slides, index, theme) } }
    return PlayerUiState(
        phase = model.phase,
        look = slideLookOf(session, theme),
        slide = slide,
        countdown = model.slideshow.takeIf { slide != null },
        overlay = overlayOf(model, progress, nowMs, leavingPlayingShow = leave?.fromPlaying == true),
        leave = leave,
        keepScreenOn = model.phase in SCREEN_ON_PHASES,
        movieStartsAtMs = session?.metadata?.movieStartsAtMs,
        featuredMovie = model.featuredMovie ?: session?.metadata?.featuredMovie,
    )
}

private fun overlayOf(
    model: SessionUiModel,
    progress: PreparationProgress,
    nowMs: Long,
    leavingPlayingShow: Boolean,
): PlayerOverlay =
    when (model.phase) {
        // A finished show hands over to the end screen, which is a screen of its own.
        SessionPhase.None, SessionPhase.Restoring, SessionPhase.Playing, SessionPhase.Finished -> PlayerOverlay.None
        SessionPhase.Preparing -> preparingOverlayOf(progress)
        SessionPhase.Failed -> model.failure?.let { PlayerOverlay.Failed(failureMessageOf(it), canRetry(it), failureTitleOf(it)) }
        SessionPhase.Ready -> readyOverlayOf(model)
        SessionPhase.Paused -> if (leavingPlayingShow) null else pausedOverlayOf(model, nowMs)
    } ?: PlayerOverlay.None

private fun preparingOverlayOf(progress: PreparationProgress): PlayerOverlay =
    PlayerOverlay.Preparing(preparingStepOf(progress), preparingCountOf(progress), progress.done, progress.total)

private fun readyOverlayOf(model: SessionUiModel): PlayerOverlay? {
    val session = model.session ?: return null
    val slides = model.slideshow.slides
    val title = session.metadata.packTitle
    val summary = session.metadata.movieStartsAtMs?.let { dotJoined(listOf(UiText.Verbatim(title), movieTimeOf(it))) }
    return PlayerOverlay.Ready(
        summary = summary ?: readySummaryOf(title, slides.questionCount(), slides.totalMs()),
        line = readyLineOf(session.assets.report),
    )
}

private fun pausedOverlayOf(
    model: SessionUiModel,
    nowMs: Long,
): PlayerOverlay? {
    val session = model.session ?: return null
    val show = model.slideshow
    val slide = show.slides.getOrNull(show.index) ?: return null
    val status =
        session.metadata.movieStartsAtMs?.let { deadline ->
            dotJoined(
                listOfNotNull(
                    UiText.Res(R.string.player_timed_question, listOf(questionIndexOfSlide(show.index) + 1)),
                    UiText.Res(R.string.player_position_answer).takeIf { slide.kind == SlideKind.Answer },
                    movieTimeOf(deadline),
                ),
            )
        }
    return PlayerOverlay.Paused(
        packTitle = session.metadata.packTitle,
        status = status ?: pauseStatusOf(slide.questionIndex + 1, show.slides.questionCount(), slide.kind, remainingTotalMs(show, nowMs)),
        credits = creditsOf(session.pack.credits),
        music = musicCreditOf(session.musicPlaylist),
    )
}

private fun movieTimeOf(deadline: Long): UiText = UiText.Res(R.string.player_movie_starts_at, listOf(UiText.ClockTime(deadline)))

// The pack's credits as one paragraph, in the pack's order; none when it lists none.
private fun creditsOf(credits: List<String>): String? = credits.joinToString(separator = " ").ifEmpty { null }

// The host watches these: a bar filling or a slide counting down, so the TV must not dim or start its
// screensaver. On the ready card nothing moves until the host presses Start, and paused, finished or
// failed the show stands still, so the screen may sleep as it would for a paused video: Android TV's app
// quality guidelines ask an app to let the screensaver start while nothing the viewer started plays or
// moves.
private val SCREEN_ON_PHASES = setOf(SessionPhase.Preparing, SessionPhase.Playing)
