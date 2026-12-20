// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UrlsTest {
    private fun catalogUrl(
        input: String,
        allowCleartext: Boolean = false,
    ): String? = (normaliseServerAddress(input, allowCleartext) as? ServerAddress.Valid)?.catalogUrl

    private fun problem(
        input: String,
        allowCleartext: Boolean = false,
    ): AddressProblem? = (normaliseServerAddress(input, allowCleartext) as? ServerAddress.Invalid)?.problem

    private fun resolved(
        value: String,
        base: String = BASE,
        allowCleartext: Boolean = false,
    ): String? = resolveUrl(value, base, allowCleartext)

    // ── The server address ──────────────────────────────────────────────────

    @Test
    fun `the default server reads as its v1 catalog`() {
        assertEquals("https://northern-reel.tinkernorth.com/v1/catalog.json", catalogUrl(DEFAULT_SERVER_ADDRESS))
    }

    @Test
    fun `every row of the documented address table gives its catalog url`() {
        val table =
            mapOf(
                "northern-reel.tinkernorth.com" to "https://northern-reel.tinkernorth.com/v1/catalog.json",
                "https://example.com/trivia" to "https://example.com/trivia/v1/catalog.json",
                "https://example.com/trivia/" to "https://example.com/trivia/v1/catalog.json",
                "example.com:8443" to "https://example.com:8443/v1/catalog.json",
                "https://example.com/night/catalog.json" to "https://example.com/night/catalog.json",
            )
        table.forEach { (typed, expected) -> assertEquals(typed, expected, catalogUrl(typed)) }
    }

    @Test
    fun `every refusal of the documented address table names its problem`() {
        assertEquals(AddressProblem.UserInfo, problem("https://me@example.com"))
        assertEquals(AddressProblem.QueryOrFragment, problem("https://example.com/?pack=1"))
        assertEquals(AddressProblem.UnsupportedScheme, problem("ftp://example.com"))
    }

    @Test
    fun `spaces and line breaks around a pasted address are trimmed`() {
        assertEquals("https://northern-reel.tinkernorth.com/v1/catalog.json", catalogUrl("  northern-reel.tinkernorth.com \n"))
        assertEquals("https://example.com/night/catalog.json", catalogUrl("\thttps://example.com/night/catalog.json\r\n"))
    }

    @Test
    fun `a pasted catalog url is used as it is, whatever the case of its extension`() {
        assertEquals("https://example.com/Night/Catalog.JSON", catalogUrl("https://example.com/Night/Catalog.JSON"))
    }

    @Test
    fun `the normalised address keeps the path and lowers the scheme and host`() {
        val valid = normaliseServerAddress("HTTPS://Trivia.Example.COM/Night", allowCleartext = false) as ServerAddress.Valid
        assertEquals("https://trivia.example.com/Night", valid.address)
        assertEquals("https://trivia.example.com/Night/v1/catalog.json", valid.catalogUrl)
    }

    @Test
    fun `plain http works only where cleartext is allowed`() {
        assertEquals("http://127.0.0.1:8787/v1/catalog.json", catalogUrl("http://127.0.0.1:8787", allowCleartext = true))
        assertEquals(AddressProblem.CleartextNotAllowed, problem("http://127.0.0.1:8787"))
    }

    @Test
    fun `an empty address is blank`() {
        assertEquals(AddressProblem.Blank, problem(""))
        assertEquals(AddressProblem.Blank, problem("  \n"))
    }

    @Test
    fun `an address without a host is refused`() {
        assertEquals(AddressProblem.NoHost, problem("https://"))
        assertEquals(AddressProblem.NoHost, problem("https:///trivia"))
        assertEquals(AddressProblem.NoHost, problem("https://:8443"))
    }

    @Test
    fun `a port that is not a number from 0 to 65535 is not a web address`() {
        assertEquals(AddressProblem.NotAWebAddress, problem("example.com:http"))
        assertEquals(AddressProblem.NotAWebAddress, problem("example.com:65536"))
        assertEquals(AddressProblem.NotAWebAddress, problem("https://[::1"))
        assertEquals("https://example.com:65535/v1/catalog.json", catalogUrl("example.com:65535"))
        assertEquals("https://[::1]:8443/v1/catalog.json", catalogUrl("[::1]:8443"))
    }

    @Test
    fun `a fragment or an empty query is refused like a query`() {
        assertEquals(AddressProblem.QueryOrFragment, problem("https://example.com/#top"))
        assertEquals(AddressProblem.QueryOrFragment, problem("example.com/trivia?"))
    }

    @Test
    fun `characters a url cannot hold are refused`() {
        assertEquals(AddressProblem.InvalidCharacters, problem("my trivia server.com"))
        assertEquals(AddressProblem.InvalidCharacters, problem("https://example.com/café"))
        assertEquals(AddressProblem.InvalidCharacters, problem("https://example.com/100%"))
    }

    @Test
    fun `user info is refused even with a password`() {
        assertEquals(AddressProblem.UserInfo, problem("https://me:secret@example.com/trivia"))
    }

    // ── Relative URLs ───────────────────────────────────────────────────────

    @Test
    fun `every row of the documented relative url table resolves against the final url`() {
        val table =
            mapOf(
                "packs/x.json" to "https://example.com/a/b/packs/x.json",
                "../x.json" to "https://example.com/a/x.json",
                "../../../x.json" to "https://example.com/x.json",
                "/x.json" to "https://example.com/x.json",
                "//cdn.example.com/x.json" to "https://cdn.example.com/x.json",
                "x.json?v=2" to "https://example.com/a/b/x.json?v=2",
                "x.json#top" to "https://example.com/a/b/x.json",
                "https://cdn.example.com/x.json" to "https://cdn.example.com/x.json",
                "https://cdn.example.com/c/../x.json" to "https://cdn.example.com/x.json",
                "c//d/x.json" to "https://example.com/a/b/c//d/x.json",
            )
        table.forEach { (field, expected) -> assertEquals(field, expected, resolved(field)) }
    }

    @Test
    fun `a query or a fragment alone resolves against the document itself`() {
        assertEquals("https://example.com/a/b/catalog.json?v=2", resolved("?v=2"))
        assertEquals("https://example.com/a/b/catalog.json", resolved("#top"))
        assertEquals("https://example.com/p.json?x=1", resolved("#top", base = "https://example.com/p.json?x=1"))
    }

    @Test
    fun `dot segments are removed wherever they are, even above the root`() {
        assertEquals("https://example.com/a/c.png", resolved("/a/./b/../c.png"))
        assertEquals("https://example.com/c.png", resolved("a/b/../../../../../c.png"))
        assertEquals("https://example.com/a/b/", resolved("."))
        assertEquals("https://example.com/a/", resolved(".."))
        assertEquals("https://cdn.example.com/y.png", resolved("https://cdn.example.com/x/../y.png"))
    }

    @Test
    fun `brackets the url rule allows in a path or query survive resolution`() {
        assertEquals("https://example.com/a/b/x.png?size[0]=1", resolved("x.png?size[0]=1"))
        assertEquals("https://[::1]/x.png", resolved("//[::1]/x.png"))
    }

    @Test
    fun `the scheme is lowered and the rest is kept as sent`() {
        assertEquals("https://CDN.Example.com/X.png", resolved("HTTPS://CDN.Example.com/X.png"))
        assertEquals("https://example.com/a/b/caf%C3%A9.png", resolved("caf%C3%A9.png"))
    }

    @Test
    fun `urls of another scheme are never usable`() {
        val unusable =
            listOf(
                "file:///etc/passwd",
                "ftp://example.com/x.png",
                "javascript:alert(1)",
                "data:image/png;base64,iVBO",
                "mailto:x@example.com",
            )
        unusable.forEach { assertNull(it, resolved(it)) }
    }

    @Test
    fun `an entry URL must form a request the app can send`() {
        listOf("https://:443/p.json", "https://example.org:abc/p.json", "https://example.org:65536/p.json", "https://[abc]/x")
            .forEach { assertNull(it, resolved(it)) }
        assertNull(resolved("x".repeat(MAX_URL_LENGTH)))
        assertEquals("https://[::1]:65535/p", resolved("https://[::1]:65535/p"))
    }

    @Test
    fun `plain http is usable only where cleartext is allowed`() {
        assertNull(resolved("http://example.com/x.png"))
        assertEquals("http://example.com/x.png", resolved("http://example.com/x.png", allowCleartext = true))
        assertEquals(
            "http://127.0.0.1:8787/v1/x.png",
            resolved("x.png", base = "http://127.0.0.1:8787/v1/catalog.json", allowCleartext = true),
        )
        assertNull(resolved("x.png", base = "http://127.0.0.1:8787/v1/catalog.json"))
    }

    @Test
    fun `a url with a user name or password is never usable`() {
        assertNull(resolved("https://user:secret@example.com/x.png"))
        assertNull(resolved("//user@example.com/x.png"))
    }

    @Test
    fun `a url must be 1 to 2048 characters of encoded ascii`() {
        val base = "https://example.com/a/b/"
        val longest = "x".repeat(MAX_URL_LENGTH - base.length - ".png".length) + ".png"
        assertEquals(base + longest, resolved(longest))
        assertEquals(base + longest, resolved(base + longest))
        assertNull(resolved("x$longest"))
        assertNull(resolved(""))
        assertNull(resolved("a castle.png"))
        assertNull(resolved("caf\u00e9.png"))
        assertNull(resolved("100%.png"))
        assertNull(resolved("100%2.png"))
        assertNull(resolved("x.png\n"))
    }

    @Test
    fun `an absolute url needs a host`() {
        assertNull(resolved("https:///x.png"))
        assertNull(resolved("https://:443/x.png"))
        assertNull(resolved("https:x.png"))
    }
}

private const val BASE = "https://example.com/a/b/catalog.json"
