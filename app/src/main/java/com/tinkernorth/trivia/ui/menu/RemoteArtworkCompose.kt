// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader

/**
 * Loads wide-colour cinema artwork via [RemoteArtworkLoader] and remembers it as a Compose
 * [ImageBitmap]. Peeks the memory cache synchronously so already-decoded posters and backdrops
 * render on frame 0 without flicker. When [keepPreviousWhileLoading] is true (recommended for
 * full-bleed backdrops), the previous image stays visible until the next URL finishes decoding so
 * crossfades glide smoothly from film to film.
 */
@Composable
fun rememberRemoteArtwork(
    loader: RemoteArtworkLoader,
    url: String?,
    maxWidth: Int = DEFAULT_ARTWORK_WIDTH,
    maxHeight: Int = DEFAULT_ARTWORK_HEIGHT,
    keepPreviousWhileLoading: Boolean = false,
    retryKey: Any = Unit,
): ImageBitmap? {
    val normalized = url?.trim()?.takeIf { it.isNotEmpty() }
    val peeked =
        remember(loader, normalized, maxWidth, maxHeight, retryKey) {
            normalized?.let { loader.peek(it, maxWidth, maxHeight)?.asImageBitmap() }
        }
    var loaded by remember(loader) { mutableStateOf<Pair<String?, ImageBitmap?>>(normalized to peeked) }

    LaunchedEffect(loader, normalized, maxWidth, maxHeight, retryKey) {
        if (normalized == null) {
            loaded = null to null
            return@LaunchedEffect
        }
        val cached = loader.peek(normalized, maxWidth, maxHeight)?.asImageBitmap()
        if (cached != null) {
            loaded = normalized to cached
            return@LaunchedEffect
        }
        if (!keepPreviousWhileLoading) {
            loaded = normalized to null
        }
        val decoded = loader.load(normalized, maxWidth, maxHeight)?.asImageBitmap()
        loaded = normalized to decoded
    }

    return when {
        normalized == null -> null
        peeked != null -> peeked
        loaded.first == normalized -> loaded.second
        keepPreviousWhileLoading -> loaded.second
        else -> null
    }
}

private const val DEFAULT_ARTWORK_WIDTH = 1920
private const val DEFAULT_ARTWORK_HEIGHT = 1080
