// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.slideshow

import org.junit.Assert.assertEquals
import org.junit.Test

class SlideshowSettingsTest {
    @Test
    fun `the music levels are the documented volumes`() {
        assertEquals(listOf(0f, 0.35f, 0.6f, 1f), MusicLevel.entries.map(MusicLevel::volume))
    }

    @Test
    fun `a track without gain plays at the level's volume`() {
        for (level in MusicLevel.entries) assertEquals(level.name, level.volume, musicVolume(level, 0f), TOLERANCE)
    }

    @Test
    fun `a track's gain lowers the level in decibels`() {
        assertEquals(0.5012f, musicVolume(MusicLevel.High, -6f), TOLERANCE)
        assertEquals(0.06f, musicVolume(MusicLevel.Medium, -20f), TOLERANCE)
        assertEquals(0.2478f, musicVolume(MusicLevel.Low, -3f), TOLERANCE)
    }

    @Test
    fun `a gain outside -20 to 0 counts as the nearest end`() {
        assertEquals(musicVolume(MusicLevel.High, -20f), musicVolume(MusicLevel.High, -45f), TOLERANCE)
        assertEquals(MusicLevel.High.volume, musicVolume(MusicLevel.High, 6f), TOLERANCE)
    }

    @Test
    fun `off is silent whatever the track`() {
        assertEquals(0f, musicVolume(MusicLevel.Off, -3f), 0f)
    }

    @Test
    fun `the theme choices stand for the built-in themes`() {
        assertEquals(
            listOf(null, "tinkernorth", "tinkernorth-light", "cinema-midnight", "classic-starlight", "halloween"),
            SlideThemeChoice.entries.map(SlideThemeChoice::themeId),
        )
    }

    @Test
    fun `settings offer 15, 20, 30, 45 and 60 seconds per slide`() {
        assertEquals(listOf(15, 20, 30, 45, 60), SECONDS_PER_SLIDE_CHOICES)
    }

    private companion object {
        const val TOLERANCE = 0.0005f
    }
}
