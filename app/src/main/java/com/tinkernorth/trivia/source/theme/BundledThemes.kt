// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.theme

import android.util.Log
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.content.parseThemeDocument
import com.tinkernorth.trivia.core.model.CINEMA_MIDNIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.CLASSIC_STARLIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.HALLOWEEN_THEME_ID
import com.tinkernorth.trivia.core.model.SlideTheme
import com.tinkernorth.trivia.core.model.TINKERNORTH_LIGHT_THEME_ID
import com.tinkernorth.trivia.core.model.TINKERNORTH_SLIDE_THEME
import com.tinkernorth.trivia.core.model.TINKERNORTH_THEME_ID
import kotlinx.serialization.json.Json
import java.io.IOException
import java.io.InputStream

// The slide themes the app ships are theme documents in res/raw, read by the same parser as a server's
// themes, so a built-in id behaves exactly like a catalog theme (docs/api.md, "Built-in ids").

/** The raw resource holding the bundled theme with the built-in [id], or null for any other id. */
internal fun bundledThemeResource(id: String): Int? =
    when (id) {
        TINKERNORTH_THEME_ID -> R.raw.theme_tinkernorth
        TINKERNORTH_LIGHT_THEME_ID -> R.raw.theme_tinkernorth_light
        CINEMA_MIDNIGHT_THEME_ID -> R.raw.theme_cinema_midnight
        CLASSIC_STARLIGHT_THEME_ID -> R.raw.theme_classic_starlight
        HALLOWEEN_THEME_ID -> R.raw.theme_halloween
        else -> null
    }

/**
 * The bundled theme with the built-in [id], or null when [id] is not built in. [openRaw] opens a raw
 * resource (Resources::openRawResource). A resource that cannot be read gives the documented defaults,
 * which the dark theme equals. Blocks: call it off the main thread.
 */
internal fun readBundledTheme(
    id: String,
    json: Json,
    openRaw: (Int) -> InputStream,
): SlideTheme? {
    val resource = bundledThemeResource(id) ?: return null
    val bytes =
        try {
            openRaw(resource).use(InputStream::readBytes)
        } catch (e: IOException) {
            Log.w(TAG, "bundled theme $id could not be read", e)
            null
        }
    val parsed = bytes?.let { parseThemeDocument(it, BUNDLED_THEME_URL, TINKERNORTH_SLIDE_THEME, json, allowCleartext = false) }
    return parsed?.model ?: TINKERNORTH_SLIDE_THEME
}

private const val TAG = "BundledThemes"

// The base for relative URLs, which bundled themes do not use: any would resolve to a scheme the app
// never fetches, so it would count as unusable.
private const val BUNDLED_THEME_URL = "android.resource://com.tinkernorth.northernreel/raw/"
