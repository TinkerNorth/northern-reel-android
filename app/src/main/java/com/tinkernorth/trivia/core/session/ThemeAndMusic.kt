// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.session

import com.tinkernorth.trivia.core.model.AudioTrack
import com.tinkernorth.trivia.core.model.CINEMA_MIDNIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.CLASSIC_STARLIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.Catalog
import com.tinkernorth.trivia.core.model.HALLOWEEN_THEME_ID
import com.tinkernorth.trivia.core.model.Pack
import com.tinkernorth.trivia.core.model.PackEntry
import com.tinkernorth.trivia.core.model.SNEAKY_SNITCH_AUDIO_ID
import com.tinkernorth.trivia.core.model.SlideTheme
import com.tinkernorth.trivia.core.model.TINKERNORTH_LIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.TINKERNORTH_SLIDE_THEME
import com.tinkernorth.trivia.core.model.TINKERNORTH_THEME_ID
import com.tinkernorth.trivia.core.slideshow.SlideThemeChoice

// Choosing the theme and the music (docs/api.md, Pack): the pack's id, else its catalog entry's, else
// the catalog's default, each looked up among the catalog's own definitions first and then among the
// built-in ids, moving on when neither has it.

/** The theme ids the app has without a catalog defining them. */
val BUILT_IN_THEME_IDS: Set<String> =
    setOf(
        TINKERNORTH_THEME_ID,
        TINKERNORTH_LIGHT_THEME_ID,
        CINEMA_MIDNIGHT_THEME_ID,
        CLASSIC_STARLIGHT_THEME_ID,
        HALLOWEEN_THEME_ID,
    )

/** The id of the theme [pack] plays in by its own choice, before the host's Settings: always one that exists. */
fun packThemeId(
    pack: Pack,
    entry: PackEntry,
    catalog: Catalog,
): String {
    val candidates = listOf(pack.theme, entry.theme, catalog.defaultTheme)
    return firstKnown(candidates, catalog.themes.keys, BUILT_IN_THEME_IDS) ?: TINKERNORTH_THEME_ID
}

/**
 * The theme [pack] plays in by its own choice: the catalog's definition of [packThemeId], else the
 * built-in theme of that id that [builtIn] reads.
 */
fun packThemeFor(
    pack: Pack,
    entry: PackEntry,
    catalog: Catalog,
    builtIn: (String) -> SlideTheme?,
): SlideTheme {
    val id = packThemeId(pack, entry, catalog)
    return catalog.themes[id] ?: builtIn(id) ?: TINKERNORTH_SLIDE_THEME
}

/** The catalog track [pack] plays, or null for the app's own track, the built-in `sneaky-snitch`. */
fun packMusicFor(
    pack: Pack,
    entry: PackEntry,
    catalog: Catalog,
): AudioTrack? {
    val id = firstKnown(listOf(pack.audio, entry.audio, catalog.defaultAudio), catalog.audio.keys, setOf(SNEAKY_SNITCH_AUDIO_ID))
    return catalog.audio[id ?: SNEAKY_SNITCH_AUDIO_ID]
}

/**
 * The ordered catalog tracks [pack] plays sequentially (repeating when the list finishes), or an
 * empty list when the app's built-in `sneaky-snitch` track should play. Prefers the first
 * non-empty playlist among the pack, its catalog entry, and the catalog's defaults; falls back to
 * [packMusicFor] when no playlist names any known track.
 */
fun packMusicPlaylistFor(
    pack: Pack,
    entry: PackEntry,
    catalog: Catalog,
): List<AudioTrack> {
    val builtIn = setOf(SNEAKY_SNITCH_AUDIO_ID)
    val candidates = listOf(pack.audioPlaylist, entry.audioPlaylist, catalog.defaultAudioPlaylist)
    for (ids in candidates) {
        val known = ids.filter { it in catalog.audio || it in builtIn }
        if (known.isNotEmpty()) {
            return known.mapNotNull(catalog.audio::get)
        }
    }
    return listOfNotNull(packMusicFor(pack, entry, catalog))
}

/**
 * The theme the slides show: one of the app's own when the host picked it in Settings, which wins over
 * everything a pack asks for, else [packTheme]. A catalog's own theme of the same id never stands in
 * for the app's: the Settings choice is about the app, not about a server.
 */
fun effectiveTheme(
    choice: SlideThemeChoice,
    packTheme: SlideTheme,
    builtIn: (String) -> SlideTheme?,
): SlideTheme = choice.themeId?.let(builtIn) ?: packTheme

private fun firstKnown(
    candidates: List<String?>,
    defined: Set<String>,
    builtIn: Set<String>,
): String? = candidates.filterNotNull().firstOrNull { it in defined || it in builtIn }
