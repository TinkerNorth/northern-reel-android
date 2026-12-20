// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import com.tinkernorth.trivia.core.model.AudioTrack
import com.tinkernorth.trivia.core.model.RejectReason
import com.tinkernorth.trivia.core.model.RoundKey
import com.tinkernorth.trivia.core.session.DegradeReport
import com.tinkernorth.trivia.core.slideshow.SlideKind
import com.tinkernorth.trivia.source.session.PreparationFailure
import com.tinkernorth.trivia.source.session.PreparationProgress
import com.tinkernorth.trivia.source.session.PreparationStage
import com.tinkernorth.trivia.ui.common.EnglishStrings
import com.tinkernorth.trivia.ui.common.UiText
import com.tinkernorth.trivia.ui.common.resolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerCopyTest {
    private val english = EnglishStrings()

    private fun UiText?.english(): String? = this?.resolve(english)

    // ── The pause overlay ───────────────────────────────────────────────────

    @Test
    fun `a paused question slide says which question and how long the show has left`() {
        assertEquals(
            "Question 12 of 60 · About 38 minutes left",
            pauseStatusOf(12, 60, SlideKind.Question, remainingMs = 38 * MINUTE).english(),
        )
    }

    @Test
    fun `a paused answer slide says so after the question number`() {
        assertEquals(
            "Question 12 of 60 · Answer · About 38 minutes left",
            pauseStatusOf(12, 60, SlideKind.Answer, remainingMs = 38 * MINUTE).english(),
        )
    }

    @Test
    fun `the time left rounds to the nearest minute and counts one minute as one`() {
        assertEquals("Question 1 of 2 · About 1 minute left", pauseStatusOf(1, 2, SlideKind.Question, remainingMs = 80_000).english())
        assertEquals("Question 1 of 2 · About 2 minutes left", pauseStatusOf(1, 2, SlideKind.Question, remainingMs = 90_000).english())
        assertEquals("Question 1 of 2 · About 1 minute left", pauseStatusOf(1, 2, SlideKind.Question, remainingMs = 1_000).english())
    }

    @Test
    fun `with no time left the line ends at the position`() {
        assertEquals("Question 60 of 60 · Answer", pauseStatusOf(60, 60, SlideKind.Answer, remainingMs = 0).english())
    }

    // ── The ready card ──────────────────────────────────────────────────────

    @Test
    fun `the ready card names the pack, its questions and about how long it runs`() {
        assertEquals(
            "Sample: movie night · 11 questions · About 11 minutes",
            readySummaryOf("Sample: movie night", questionCount = 11, totalMs = 11 * MINUTE).english(),
        )
        assertEquals("Quick · 1 question · About 1 minute", readySummaryOf("Quick", questionCount = 1, totalMs = MINUTE).english())
    }

    @Test
    fun `a whole pack is just ready`() {
        assertEquals("Ready.", readyLineOf(DegradeReport()).english())
        assertEquals("Ready.", readyLineOf(DegradeReport(emojiWithoutGlyphs = 2)).english())
        assertEquals("Ready.", readyLineOf(DegradeReport(portraitsNotCutOut = 1)).english())
    }

    @Test
    fun `the ready line reads as the server checker prints it for the sample pack`() {
        assertEquals(
            "Ready. 1 question needs a newer version of Northern Reel and 1 picture could not be downloaded.",
            readyLineOf(DegradeReport(unknownTypeQuestions = 1, failedPictures = 1)).english(),
        )
    }

    @Test
    fun `three or more parts take commas and a final and, in the contract's order`() {
        assertEquals(
            "Ready. 3 questions need a newer version of Northern Reel, 2 questions could not be read," +
                " and 1 picture could not be downloaded.",
            readyLineOf(DegradeReport(unknownTypeQuestions = 3, unreadableQuestions = 2, failedPictures = 1)).english(),
        )
        assertEquals(
            "Ready. 1 question needs a newer version of Northern Reel, 1 question could not be read," +
                " 4 pictures could not be downloaded," +
                " the music could not be downloaded, and the theme's fonts could not be loaded.",
            readyLineOf(
                DegradeReport(
                    unknownTypeQuestions = 1,
                    unreadableQuestions = 1,
                    failedPictures = 4,
                    musicFailed = true,
                    fontsFailed = true,
                ),
            ).english(),
        )
    }

    @Test
    fun `a part that opens the sentence starts with a capital`() {
        assertEquals("Ready. The music could not be downloaded.", readyLineOf(DegradeReport(musicFailed = true)).english())
        assertEquals(
            "Ready. The music could not be downloaded and the theme's fonts could not be loaded.",
            readyLineOf(DegradeReport(musicFailed = true, fontsFailed = true)).english(),
        )
    }

    // ── The prepare overlay ─────────────────────────────────────────────────

    @Test
    fun `the prepare overlay says what the preparation is doing`() {
        val steps =
            mapOf(
                PreparationStage.Idle to "Reading the pack…",
                PreparationStage.FetchingPack to "Reading the pack…",
                PreparationStage.Downloading to "Downloading pictures and music…",
                PreparationStage.CuttingOut to "Cutting out the mystery stars…",
                PreparationStage.Finishing to "Almost ready…",
                PreparationStage.Done to "Almost ready…",
            )
        for ((stage, words) in steps) {
            assertEquals(stage.name, words, preparingStepOf(PreparationProgress(stage)).english())
        }
    }

    @Test
    fun `the prepare overlay counts files only while a step counts them`() {
        assertEquals("12 of 40", preparingCountOf(PreparationProgress(PreparationStage.Downloading, done = 12, total = 40)).english())
        assertEquals("0 of 3", preparingCountOf(PreparationProgress(PreparationStage.CuttingOut, done = 0, total = 3)).english())
        assertNull(preparingCountOf(PreparationProgress(PreparationStage.FetchingPack)))
    }

    // ── The failure card ────────────────────────────────────────────────────

    @Test
    fun `every failure has words of its own`() {
        val messages = FAILURES.map { failureMessageOf(it).english() }
        assertEquals(messages.toString(), FAILURES.size, messages.toSet().size)
        assertTrue(messages.all { !it.isNullOrBlank() })
    }

    @Test
    fun `a pack too big for the device says how much room it needs`() {
        assertEquals(
            "This pack needs up to 300 MB of free space. Make some room, then try again.",
            failureMessageOf(PreparationFailure.NotEnoughSpace(300_000_000)).english(),
        )
    }

    @Test
    fun `an unreadable pack says why when the reason helps the host`() {
        assertEquals("This pack is too large to read.", failureMessageOf(PreparationFailure.Unreadable(RejectReason.TooLarge)).english())
        assertEquals(
            "This pack has no questions this version of Northern Reel can play.",
            failureMessageOf(PreparationFailure.Unreadable(RejectReason.NoValidQuestions)).english(),
        )
        assertEquals("This pack couldn't be read.", failureMessageOf(PreparationFailure.Unreadable(RejectReason.NotJson)).english())
    }

    @Test
    fun `retry is offered when the same request can still start the show`() {
        assertFalse(canRetry(PreparationFailure.MovieStarted))
        assertFalse(canRetry(PreparationFailure.NeedsNewerApp))
        val permanent = setOf(PreparationFailure.MovieStarted, PreparationFailure.NeedsNewerApp)
        assertTrue(FAILURES.filterNot { it in permanent }.all(::canRetry))
    }

    // ── Credits ─────────────────────────────────────────────────────────────

    @Test
    fun `the bundled track is credited as its licence asks`() {
        assertEquals(
            "Music: “Sneaky Snitch” Kevin MacLeod (incompetech.com). Licensed under Creative Commons: By Attribution 4.0." +
                " Trimmed, normalised and looped for Northern Reel.",
            musicCreditOf(null).english(),
        )
    }

    @Test
    fun `a pack's own track is credited by its attribution, else its title`() {
        val chime = AudioTrack(id = "chime", url = "https://example.com/chime.ogg", title = "Chime", attribution = "Chime, CC0")
        assertEquals("Music: Chime, CC0", musicCreditOf(chime).english())
        assertEquals("Music: Chime", musicCreditOf(chime.copy(attribution = null)).english())
        assertNull(musicCreditOf(chime.copy(attribution = null, title = null)))
    }

    // ── Chips ───────────────────────────────────────────────────────────────

    @Test
    fun `every round has a chip label of its own`() {
        val labels = RoundKey.entries.map { UiText.Res(roundLabelOf(it)).english() }
        assertEquals(RoundKey.entries.size, labels.toSet().size)
        assertEquals("TRUE OR FALSE", UiText.Res(roundLabelOf(RoundKey.TrueFalse)).english())
    }

    private companion object {
        const val MINUTE = 60_000L

        val FAILURES =
            listOf(
                PreparationFailure.MovieStarted,
                PreparationFailure.AccessRefused,
                PreparationFailure.Unreachable,
                PreparationFailure.InsecureConnection,
                PreparationFailure.NeedsNewerApp,
                PreparationFailure.Unreadable(RejectReason.TooLarge),
                PreparationFailure.Unreadable(RejectReason.NoValidQuestions),
                PreparationFailure.Unreadable(RejectReason.MissingQuestions),
                PreparationFailure.LocalNetworkPermissionNeeded,
                PreparationFailure.NotEnoughSpace(300_000_000),
                PreparationFailure.UnexpectedResponse,
                PreparationFailure.StorageFailed,
            )
    }
}
