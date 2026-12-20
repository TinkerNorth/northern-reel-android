// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.model

/**
 * A server's catalog as the app uses it: the packs it lists, in order, and the themes and music
 * they may name, by id. Themes are already merged over the built-in `tinkernorth` theme.
 */
data class Catalog(
    val packs: List<PackEntry>,
    val themes: Map<String, SlideTheme>,
    val audio: Map<String, AudioTrack>,
    // The catalog's `defaults`: used when neither a pack nor its entry names a theme or a track.
    val defaultTheme: String?,
    val defaultAudio: String?,
    // The requested catalogue URL scopes saved packs, even when two servers share a media host.
    val sourceUrl: String? = null,
    val fromDisk: Boolean = false,
    val defaultAudioPlaylist: List<String> = emptyList(),
)

/**
 * One pack in the pack list. URLs are absolute and usable; optional fields that were invalid are null.
 * [disabled] marks an entry whose `minAppVersion` is newer than this app: listed, but not playable.
 */
data class PackEntry(
    val id: String,
    val title: String,
    val url: String,
    val description: String? = null,
    val questionCount: Int? = null,
    val language: String? = null,
    val audience: String? = null,
    val cover: String? = null,
    val theme: String? = null,
    val audio: String? = null,
    // YYYY-MM-DD, a real calendar date.
    val updated: String? = null,
    val minAppVersion: AppVersion? = null,
    val disabled: Boolean = false,
    val audioPlaylist: List<String> = emptyList(),
)
