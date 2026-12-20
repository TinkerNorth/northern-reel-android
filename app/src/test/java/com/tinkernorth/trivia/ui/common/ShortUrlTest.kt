// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class ShortUrlTest {
    @Test
    fun `a web address loses its scheme and its closing slash`() {
        assertEquals("northern-reel.tinkernorth.com", shortUrlOf("https://northern-reel.tinkernorth.com"))
        assertEquals("northern-reel.tinkernorth.com/privacy", shortUrlOf("https://northern-reel.tinkernorth.com/privacy/"))
        assertEquals(
            "github.com/TinkerNorth/northern-reel-android",
            shortUrlOf("https://github.com/TinkerNorth/northern-reel-android"),
        )
        assertEquals("127.0.0.1:8787", shortUrlOf("http://127.0.0.1:8787/"))
    }

    @Test
    fun `the scheme goes in any case, and only at the start`() {
        assertEquals("Example.com/a", shortUrlOf("HTTPS://Example.com/a"))
        assertEquals("example.com/https://x", shortUrlOf("https://example.com/https://x"))
        assertEquals("example.com/page", shortUrlOf("example.com/page"))
    }
}
