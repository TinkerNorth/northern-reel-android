// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.composer

import com.tinkernorth.trivia.architecture.testing.composerTest
import com.tinkernorth.trivia.architecture.testing.fakeUpstream
import com.tinkernorth.trivia.architecture.testing.probe
import com.tinkernorth.trivia.core.slideshow.SessionSnapshot
import com.tinkernorth.trivia.core.slideshow.SessionStatus
import com.tinkernorth.trivia.source.update.UpdateNoticePhase
import com.tinkernorth.trivia.source.update.UpdateNoticeStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test

// What the main menu knows of the trivia kept for later, from its snapshot alone.
@OptIn(ExperimentalCoroutinesApi::class)
class MainMenuComposerTest {
    @Test
    fun `without a kept trivia the menu has nothing to resume`() {
        assertEquals(MainMenuState(kept = null), mainMenuStateOf(null))
    }

    @Test
    fun `a paused trivia stands on its question, counted from one, and says when the answer shows`() {
        assertEquals(
            KeptTrivia("Movie night", questionNumber = 12, questionCount = 60, onAnswer = false, progress = KeptProgress.Paused),
            mainMenuStateOf(snapshot(slideIndex = 22, SessionStatus.Paused)).kept,
        )
        assertEquals(
            KeptTrivia("Movie night", questionNumber = 12, questionCount = 60, onAnswer = true, progress = KeptProgress.Paused),
            mainMenuStateOf(snapshot(slideIndex = 23, SessionStatus.Paused)).kept,
        )
    }

    @Test
    fun `a trivia the app closed on while it played comes back paused`() {
        assertEquals(KeptProgress.Paused, mainMenuStateOf(snapshot(slideIndex = 4, SessionStatus.Playing)).kept?.progress)
    }

    @Test
    fun `a trivia still on its ready card has not started, and one past its last slide has finished`() {
        val ready = mainMenuStateOf(snapshot(slideIndex = 0, SessionStatus.Ready)).kept
        assertEquals(KeptProgress.NotStarted, ready?.progress)
        assertEquals(1, ready?.questionNumber)
        assertEquals(KeptProgress.Finished, mainMenuStateOf(snapshot(slideIndex = 119, SessionStatus.Finished)).kept?.progress)
    }

    @Test
    fun `the menu follows the session store as trivia are kept and stopped`() =
        composerTest {
            val snapshots = fakeUpstream<SessionSnapshot?>(null)
            val composer = MainMenuComposer(snapshots, backgroundScope)
            val probe = composer.probe(this)
            runCurrent()

            snapshots.value = snapshot(slideIndex = 2, SessionStatus.Paused)
            runCurrent()
            snapshots.value = snapshot(slideIndex = 3, SessionStatus.Paused)
            runCurrent()
            snapshots.value = null
            runCurrent()

            probe.assertSequence(
                MainMenuState(),
                MainMenuState(KeptTrivia("Movie night", 2, 60, onAnswer = false, progress = KeptProgress.Paused)),
                MainMenuState(KeptTrivia("Movie night", 2, 60, onAnswer = true, progress = KeptProgress.Paused)),
                MainMenuState(),
            )
        }

    @Test
    fun `a snapshot that moves only in time changes nothing the menu shows`() =
        composerTest {
            val snapshots = fakeUpstream<SessionSnapshot?>(snapshot(slideIndex = 2, SessionStatus.Paused))
            val composer = MainMenuComposer(snapshots, backgroundScope)
            val probe = composer.probe(this)
            runCurrent()

            snapshots.value = snapshot(slideIndex = 2, SessionStatus.Paused).copy(slideElapsedMs = 9_000)
            runCurrent()

            assertEquals(1, probe.sequence.size)
        }

    @Test
    fun `the support reminder's inputs join the menu as they change`() =
        composerTest {
            val dismissedAt = fakeUpstream(0L)
            val supporter = fakeUpstream(false)
            val composer = MainMenuComposer(fakeUpstream<SessionSnapshot?>(null), backgroundScope, dismissedAt, supporter)
            val probe = composer.probe(this)
            runCurrent()

            dismissedAt.value = PUT_OFF_MS
            runCurrent()
            supporter.value = true
            runCurrent()

            probe.assertSequence(
                MainMenuState(),
                MainMenuState(reminderDismissedAtMs = PUT_OFF_MS),
                MainMenuState(reminderDismissedAtMs = PUT_OFF_MS, supporter = true),
            )
        }

    @Test
    fun `the update check joins the menu as it goes`() =
        composerTest {
            val idle = UpdateNoticeStatus(phase = UpdateNoticePhase.Idle)
            val updates = fakeUpstream(idle)
            val composer = MainMenuComposer(fakeUpstream<SessionSnapshot?>(null), backgroundScope, updates = updates)
            val probe = composer.probe(this)
            runCurrent()

            val offered = UpdateNoticeStatus(phase = UpdateNoticePhase.Available, availableVersion = "1.2.0", downloadUrl = NOTES)
            updates.value = offered
            runCurrent()

            probe.assertSequence(MainMenuState(update = idle), MainMenuState(update = offered))
        }

    private companion object {
        const val PUT_OFF_MS = 1_790_000_000_000L
        const val NOTES = "https://github.com/TinkerNorth/northern-reel-android/releases/tag/1.2.0"
    }
}

private fun snapshot(
    slideIndex: Int,
    status: SessionStatus,
): SessionSnapshot =
    SessionSnapshot(
        sessionId = "session-1",
        packId = "night",
        packTitle = "Movie night",
        packVersionHash = "0".repeat(64),
        questionCount = 60,
        slideIndex = slideIndex,
        slideElapsedMs = 0,
        status = status,
        questionSeconds = 30,
        answerSeconds = 30,
        createdAtMs = 0,
        themeChoice = "pack",
    )
