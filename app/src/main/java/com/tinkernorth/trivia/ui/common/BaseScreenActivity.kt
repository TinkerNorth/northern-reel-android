// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.common

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.viewbinding.ViewBinding
import com.tinkernorth.trivia.databinding.ScreenScaffoldBinding

// Standard TV screens extend BaseScreenActivity so 4K wide-colour display configuration,
// system-bar handling, TV overscan safe margins and screen transitions apply consistently.
abstract class BaseScreenActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TvDisplayManager.configureWindow(this)
    }

    protected fun <B : ViewBinding> setScaffoldContent(inflate: (LayoutInflater, ViewGroup, Boolean) -> B): B {
        val scaffold = ScreenScaffoldBinding.inflate(layoutInflater)
        setContentView(scaffold.root)
        val content = inflate(layoutInflater, scaffold.screenContent, true)
        applyTriviaSystemBars(scaffold.root)
        applyTriviaActivityTransitions()
        return content
    }

    protected fun setTvComposeContent(content: @Composable () -> Unit) {
        applyTriviaEdgeToEdge()
        applyTriviaActivityTransitions()
        setContent(content = content)
    }
}
