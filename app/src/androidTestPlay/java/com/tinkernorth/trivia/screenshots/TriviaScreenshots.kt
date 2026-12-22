// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.screenshots

import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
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
import com.tinkernorth.trivia.ui.sources.ConnectionsActivity
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Play listing screenshot harness. Runs offline against the bundled sample server in CI by default,
 * or against the live open-source `northern-reel.tinkernorth.com` catalog when `-e useLiveCatalog true` is
 * passed for release store-listing captures.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class TriviaScreenshots {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as TriviaApplication
    private val args = InstrumentationRegistry.getArguments()
    private val locale = args.getString("testLocale")
    private val useLiveCatalog = args.getString("useLiveCatalog")?.equals("true", ignoreCase = true) == true
    private val liveServer = args.getString("liveServer")?.takeIf { it.isNotBlank() } ?: LIVE_SERVER
    private val livePacks = LIVE_PACKS[Locale.forLanguageTag(locale.orEmpty()).language] ?: LIVE_PACKS.getValue("en")
    private val television =
        app.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

    @Before
    fun prepare() {
        assumeTrue("Listing captures run with a testLocale", locale != null)
        require(Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*").matches(checkNotNull(locale)))
        val form = args.getString("captureForm")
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
        if (useLiveCatalog) resetToDefaultServer()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                orient(landscape = false)
                val homeTitle = app.getString(R.string.home_trivia_title)
                val startTrivia = app.getString(R.string.home_start_trivia)
                val reminderHeadline = app.getString(R.string.donate_bar_headline)
                val connectionsNotice = app.getString(R.string.home_notice_connections_title)
                awaitWindowLabels("the Trivia-first Home screen") { labels ->
                    homeTitle in labels &&
                        startTrivia in labels &&
                        reminderHeadline !in labels &&
                        connectionsNotice !in labels &&
                        (!useLiveCatalog || (livePacks.halloweenTitle in labels && livePacks.christmasTitle in labels))
                }
                if (useLiveCatalog) SystemClock.sleep(COVER_SETTLE_MS)
                capture(if (useLiveCatalog) "01_home" else "01_main_menu")
            }
        } finally {
            if (previous == null) store.clear() else store.write(previous)
        }
    }

    @Test
    fun shot02_pack_list() {
        if (useLiveCatalog) {
            resetToDefaultServer()
            val setupIntent =
                Intent(app, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_INITIAL_SCREEN, MainActivity.SCREEN_SETUP)
            ActivityScenario.launch<MainActivity>(setupIntent).use {
                val startCta = app.getString(R.string.home_start_trivia)
                val durationLabel = app.getString(R.string.setup_duration_eyebrow)
                awaitWindowLabels("the Show Setup screen") { labels ->
                    startCta in labels &&
                        durationLabel in labels &&
                        livePacks.allTitle in labels &&
                        livePacks.halloweenTitle in labels
                }
                SystemClock.sleep(COVER_SETTLE_MS)
                capture("02_show_setup")
            }
            return
        }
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
    fun shot03_question() {
        if (useLiveCatalog) {
            captureSlide(liveServer, HALLOWEEN + livePacks.idSuffix, HALLOWEEN_QUESTION_SLIDE, "03_halloween_question")
        } else {
            captureSlide(SAMPLE_SERVER, MOVIE, 0, "03_question")
        }
    }

    @Test
    fun shot04_answer() {
        assumeTrue(television)
        if (useLiveCatalog) {
            captureSlide(liveServer, CHRISTMAS + livePacks.idSuffix, CHRISTMAS_ANSWER_SLIDE, "04_christmas_answer")
        } else {
            captureSlide(SAMPLE_SERVER, MOVIE, 1, "04_answer")
        }
    }

    @Test
    fun shot05_mystery_star() {
        assumeTrue(television)
        if (useLiveCatalog) {
            captureSlide(SAMPLE_SERVER, SPACE, ORBIT_QUESTION + 1, "05_mystery_star_reveal")
        } else {
            captureSlide(SAMPLE_SERVER, SPACE, ORBIT_QUESTION, "05_mystery_star")
        }
    }

    @Test
    fun shot06_mystery_star_reveal() {
        if (useLiveCatalog) {
            assumeTrue(television)
            captureSlide(liveServer, HALLOWEEN + livePacks.idSuffix, HALLOWEEN_TITLE_SLIDE, "06_mixed_up_title")
            return
        }
        val name = if (television) "06_mystery_star_reveal" else "04_mystery_star_reveal"
        captureSlide(SAMPLE_SERVER, SPACE, ORBIT_QUESTION + 1, name)
    }

    @Test
    fun shot07_mixed_up_title() {
        assumeTrue(television)
        if (useLiveCatalog) {
            resetToDefaultServer()
            ActivityScenario.launch(ConnectionsActivity::class.java).use {
                val title = app.getString(R.string.connections_title)
                val jellyfin = app.getString(R.string.sources_name_jellyfin)
                awaitWindowLabels("the Connections screen") { title in it && jellyfin in it }
                capture("07_connections")
            }
            return
        }
        captureSlide(SAMPLE_SERVER, MOVIE, 14, "07_mixed_up_title")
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

    private fun resetToDefaultServer() {
        ActivityScenario.launch(SettingsActivity::class.java).use { settings ->
            settings.onActivity { ViewModelProvider(it)[SettingsViewModel::class.java].useDefaultServer() }
        }
    }

    private fun captureSlide(
        server: String,
        pack: String,
        index: Int,
        name: String,
    ) {
        app.startActivity(
            Intent(app, DebugLaunchActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(DebugLaunchActivity.EXTRA_SERVER, server)
                .putExtra(DebugLaunchActivity.EXTRA_PACK, pack),
        )
        if (!television) {
            waitForPlayer()
            orient(landscape = true)
        }
        val player = waitForPlayer()
        try {
            instrumentation.runOnMainSync {
                val model = ViewModelProvider(player)[PlayerViewModel::class.java]
                val state = model.uiState.value
                if (state.overlay is PlayerOverlay.Ready) {
                    model.start()
                }
                val current =
                    model.uiState.value.slide
                        ?.let { it.index } ?: 0
                val delta = index - current
                if (delta > 0) {
                    repeat(delta) { model.next() }
                } else if (delta < 0) {
                    repeat(-delta) { model.previous() }
                }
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
        repeat(10) {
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
            SystemClock.sleep(100)
            val frame = takeScreenshot()
            val filled = frame.getPixel(bounds.left + bounds.width() * 64 / 100, bounds.centerY())
            val empty = frame.getPixel(bounds.left + bounds.width() * 72 / 100, bounds.centerY())
            if (colorNear(filled, fill) && colorNear(empty, track)) return frame
            frame.recycle()
        }
        error("Countdown did not settle at two thirds on slide $index")
    }

    private fun colorNear(
        actual: Int,
        expected: Int,
    ): Boolean =
        abs(Color.red(actual) - Color.red(expected)) <= COLOR_TOLERANCE &&
            abs(Color.green(actual) - Color.green(expected)) <= COLOR_TOLERANCE &&
            abs(Color.blue(actual) - Color.blue(expected)) <= COLOR_TOLERANCE

    private fun PlayerActivity.hasSlideArt(state: PlayerUiState): Boolean {
        if (state.overlay != PlayerOverlay.None) return false
        val background = state.slide?.background
        if (background != null && bitmaps.peek(bitmaps.request(background, PictureSlot.Background)) == null) {
            return false
        }
        if (state.look.decorations.any { bitmaps.peek(bitmaps.request(it, PictureSlot.Decoration)) == null }) {
            return false
        }
        return when (val content = state.slide?.content) {
            is SlideContent.ChoiceQuestion -> findViewById<ImageView>(R.id.pictogram)?.drawable != null
            is SlideContent.ChoiceAnswer -> findViewById<View>(R.id.recap)?.isShown == true
            is SlideContent.TitleQuestion -> findViewById<View>(R.id.tiles)?.isShown == true
            is SlideContent.StarQuestion -> {
                val mask = (content.picture as? StarPicture.Silhouette)?.mask
                mask != null && bitmaps.peek(bitmaps.request(mask, PictureSlot.Portrait)) != null
            }
            is SlideContent.StarAnswer -> {
                val file = (content.picture as? StarPicture.Cutout)?.file
                file != null && bitmaps.peek(bitmaps.request(file, PictureSlot.Portrait)) != null
            }
            else -> false
        }
    }

    private fun waitForPlayer(): PlayerActivity {
        var ready: PlayerActivity? = null
        waitFor("the prepared or playing player") {
            ready =
                ActivityLifecycleMonitorRegistry
                    .getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<PlayerActivity>()
                    .firstOrNull { activity ->
                        val state = ViewModelProvider(activity)[PlayerViewModel::class.java].uiState.value
                        state.overlay is PlayerOverlay.Ready || (state.overlay == PlayerOverlay.None && state.slide != null)
                    }
            ready != null
        }
        return checkNotNull(ready)
    }

    private fun waitFor(
        label: String,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 60_000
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
        instrumentation.waitForIdleSync()
        SystemClock.sleep(400)
        val picture = screenshot()
        try {
            val directory = File(app.filesDir, "screengrab/$language").apply { mkdirs() }
            picture.setHasAlpha(false)
            File(directory, "$name.png").outputStream().use { check(picture.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            picture.recycle()
        }
    }

    // The live catalog's packs as a language sees them: the pack list shows a language its own packs first,
    // so that language's Home names them (and a pack's id carries the language), while every other
    // language sees the English packs.
    private data class LivePacks(
        val idSuffix: String,
        val allTitle: String,
        val halloweenTitle: String,
        val christmasTitle: String,
    )

    private companion object {
        val LIVE_PACKS =
            mapOf(
                "en" to LivePacks("", "All movie trivia", "Halloween movie night", "Christmas movie night"),
                "ko" to LivePacks("-ko", "모든 영화 퀴즈", "핼러윈 무비 나이트", "크리스마스 무비 나이트"),
            )
        const val MOVIE = "sample-movie-night"
        const val SPACE = "sample-space-explorers"
        const val HALLOWEEN = "halloween-night"
        const val CHRISTMAS = "christmas-night"
        const val HALLOWEEN_QUESTION_SLIDE = 4
        const val CHRISTMAS_ANSWER_SLIDE = 5
        const val HALLOWEEN_TITLE_SLIDE = 42
        const val ORBIT_QUESTION = 12
        const val SAMPLE_SERVER = "http://127.0.0.1:18787"
        const val LIVE_SERVER = "https://northern-reel.tinkernorth.com"
        const val COVER_SETTLE_MS = 1_500L
        const val COLOR_TOLERANCE = 6
    }
}
