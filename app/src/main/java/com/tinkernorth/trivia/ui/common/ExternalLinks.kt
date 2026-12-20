// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.common

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri

// The one place a browser or media ACTION_VIEW intent is built. A device without a handler
// (a TV box, a locked-down profile, an uninstalled client) throws on startActivity, and
// ExternalLinkGuardTest pins every ACTION_VIEW to this helper so failures are always caught
// cleanly instead of crashing the screen.
fun Activity.openExternalLink(
    url: String,
    onFailure: () -> Unit,
) {
    val intent =
        Intent(Intent.ACTION_VIEW, url.toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(intent) }
        .onFailure { onFailure() }
}

/**
 * Launches a media deep link or content/file URI (such as Plex, Stremio, or an external video
 * player like VLC/MPV/Nova/Just Player). Returns `true` only when a matching handler resolves
 * and `startActivity` succeeds without throwing.
 */
@SuppressLint("QueryPermissionsNeeded")
fun openExternalMediaIntent(
    context: Context,
    uri: Uri,
    mimeType: String? = null,
    targetPackage: String? = null,
): Boolean {
    val intent = buildExternalMediaIntent(uri, mimeType, targetPackage)
    if (!canResolveExternalIntent(context.packageManager, intent)) return false
    return runCatching { context.startActivity(intent) }.isSuccess
}

internal fun buildExternalMediaIntent(
    uri: Uri,
    mimeType: String? = null,
    targetPackage: String? = null,
): Intent =
    Intent(Intent.ACTION_VIEW).apply {
        val cleanMime = mimeType?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanMime != null) {
            setDataAndType(uri, cleanMime)
        }
        if (cleanMime == null) {
            data = uri
        }
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (uri.scheme.equals(CONTENT_SCHEME, ignoreCase = true)) {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val cleanPackage = targetPackage?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanPackage != null) {
            setPackage(cleanPackage)
        }
    }

// Package visibility for supported media servers, players, and video/* handlers is declared in <queries>.
@SuppressLint("QueryPermissionsNeeded")
private fun canResolveExternalIntent(
    packageManager: PackageManager,
    intent: Intent,
): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(0L)) != null
    } else {
        @Suppress("DEPRECATION")
        packageManager.resolveActivity(intent, 0) != null
    }

/**
 * [url] the short way people read a web address out and type it: without its scheme and without a
 * closing slash ("northern-reel.tinkernorth.com/privacy").
 */
fun shortUrlOf(url: String): String {
    val scheme = SCHEME.find(url)?.value.orEmpty()
    return url.removePrefix(scheme).removeSuffix("/")
}

private const val CONTENT_SCHEME = "content"
private val SCHEME = Regex("^[Hh][Tt][Tt][Pp][Ss]?://")
