// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import android.view.MotionEvent
import kotlin.math.abs

/** A sideways swipe across the slide, named for the way the finger went. */
enum class SlideSwipe {
    Leftward,
    Rightward,
}

/**
 * Follows one finger from touch down to lift-off and reads the lift-off as the swipe it made, if any
 * ([slideSwipeOf]). A second finger, or a touch the system cancels (its back gesture, say), ends the
 * touch with no swipe.
 */
class SlideSwipeTracker(
    private val minDistance: Float,
) {
    private var start: TouchPoint? = null

    /** The swipe that a touch event's masked [action] at ([x], [y]) completes, or null. */
    fun track(
        action: Int,
        x: Float,
        y: Float,
    ): SlideSwipe? =
        when (action) {
            MotionEvent.ACTION_DOWN -> begin(TouchPoint(x, y))
            MotionEvent.ACTION_UP -> finish(TouchPoint(x, y))
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> abandon()
            else -> null
        }

    private fun begin(point: TouchPoint): SlideSwipe? {
        start = point
        return null
    }

    private fun finish(point: TouchPoint): SlideSwipe? {
        val from = start ?: return null
        start = null
        return slideSwipeOf(dx = point.x - from.x, dy = point.y - from.y, minDistance)
    }

    private fun abandon(): SlideSwipe? {
        start = null
        return null
    }
}

private data class TouchPoint(
    val x: Float,
    val y: Float,
)

/**
 * The swipe of a finger that went [dx] across and [dy] down between touch down and lift-off: none
 * when it went less than [minDistance] across, or at least as far up or down as across.
 */
internal fun slideSwipeOf(
    dx: Float,
    dy: Float,
    minDistance: Float,
): SlideSwipe? {
    val across = abs(dx)
    val wentFarEnough = across >= minDistance
    val wentSideways = across > abs(dy)
    if (!wentFarEnough || !wentSideways) return null
    return if (dx < 0) SlideSwipe.Leftward else SlideSwipe.Rightward
}
