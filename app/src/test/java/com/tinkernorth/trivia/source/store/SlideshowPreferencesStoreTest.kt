// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.store

import com.tinkernorth.trivia.core.slideshow.EndBehaviour
import com.tinkernorth.trivia.core.slideshow.MusicLevel
import com.tinkernorth.trivia.core.slideshow.SECONDS_PER_SLIDE_CHOICES
import com.tinkernorth.trivia.core.slideshow.SlideThemeChoice
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class SlideshowPreferencesStoreTest {
    @Test
    fun `a fresh install plays medium music for each pack's own seconds, ends on the end screen and uses the pack's theme`() {
        val (context, _) = mapBackedPrefs()

        val preferences = SlideshowPreferencesStore(context).state.value

        assertEquals(SlideshowPreferences(MusicLevel.Medium, null, EndBehaviour.ShowEnd, SlideThemeChoice.PackDefault), preferences)
        verifyOnlyPrefsFile(context, USER_PREFERENCES_FILE)
    }

    @Test
    fun `every choice is published, saved and read back after a restart`() {
        val (context, _) = mapBackedPrefs()
        val store = SlideshowPreferencesStore(context)
        val chosen = SlideshowPreferences(MusicLevel.Low, 45, EndBehaviour.StartOver, SlideThemeChoice.TinkerNorthLight)

        store.setMusicLevel(chosen.musicLevel)
        store.setSecondsPerSlide(chosen.secondsPerSlide)
        store.setEndBehaviour(chosen.endBehaviour)
        store.setSlideTheme(chosen.slideTheme)

        assertEquals(chosen, store.state.value)
        assertEquals(chosen, SlideshowPreferencesStore(context).state.value)
    }

    @Test
    fun `the stored values are fixed strings and numbers`() {
        val (context, backing) = mapBackedPrefs()
        val store = SlideshowPreferencesStore(context)

        store.setMusicLevel(MusicLevel.High)
        store.setSecondsPerSlide(20)
        store.setEndBehaviour(EndBehaviour.StartOver)
        store.setSlideTheme(SlideThemeChoice.TinkerNorthDark)

        val expected =
            mapOf(
                "slideshow_music_level" to "high",
                "slideshow_seconds_per_slide" to 20,
                "slideshow_end_behaviour" to "start_over",
                "slideshow_slide_theme" to "tinkernorth",
            )
        assertEquals(expected, backing.toMap())
    }

    @Test
    fun `each level, ending and theme has its own stored value`() {
        assertEquals(listOf("off", "low", "medium", "high"), MusicLevel.entries.map { it.toStorageValue() })
        assertEquals(listOf("show_end", "start_over"), EndBehaviour.entries.map { it.toStorageValue() })
        assertEquals(
            listOf("pack", "tinkernorth", "tinkernorth-light", "cinema-midnight", "classic-starlight", "halloween"),
            SlideThemeChoice.entries.map { it.storageValue },
        )
        for (level in MusicLevel.entries) assertEquals(level, musicLevelFromStorage(level.toStorageValue()))
        for (ending in EndBehaviour.entries) assertEquals(ending, endBehaviourFromStorage(ending.toStorageValue()))
        for (theme in SlideThemeChoice.entries) assertEquals(theme, slideThemeFromStorage(theme.storageValue))
    }

    @Test
    fun `going back to each pack's own seconds removes the stored number`() {
        val (context, backing) = mapBackedPrefs()
        val store = SlideshowPreferencesStore(context)
        store.setSecondsPerSlide(60)

        store.setSecondsPerSlide(null)

        assertEquals(null, store.state.value.secondsPerSlide)
        assertFalse(backing.containsKey(SlideshowPreferencesStore.KEY_SECONDS_PER_SLIDE))
    }

    @Test
    fun `only the offered seconds can be chosen`() {
        val (context, _) = mapBackedPrefs()
        val store = SlideshowPreferencesStore(context)

        for (seconds in listOf(5, 25, 300)) {
            assertThrows("$seconds", IllegalArgumentException::class.java) { store.setSecondsPerSlide(seconds) }
        }
        for (seconds in SECONDS_PER_SLIDE_CHOICES) store.setSecondsPerSlide(seconds)
    }

    @Test
    fun `values this build does not know read as each choice's default`() {
        val unknown =
            mutableMapOf<String, Any?>(
                SlideshowPreferencesStore.KEY_MUSIC_LEVEL to "loud",
                SlideshowPreferencesStore.KEY_SECONDS_PER_SLIDE to 25,
                SlideshowPreferencesStore.KEY_END_BEHAVIOUR to "rewind",
                SlideshowPreferencesStore.KEY_SLIDE_THEME to "retro-neon",
            )
        val (context, _) = mapBackedPrefs(unknown)

        assertEquals(SlideshowPreferences(), SlideshowPreferencesStore(context).state.value)
    }

    @Test
    fun `values of another type read as each choice's default`() {
        val damaged =
            mutableMapOf<String, Any?>(
                SlideshowPreferencesStore.KEY_MUSIC_LEVEL to 3,
                SlideshowPreferencesStore.KEY_SECONDS_PER_SLIDE to "45",
                SlideshowPreferencesStore.KEY_END_BEHAVIOUR to true,
                SlideshowPreferencesStore.KEY_SLIDE_THEME to 1L,
                SlideshowPreferencesStore.KEY_SHOW_COUNTDOWN_BADGE to "yes",
                SlideshowPreferencesStore.KEY_TRANSITION_ENABLED to 0,
                SlideshowPreferencesStore.KEY_VOICE_ANNOUNCEMENT_ENABLED to "no",
                SlideshowPreferencesStore.KEY_CHIMES_ENABLED to 1L,
                SlideshowPreferencesStore.KEY_PREFER_HIGHEST_RESOLUTION to "4k",
                SlideshowPreferencesStore.KEY_WIDE_COLOR_GAMUT_ENABLED to 2,
                SlideshowPreferencesStore.KEY_JELLYFIN_REMOTE_AUTO_PLAY to "auto",
            )
        val (context, _) = mapBackedPrefs(damaged)

        assertEquals(SlideshowPreferences(), SlideshowPreferencesStore(context).state.value)
    }

    @Test
    fun `movie night and 4k display preferences persist and restore across restarts`() {
        val (context, _) = mapBackedPrefs()
        val store = SlideshowPreferencesStore(context)

        store.setShowCountdownBadge(false)
        store.setTransitionEnabled(false)
        store.setVoiceAnnouncementEnabled(false)
        store.setChimesEnabled(false)
        store.setPreferHighestResolution(false)
        store.setWideColorGamutEnabled(false)
        store.setJellyfinRemoteAutoPlay(false)

        val expected =
            SlideshowPreferences(
                showCountdownBadge = false,
                transitionEnabled = false,
                voiceAnnouncementEnabled = false,
                chimesEnabled = false,
                preferHighestResolution = false,
                wideColorGamutEnabled = false,
                jellyfinRemoteAutoPlay = false,
            )
        assertEquals(expected, store.state.value)
        assertEquals(expected, SlideshowPreferencesStore(context).state.value)
    }

    @Test
    fun `local player target persists under slideshow_local_player_target and defaults safely on unknown or damaged values`() {
        val (context, backing) = mapBackedPrefs()
        val store = SlideshowPreferencesStore(context)

        assertEquals(LocalPlayerTarget.BUILT_IN, store.state.value.localPlayerTarget)
        for (target in LocalPlayerTarget.entries) {
            store.setLocalPlayerTarget(target)
            assertEquals(target, store.state.value.localPlayerTarget)
            assertEquals(target.storageKey, backing[SlideshowPreferencesStore.KEY_LOCAL_PLAYER_TARGET])
            assertEquals(target, SlideshowPreferencesStore(context).state.value.localPlayerTarget)
        }

        val (unknownContext, _) =
            mapBackedPrefs(mutableMapOf(SlideshowPreferencesStore.KEY_LOCAL_PLAYER_TARGET to "future_player"))
        assertEquals(LocalPlayerTarget.BUILT_IN, SlideshowPreferencesStore(unknownContext).state.value.localPlayerTarget)

        val (damagedContext, _) =
            mapBackedPrefs(mutableMapOf(SlideshowPreferencesStore.KEY_LOCAL_PLAYER_TARGET to 123))
        assertEquals(LocalPlayerTarget.BUILT_IN, SlideshowPreferencesStore(damagedContext).state.value.localPlayerTarget)
    }
}
