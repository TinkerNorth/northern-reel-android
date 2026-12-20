// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.session

import com.tinkernorth.trivia.core.content.readStrictJson
import com.tinkernorth.trivia.core.model.AudioTrackDto
import com.tinkernorth.trivia.core.model.PortraitMode
import com.tinkernorth.trivia.core.model.ThemeDto
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The layout of assets.json this build writes; a file in any other layout counts as unreadable. */
const val ASSETS_FORMAT_VERSION = 1

/**
 * What preparation made of a pack, kept beside it as assets.json, so a session plays again after a
 * restart with nothing but its folder. The names are a format: add fields, never rename one.
 */
@Serializable
data class SessionAssets(
    val formatVersion: Int = ASSETS_FORMAT_VERSION,
    // Where pack.json came from after redirects: the base its relative URLs resolve against.
    val packUrl: String,
    // The theme the pack plays in by its own choice, kept as a catalog would send it.
    val theme: ThemeDto,
    // The catalog track the session plays, kept as a catalog would send it; null for the bundled one.
    val music: AudioTrackDto? = null,
    // Ordered playlist of catalog tracks when a session plays multiple songs sequentially; empty for legacy single-track sessions.
    val musicPlaylist: List<AudioTrackDto> = emptyList(),
    // Every file that arrived and passed its checks: its URL, and its name in the session folder.
    val files: Map<String, String> = emptyMap(),
    // How each mystery star's portrait is drawn, by question id.
    val portraits: Map<String, StoredPortrait> = emptyMap(),
    // The emoji questions shown as text that this device's fonts cannot fully draw, by id.
    val emojiWithoutGlyphs: List<String> = emptyList(),
    val report: DegradeReport = DegradeReport(),
)

/**
 * A portrait as preparation left it, by the names of its files in the session folder: [mask] is the PNG
 * whose transparency is the silhouette (made from the pack's silhouette or cutout, or cut out on the
 * device), [reveal] the picture on the answer slide (the cutout, or a placeholder's original photo).
 * A placeholder has no mask, and its reveal is absent when the original did not arrive either.
 */
@Serializable
data class StoredPortrait(
    val mode: PortraitMode,
    val mask: String? = null,
    val reveal: String? = null,
)

fun encodeSessionAssets(
    assets: SessionAssets,
    json: Json,
): ByteArray = json.encodeToString(SessionAssets.serializer(), assets).toByteArray()

/** The assets [bytes] hold, or null when they hold none this build can use: damaged, or another layout. */
fun decodeSessionAssets(
    bytes: ByteArray,
    json: Json,
): SessionAssets? {
    val element = readStrictJson(bytes.decodeToString()) ?: return null
    val assets =
        try {
            json.decodeFromJsonElement(SessionAssets.serializer(), element)
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    return assets?.takeIf { it.formatVersion == ASSETS_FORMAT_VERSION }
}
