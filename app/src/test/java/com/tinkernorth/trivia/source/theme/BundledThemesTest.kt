// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.theme

import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.architecture.testing.appModuleDir
import com.tinkernorth.trivia.core.content.APP_JSON
import com.tinkernorth.trivia.core.content.parseThemeDocument
import com.tinkernorth.trivia.core.model.CINEMA_MIDNIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.CLASSIC_STARLIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.HALLOWEEN_THEME_ID
import com.tinkernorth.trivia.core.model.ParseReport
import com.tinkernorth.trivia.core.model.RoundKey
import com.tinkernorth.trivia.core.model.SlideColors
import com.tinkernorth.trivia.core.model.SlideTheme
import com.tinkernorth.trivia.core.model.TINKERNORTH_LIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.TINKERNORTH_SLIDE_THEME
import com.tinkernorth.trivia.core.model.TINKERNORTH_THEME_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream

class BundledThemesTest {
    private val rawDir = File(appModuleDir(), "src/main/res/raw")

    private fun openRaw(resource: Int): InputStream =
        when (resource) {
            R.raw.theme_tinkernorth -> File(rawDir, "theme_tinkernorth.json").inputStream()
            R.raw.theme_tinkernorth_light -> File(rawDir, "theme_tinkernorth_light.json").inputStream()
            R.raw.theme_cinema_midnight -> File(rawDir, "theme_cinema_midnight.json").inputStream()
            R.raw.theme_classic_starlight -> File(rawDir, "theme_classic_starlight.json").inputStream()
            R.raw.theme_halloween -> File(rawDir, "theme_halloween.json").inputStream()
            else -> error("no raw resource $resource")
        }

    private fun parseRaw(name: String) =
        checkNotNull(parseThemeDocument(File(rawDir, name).readBytes(), BASE, TINKERNORTH_SLIDE_THEME, APP_JSON, allowCleartext = false))

    @Test
    fun `the dark theme is exactly the documented defaults`() {
        assertEquals(DARK, TINKERNORTH_SLIDE_THEME)
        assertEquals(DARK, readBundledTheme(TINKERNORTH_THEME_ID, APP_JSON, ::openRaw))
    }

    // Read over a theme of zeros, so a key the table leaves out would show as zero.
    @Test
    fun `the built-in theme holds the defaults docs api md documents`() {
        val docs = File(appModuleDir().parentFile, "docs/api.md").readText()
        val colours = DOCS_COLOUR_ROW.findAll(docs).joinToString(",") { "\"${it.groupValues[1]}\": \"${it.groupValues[2]}\"" }
        val options = checkNotNull(DOCS_OPTIONS_ROW.find(docs)).groupValues[1]
        val rounds =
            DOCS_ROUND_COLOUR
                .findAll(docs.substringAfter(DOCS_ROUNDS_SENTENCE))
                .take(RoundKey.entries.size)
                .joinToString(",") { "\"${it.groupValues[1]}\": \"${it.groupValues[2]}\"" }
        val glowAlpha = checkNotNull(DOCS_GLOW_DEFAULT.find(docs)).groupValues[1]
        val theme = """{"id": "tinkernorth", "colors": {$colours, "options": $options, "rounds": {$rounds}}, "glowAlpha": $glowAlpha}"""
        val parsed = checkNotNull(parseThemeDocument(theme.toByteArray(), BASE, ZEROS, APP_JSON, allowCleartext = false))
        assertEquals(ParseReport(), parsed.report)
        assertEquals(TINKERNORTH_SLIDE_THEME.copy(name = null), parsed.model)
    }

    @Test
    fun `the light theme has every colour of the TinkerNorth light palette`() {
        assertEquals(LIGHT, readBundledTheme(TINKERNORTH_LIGHT_THEME_ID, APP_JSON, ::openRaw))
    }

    @Test
    fun `both theme documents are complete, so nothing in them is repaired or left to the defaults`() {
        assertEquals(ParseReport(), parseRaw("theme_tinkernorth.json").report)
        assertEquals(ParseReport(), parseRaw("theme_tinkernorth_light.json").report)
        assertEquals(LIGHT, parseRaw("theme_tinkernorth_light.json").model)
    }

    @Test
    fun `cinema midnight, classic starlight and halloween themes map cleanly and parse with zero repairs`() {
        assertEquals(R.raw.theme_cinema_midnight, bundledThemeResource(CINEMA_MIDNIGHT_THEME_ID))
        assertEquals(R.raw.theme_classic_starlight, bundledThemeResource(CLASSIC_STARLIGHT_THEME_ID))
        assertEquals(R.raw.theme_halloween, bundledThemeResource(HALLOWEEN_THEME_ID))

        assertEquals(ParseReport(), parseRaw("theme_cinema_midnight.json").report)
        assertEquals(ParseReport(), parseRaw("theme_classic_starlight.json").report)
        assertEquals(ParseReport(), parseRaw("theme_halloween.json").report)

        assertEquals("Cinema Midnight", readBundledTheme(CINEMA_MIDNIGHT_THEME_ID, APP_JSON, ::openRaw)?.name)
        assertEquals("Classic Starlight", readBundledTheme(CLASSIC_STARLIGHT_THEME_ID, APP_JSON, ::openRaw)?.name)
        assertEquals("Halloween Night", readBundledTheme(HALLOWEEN_THEME_ID, APP_JSON, ::openRaw)?.name)
    }

