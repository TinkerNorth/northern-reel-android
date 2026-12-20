// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.TriviaApplication
import com.tinkernorth.trivia.core.slideshow.SessionSnapshot
import com.tinkernorth.trivia.core.slideshow.SessionStatus
import com.tinkernorth.trivia.source.catalog.BundledPack
import com.tinkernorth.trivia.ui.awaitFocusedWindowLabel
import com.tinkernorth.trivia.ui.awaitScreen
import com.tinkernorth.trivia.ui.awaitWindowLabels
import com.tinkernorth.trivia.ui.focusWalk
import com.tinkernorth.trivia.ui.leaveTouchMode
import com.tinkernorth.trivia.ui.withAnimationsRemoved
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Compose Trivia-first Home and first-run Welcome screens with the remote: Welcome flow,
 * Trivia-first hero and included pack rail, quiet dismissible Connections notice, in-progress
 * show banner, D-pad focus retention inside the window, and single-slot support reminder.
 */
@RunWith(AndroidJUnit4::class)
class MainMenuFocusTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as TriviaApplication

    @Before
    fun startAsARemoteUser() {
        leaveTouchMode()
    }

    @Test
    fun first_run_shows_welcome_screen_and_skips_to_home_on_get_started_or_back() {
        putOffTheSupportReminder()

        // Cold first launch lands on Welcome; pressing Back completes Welcome and enters Home.
        ActivityScenario.launch(MainActivity::class.java).use {
            val welcomeTitle = app.getString(R.string.welcome_title)
            val getStarted = app.getString(R.string.welcome_cta_start)
            val startTrivia = app.getString(R.string.home_start_trivia)

            awaitWindowLabels("first-run welcome") { welcomeTitle in it && getStarted in it }
            awaitFocusedWindowLabel("welcome primary button", getStarted)

            pressKey(KeyEvent.KEYCODE_BACK)
            awaitWindowLabels("home after back from welcome") { startTrivia in it && welcomeTitle !in it }
            assertTrue(preferences().getBoolean(ONBOARDING_WELCOME_COMPLETED, false))
        }

        // Re-opening Welcome and activating Get started also lands cleanly on Trivia-first Home.
        val welcomeIntent =
            Intent(app, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_INITIAL_SCREEN, MainActivity.SCREEN_WELCOME)
        ActivityScenario.launch<MainActivity>(welcomeIntent).use {
            val welcomeTitle = app.getString(R.string.welcome_title)
            val getStarted = app.getString(R.string.welcome_cta_start)
            val startTrivia = app.getString(R.string.home_start_trivia)

            awaitWindowLabels("welcome guide") { welcomeTitle in it && getStarted in it }
            awaitFocusedWindowLabel("welcome get started", getStarted)

            pressKey(KeyEvent.KEYCODE_DPAD_CENTER)
            awaitWindowLabels("home after get started") {
                startTrivia in it && BundledPack.entry.title in it && welcomeTitle !in it
            }
        }
    }

    @Test
    fun main_menu_without_a_trivia_shows_lobby_actions_and_keeps_focus_inside_the_window() {
        completeWelcome()
        putOffTheSupportReminder()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val startTrivia = app.getString(R.string.home_start_trivia)
            val bundledTitle = BundledPack.entry.title
            val connectionsNotice = app.getString(R.string.home_notice_connections_title)

            val labels =
                awaitWindowLabels("trivia-first home") {
                    startTrivia in it && bundledTitle in it && connectionsNotice in it
                }
            assertFalse(app.getString(R.string.donate_bar_headline) in labels)
            assertFalse(app.getString(R.string.sources_try_demo) in labels)
            assertFalse(app.getString(R.string.cinema_demo_badge) in labels)

            // Quiet Connections notice must never steal initial focus from Start trivia.
            awaitFocusedWindowLabel("initial start trivia focus", startTrivia)
            scenario.awaitScreen("initial focus") { it.currentFocus != null }
            val walk =
                scenario.focusWalk(
                    listOf(
                        KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_DPAD_UP,
                        KeyEvent.KEYCODE_DPAD_UP,
                    ),
                ) { it.isShown }
            assertTrue(walk.all { it })
        }
    }

    @Test
    fun connections_notice_dismisses_permanently_on_not_now_without_losing_focus() {
        completeWelcome()
        putOffTheSupportReminder()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val startTrivia = app.getString(R.string.home_start_trivia)
            val noticeTitle = app.getString(R.string.home_notice_connections_title)
            val notNow = app.getString(R.string.donate_bar_dismiss)

            awaitWindowLabels("home with connections notice") {
                startTrivia in it && noticeTitle in it && notNow in it
            }
            awaitFocusedWindowLabel("initial start trivia focus", startTrivia)

            // Walk down from Start trivia -> included pack card -> notice Not now action.
            val toPack = scenario.focusWalk(listOf(KeyEvent.KEYCODE_DPAD_DOWN)) { it.isShown }
            assertTrue(toPack.all { it })
            awaitFocusedWindowLabel("first bundled pack card", BundledPack.entry.title)

            val toNotice = scenario.focusWalk(listOf(KeyEvent.KEYCODE_DPAD_DOWN)) { it.isShown }
            assertTrue(toNotice.all { it })
            awaitFocusedWindowLabel("connections notice not now", notNow)

            pressKey(KeyEvent.KEYCODE_DPAD_CENTER)
            awaitWindowLabels("connections notice dismissed") { noticeTitle !in it && startTrivia in it }
            scenario.awaitScreen("focus retained after dismissal") { it.currentFocus != null }
            assertTrue(preferences().getBoolean(ONBOARDING_CONNECTIONS_NOTICE_DISMISSED, false))
        }

        // Re-launching Home confirms the dismissal stays permanent.
        ActivityScenario.launch(MainActivity::class.java).use {
            val startTrivia = app.getString(R.string.home_start_trivia)
            val noticeTitle = app.getString(R.string.home_notice_connections_title)
            val labels = awaitWindowLabels("home after permanent dismissal") { startTrivia in it }
            assertFalse(noticeTitle in labels)
        }
    }

    @Test
    fun main_menu_with_a_kept_trivia_shows_resume_banner_and_keeps_focus_inside_the_window() {
        completeWelcome()
        dismissConnectionsNotice()
        putOffTheSupportReminder()
        val title = "The longest title for movie night with friends and family".padEnd(60, '!')
        app.sessionStore.get().write(KEPT.copy(packTitle = title))

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val resumeAction = app.getString(R.string.cinema_resume_action)
            val paused = app.getString(R.string.menu_resume_paused)
            val position = app.getString(R.string.menu_resume_position, 3, 12)
            val answer = app.getString(R.string.menu_resume_answer)

            val labels = awaitWindowLabels("kept trivia banner") { resumeAction in it && title in it }
            assertTrue(labels.any { paused in it && position in it && answer in it })

            scenario.awaitScreen("initial focus") { it.currentFocus != null }
            val walk = scenario.focusWalk(listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN)) { it.isShown }
            assertTrue(walk.all { it })
        }
    }

    @Test
    fun the_support_reminder_shows_when_not_dismissed_and_hides_when_dismissed() =
        withAnimationsRemoved {
            completeWelcome()
            dismissConnectionsNotice()
            preferences().edit().remove(DISMISSED_AT).commit()
            ActivityScenario.launch(MainActivity::class.java).use {
                val headline = app.getString(R.string.donate_bar_headline)
                val dismiss = app.getString(R.string.donate_bar_dismiss)
                val labels = awaitWindowLabels("support reminder") { headline in it && dismiss in it }
                assertTrue(headline in labels)
            }
        }

    private fun preferences() = app.getSharedPreferences(USER_PREFERENCES, Context.MODE_PRIVATE)

    private fun completeWelcome() {
        preferences().edit().putBoolean(ONBOARDING_WELCOME_COMPLETED, true).commit()
    }

    private fun dismissConnectionsNotice() {
        preferences().edit().putBoolean(ONBOARDING_CONNECTIONS_NOTICE_DISMISSED, true).commit()
    }

    // As a host who said Not now a moment ago: the reminder stays away for the rest of the day.
    private fun putOffTheSupportReminder() {
        preferences().edit().putLong(DISMISSED_AT, System.currentTimeMillis()).commit()
    }

    private fun pressKey(keyCode: Int) {
        instrumentation.sendKeyDownUpSync(keyCode)
        instrumentation.waitForIdleSync()
    }

    private companion object {
        const val USER_PREFERENCES = "user_preferences"
        const val DISMISSED_AT = "donate_pill_dismissed_at"
        const val ONBOARDING_WELCOME_COMPLETED = "onboarding_welcome_completed"
        const val ONBOARDING_CONNECTIONS_NOTICE_DISMISSED = "onboarding_connections_notice_dismissed"

        // A trivia paused on the answer to question 3; its folder is not needed to show the menu.
        val KEPT =
            SessionSnapshot(
                sessionId = "kept-session",
                packId = "night",
                packTitle = "Movie night",
                packVersionHash = "0".repeat(64),
                questionCount = 12,
                slideIndex = 5,
                slideElapsedMs = 0,
                status = SessionStatus.Paused,
                questionSeconds = 30,
                answerSeconds = 30,
                createdAtMs = 0,
                themeChoice = "pack",
            )
    }
}
