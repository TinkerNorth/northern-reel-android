// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// The catalog document as sent (api/schema/catalog.schema.json and audio.schema.json). Property names
// are the wire names. Lists of items stay raw JSON: each item is checked and decoded on its own, so
// one bad entry, theme or track never takes the others down.

@Serializable
data class CatalogDto(
    val schemaVersion: Int = 0,
    val defaults: CatalogDefaultsDto? = null,
    val packs: List<JsonElement> = emptyList(),
    val themes: List<JsonElement> = emptyList(),
    val audio: List<JsonElement> = emptyList(),
)

@Serializable
data class CatalogDefaultsDto(
    val theme: String? = null,
    val audio: String? = null,
    val audioPlaylist: List<JsonElement>? = null,
)

@Serializable
data class PackEntryDto(
    val id: String = "",
    val title: String = "",
    val url: String = "",
    val description: String? = null,
    val questionCount: Int? = null,
    val language: String? = null,
    val audience: String? = null,
    val cover: String? = null,
    val theme: String? = null,
    val audio: String? = null,
    val audioPlaylist: List<JsonElement>? = null,
    val updated: String? = null,
    val minAppVersion: String? = null,
)

@Serializable
data class AudioTrackDto(
    val id: String = "",
    val url: String = "",
    val title: String? = null,
    val artist: String? = null,
    val license: String? = null,
    val attribution: String? = null,
    val gainDb: Double? = null,
)
