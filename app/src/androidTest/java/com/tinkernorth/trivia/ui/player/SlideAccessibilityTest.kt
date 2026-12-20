// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.model.Question
import com.tinkernorth.trivia.core.model.QuestionCommon
import com.tinkernorth.trivia.core.model.Round
import com.tinkernorth.trivia.core.model.RoundKey
import com.tinkernorth.trivia.core.model.TINKERNORTH_SLIDE_THEME
import com.tinkernorth.trivia.core.slideshow.SlideKind
import com.tinkernorth.trivia.databinding.ActivityPlayerBinding
import com.tinkernorth.trivia.databinding.ViewSlideArtboardBinding
import com.tinkernorth.trivia.databinding.ViewSlideBackgroundBinding
import com.tinkernorth.trivia.databinding.ViewSlideChromeBinding
import com.tinkernorth.trivia.source.media.BitmapLoader
import com.tinkernorth.trivia.source.media.TypefaceLoader
import com.tinkernorth.trivia.ui.common.UiText
import com.tinkernorth.trivia.ui.menu.MainActivity
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The real player's renderers in an attached window, read through Android's accessibility service tree. */
@RunWith(AndroidJUnit4::class)
class SlideAccessibilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val originalFlags = automation.serviceInfo.flags
    private lateinit var screen: ActivityScenario<MainActivity>
    private lateinit var binding: ActivityPlayerBinding
    private lateinit var renderer: SlideRenderer
    private var slideAccessibility: Int = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private val hudState = mutableStateOf(PlayerUiState())

    @Before
    fun openPlayerWindow() {
        // A service gets the meaningful subtree. UiAutomation's default also includes decorative views.
        automation.serviceInfo =
            automation.serviceInfo.apply {
                flags = flags and AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS.inv()
            }
        screen = ActivityScenario.launch(MainActivity::class.java)
        screen.onActivity { activity ->
            val inflater = LayoutInflater.from(artboardContextOf(activity, R.style.Theme_Trivia_Overlay))
            binding = ActivityPlayerBinding.inflate(inflater)
            activity.setContentView(binding.root)
            slideAccessibility = binding.slideCanvas.importantForAccessibility
            val layers = ViewSlideArtboardBinding.inflate(inflater, binding.slideArtboard)
            val scope = activity.lifecycleScope
            val media = SlideMedia(scope, Dispatchers.IO, BitmapLoader(activity, scope, Dispatchers.IO), TypefaceLoader())
            renderer =
                SlideRenderer(
                    binding.slideCanvas,
                    ViewSlideBackgroundBinding.bind(binding.slideArtboard),
                    layers.slideContent,
                    ViewSlideChromeBinding.bind(binding.slideArtboard),
                    media,
                ) { 0L }
            binding.cinemaHudOverlay.setContent {
                CinemaTheme {
                    PlayerCinemaHud(
                        state = hudState.value,
                        showCountdownBadge = false,
                        actions = NO_OP_HUD_ACTIONS,
                    )
                }
            }
            setOverlay(PlayerOverlay.None)
        }
    }

    @After
    fun closeWindow() {
        try {
            if (::screen.isInitialized) screen.close()
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
        }
    }

    @Test
    fun mixed_up_and_solved_titles_are_read_as_the_letters_currently_shown() {
        val scramble = SlideContent.TitleQuestion(tileWordsOf(listOf("NAMOA")), null)
        show(SlideKind.Question, RoundKey.MixedUpTitle, scramble)
        awaitLabels("NAMOA", absent = setOf("MOANA"))

        show(SlideKind.Answer, RoundKey.MixedUpTitle, SlideContent.TitleAnswer(tileWordsOf(listOf("MOANA"))))
        awaitLabels("MOANA", absent = setOf("NAMOA"))
    }

    @Test
    fun the_picture_row_and_its_rebound_text_row_each_expose_only_the_current_clue() {
        val picture = File.createTempFile("emoji-clue", ".png", instrumentation.targetContext.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.BLUE)
            picture.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            val pictures = EmojiRow.Pictures(listOf(picture), "🏎️⚡")
            show(SlideKind.Question, RoundKey.Emoji, SlideContent.EmojiQuestion(pictures))
            awaitLabels("🏎️⚡")

            show(SlideKind.Question, RoundKey.Emoji, SlideContent.EmojiQuestion(EmojiRow.Text("🌕🚀")))
            awaitLabels("🌕🚀", absent = setOf("🏎️⚡"))
        } finally {
            picture.delete()
        }
    }

    @Test
    fun the_spoken_verdict_moves_to_the_new_correct_choice_when_answer_views_are_reused() {
        val question = Question.MultipleChoice(QuestionCommon("stars"), Round.Standard, "Which star?", listOf("Vega", "Sirius"), 0)
        val colors = TINKERNORTH_SLIDE_THEME.colors
        val labels = question.options.map { text -> string(R.string.slide_correct_option, text) }
        show(SlideKind.Answer, RoundKey.Standard, choiceAnswerOf(question, colors))
        awaitLabels(labels[0], "Sirius", absent = setOf(labels[1]))

        show(SlideKind.Answer, RoundKey.Standard, choiceAnswerOf(question.copy(answer = 1), colors))
        awaitLabels("Vega", labels[1], absent = setOf(labels[0]))
    }

    @Test
    fun pause_exposes_its_controls_and_resume_restores_the_covered_slide() {
        val content = SlideContent.TrueFalseQuestion("The Moon orbits Earth.")
        val resume = string(R.string.cinema_pause_resume)
        val next = string(R.string.cinema_pause_next)
        show(SlideKind.Question, RoundKey.TrueFalse, content)
        awaitLabels(content.statement, absent = setOf(resume))

        screen.onActivity { setOverlay(PlayerOverlay.Paused("Space", UiText.Verbatim("Question 1"))) }
        awaitLabels(resume, next, absent = setOf(content.statement))

        screen.onActivity { setOverlay(PlayerOverlay.None) }
        awaitLabels(content.statement, absent = setOf(resume, next))
    }

    private fun setOverlay(overlay: PlayerOverlay) {
        hudState.value = hudState.value.copy(overlay = overlay)
        binding.slideCanvas.importantForAccessibility =
            if (overlay != PlayerOverlay.None) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else slideAccessibility
    }

    private fun show(
        kind: SlideKind,
        round: RoundKey,
        content: SlideContent,
    ) {
        screen.onActivity { renderer.render(PlayerUiState(slide = SlideModel(0, kind, round, content))) }
    }

    private fun string(
        resource: Int,
        vararg args: String,
    ): String {
        lateinit var value: String
        screen.onActivity { value = it.getString(resource, *args) }
        return value
    }

    private fun awaitLabels(
        vararg present: String,
        absent: Set<String> = emptySet(),
    ) {
        val until = SystemClock.uptimeMillis() + 5_000
        var labels: List<String>
        do {
            labels = buildList { automation.rootInActiveWindow?.let { collectLabels(it, this) } }
            if (present.all { expected -> labels.count { it == expected } == 1 } && absent.none { it in labels }) return
            SystemClock.sleep(60)
        } while (SystemClock.uptimeMillis() < until)
        fail("Expected each of ${present.toList()} once, with $absent absent. Android exposed $labels")
    }

    private fun collectLabels(
        node: AccessibilityNodeInfo,
        destination: MutableList<String>,
    ) {
        (node.contentDescription ?: node.text)?.toString()?.let(destination::add)
        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { collectLabels(it, destination) }
        }
    }

    private companion object {
        val NO_OP_HUD_ACTIONS =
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
    }
}
