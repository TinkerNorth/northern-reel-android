// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import android.view.KeyEvent
import com.tinkernorth.trivia.source.session.SessionPhase

/** What a key on the remote asks of the player. */
sealed interface PlayerAction {
    // Pause, which brings up the pause overlay.
    data object Pause : PlayerAction

    data object Resume : PlayerAction

    // The next or the previous slide, playing on.
    data object Next : PlayerAction

    data object Previous : PlayerAction

    // Play from the ready card.
    data object Start : PlayerAction

    // The leave dialog; a show that was playing is paused first, and plays on if the host stays.
    data class Leave(
        val fromPlaying: Boolean,
    ) : PlayerAction

    // Give up on the pack being got ready (or on its failure), and go back.
    data object CancelPreparation : PlayerAction

    // Nothing is on to leave: the screen just closes.
    data object Close : PlayerAction
}

/**
 * Whether a key event should act at all: only its first press does, so holding a key down never steps
 * through slides on its own and a key's release never acts twice.
 */
fun isFirstPress(
    action: Int,
    repeatCount: Int,
): Boolean = action == KeyEvent.ACTION_DOWN && repeatCount == 0

/**
 * What [keyCode] does in [state], or null when the player leaves the key to the platform: focus moves
 * between the overlay's buttons, the centre button presses the focused one, a gamepad's buttons fall
 * back to their D-pad meanings, and the volume keys keep working. Back arrives here from the back
 * dispatcher, never as a key event.
 *
 * | State | Keys | Action |
 * |---|---|---|
 * | Playing | centre, Enter, Space, play/pause, pause, up, down, Menu, Info | pause, overlay up |
 * | Playing | right, next, fast forward / left, previous, rewind | next / previous slide |
 * | Paused, overlay up | play, play/pause | resume (the D-pad moves focus) |
 * | Ready card | centre, Enter, play, play/pause | start |
 * | Anything on | Stop, Back | the leave dialog, pausing first if playing |
 * | Preparing (or its failure) | Back | give up on the pack |
 */
fun playerActionFor(
    state: PlayerUiState,
    keyCode: Int,
): PlayerAction? {
    val phase = state.phase
    return when (keyCode) {
        KeyEvent.KEYCODE_BACK -> backActionIn(phase)
        KeyEvent.KEYCODE_MEDIA_STOP -> if (phase == SessionPhase.None) null else leaveFrom(phase)
        else ->
            when (phase) {
                SessionPhase.Playing -> playingActionFor(keyCode)
                SessionPhase.Paused -> PlayerAction.Resume.takeIf { keyCode in RESUME_KEYS }
                SessionPhase.Ready -> PlayerAction.Start.takeIf { keyCode in START_KEYS }
                SessionPhase.None,
                SessionPhase.Restoring,
                SessionPhase.Preparing,
                SessionPhase.Failed,
                SessionPhase.Finished,
                -> null
            }
    }
}

/**
 * What a sideways swipe across the slide does in [state]: while the show plays, a leftward swipe goes
 * to the next slide as the right key does, and a rightward one to the previous slide as the left key
 * does. Anywhere else, and while the leave dialog comes up, it is null and the touch is left to what is
 * on screen.
 */
fun playerActionForSwipe(
    state: PlayerUiState,
    swipe: SlideSwipe,
): PlayerAction? {
    val isPlayingUncovered = state.phase == SessionPhase.Playing && state.leave == null
    if (!isPlayingUncovered) return null
    return when (swipe) {
        SlideSwipe.Leftward -> PlayerAction.Next
        SlideSwipe.Rightward -> PlayerAction.Previous
    }
}

private fun backActionIn(phase: SessionPhase): PlayerAction =
    when (phase) {
        SessionPhase.Preparing, SessionPhase.Failed -> PlayerAction.CancelPreparation
        SessionPhase.None, SessionPhase.Restoring -> PlayerAction.Close
        SessionPhase.Ready, SessionPhase.Playing, SessionPhase.Paused, SessionPhase.Finished -> leaveFrom(phase)
    }

private fun leaveFrom(phase: SessionPhase): PlayerAction = PlayerAction.Leave(fromPlaying = phase == SessionPhase.Playing)

private fun playingActionFor(keyCode: Int): PlayerAction? =
    when (keyCode) {
        in PAUSE_KEYS -> PlayerAction.Pause
        in NEXT_KEYS -> PlayerAction.Next
        in PREVIOUS_KEYS -> PlayerAction.Previous
        else -> null
    }

private val PAUSE_KEYS =
    setOf(
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_SPACE,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_MENU,
        KeyEvent.KEYCODE_INFO,
    )

private val NEXT_KEYS = setOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)

private val PREVIOUS_KEYS = setOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND)

private val RESUME_KEYS = setOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)

private val START_KEYS =
    setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
