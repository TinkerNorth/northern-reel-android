// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.slideshow

import com.tinkernorth.trivia.core.model.CINEMA_MIDNIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.CLASSIC_STARLIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.HALLOWEEN_THEME_ID
import com.tinkernorth.trivia.core.model.TINKERNORTH_LIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.TINKERNORTH_THEME_ID
import kotlin.math.pow

/** How loud the music plays (Settings, Music): the player's volume before the track's own gain. */
enum class MusicLevel(
    val volume: Float,
) {
    Off(0f),
    Low(0.35f),
    Medium(0.6f),
    High(1f),
}

/**
 * The slide theme the host picked in Settings: the pack's own, or one of the app's built-in themes,
 * which then wins over whatever the pack asks for. [storageValue] is what a session's snapshot records
 * as its theme choice: a schema, so add values, never rename one.
 */
enum class SlideThemeChoice(
    val storageValue: String,
    // The built-in theme the choice stands for; null for the pack's own.
    val themeId: String?,
) {
    PackDefault("pack", null),
    TinkerNorthDark("tinkernorth", TINKERNORTH_THEME_ID),
    TinkerNorthLight("tinkernorth-light", TINKERNORTH_LIGHT_THEME_ID),
    CinemaMidnight("cinema-midnight", CINEMA_MIDNIGHT_THEME_ID),
    ClassicStarlight("classic-starlight", CLASSIC_STARLIGHT_THEME_ID),
    Halloween("halloween", HALLOWEEN_THEME_ID),
}

/** The seconds per slide Settings offers besides each pack's own. */
val SECONDS_PER_SLIDE_CHOICES: List<Int> = listOf(15, 20, 30, 45, 60)

/**
 * The player volume for the host's music [level] and a track's [gainDb]: the level lowered by the gain,
 * which is clamped into -20..0 dB, so a track can only ever play quieter than the level.
 */
fun musicVolume(
    level: MusicLevel,
    gainDb: Float,
): Float = level.volume * DECIBEL_BASE.pow(gainDb.coerceIn(MIN_GAIN_DB, 0f) / DECIBELS_PER_DECADE)

private const val DECIBEL_BASE = 10f
private const val DECIBELS_PER_DECADE = 20f
private const val MIN_GAIN_DB = -20f
