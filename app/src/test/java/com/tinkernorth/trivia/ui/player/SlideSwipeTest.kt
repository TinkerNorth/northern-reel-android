// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SlideSwipeTest {
    // ── One finger's travel ─────────────────────────────────────────────────

    @Test
    fun `a finger that goes far enough to the left is a leftward swipe`() {
        assertEquals(SlideSwipe.Leftward, slideSwipeOf(dx = -FAR, dy = 0f, MIN_DISTANCE))
    }

    @Test
    fun `a finger that goes far enough to the right is a rightward swipe`() {
        assertEquals(SlideSwipe.Rightward, slideSwipeOf(dx = FAR, dy = 0f, MIN_DISTANCE))
    }

    @Test
    fun `a finger that goes exactly the least distance across is a swipe`() {
        assertEquals(SlideSwipe.Rightward, slideSwipeOf(dx = MIN_DISTANCE, dy = 0f, MIN_DISTANCE))
    }

    @Test
    fun `a finger that stops short of the least distance is no swipe, so a tap stays a tap`() {
        assertNull(slideSwipeOf(dx = SHORT, dy = 0f, MIN_DISTANCE))
        assertNull(slideSwipeOf(dx = -SHORT, dy = 0f, MIN_DISTANCE))
    }

    @Test
    fun `a swipe that drifts a little up or down is still a swipe`() {
        assertEquals(SlideSwipe.Leftward, slideSwipeOf(dx = -FAR, dy = SHORT, MIN_DISTANCE))
    }

    @Test
    fun `a finger that goes further down than across is no swipe`() {
        assertNull(slideSwipeOf(dx = FAR, dy = FURTHER, MIN_DISTANCE))
        assertNull(slideSwipeOf(dx = -FAR, dy = -FURTHER, MIN_DISTANCE))
    }

    @Test
    fun `a finger that goes as far down as across is no swipe`() {
        assertNull(slideSwipeOf(dx = FAR, dy = -FAR, MIN_DISTANCE))
    }

    // ── One touch, from touch down to lift-off ──────────────────────────────

    @Test
    fun `a touch is read as the swipe it made when the finger lifts off`() {
        val tracker = SlideSwipeTracker(MIN_DISTANCE)
        assertNull(tracker.track(MotionEvent.ACTION_DOWN, START_X, START_Y))
        assertNull(tracker.track(MotionEvent.ACTION_MOVE, START_X - SHORT, START_Y))
        assertEquals(SlideSwipe.Leftward, tracker.track(MotionEvent.ACTION_UP, START_X - FAR, START_Y))
    }

    @Test
    fun `a move on the way completes no swipe, however far it goes`() {
        val tracker = SlideSwipeTracker(MIN_DISTANCE)
        tracker.track(MotionEvent.ACTION_DOWN, START_X, START_Y)
        assertNull(tracker.track(MotionEvent.ACTION_MOVE, START_X + FAR, START_Y))
    }

    @Test
    fun `a lift-off with no touch down before it is no swipe`() {
        val tracker = SlideSwipeTracker(MIN_DISTANCE)
        assertNull(tracker.track(MotionEvent.ACTION_UP, START_X + FAR, START_Y))
    }

    @Test
    fun `a touch counts once, so a second lift-off without a new touch down is no swipe`() {
        val tracker = SlideSwipeTracker(MIN_DISTANCE)
        tracker.track(MotionEvent.ACTION_DOWN, START_X, START_Y)
        assertEquals(SlideSwipe.Rightward, tracker.track(MotionEvent.ACTION_UP, START_X + FAR, START_Y))
        assertNull(tracker.track(MotionEvent.ACTION_UP, START_X + FAR, START_Y))
    }

    @Test
    fun `each touch is measured from its own touch down`() {
        val tracker = SlideSwipeTracker(MIN_DISTANCE)
        tracker.track(MotionEvent.ACTION_DOWN, START_X, START_Y)
        tracker.track(MotionEvent.ACTION_UP, START_X + FAR, START_Y)
        tracker.track(MotionEvent.ACTION_DOWN, START_X + FAR, START_Y)
        assertNull(tracker.track(MotionEvent.ACTION_UP, START_X + FAR, START_Y))
    }

    @Test
    fun `a second finger ends the touch with no swipe`() {
        val tracker = SlideSwipeTracker(MIN_DISTANCE)
        tracker.track(MotionEvent.ACTION_DOWN, START_X, START_Y)
        assertNull(tracker.track(MotionEvent.ACTION_POINTER_DOWN, START_X, START_Y))
        assertNull(tracker.track(MotionEvent.ACTION_UP, START_X + FAR, START_Y))
    }

    @Test
    fun `a cancelled touch, such as one the system takes for its back gesture, ends with no swipe`() {
        val tracker = SlideSwipeTracker(MIN_DISTANCE)
        tracker.track(MotionEvent.ACTION_DOWN, START_X, START_Y)
        assertNull(tracker.track(MotionEvent.ACTION_CANCEL, START_X + FAR, START_Y))
        assertNull(tracker.track(MotionEvent.ACTION_UP, START_X + FAR, START_Y))
    }

    private companion object {
        const val MIN_DISTANCE = 32f
        const val SHORT = 31f
        const val FAR = 200f
        const val FURTHER = 201f
        const val START_X = 400f
        const val START_Y = 300f
    }
}
