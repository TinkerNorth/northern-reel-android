// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.end

import com.tinkernorth.trivia.core.model.AudioTrack
import com.tinkernorth.trivia.source.session.SessionPhase
import com.tinkernorth.trivia.source.session.SessionUiModel
import com.tinkernorth.trivia.ui.common.EnglishStrings
import com.tinkernorth.trivia.ui.common.UiText
import com.tinkernorth.trivia.ui.common.resolve
import com.tinkernorth.trivia.ui.player.sessionOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The end screen, read as the host reads it.
class EndUiStateTest {
    private val english = EnglishStrings()

    private fun UiText?.english(): String? = this?.resolve(english)

    private fun ended(
        credits: List<String> = CREDITS,
        music: AudioTrack? = null,
        dismissedAtMs: Long = 0,
        supporter: Boolean = false,
        nowMs: Long = NOW_MS,
    ): EndUiState {
        val session = sessionOf(credits = credits, music = music)
        return endUiStateOf(SessionUiModel(SessionPhase.Finished, session = session), dismissedAtMs, supporter, nowMs)
    }

    @Test
    fun `the end names the pack`() {
        assertEquals("That's the end of Movie night", ended().title.english())
        assertEquals(SessionPhase.Finished, ended().phase)
    }

    @Test
    fun `movie time ends the show with the credits and no support reminder`() {
        val pack = sessionOf(credits = CREDITS)
        val session = pack.copy(metadata = pack.metadata.copy(movieStartsAtMs = NOW_MS))
        val state = endUiStateOf(SessionUiModel(SessionPhase.Finished, session = session), 0, false, NOW_MS)

        assertEquals("Time for the movie", state.title.english())
        assertTrue(state.movieTime)
        assertFalse(state.supportReminder)
        assertEquals(CREDITS, state.credits)
    }

    @Test
    fun `every credit the pack lists is shown whole, in the pack's order`() {
        val long = "Photo: ".padEnd(200, 'x')
        val credits = List(50) { if (it == 7) long else "Credit ${it + 1}" }

        assertEquals(credits, ended(credits = credits).credits)
    }

    @Test
    fun `the music is credited in full, the app's own track word for word`() {
        assertEquals(
            "Music: “Sneaky Snitch” Kevin MacLeod (incompetech.com). Licensed under Creative Commons: By Attribution 4.0. " +
                "Trimmed, normalised and looped for Northern Reel.",
            ended(music = null).music.english(),
        )
        val chime = AudioTrack(id = "chime", url = "https://example.com/chime.ogg", title = "Chime", attribution = "Chime, CC0")
        assertEquals("Music: Chime, CC0", ended(music = chime).music.english())
    }

    @Test
    fun `a trivia still being read back, or gone, shows nothing yet`() {
        val reading = endUiStateOf(SessionUiModel(SessionPhase.Restoring), reminderDismissedAtMs = 0, supporter = false, nowMs = NOW_MS)

        assertEquals(SessionPhase.Restoring, reading.phase)
        assertNull(reading.title)
        assertTrue(reading.credits.isEmpty())
        assertNull(reading.music)
    }

    @Test
    fun `the support reminder follows Dish's rule on the end screen too`() {
        assertTrue(ended().supportReminder)
        assertFalse(ended(dismissedAtMs = NOW_MS - 1).supportReminder)
        assertTrue(ended(dismissedAtMs = NOW_MS - DAY_MS).supportReminder)
        assertFalse(ended(supporter = true).supportReminder)
    }

    private companion object {
        const val NOW_MS = 1_790_000_000_000L
        const val DAY_MS = 24L * 60 * 60 * 1000
        val CREDITS = listOf("Questions: the Trivia sample.", "Pictures: CC0.")
    }
}
