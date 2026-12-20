// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalLinksMediaIntentTest {
    @Test
    @Suppress("DEPRECATION")
    fun `openExternalMediaIntent returns true when handler resolves and starts activity`() {
        val packageManager = mockk<PackageManager>()
        val context = mockk<Context>()
        val uri = mockk<Uri>()
        every { uri.scheme } returns "content"
        every { context.packageManager } returns packageManager
        every { packageManager.resolveActivity(any<Intent>(), 0) } returns ResolveInfo()
        every { context.startActivity(any<Intent>()) } just runs

        val launched =
            openExternalMediaIntent(
                context = context,
                uri = uri,
                mimeType = "video/mp4",
                targetPackage = "org.videolan.vlc",
            )

        assertTrue(launched)
        verify(exactly = 1) { context.startActivity(any<Intent>()) }
    }

    @Test
    @Suppress("DEPRECATION")
    fun `openExternalMediaIntent returns false without launching when no handler resolves`() {
        val packageManager = mockk<PackageManager>()
        val context = mockk<Context>()
        val uri = mockk<Uri>()
        every { uri.scheme } returns "plex"
        every { context.packageManager } returns packageManager
        every { packageManager.resolveActivity(any<Intent>(), 0) } returns null

        val launched =
            openExternalMediaIntent(
                context = context,
                uri = uri,
                targetPackage = "com.plexapp.android",
            )

        assertFalse(launched)
        verify(exactly = 0) { context.startActivity(any<Intent>()) }
    }

    @Test
    @Suppress("DEPRECATION")
    fun `openExternalMediaIntent catches activity launch failures and returns false`() {
        val packageManager = mockk<PackageManager>()
        val context = mockk<Context>()
        val uri = mockk<Uri>()
        every { uri.scheme } returns "stremio"
        every { context.packageManager } returns packageManager
        every { packageManager.resolveActivity(any<Intent>(), 0) } returns ResolveInfo()
        every { context.startActivity(any<Intent>()) } throws ActivityNotFoundException("not installed")

        val launched = openExternalMediaIntent(context = context, uri = uri)

        assertFalse(launched)
    }
}
