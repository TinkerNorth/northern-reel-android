// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.packs

import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.ui.awaitScreen
import com.tinkernorth.trivia.ui.awaitWindowLabels
import com.tinkernorth.trivia.ui.focusWalk
import com.tinkernorth.trivia.ui.leaveTouchMode
import com.tinkernorth.trivia.ui.settings.SettingsActivity
import com.tinkernorth.trivia.ui.settings.SettingsViewModel
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

/**
 * The Compose trivia staging screen ([PackListActivity]) with the remote against a loopback server
 * on 127.0.0.1: starter + remote packs render, failed/empty catalogs keep the starter playable
 * with the untimed `No timer` / `In 30 min` controls, and D-pad focus stays inside the window.
 */
@RunWith(AndroidJUnit4::class)
class PackListFocusTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var previousServer: String? = null
    private val server = MockWebServer()

    @Before
    fun startAsARemoteUser() {
        leaveTouchMode()
    }

    @After
    fun stopServer() {
        try {
            previousServer?.let { previous -> withSettings { it.changeServer(previous) } }
        } finally {
            server.close()
        }
    }

    private fun withSettings(block: (SettingsViewModel) -> Unit) {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { block(ViewModelProvider(it)[SettingsViewModel::class.java]) }
        }
    }

    // Select the loopback through Settings so an existing ServerStore and a new process both see it.
    private fun serve(catalog: MockResponse) {
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.url.encodedPath == CATALOG_PATH) catalog else MockResponse.Builder().code(NOT_FOUND).build()
            }
        server.start(InetAddress.getByName(LOOPBACK), 0)
        withSettings { settings ->
            previousServer = settings.uiState.value.server.address
            settings.changeServer("http://$LOOPBACK:${server.port}")
        }
    }

    @Test
    fun pack_list_loads_remote_packs_and_keeps_focus_inside_the_window() {
        serve(MockResponse.Builder().body(catalogOf(PACKS)).build())

        ActivityScenario.launch(PackListActivity::class.java).use { scenario ->
            val startCta = context.getString(R.string.home_start_trivia)
            awaitWindowLabels("starter and remote packs") { startCta in it && "Pack 1" in it }
            scenario.awaitScreen("initial focus") { it.currentFocus != null }

            val walk =
                scenario.focusWalk(
                    listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT),
                ) { it.isShown }
            assertTrue(walk.all { it })
        }
    }

    @Test
    fun failed_catalog_keeps_the_starter_and_start_cta_available() {
        serve(MockResponse.Builder().code(NOT_FOUND).build())
        ActivityScenario.launch(PackListActivity::class.java).use { scenario ->
            val startCta = context.getString(R.string.home_start_trivia)
            val included = context.getString(R.string.pack_included)
            awaitWindowLabels("starter pack under failed catalog") { startCta in it && included in it }
            scenario.awaitScreen("initial focus") { it.currentFocus != null }
            val walk = scenario.focusWalk(listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP)) { it.isShown }
            assertTrue(walk.all { it })
        }
    }

    @Test
    fun empty_catalog_keeps_staging_controls_across_recreation() {
        serve(MockResponse.Builder().body(catalogOf(0)).build())
        ActivityScenario.launch(PackListActivity::class.java).use { scenario ->
            val startCta = context.getString(R.string.home_start_trivia)
            val noTimer = context.getString(R.string.setup_no_timer)
            val preset = context.getString(R.string.cinema_setup_in_30)
            awaitWindowLabels("showtime controls") { startCta in it && noTimer in it && preset in it }
            scenario.recreate()
            awaitWindowLabels("restored showtime controls") { startCta in it && noTimer in it && preset in it }
        }
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val CATALOG_PATH = "/v1/catalog.json"
        const val NOT_FOUND = 404
        const val PACKS = 5
    }
}

private fun catalogOf(packs: Int): String {
    val entries =
        (1..packs).joinToString(",") { n ->
            """{"id": "pack-$n", "title": "Pack $n", "url": "packs/pack-$n.json",""" +
                """ "description": "Questions for a movie night, number $n.", "questionCount": 12, "audience": "Ages 6 and up"}"""
        }
    return """{"schemaVersion": 1, "packs": [$entries]}"""
}
