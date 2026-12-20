// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.common

import android.view.View
import android.view.animation.AnimationUtils
import com.tinkernorth.trivia.R

/**
 * Grows the view to [FOCUSED_SCALE] while it holds focus and returns it to its own size when focus
 * leaves. This is the second half of the brand focus treatment: Theme.Trivia's FocusRings draws the
 * ring, and the lift is what a viewer across the room notices first.
 *
 * The view's parents must not clip it (clipChildren and clipToPadding false), or the grown edge is
 * cut off. With animations removed in the system settings the size changes in one step, because the
 * size is the focus signal and the motion is what the setting asks to remove.
 *
 * Takes over the view's OnFocusChangeListener.
 */
fun View.scaleOnFocus() {
    val duration = resources.getInteger(R.integer.motion_duration_short).toLong()
    val interpolator = AnimationUtils.loadInterpolator(context, R.interpolator.trivia_ease_emphasized)
    setOnFocusChangeListener { view, hasFocus ->
        val scale = if (hasFocus) FOCUSED_SCALE else 1f
        view.animate().cancel()
        if (view.context.animationsDisabled()) {
            view.scaleX = scale
            view.scaleY = scale
        } else {
            view
                .animate()
                .scaleX(scale)
                .scaleY(scale)
                .setDuration(duration)
                .setInterpolator(interpolator)
        }
    }
    // Focus can land before the listener does (restored state, a request made first).
    if (isFocused) {
        scaleX = FOCUSED_SCALE
        scaleY = FOCUSED_SCALE
    }
}

private const val FOCUSED_SCALE = 1.03f
