// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import android.view.KeyEvent
import com.tinkernorth.trivia.source.session.SessionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerActionTest {
    private fun actionIn(
        phase: SessionPhase,
        keyCode: Int,
    ): PlayerAction? = playerActionFor(PlayerUiState(phase = phase), keyCode)

    // ── Playing, no overlay ────────────────────────────────────────────────

    @Test
    fun `while playing, the pause keys pause and bring up the overlay`() {
        for (key in PAUSE_KEYS) {
            assertEquals("key $key", PlayerAction.Pause, actionIn(SessionPhase.Playing, key))
        }
    }

    @Test
    fun `while playing, right and the forward keys go to the next slide`() {
        for (key in listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) {
            assertEquals(PlayerAction.Next, actionIn(SessionPhase.Playing, key))
        }
    }

    @Test
    fun `while playing, left and the backward keys go to the previous slide`() {
        for (key in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND)) {
            assertEquals(PlayerAction.Previous, actionIn(SessionPhase.Playing, key))
        }
    }

    @Test
    fun `while playing, Back and Stop pause first and ask before leaving`() {
        assertEquals(PlayerAction.Leave(fromPlaying = true), actionIn(SessionPhase.Playing, KeyEvent.KEYCODE_BACK))
        assertEquals(PlayerAction.Leave(fromPlaying = true), actionIn(SessionPhase.Playing, KeyEvent.KEYCODE_MEDIA_STOP))
    }

    @Test
    fun `while playing, play is no command, because the show already plays`() {
        assertNull(actionIn(SessionPhase.Playing, KeyEvent.KEYCODE_MEDIA_PLAY))
    }

    // ── Paused, overlay up ──────────────────────────────────────────────────

    @Test
    fun `while paused, play and play-pause resume`() {
        assertEquals(PlayerAction.Resume, actionIn(SessionPhase.Paused, KeyEvent.KEYCODE_MEDIA_PLAY))
        assertEquals(PlayerAction.Resume, actionIn(SessionPhase.Paused, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
    }

    @Test
    fun `while paused, the D-pad and its centre are left to focus and the focused button`() {
        for (key in D_PAD + listOf(KeyEvent.KEYCODE_ENTER)) {
            assertNull("key $key", actionIn(SessionPhase.Paused, key))
        }
    }

    @Test
    fun `while paused, the other media keys do nothing`() {
        for (key in listOf(KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS)) {
            assertNull("key $key", actionIn(SessionPhase.Paused, key))
        }
    }

    @Test
    fun `while paused, Back and Stop ask before leaving without resuming after`() {
        assertEquals(PlayerAction.Leave(fromPlaying = false), actionIn(SessionPhase.Paused, KeyEvent.KEYCODE_BACK))
        assertEquals(PlayerAction.Leave(fromPlaying = false), actionIn(SessionPhase.Paused, KeyEvent.KEYCODE_MEDIA_STOP))
    }

    // ── Ready card ──────────────────────────────────────────────────────────

    @Test
    fun `on the ready card, centre, Enter, play and play-pause start the show`() {
        for (key in listOf(
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        )) {
            assertEquals("key $key", PlayerAction.Start, actionIn(SessionPhase.Ready, key))
        }
    }

    @Test
    fun `on the ready card, the arrows are left to focus`() {
        for (key in D_PAD - KeyEvent.KEYCODE_DPAD_CENTER) {
            assertNull("key $key", actionIn(SessionPhase.Ready, key))
        }
    }

    @Test
    fun `on the ready card, Back and Stop ask before leaving`() {
        assertEquals(PlayerAction.Leave(fromPlaying = false), actionIn(SessionPhase.Ready, KeyEvent.KEYCODE_BACK))
        assertEquals(PlayerAction.Leave(fromPlaying = false), actionIn(SessionPhase.Ready, KeyEvent.KEYCODE_MEDIA_STOP))
    }

    // ── Preparing ───────────────────────────────────────────────────────────

    @Test
    fun `while preparing, Back gives up on the pack, and so it does on its failure card`() {
        assertEquals(PlayerAction.CancelPreparation, actionIn(SessionPhase.Preparing, KeyEvent.KEYCODE_BACK))
        assertEquals(PlayerAction.CancelPreparation, actionIn(SessionPhase.Failed, KeyEvent.KEYCODE_BACK))
    }

    @Test
    fun `while preparing, Stop asks before leaving like anywhere else`() {
        assertEquals(PlayerAction.Leave(fromPlaying = false), actionIn(SessionPhase.Preparing, KeyEvent.KEYCODE_MEDIA_STOP))
        assertEquals(PlayerAction.Leave(fromPlaying = false), actionIn(SessionPhase.Failed, KeyEvent.KEYCODE_MEDIA_STOP))
    }

    @Test
    fun `while preparing or failed, every other key is left to the overlay's buttons`() {
        for (phase in listOf(SessionPhase.Preparing, SessionPhase.Failed)) {
            for (key in PAUSE_KEYS + D_PAD + listOf(KeyEvent.KEYCODE_MEDIA_PLAY)) {
                assertNull("$phase key $key", actionIn(phase, key))
            }
        }
    }

    // ── The end, and nothing on ─────────────────────────────────────────────

    @Test
    fun `after the last slide, Back and Stop ask before leaving and the rest is left to the end card`() {
        assertEquals(PlayerAction.Leave(fromPlaying = false), actionIn(SessionPhase.Finished, KeyEvent.KEYCODE_BACK))
        assertEquals(PlayerAction.Leave(fromPlaying = false), actionIn(SessionPhase.Finished, KeyEvent.KEYCODE_MEDIA_STOP))
        for (key in PAUSE_KEYS + D_PAD + listOf(KeyEvent.KEYCODE_MEDIA_PLAY)) {
            assertNull("key $key", actionIn(SessionPhase.Finished, key))
        }
    }

    @Test
    fun `with nothing on, Back just closes the screen and Stop has nothing to stop`() {
        assertEquals(PlayerAction.Close, actionIn(SessionPhase.None, KeyEvent.KEYCODE_BACK))
        assertEquals(PlayerAction.Close, actionIn(SessionPhase.Restoring, KeyEvent.KEYCODE_BACK))
        assertNull(actionIn(SessionPhase.None, KeyEvent.KEYCODE_MEDIA_STOP))
    }

    @Test
    fun `volume and other keys are always left to the platform`() {
        for (phase in SessionPhase.entries) {
            for (key in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_A)) {
                assertNull("$phase key $key", actionIn(phase, key))
            }
        }
    }

    // ── Swipes across the slide ─────────────────────────────────────────────

    @Test
    fun `while playing, a leftward swipe goes to the next slide and a rightward one to the previous`() {
        val playing = PlayerUiState(phase = SessionPhase.Playing)
        assertEquals(PlayerAction.Next, playerActionForSwipe(playing, SlideSwipe.Leftward))
        assertEquals(PlayerAction.Previous, playerActionForSwipe(playing, SlideSwipe.Rightward))
    }

    @Test
    fun `while the leave dialog comes up over the playing show, a swipe does nothing`() {
        val leaving = PlayerUiState(phase = SessionPhase.Playing, leave = LeaveRequest(fromPlaying = true))
        for (swipe in SlideSwipe.entries) {
            assertNull("$swipe", playerActionForSwipe(leaving, swipe))
        }
    }

    @Test
    fun `outside play, a swipe is left to whatever is on screen`() {
        for (phase in SessionPhase.entries - SessionPhase.Playing) {
            for (swipe in SlideSwipe.entries) {
                assertNull("$phase $swipe", playerActionForSwipe(PlayerUiState(phase = phase), swipe))
            }
        }
    }

    // ── First presses only ──────────────────────────────────────────────────

    @Test
    fun `only the first press of a key acts, never a repeat or a release`() {
        assertTrue(isFirstPress(KeyEvent.ACTION_DOWN, repeatCount = 0))
        assertFalse(isFirstPress(KeyEvent.ACTION_DOWN, repeatCount = 1))
        assertFalse(isFirstPress(KeyEvent.ACTION_UP, repeatCount = 0))
    }

    private companion object {
        val PAUSE_KEYS =
            listOf(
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
        val D_PAD =
            listOf(
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER,
            )
    }
}
