// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestUrlTest {
    private fun refusal(
        url: String,
        allowCleartext: Boolean = false,
    ): FetchFailure? = (requestUrlOf(url, allowCleartext) as? RequestUrl.Refused)?.failure

    private fun usable(
        url: String,
        allowCleartext: Boolean = false,
    ): java.net.URL =
        (requestUrlOf(url, allowCleartext) as? RequestUrl.Usable)?.url
            ?: throw AssertionError("expected $url to be requestable, got ${requestUrlOf(url, allowCleartext)}")

    @Test
    fun `an https url with a host is requested as it is`() {
        val url = usable("https://cdn.example.com:8443/v1/packs/x.json?v=2")

        assertEquals("https://cdn.example.com:8443/v1/packs/x.json?v=2", url.toString())
    }

    @Test
    fun `the scheme is read in any case`() {
        assertEquals("https", usable("HTTPS://example.com/x.json").protocol)
    }

    @Test
    fun `plain http is requested only where cleartext is allowed`() {
        assertEquals(FetchFailure.SchemeNotAllowed, refusal("http://127.0.0.1:8787/v1/catalog.json"))
        assertEquals("http", usable("http://127.0.0.1:8787/v1/catalog.json", allowCleartext = true).protocol)
    }

    @Test
    fun `every other scheme is not allowed, cleartext or not`() {
        val others =
            listOf(
                "file:///etc/hosts",
                "ftp://example.com/x.json",
                "content://com.example/x",
                "data:text/plain,hi",
                "javascript:alert(1)",
                "android.resource://com.tinkernorth.northernreel/raw/x",
            )
        for (url in others) {
            assertEquals(url, FetchFailure.SchemeNotAllowed, refusal(url, allowCleartext = true))
        }
    }

    @Test
    fun `a user name or password makes a url invalid`() {
        assertEquals(FetchFailure.InvalidUrl, refusal("https://reader@example.com/x.json"))
        assertEquals(FetchFailure.InvalidUrl, refusal("https://reader:secret@example.com/x.json"))
    }

    @Test
    fun `a url without a usable host is invalid`() {
        val hostless =
            listOf(
                "/v1/catalog.json",
                "v1/catalog.json",
                "https:///x.json",
                "https://:443/x.json",
                "https:x.json",
                "//example.com/x",
            )
        for (url in hostless) {
            assertEquals(url, FetchFailure.InvalidUrl, refusal(url))
        }
    }

    @Test
    fun `a port that is not a port makes a url invalid`() {
        assertEquals(FetchFailure.InvalidUrl, refusal("https://example.com:99999/x.json"))
        assertEquals(FetchFailure.InvalidUrl, refusal("https://example.com:http/x.json"))
    }

    @Test
    fun `characters a url cannot hold make it invalid`() {
        val unencoded = listOf("https://example.com/a b.json", "https://example.com/caf${Char(0xE9)}.json", "https://example.com/100%.json")
        for (url in unencoded) {
            assertEquals(url, FetchFailure.InvalidUrl, refusal(url))
        }
    }

    @Test
    fun `a url longer than 2048 characters is invalid`() {
        val prefix = "https://example.com/"
        val longest = prefix + "a".repeat(MAX_URL_LENGTH - prefix.length)

        usable(longest)
        assertEquals(FetchFailure.InvalidUrl, refusal(longest + "a"))
    }

    @Test
    fun `square brackets in a path go out percent-encoded, around an ipv6 host as they are`() {
        val url = usable("https://[::1]:8443/media/a[1].png?size=[2]")

        assertEquals("[::1]", url.host)
        assertEquals("/media/a%5B1%5D.png", url.path)
        assertEquals("size=[2]", url.query)
    }

    @Test
    fun `the fragment never goes to the server`() {
        assertNull(usable("https://example.com/x.json#top").ref)
    }

    @Test
    fun `a redirect resolves against the url that sent it`() {
        val current = "https://example.com/a/b/catalog.json"

        assertEquals("https://example.com/a/c/x.json", redirectTarget(current, "../c/x.json"))
        assertEquals("https://example.com/x.json", redirectTarget(current, "/x.json"))
        assertEquals("https://cdn.example.com/x.json", redirectTarget(current, "//cdn.example.com/x.json"))
        assertEquals("http://other.example.com/x.json", redirectTarget(current, "http://other.example.com/x.json"))
        assertEquals("https://example.com/a/b/catalog.json?v=2", redirectTarget(current, "?v=2"))
    }

    @Test
    fun `only a redirect from https to http is a downgrade`() {
        assertTrue(isDowngrade("https://example.com/a", "http://example.com/a"))
        assertTrue(isDowngrade("HTTPS://example.com/a", "HTTP://example.com/a"))
        assertFalse(isDowngrade("http://127.0.0.1/a", "https://example.com/a"))
        assertFalse(isDowngrade("https://example.com/a", "https://cdn.example.com/a"))
        assertFalse(isDowngrade("http://127.0.0.1/a", "http://localhost/a"))
    }

    @Test
    fun `the diagnostic for a refused address carries only its failure category and status`() {
        val refusal = requestUrlOf("https://reader@example.com/private?pass=one", false) as RequestUrl.Refused
        assertEquals("Document failed: InvalidUrl (HTTP 0)", failureSummary("Document", refusal.failure, 0))
    }
}
