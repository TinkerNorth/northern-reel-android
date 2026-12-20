// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.ui.awaitScreen
import com.tinkernorth.trivia.ui.awaitWindowLabels
import com.tinkernorth.trivia.ui.focusWalk
import com.tinkernorth.trivia.ui.leaveTouchMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Dish-style Connections screen ([ConnectionsActivity]) with the remote: every real movie
 * source row under ADD A CONNECTION and the TRIVIA SERVER row render, D-pad down walks through
 * the list without losing focus, and Back finishes cleanly.
 */
@RunWith(AndroidJUnit4::class)
class ConnectionsFocusTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @Before
    fun startAsARemoteUser() {
        leaveTouchMode()
    }

    @Test
    fun connections_lists_all_sources_and_trivia_server_walks_focus_and_finishes_on_back() {
        ActivityScenario.launch(ConnectionsActivity::class.java).use { scenario ->
            val addSection = context.getString(R.string.connections_section_add)
            val jellyfin = context.getString(R.string.sources_name_jellyfin)
            val plex = context.getString(R.string.sources_name_plex)
            val emby = context.getString(R.string.sources_name_emby)
            val kodi = context.getString(R.string.sources_name_kodi)
            val local = context.getString(R.string.sources_name_local)
            val stremio = context.getString(R.string.sources_name_stremio)
            val triviaSection = context.getString(R.string.connections_section_trivia)

            awaitWindowLabels("connections initial rows") {
                addSection in it && jellyfin in it && plex in it && emby in it
            }
            scenario.awaitScreen("initial focus") { it.currentFocus != null }

            val walk = scenario.focusWalk(List(LIST_STEPS) { KeyEvent.KEYCODE_DPAD_DOWN }) { it.isShown }
            assertTrue(walk.all { it })

            val labels =
                awaitWindowLabels("lower connections rows and trivia server") {
                    kodi in it && local in it && stremio in it && triviaSection in it
                }
            assertTrue(triviaSection in labels)

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            instrumentation.waitForIdleSync()

            val deadline = SystemClock.uptimeMillis() + FINISH_AWAIT_MS
            while (scenario.state != Lifecycle.State.DESTROYED && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(POLL_MS)
            }
            assertEquals(Lifecycle.State.DESTROYED, scenario.state)
        }
    }

    private companion object {
        const val LIST_STEPS = 6
        const val FINISH_AWAIT_MS = 10_000L
        const val POLL_MS = 50L
    }
}
