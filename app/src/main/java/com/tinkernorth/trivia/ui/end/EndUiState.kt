// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.end

import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.source.session.SessionPhase
import com.tinkernorth.trivia.source.session.SessionUiModel
import com.tinkernorth.trivia.ui.common.UiText
import com.tinkernorth.trivia.ui.donate.donatePillShown
import com.tinkernorth.trivia.ui.player.musicCreditOf

/**
 * The end screen: "That's the end of <pack>", every credit the pack lists and the music's, each in full,
 * and whether the support reminder shows. [phase] is the session's, so the screen can tell a trivia that
 * ended from one still being read back, and from one that is gone.
 */
data class EndUiState(
    val phase: SessionPhase = SessionPhase.None,
    val title: UiText? = null,
    val credits: List<String> = emptyList(),
    val music: UiText? = null,
    val supportReminder: Boolean = false,
    val movieTime: Boolean = false,
)

/**
 * The end screen for the session coordinator's [model], with the support reminder's inputs (when the host
 * last put it off, and whether they are a monthly supporter) weighed at [nowMs] on the wall clock.
 */
fun endUiStateOf(
    model: SessionUiModel,
    reminderDismissedAtMs: Long,
    supporter: Boolean,
    nowMs: Long,
): EndUiState {
    val session = model.session
    val movieTime = session?.metadata?.movieStartsAtMs != null
    return EndUiState(
        phase = model.phase,
        title =
            when {
                movieTime -> UiText.Res(R.string.player_movie_time)
                session != null -> UiText.Res(R.string.player_end_title, listOf(session.metadata.packTitle))
                else -> null
            },
        credits = session?.pack?.credits.orEmpty(),
        music = session?.let { musicCreditOf(it.musicPlaylist) },
        supportReminder = !movieTime && donatePillShown(reminderDismissedAtMs, supporter, nowMs),
        movieTime = movieTime,
    )
}
