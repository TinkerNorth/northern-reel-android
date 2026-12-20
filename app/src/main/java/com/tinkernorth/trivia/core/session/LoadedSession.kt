// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.session

import com.tinkernorth.trivia.core.content.parsePack
import com.tinkernorth.trivia.core.content.readStoredAudioTrack
import com.tinkernorth.trivia.core.content.readStoredTheme
import com.tinkernorth.trivia.core.model.AudioTrack
import com.tinkernorth.trivia.core.model.Pack
import com.tinkernorth.trivia.core.model.Parsed
import com.tinkernorth.trivia.core.model.SlideTheme
import com.tinkernorth.trivia.core.slideshow.SessionMetadata
import com.tinkernorth.trivia.core.slideshow.SessionSnapshot
import com.tinkernorth.trivia.core.slideshow.metadataOf
import kotlinx.serialization.json.Json
import java.io.File

/**
 * A session the slideshow can play: what it is, its pack, the theme and track the pack asked for, and
 * where its files are. [music] is the pack's own track only when its file arrived; otherwise the
 * bundled track plays.
 */
data class LoadedSession(
    val metadata: SessionMetadata,
    val pack: Pack,
    val packTheme: SlideTheme,
    val music: AudioTrack?,
    val assets: SessionAssets,
    val folder: File,
    val musicPlaylist: List<AudioTrack> = listOfNotNull(music),
) {
    /** The file the media at [url] was kept as, or null when it did not arrive. */
    fun fileFor(
        url: String?,
        kind: MediaKind = MediaKind.Image,
    ): File? = url?.let(assets.files::get)?.takeIf(kind::accepts)?.let { File(folder, it) }

    /** The session file named [name], as assets.json names portrait files. */
    fun fileNamed(name: String?): File? = name?.let { File(folder, it) }

    /** The session's own track, or null for the bundled one. */
    val musicFile: File? get() = music?.let { fileFor(it.url, MediaKind.Audio) }

    /** All downloaded playlist tracks in authored order, paired with their metadata; empty for the bundled track. */
    val musicFiles: List<Pair<AudioTrack, File>>
        get() = musicPlaylist.mapNotNull { track -> fileFor(track.url, MediaKind.Audio)?.let { track to it } }
}

/**
 * The session [snapshot] stands for, read back from its folder: [packBytes] must still be the pack the
 * snapshot fingerprinted, and the pack, its assets, theme and track must all still read under the rules
 * this build applies. Null otherwise: a session that cannot be shown as it was prepared is not shown.
 */
fun keptSessionOf(
    snapshot: SessionSnapshot,
    packBytes: ByteArray?,
    assetsBytes: ByteArray?,
    folder: File,
    json: Json,
    allowCleartext: Boolean,
): LoadedSession? = keptSessionOf(metadataOf(snapshot), packBytes, assetsBytes, folder, json, allowCleartext)

internal fun keptSessionOf(
    metadata: SessionMetadata,
    packBytes: ByteArray?,
    assetsBytes: ByteArray?,
    folder: File,
    json: Json,
    allowCleartext: Boolean,
): LoadedSession? {
    if (packBytes == null || assetsBytes == null || sha256Hex(packBytes) != metadata.packVersionHash) return null
    val assets = decodeSessionAssets(assetsBytes, json) ?: return null
    val content = keptContentOf(packBytes, assets, json, allowCleartext) ?: return null
    return LoadedSession(metadata, content.pack, content.theme, content.music, assets, folder, content.musicPlaylist)
}

private class KeptContent(
    val pack: Pack,
    val theme: SlideTheme,
    val music: AudioTrack?,
    val musicPlaylist: List<AudioTrack>,
)

private fun keptContentOf(
    packBytes: ByteArray,
    assets: SessionAssets,
    json: Json,
    allowCleartext: Boolean,
): KeptContent? {
    val pack = (parsePack(packBytes, assets.packUrl, json, allowCleartext) as? Parsed.Ok)?.model ?: return null
    val theme = readStoredTheme(assets.theme, assets.packUrl, json, allowCleartext) ?: return null
    val storedList = assets.musicPlaylist.ifEmpty { listOfNotNull(assets.music) }
    if (storedList.isEmpty()) return KeptContent(pack, theme, music = null, musicPlaylist = emptyList())
    val decoded =
        storedList.map { stored ->
            readStoredAudioTrack(stored, assets.packUrl, json, allowCleartext) ?: return null
        }
    val kept = decoded.filter { assets.files[it.url]?.let(MediaKind.Audio::accepts) == true }
    return KeptContent(pack, theme, music = kept.firstOrNull(), musicPlaylist = kept)
}
