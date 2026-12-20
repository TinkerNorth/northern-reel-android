// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.common

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.viewbinding.ViewBinding
import kotlin.math.max

// Full-screen immersive screens (the 4K slideshow and pre-movie cinema transition) own the whole
// window in wide-colour / HDR mode with hidden system bars.
abstract class BaseImmersiveActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TvDisplayManager.configureWindow(this)
    }

    protected fun <B : ViewBinding> setImmersiveContent(inflate: (LayoutInflater) -> B): B {
        val content = inflate(layoutInflater)
        setContentView(content.root)
        enableEdgeToEdge()
        ViewCompat.setOnApplyWindowInsetsListener(content.root, ::padClearOfCutout)
        hideSystemBars()
        applyTriviaActivityTransitions()
        return content
    }

    protected fun setImmersiveComposeContent(content: @Composable () -> Unit) {
        enableEdgeToEdge()
        setContent(content = content)
        hideSystemBars()
        applyTriviaActivityTransitions()
    }

    // A dialog or another window taking focus can bring the bars back, so they are hidden again
    // whenever this window regains focus.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

private fun padClearOfCutout(
    view: View,
    windowInsets: WindowInsetsCompat,
): WindowInsetsCompat {
    val insets =
        windowInsets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
    val mirror = max(insets.left, insets.right)
    view.updatePadding(left = mirror, top = insets.top, right = mirror, bottom = insets.bottom)
    return windowInsets
}
