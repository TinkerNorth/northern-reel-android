// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.model

/** The id of the app's dark slide theme, the default for every pack. */
const val TINKERNORTH_THEME_ID = "tinkernorth"

/** The id of the app's light slide theme. */
const val TINKERNORTH_LIGHT_THEME_ID = "tinkernorth-light"

/** The id of the app's cinema midnight slide theme. */
const val CINEMA_MIDNIGHT_THEME_ID = "cinema-midnight"

/** The id of the app's classic starlight slide theme. */
const val CLASSIC_STARLIGHT_THEME_ID = "classic-starlight"

/** The id of the app's Halloween night slide theme. */
const val HALLOWEEN_THEME_ID = "halloween"

/**
 * What a theme colours by round (docs/api.md, Theme): a multiple choice question's round, or the
 * type of any other question. [wireName] is the key in a theme's `rounds` and `backgrounds`.
 */
enum class RoundKey(
    val wireName: String,
) {
    Standard("standard"),
    OddOneOut("odd_one_out"),
    WhereInTheWorld("where_in_the_world"),
    WhoSaidIt("who_said_it"),
    TrueFalse("true_false"),
    FinishTheLine("finish_the_line"),
    MixedUpTitle("mixed_up_title"),
    Emoji("emoji"),
    MysteryStar("mystery_star"),
}

/**
 * A slide theme with nothing left to resolve: every colour an opaque ARGB int, the glow strength
 * within 0..1, and absolute URLs for fonts, backgrounds and decorations.
 */
data class SlideTheme(
    val id: String,
    val name: String?,
    val colors: SlideColors,
    val glowAlpha: Float,
    val fonts: ThemeFonts = ThemeFonts(),
    val backgrounds: ThemeBackgrounds = ThemeBackgrounds(),
    // At most 4 small images for the top right corner of every slide.
    val decorations: List<String> = emptyList(),
)

/** The colour roles of docs/api.md's `colors` table. [options] holds exactly 4; [rounds] every [RoundKey]. */
data class SlideColors(
    val background: Int,
    val backgroundGradientEnd: Int,
    val surface: Int,
    val surfaceStroke: Int,
    val onBackground: Int,
    val onSurface: Int,
    val muted: Int,
    val accent: Int,
    val onAccent: Int,
    val correct: Int,
    val onCorrect: Int,
    val incorrect: Int,
    val onIncorrect: Int,
    val options: List<Int>,
    val timerQuestion: Int,
    val timerAnswer: Int,
    val timerTrack: Int,
    val silhouette: Int,
    val silhouetteBackdrop: Int,
    val rounds: Map<RoundKey, Int>,
)

/** Theme fonts; null means the app's own: Roboto Mono for [display], Inter for [body]. */
data class ThemeFonts(
    val display: String? = null,
    val body: String? = null,
)

/** Background images by slide. A slide uses its round's image, else [question] or [answer], else [default]. */
data class ThemeBackgrounds(
    val default: String? = null,
    val question: String? = null,
    val answer: String? = null,
    val rounds: Map<RoundKey, String> = emptyMap(),
)

/**
 * The built-in `tinkernorth` theme: the defaults of docs/api.md's Theme section, which every other
 * theme is merged over. res/raw/theme_tinkernorth.json holds the same values for the shared parser.
 */
val TINKERNORTH_SLIDE_THEME =
    SlideTheme(
        id = TINKERNORTH_THEME_ID,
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
                rounds =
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
                    ),
            ),
        glowAlpha = 0.22f,
    )

private const val OPAQUE = 0xFF shl 24

private fun rgb(value: Int): Int = OPAQUE or value
