// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.screenshots

import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import androidx.core.content.edit
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.TriviaApplication
import com.tinkernorth.trivia.core.session.PictureSlot
import com.tinkernorth.trivia.core.slideshow.SlideKind
import com.tinkernorth.trivia.debug.DebugLaunchActivity
import com.tinkernorth.trivia.ui.awaitWindowLabels
import com.tinkernorth.trivia.ui.menu.MainActivity
import com.tinkernorth.trivia.ui.packs.PackListActivity
import com.tinkernorth.trivia.ui.player.CountdownBarView
import com.tinkernorth.trivia.ui.player.PlayerActivity
import com.tinkernorth.trivia.ui.player.PlayerOverlay
import com.tinkernorth.trivia.ui.player.PlayerUiState
import com.tinkernorth.trivia.ui.player.PlayerViewModel
import com.tinkernorth.trivia.ui.player.SlideContent
import com.tinkernorth.trivia.ui.player.StarPicture
import com.tinkernorth.trivia.ui.settings.SettingsActivity
import com.tinkernorth.trivia.ui.settings.SettingsViewModel
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.Locale

/** The Play listing shows the app's own menus and slides from the public sample packs. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class TriviaScreenshots {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as TriviaApplication
    private val locale = InstrumentationRegistry.getArguments().getString("testLocale")
    private val television =
        app.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

    @Before
    fun prepare() {
        assumeTrue("Listing captures run with a testLocale", locale != null)
        require(Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*").matches(checkNotNull(locale)))
        val form = InstrumentationRegistry.getArguments().getString("captureForm")
        check(form == if (television) "tv" else "phone") { "Display mode does not match the requested form factor" }
        app.getSharedPreferences("user_preferences", Context.MODE_PRIVATE).edit(commit = true) {
            putLong("donate_pill_dismissed_at", System.currentTimeMillis())
            putBoolean("onboarding_welcome_completed", true)
            putBoolean("onboarding_connections_notice_dismissed", true)
        }
        instrumentation.setInTouchMode(!television)
    }

    @After
    fun releaseRotation() {
        if (locale != null && !television) instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    @Test
    fun shot01_main_menu() {
        val store = app.sessionStore.get()
        val previous = store.state.value
        store.clear()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                orient(landscape = false)
                val homeTitle = app.getString(R.string.home_trivia_title)
                val startTrivia = app.getString(R.string.home_start_trivia)
                val reminderHeadline = app.getString(R.string.donate_bar_headline)
                val connectionsNotice = app.getString(R.string.home_notice_connections_title)
                awaitWindowLabels("the Trivia-first Home screen") {
                    homeTitle in it && startTrivia in it && reminderHeadline !in it && connectionsNotice !in it
                }
                capture("01_main_menu")
            }
        } finally {
            if (previous == null) store.clear() else store.write(previous)
        }
    }

    @Test
    fun shot02_pack_list() {
        ActivityScenario.launch(SettingsActivity::class.java).use { settings ->
            settings.onActivity { ViewModelProvider(it)[SettingsViewModel::class.java].changeServer(SAMPLE_SERVER) }
        }
        ActivityScenario.launch(PackListActivity::class.java).use {
            orient(landscape = false)
            val startCta = app.getString(R.string.home_start_trivia)
            val included = app.getString(R.string.pack_included)
            awaitWindowLabels("the included pack and staging screen") { startCta in it && included in it }
            capture("02_pack_list")
        }
    }

    @Test
    fun shot03_question() = captureSlide(MOVIE, 0, "03_question")

    @Test
    fun shot04_answer() {
        assumeTrue(television)
        captureSlide(MOVIE, 1, "04_answer")
    }

    @Test
    fun shot05_mystery_star() {
        assumeTrue(television)
        captureSlide(SPACE, ORBIT_QUESTION, "05_mystery_star")
    }

    @Test
    fun shot06_mystery_star_reveal() {
        val name = if (television) "06_mystery_star_reveal" else "04_mystery_star_reveal"
        captureSlide(SPACE, ORBIT_QUESTION + 1, name)
    }

    @Test
    fun shot07_mixed_up_title() {
        assumeTrue(television)
        captureSlide(MOVIE, 14, "07_mixed_up_title")
    }

    @Test
    fun shot08_settings() {
        assumeTrue(television)
        ActivityScenario.launch(SettingsActivity::class.java).use { screen ->
            screen.onActivity { ViewModelProvider(it)[SettingsViewModel::class.java].useDefaultServer() }
            val settingsTitle = app.getString(R.string.settings_cat_connections)
            awaitWindowLabels("the settings screen") { settingsTitle in it }
            capture("08_settings")
        }
    }

    private fun captureSlide(
        pack: String,
        index: Int,
        name: String,
    ) {
        app.startActivity(
            Intent(app, DebugLaunchActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(DebugLaunchActivity.EXTRA_SERVER, SAMPLE_SERVER)
                .putExtra(DebugLaunchActivity.EXTRA_PACK, pack),
        )
        if (!television) {
            waitForPlayer()
            orient(landscape = true)
        }
        // Rotating can recreate the activity. Drive the ready card in the current window.
        val player = waitForPlayer()
        try {
            instrumentation.runOnMainSync {
                val model = ViewModelProvider(player)[PlayerViewModel::class.java]
                model.start()
                repeat(index) { model.next() }
            }
            waitFor("slide $index and its pictures") {
                val state = ViewModelProvider(player)[PlayerViewModel::class.java].uiState.value
                if (state.slide?.index != index) return@waitFor false
                if (pack == SPACE) {
                    check(isOrbit(state.slide.content)) { "The store mystery star must be Orbit" }
                }
                player.hasSlideArt(state)
            }
            capture(name) { player.captureTimedSlide(index) }
        } finally {
            instrumentation.runOnMainSync { player.finish() }
        }
    }

    private fun isOrbit(content: SlideContent?): Boolean =
        when (content) {
            is SlideContent.StarQuestion -> (content.picture as? StarPicture.Silhouette)?.mask?.name == "star-orbit.mask.png"
            is SlideContent.StarAnswer -> content.name == "Orbit"
            else -> false
        }

    private fun PlayerActivity.captureTimedSlide(index: Int): Bitmap {
        val bar = findViewById<CountdownBarView>(R.id.countdownBar)
        val bounds = Rect()
        var fill = 0
        var track = 0
        repeat(8) {
            instrumentation.runOnMainSync {
                val state = ViewModelProvider(this)[PlayerViewModel::class.java].uiState.value
                val slide = checkNotNull(state.slide)
                check(slide.index == index)
                val colors = state.look.theme.colors
                fill = if (slide.kind == SlideKind.Question) colors.timerQuestion else colors.timerAnswer
                track = colors.timerTrack
                val countdown = checkNotNull(state.countdown)
                val fixedTime = checkNotNull(countdown.runningSinceMs) + countdown.slides[index].durationMs / 3
                bar.setCountdown(countdown) { fixedTime }
                check(bar.getGlobalVisibleRect(bounds))
            }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(80)
            val frame = takeScreenshot()
            // A late picture or font can repaint the bar with the live clock. Check the actual display.
            val filled = frame.getPixel(bounds.left + bounds.width() * 64 / 100, bounds.centerY())
            val empty = frame.getPixel(bounds.left + bounds.width() * 72 / 100, bounds.centerY())
            if (filled == fill && empty == track) return frame
            frame.recycle()
        }
        error("Countdown did not settle at two thirds on slide $index")
    }

    private fun PlayerActivity.hasSlideArt(state: PlayerUiState): Boolean {
        if (state.overlay != PlayerOverlay.None) return false
        return when (val content = state.slide?.content) {
            is SlideContent.ChoiceQuestion -> findViewById<ImageView>(R.id.pictogram)?.drawable != null
            is SlideContent.ChoiceAnswer -> findViewById<View>(R.id.recap)?.isShown == true
            is SlideContent.TitleQuestion -> findViewById<View>(R.id.tiles)?.isShown == true
            is SlideContent.StarQuestion ->
                (content.picture as? StarPicture.Silhouette)?.mask?.let { bitmaps.peek(bitmaps.request(it, PictureSlot.Portrait)) } !=
                    null
            is SlideContent.StarAnswer ->
                (content.picture as? StarPicture.Cutout)?.file?.let { bitmaps.peek(bitmaps.request(it, PictureSlot.Portrait)) } !=
                    null
            else -> false
        }
    }

    private fun waitForPlayer(): PlayerActivity {
        var ready: PlayerActivity? = null
        waitFor("the ready card") {
            ready =
                ActivityLifecycleMonitorRegistry
                    .getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<PlayerActivity>()
                    .firstOrNull { activity ->
                        ViewModelProvider(activity)[PlayerViewModel::class.java].uiState.value.overlay is PlayerOverlay.Ready
                    }
            ready != null
        }
        return checkNotNull(ready)
    }

    private fun waitFor(
        label: String,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            var satisfied = false
            instrumentation.runOnMainSync { satisfied = condition() }
            if (satisfied) return
            SystemClock.sleep(50)
        }
        error("Timed out waiting for $label")
    }

    private fun orient(landscape: Boolean) {
        if (television) return
        val rotation = if (landscape) UiAutomation.ROTATION_FREEZE_90 else UiAutomation.ROTATION_FREEZE_0
        check(instrumentation.uiAutomation.setRotation(rotation))
        val expected = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        waitFor("the resumed window's orientation") {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).any {
                val window = it.window.decorView
                it.resources.configuration.orientation == expected &&
                    window.width > 0 &&
                    window.height > 0 &&
                    (window.width > window.height) == landscape
            }
        }
    }

    private fun takeScreenshot(): Bitmap {
        val frame = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        if (frame.config != Bitmap.Config.HARDWARE) return frame
        return frame.copy(Bitmap.Config.ARGB_8888, false).also { frame.recycle() }
    }

    private fun capture(
        name: String,
        screenshot: () -> Bitmap = ::takeScreenshot,
    ) {
        val language = checkNotNull(locale)
        val requested = Locale.forLanguageTag(language)
        val active = app.resources.configuration.locales[0]
        check(active.language == requested.language && (requested.country.isEmpty() || active.country == requested.country)) {
            "App locale $active differs from $language"
        }
        // The view has its data. Give the window transition and the rendered frames time to reach the display.
        instrumentation.waitForIdleSync()
        SystemClock.sleep(350)
        val picture = screenshot()
        try {
            val directory = File(app.filesDir, "screengrab/$language").apply { mkdirs() }
            picture.setHasAlpha(false)
            File(directory, "$name.png").outputStream().use { check(picture.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            picture.recycle()
        }
    }

    private companion object {
        const val MOVIE = "sample-movie-night"
        const val SPACE = "sample-space-explorers"
        const val ORBIT_QUESTION = 12
        const val SAMPLE_SERVER = "http://127.0.0.1:18787"
    }
}
