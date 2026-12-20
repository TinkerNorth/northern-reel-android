// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.session

import com.tinkernorth.trivia.core.model.SlideTheme
import com.tinkernorth.trivia.core.model.TINKERNORTH_SLIDE_THEME
import com.tinkernorth.trivia.core.slideshow.SlideThemeChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ThemeAndMusicTest {
    private val catalogThemes = mapOf("pumpkin" to themeNamed("pumpkin"), "space" to themeNamed("space"))
    private val catalogTracks = mapOf("chime" to track("chime"), "drums" to track("drums"))
    private val defined = catalog(themes = catalogThemes, audio = catalogTracks, defaultTheme = "space", defaultAudio = "drums")

    // ── The pack's theme ────────────────────────────────────────────────────

    @Test
    fun `the pack's theme wins over its entry's and the catalog default`() {
        assertEquals("pumpkin", packThemeId(pack(theme = "pumpkin"), entry(theme = "space"), defined))
    }

    @Test
    fun `without one of its own the pack takes its entry's, then the catalog default`() {
        assertEquals("pumpkin", packThemeId(pack(), entry(theme = "pumpkin"), defined))
        assertEquals("space", packThemeId(pack(), entry(), defined))
    }

    @Test
    fun `with nothing named the pack plays in tinkernorth`() {
        assertEquals("tinkernorth", packThemeId(pack(), entry(), catalog()))
    }

    @Test
    fun `an id that is neither defined nor built in is passed over`() {
        assertEquals("space", packThemeId(pack(theme = "retro-arcade"), entry(theme = "missing"), defined))
        assertEquals("tinkernorth", packThemeId(pack(theme = "retro-arcade"), entry(), catalog(defaultTheme = "gone")))
    }

    @Test
    fun `a built-in id counts without a definition`() {
        assertEquals("tinkernorth-light", packThemeId(pack(theme = "tinkernorth-light"), entry(theme = "pumpkin"), defined))
        assertEquals("cinema-midnight", packThemeId(pack(theme = "cinema-midnight"), entry(theme = "pumpkin"), defined))
        assertEquals("classic-starlight", packThemeId(pack(theme = "classic-starlight"), entry(theme = "pumpkin"), defined))
        assertEquals("halloween", packThemeId(pack(theme = "halloween"), entry(theme = "pumpkin"), defined))
    }

    @Test
    fun `the catalog's definition is used before the built-in theme`() {
        val ownDark = themeNamed("tinkernorth").copy(glowAlpha = 0.5f)
        val withOwnDark = catalog(themes = mapOf("tinkernorth" to ownDark))

        assertSame(ownDark, packThemeFor(pack(theme = "tinkernorth"), entry(), withOwnDark, ::builtIn))
        assertSame(LIGHT, packThemeFor(pack(theme = "tinkernorth-light"), entry(), withOwnDark, ::builtIn))
        assertSame(catalogThemes["space"], packThemeFor(pack(), entry(), defined, ::builtIn))
    }

    @Test
    fun `a built-in theme that cannot be read falls back to the defaults`() {
        assertEquals(TINKERNORTH_SLIDE_THEME, packThemeFor(pack(), entry(), catalog()) { null })
    }

    // ── The host's choice ───────────────────────────────────────────────────

    @Test
    fun `the host's choice of an app theme wins over the pack's`() {
        val packTheme = catalogThemes.getValue("pumpkin")

        assertSame(packTheme, effectiveTheme(SlideThemeChoice.PackDefault, packTheme, ::builtIn))
        assertSame(DARK, effectiveTheme(SlideThemeChoice.TinkerNorthDark, packTheme, ::builtIn))
        assertSame(LIGHT, effectiveTheme(SlideThemeChoice.TinkerNorthLight, packTheme, ::builtIn))
    }

    @Test
    fun `an app theme that cannot be read leaves the pack's`() {
        val packTheme = catalogThemes.getValue("pumpkin")

        assertSame(packTheme, effectiveTheme(SlideThemeChoice.TinkerNorthLight, packTheme) { null })
    }

    // ── The music ───────────────────────────────────────────────────────────

    @Test
    fun `the pack's track wins over its entry's and the catalog default`() {
        assertEquals(catalogTracks["chime"], packMusicFor(pack(audio = "chime"), entry(audio = "drums"), defined))
        assertEquals(catalogTracks["chime"], packMusicFor(pack(), entry(audio = "chime"), defined))
        assertEquals(catalogTracks["drums"], packMusicFor(pack(), entry(), defined))
    }

    @Test
    fun `the built-in track needs no catalog entry and plays the bundled file`() {
        assertNull(packMusicFor(pack(audio = "sneaky-snitch"), entry(audio = "chime"), defined))
        assertNull(packMusicFor(pack(), entry(), catalog()))
    }

    @Test
    fun `a track that is not defined is passed over`() {
        assertEquals(catalogTracks["drums"], packMusicFor(pack(audio = "lost"), entry(audio = "gone"), defined))
    }

    @Test
    fun `a catalog track with the built-in id takes its place`() {
        val ownSnitch = track("sneaky-snitch")

        val catalog = catalog(audio = mapOf("sneaky-snitch" to ownSnitch))
        assertEquals(ownSnitch, packMusicFor(pack(audio = "sneaky-snitch"), entry(), catalog))
        assertEquals(ownSnitch, packMusicFor(pack(), entry(), catalog))
        assertEquals(ownSnitch, packMusicFor(pack(audio = "unknown"), entry(), catalog))
    }

    @Test
    fun `audioPlaylist resolves multiple tracks in order and falls back to single audio when absent`() {
        val multiPack = pack(audio = "chime").copy(audioPlaylist = listOf("chime", "missing", "drums"))
        assertEquals(listOf(catalogTracks["chime"], catalogTracks["drums"]), packMusicPlaylistFor(multiPack, entry(), defined))

        val multiEntry = entry(audio = "chime").copy(audioPlaylist = listOf("drums", "chime"))
        assertEquals(listOf(catalogTracks["drums"], catalogTracks["chime"]), packMusicPlaylistFor(pack(), multiEntry, defined))

        assertEquals(listOf(catalogTracks["chime"]), packMusicPlaylistFor(pack(audio = "chime"), entry(), defined))
    }

    private fun builtIn(id: String): SlideTheme? =
        when (id) {
            "tinkernorth" -> DARK
            "tinkernorth-light" -> LIGHT
            else -> null
        }

    private companion object {
        val DARK = themeNamed("tinkernorth")
        val LIGHT = themeNamed("tinkernorth-light")
    }
}
