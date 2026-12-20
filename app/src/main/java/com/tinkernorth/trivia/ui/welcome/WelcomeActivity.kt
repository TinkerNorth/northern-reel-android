// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.welcome

import android.os.Bundle
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.ui.common.BaseScreenActivity
import com.tinkernorth.trivia.ui.common.TriviaNavigator
import com.tinkernorth.trivia.ui.common.TvDisplayManager
import com.tinkernorth.trivia.ui.kit.TvBringIntoViewSpec
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Re-entry activity for the Welcome guide, launched from Settings -> Setup and help so the host
 * can review how offline trivia and optional movie connections work at any time.
 */
@AndroidEntryPoint
class WelcomeActivity : BaseScreenActivity() {
    @Inject lateinit var slideshowPreferences: SlideshowPreferencesStore

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyDisplayPreferences()

        setTvComposeContent {
            CinemaTheme {
                CompositionLocalProvider(LocalBringIntoViewSpec provides TvBringIntoViewSpec) {
                    WelcomeScreen(
                        isGuideMode = true,
                        onGetStarted = ::finish,
                        onConnectSource = {
                            TriviaNavigator(this).toConnections(finishOnConnect = false)
                            finish()
                        },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        applyDisplayPreferences()
    }

    private fun applyDisplayPreferences() {
        val prefs = slideshowPreferences.state.value
        TvDisplayManager.configureWindow(
            activity = this,
            preferHighestResolution = prefs.preferHighestResolution,
            wideColorGamut = prefs.wideColorGamutEnabled,
        )
    }
}