    @Test
    fun `an id that is not built in has no bundled theme`() {
        assertNull(bundledThemeResource("pumpkin"))
        assertNull(readBundledTheme("pumpkin", APP_JSON, ::openRaw))
    }

    @Test
    fun `a bundled theme that cannot be read falls back to the documented defaults`() {
        val unreadable = { _: Int -> throw IOException("damaged") }
        assertEquals(TINKERNORTH_SLIDE_THEME, readBundledTheme(TINKERNORTH_LIGHT_THEME_ID, APP_JSON, unreadable))
    }
}

private const val BASE = "android.resource://com.tinkernorth.northernreel/raw/"

// docs/api.md, Theme: the `colors` table rows, the `options` row, the sentence listing the round
// colours and the glowAlpha row.
private val DOCS_COLOUR_ROW = Regex("""\| `(\w+)` \| `(#[0-9A-Fa-f]{6})` \|""")
private val DOCS_OPTIONS_ROW = Regex("""\| `options` \| `(\[[^`]*])` \|""")
private const val DOCS_ROUNDS_SENTENCE = "`rounds` takes a colour per round key"
private val DOCS_ROUND_COLOUR = Regex("""`(\w+)`\s+`(#[0-9A-Fa-f]{6})`""")
private val DOCS_GLOW_DEFAULT = Regex("""\| `glowAlpha` \|[^\n]*Default ([0-9.]+);""")

private fun rgb(value: Int): Int = (0xFF shl 24) or value

private val DARK =
    SlideTheme(
        id = "tinkernorth",
        name = "TinkerNorth",
        colors =
            SlideColors(
                background = rgb(0x2E3440),
                backgroundGradientEnd = rgb(0x3B4252),
                surface = rgb(0x3B4252),
                surfaceStroke = rgb(0x434C5E),
                onBackground = rgb(0xECEFF4),
                onSurface = rgb(0xECEFF4),
                muted = rgb(0xAAB4C4),
                accent = rgb(0x88C0D0),
                onAccent = rgb(0x2E3440),
                correct = rgb(0xA3BE8C),
                onCorrect = rgb(0x2E3440),
                incorrect = rgb(0xBF616A),
                onIncorrect = rgb(0xECEFF4),
                options = listOf(rgb(0xD08770), rgb(0x5E81AC), rgb(0x8FBCBB), rgb(0xEBCB8B)),
                timerQuestion = rgb(0xEBCB8B),
                timerAnswer = rgb(0xA3BE8C),
                timerTrack = rgb(0x3B4252),
                silhouette = rgb(0x2E3440),
                silhouetteBackdrop = rgb(0xEBCB8B),
                rounds = roundColours(),
            ),
        glowAlpha = 0.22f,
    )

private val ZEROS =
    SlideTheme(
        id = "zeros",
        name = null,
        colors =
            SlideColors(
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                listOf(0, 0, 0, 0),
                0,
                0,
                0,
                0,
                0,
                RoundKey.entries.associateWith { 0 },
            ),
        glowAlpha = 0f,
    )

// The round colours are the same in both themes.
private fun roundColours(): Map<RoundKey, Int> =
    mapOf(
        RoundKey.Standard to rgb(0x88C0D0),
        RoundKey.OddOneOut to rgb(0xB48EAD),
        RoundKey.WhereInTheWorld to rgb(0x8FBCBB),
        RoundKey.WhoSaidIt to rgb(0x81A1C1),
        RoundKey.TrueFalse to rgb(0xD08770),
        RoundKey.FinishTheLine to rgb(0xD8DEE9),
        RoundKey.MixedUpTitle to rgb(0x5E81AC),
        RoundKey.Emoji to rgb(0xEBCB8B),
        RoundKey.MysteryStar to rgb(0xBF616A),
    )

// The light theme differs from the dark one in nine colours: the background, surface, text, accent and
// timer track roles.
private val LIGHT =
    SlideTheme(
        id = "tinkernorth-light",
        name = "TinkerNorth light",
        colors =
            SlideColors(
                background = rgb(0xECEFF4),
                backgroundGradientEnd = rgb(0xE5E9F0),
                surface = rgb(0xFFFFFF),
                surfaceStroke = rgb(0xD8DEE9),
                onBackground = rgb(0x2E3440),
                onSurface = rgb(0x2E3440),
                muted = rgb(0x4C566A),
                accent = rgb(0x3F6491),
                onAccent = rgb(0xECEFF4),
                correct = rgb(0xA3BE8C),
                onCorrect = rgb(0x2E3440),
                incorrect = rgb(0xBF616A),
                onIncorrect = rgb(0xECEFF4),
                options = listOf(rgb(0xD08770), rgb(0x5E81AC), rgb(0x8FBCBB), rgb(0xEBCB8B)),
                timerQuestion = rgb(0xEBCB8B),
                timerAnswer = rgb(0xA3BE8C),
                timerTrack = rgb(0x4C566A),
                silhouette = rgb(0x2E3440),
                silhouetteBackdrop = rgb(0xEBCB8B),
                rounds = roundColours(),
            ),
        glowAlpha = 0.22f,
    )
