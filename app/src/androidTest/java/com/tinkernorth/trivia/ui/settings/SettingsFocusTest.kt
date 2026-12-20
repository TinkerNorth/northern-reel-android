// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.settings

import android.content.Context
import android.view.KeyEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.ui.awaitScreen
import com.tinkernorth.trivia.ui.awaitWindowLabels
import com.tinkernorth.trivia.ui.focusWalk
import com.tinkernorth.trivia.ui.leaveTouchMode
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Unified Compose Settings with the remote: the category rail renders Connections, Playback,
 * Pre-show, Display and 4K, Setup and help, and About; walking down the rail keeps focus inside
 * the window; and Connections surfaces both Movie connections and Trivia server controls.
 */
@RunWith(AndroidJUnit4::class)
class SettingsFocusTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun startAsARemoteUser() {
        leaveTouchMode()
    }

    @Test
    fun settings_show_category_rail_and_walk_down_without_dropping_focus() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            val connections = context.getString(R.string.settings_cat_connections)
            val playback = context.getString(R.string.cinema_settings_cat_playback)
            val preShow = context.getString(R.string.settings_cat_preshow)
            val display = context.getString(R.string.cinema_settings_cat_display)
            val setupHelp = context.getString(R.string.settings_cat_setup_help)
            val about = context.getString(R.string.cinema_settings_cat_about)

            awaitWindowLabels("unified settings categories") {
                connections in it &&
                    playback in it &&
                    preShow in it &&
                    display in it &&
                    setupHelp in it &&
                    about in it
            }
            scenario.awaitScreen("initial focus") { it.currentFocus != null }

            val walk = scenario.focusWalk(List(RAIL_STEPS) { KeyEvent.KEYCODE_DPAD_DOWN }) { it.isShown }
            assertTrue(walk.all { it })
        }
    }

    @Test
    fun connections_category_reveals_movie_connections_and_trivia_server_controls() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            val manageConnections = context.getString(R.string.settings_manage_connections)
            val changeServer = context.getString(R.string.settings_change_server)

            awaitWindowLabels("connections pane movie CTA") { manageConnections in it }
            scenario.awaitScreen("initial focus") { it.currentFocus != null }

            // Move into the Connections detail column and walk past Auto-play + the two-row
            // Local video player chip strip to bring the Trivia server card into view.
            val walk =
                scenario.focusWalk(
                    listOf(
                        KeyEvent.KEYCODE_DPAD_RIGHT,
                        KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_DPAD_DOWN,
                    ),
                ) { it.isShown }
            assertTrue(walk.all { it })

            val labels = awaitWindowLabels("connections trivia server controls") { changeServer in it }
            assertTrue(changeServer in labels)
        }
    }

    private companion object {
        const val RAIL_STEPS = 5
    }
}
