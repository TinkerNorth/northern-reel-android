// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import android.view.LayoutInflater
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.databinding.ActivityPlayerBinding
import com.tinkernorth.trivia.ui.awaitFocusedWindowLabel
import com.tinkernorth.trivia.ui.awaitWindowLabels
import com.tinkernorth.trivia.ui.common.UiText
import com.tinkernorth.trivia.ui.leaveTouchMode
import com.tinkernorth.trivia.ui.menu.MainActivity
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The player's Compose Cinema HUD overlays and focus: only the active overlay is composed and can
 * hold focus, and reopening an overlay restores focus to its primary button.
 */
@RunWith(AndroidJUnit4::class)
class PlayerOverlaysFocusTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun startAsARemoteUser() {
        leaveTouchMode()
    }

    @Test
    fun only_the_active_overlay_is_composed_and_holds_focus() {
        val hudState = mutableStateOf(PlayerUiState())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            attachHud(scenario, hudState)

            scenario.onActivity {
                hudState.value = PlayerUiState(overlay = PlayerOverlay.Paused(packTitle = PACK, status = UiText.Verbatim(STATUS)))
            }

            val resumeLabel = context.getString(R.string.cinema_pause_resume)
            val labels = awaitWindowLabels("paused overlay") { resumeLabel in it }
            assertFalse(context.getString(R.string.action_cancel) in labels)
            assertFalse(context.getString(R.string.action_start) in labels)
            assertFalse(context.getString(R.string.action_retry) in labels)
            awaitFocusedWindowLabel("paused overlay resume", resumeLabel)
        }
    }

    @Test
    fun an_overlay_that_comes_up_again_takes_the_focus_on_its_primary_button() {
        val hudState = mutableStateOf(PlayerUiState())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            attachHud(scenario, hudState)
            val paused = PlayerUiState(overlay = PlayerOverlay.Paused(packTitle = PACK, status = UiText.Verbatim(STATUS)))
            val resumeLabel = context.getString(R.string.cinema_pause_resume)

            scenario.onActivity { hudState.value = paused }
            awaitWindowLabels("first pause") { resumeLabel in it }
            awaitFocusedWindowLabel("first pause resume", resumeLabel)

            scenario.onActivity { hudState.value = PlayerUiState(overlay = PlayerOverlay.None) }
            awaitWindowLabels("overlay cleared") { resumeLabel !in it }

            scenario.onActivity { hudState.value = paused }
            awaitWindowLabels("second pause") { resumeLabel in it }
            awaitFocusedWindowLabel("second pause resume", resumeLabel)
        }
    }

    private fun attachHud(
        scenario: ActivityScenario<MainActivity>,
        hudState: androidx.compose.runtime.MutableState<PlayerUiState>,
    ) {
        val noOpActions =
            PlayerHudActions(
                onCancelPreparation = {},
                onRetry = {},
                onStart = {},
                onResume = {},
                onPrevious = {},
                onNext = {},
                onStartTransitionNow = {},
                onPauseForLater = {},
                onStay = {},
                onStopShow = {},
            )
        scenario.onActivity { activity ->
            val binding = ActivityPlayerBinding.inflate(LayoutInflater.from(activity))
            activity.setContentView(binding.root)
            binding.cinemaHudOverlay.setContent {
                CinemaTheme {
                    PlayerCinemaHud(
                        state = hudState.value,
                        showCountdownBadge = false,
                        actions = noOpActions,
                    )
                }
            }
        }
    }

    private companion object {
        const val PACK = "Movie night"
        const val STATUS = "Question 3 of 11"
    }
}
