// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.net

import com.tinkernorth.trivia.BuildConfig
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Documents through the real client against an in-process server (contract test suite D): statuses,
// headers, revalidation, size limits, timeouts and the URLs it refuses to request.
class TriviaHttpClientTest {
    private val server = MockWebServer()
    private val client = testClient()

    @Before
    fun startServer() {
        server.start()
    }

    @After
    fun stopServer() {
        server.close()
    }

    private fun fetch(
        path: String = CATALOG_PATH,
        maxBytes: Int = MAX_DOCUMENT_BYTES,
        etag: String? = null,
    ): DocumentReply = client.fetchDocument(server.urlOf(path), maxBytes, etag?.let { DocumentValidator(server.urlOf(path), it) })

    // ── 200 ─────────────────────────────────────────────────────────────────

    @Test
    fun `a 200 brings back the body, its etag as sent and the url it came from`() {
        server.enqueue(okResponse(CATALOG_BODY, etag = WEAK_ETAG))

        val reply = fetch()

        assertEquals(200, reply.status)
        assertEquals(CATALOG_BODY, reply.bytes?.decodeToString())
        assertEquals(WEAK_ETAG, reply.etag)
        assertEquals(server.urlOf(CATALOG_PATH), reply.finalUrl)
        assertNull(reply.failure)
        assertFalse(reply.notModified)
    }

    @Test
    fun `every request is a get that names the app and asks for the body uncompressed`() {
        server.enqueue(okResponse(CATALOG_BODY))

        client.fetchDocument(server.urlOf(CATALOG_PATH), MAX_DOCUMENT_BYTES)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals(userAgentFor(BuildConfig.VERSION_NAME), request.headers["User-Agent"])
        assertEquals("identity", request.headers["Accept-Encoding"])
        assertNull(request.headers["If-None-Match"])
        assertNull(request.headers["Accept-Language"])
        assertNull(request.headers["Cookie"])
    }

    @Test
    fun `the user agent is the documented one`() {
        assertEquals(
            "NorthernReel/1.0.0 (Android; +https://github.com/TinkerNorth/northern-reel-android)",
            userAgentFor("1.0.0"),
        )
    }

    @Test
    fun `a body exactly at the limit is read whole`() {
        val body = patternBytes(SMALL_LIMIT)
        server.enqueue(okResponse(body))

        val reply = fetch(maxBytes = SMALL_LIMIT)

        assertNull(reply.failure)
        assertArrayEquals(body, reply.bytes)
    }

    // ── 304 ─────────────────────────────────────────────────────────────────

    @Test
    fun `a saved etag goes out as if-none-match and a 304 means the saved copy is current`() {
        server.enqueue(
            MockResponse
                .Builder()
                .code(304)
                .addHeader("ETag", STRONG_ETAG)
                .build(),
        )

        val reply = fetch(etag = STRONG_ETAG)

        assertEquals(STRONG_ETAG, server.takeRequest().headers["If-None-Match"])
        assertTrue(reply.notModified)
        assertNull(reply.failure)
        assertNull(reply.bytes)
        assertEquals(STRONG_ETAG, reply.etag)
    }

    @Test
    fun `a weak etag goes back exactly as it came`() {
        server.enqueue(statusResponse(304))

        fetch(etag = WEAK_ETAG)

        assertEquals(WEAK_ETAG, server.takeRequest().headers["If-None-Match"])
    }

    @Test
    fun `a 304 to a request that sent no etag is a failure`() {
        server.enqueue(statusResponse(304))

        val reply = fetch()

        assertEquals(FetchFailure.Http(304), reply.failure)
        assertFalse(reply.notModified)
    }

    @Test
    fun `an etag a request header cannot carry is not sent`() {
        server.enqueue(okResponse(CATALOG_BODY))

        val reply = fetch(etag = "\"caf${Char(0xE9)}\"")

        assertNull(server.takeRequest().headers["If-None-Match"])
        assertNull(reply.failure)
    }

    @Test
    fun `only printable ascii etags of a sane length can be echoed`() {
        assertTrue(isEchoableEtag(STRONG_ETAG))
        assertTrue(isEchoableEtag(WEAK_ETAG))
        assertFalse(isEchoableEtag(""))
        assertFalse(isEchoableEtag("\"a${Char(0x0A)}b\""))
        assertFalse(isEchoableEtag("\"${"a".repeat(1024)}\""))
    }

    // ── Statuses ────────────────────────────────────────────────────────────

    @Test
    fun `a missing or gone document is an http failure with its status`() {
        for (code in listOf(404, 410)) {
            server.enqueue(statusResponse(code))

            val reply = fetch()

            assertEquals("$code", FetchFailure.Http(code), reply.failure)
            assertEquals("$code", code, reply.status)
            assertNull("$code", reply.bytes)
        }
    }

    @Test
    fun `a refusal of access is an http failure with its status`() {
        for (code in listOf(401, 403)) {
            server.enqueue(statusResponse(code))

            assertEquals("$code", FetchFailure.Http(code), fetch().failure)
        }
    }

    @Test
    fun `transient statuses come back as they are, because the client itself never retries`() {
        val codes = listOf(408, 429, 500, 502, 503, 504)
        for (code in codes) {
            server.enqueue(statusResponse(code))

            val failure = fetch().failure

            assertEquals("$code", FetchFailure.Http(code), failure)
            assertTrue("$code", failure?.isTransient == true)
        }
        assertEquals(codes.size, server.requestCount)
    }

    @Test
    fun `any other status is a failure`() {
        for (code in listOf(204, 206, 300, 400, 418)) {
            server.enqueue(statusResponse(code))

            assertEquals("$code", FetchFailure.Http(code), fetch().failure)
        }
    }

    // ── Timeouts and broken connections ─────────────────────────────────────

    @Test
    fun `a server that never answers times out`() {
        server.enqueue(unheardResponse())

        val reply = fetch()

        assertEquals(FetchFailure.Timeout, reply.failure)
        assertEquals(0, reply.status)
    }

    @Test
    fun `a body that never comes times out`() {
        server.enqueue(lateBodyResponse(CATALOG_BODY.toByteArray()))

        val reply = fetch()

        assertEquals(FetchFailure.Timeout, reply.failure)
        assertNull(reply.bytes)
    }

    @Test
    fun `a refused connection is an io failure`() {
        val reply = client.fetchDocument(refusedUrl(CATALOG_PATH), MAX_DOCUMENT_BYTES)

        assertEquals(FetchFailure.Io, reply.failure)
        assertEquals(0, reply.status)
    }

    @Test
    fun `a connection closed before the answer is an io failure`() {
        // The JDK's own HTTP stack quietly tries such a request once more, so both tries meet a closed socket.
        repeat(2) { server.enqueue(MockResponse.Builder().onRequestStart(SocketEffect.CloseSocket()).build()) }

        assertEquals(FetchFailure.Io, fetch().failure)
    }

    @Test
    fun `a body cut off before its content length is an io failure`() {
        server.enqueue(cutOffResponse(patternBytes(SMALL_LIMIT)))

        val reply = fetch()

        assertEquals(FetchFailure.Io, reply.failure)
        assertNull(reply.bytes)
    }

    // ── Size limits ─────────────────────────────────────────────────────────

    @Test
    fun `a content length over the limit is refused before the body is read`() {
        // The body would come only after the read timeout: reading any of it would end as a timeout.
        server.enqueue(lateBodyResponse(patternBytes(SMALL_LIMIT + 1)))

        val reply = fetch(maxBytes = SMALL_LIMIT)

        assertEquals(FetchFailure.TooLarge, reply.failure)
        assertEquals(200, reply.status)
        assertNull(reply.bytes)
        assertNull(reply.etag)
    }

    @Test
    fun `a body without a length is cut off as soon as it passes the limit`() {
        server.enqueue(MockResponse.Builder().chunkedBody("x".repeat(SMALL_LIMIT * 4), maxChunkSize = CHUNK_BYTES).build())

        val reply = fetch(maxBytes = SMALL_LIMIT)

        assertEquals(FetchFailure.TooLarge, reply.failure)
        assertNull(reply.bytes)
    }

    @Test
    fun `a body without a length within the limit is read whole`() {
        val body = "y".repeat(SMALL_LIMIT)
        server.enqueue(MockResponse.Builder().chunkedBody(body, maxChunkSize = CHUNK_BYTES).build())

        assertEquals(body, fetch(maxBytes = SMALL_LIMIT).bytes?.decodeToString())
    }

    // ── URLs the client will not request ────────────────────────────────────

    @Test
    fun `a url with a user name or password is refused without a request`() {
        val withUser = "http://reader:secret@localhost:${server.port}$CATALOG_PATH"

        val reply = client.fetchDocument(withUser, MAX_DOCUMENT_BYTES)

        assertEquals(FetchFailure.InvalidUrl, reply.failure)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a file url is refused without touching the file`() {
        val reply = client.fetchDocument("file:///etc/hosts", MAX_DOCUMENT_BYTES)

        assertEquals(FetchFailure.SchemeNotAllowed, reply.failure)
        assertNull(reply.bytes)
    }

    @Test
    fun `plain http is refused where cleartext is not allowed`() {
        val reply = testClient(allowCleartext = false).fetchDocument(server.urlOf(CATALOG_PATH), MAX_DOCUMENT_BYTES)

        assertEquals(FetchFailure.SchemeNotAllowed, reply.failure)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `plain http to a host the platform keeps it from is refused without a request`() {
        val askedAbout = mutableListOf<String>()
        val guarded =
            testClient(cleartextPermitted = { host ->
                askedAbout += host
                false
            })

        val reply = guarded.fetchDocument(server.urlOf(CATALOG_PATH), MAX_DOCUMENT_BYTES)

        assertEquals(FetchFailure.SchemeNotAllowed, reply.failure)
        assertEquals(listOf("localhost"), askedAbout)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a permissive platform cannot broaden the two debug loopback hosts`() {
        val client = testClient(cleartextPermitted = { true })
        listOf("http://[::1]/pack.json", "http://example.org/pack.json").forEach { url ->
            assertEquals(FetchFailure.SchemeNotAllowed, client.fetchDocument(url, MAX_DOCUMENT_BYTES).failure)
        }
    }

    @Test
    fun `https never asks about cleartext`() {
        val askedAbout = mutableListOf<String>()
        val guarded =
            testClient(cleartextPermitted = { host ->
                askedAbout += host
                false
            })

        val reply = guarded.fetchDocument(refusedUrl(CATALOG_PATH).replace("http://", "https://"), MAX_DOCUMENT_BYTES)

        assertEquals(FetchFailure.Io, reply.failure)
        assertEquals(emptyList<String>(), askedAbout)
    }

    @Test
    fun `a relative url is not a request`() {
        assertEquals(FetchFailure.InvalidUrl, client.fetchDocument(CATALOG_PATH, MAX_DOCUMENT_BYTES).failure)
    }

    private companion object {
        const val CATALOG_PATH = "/v1/catalog.json"
        const val CATALOG_BODY = """{"schemaVersion": 1, "packs": []}"""
        const val STRONG_ETAG = "\"5f3c-1a2b\""
        const val WEAK_ETAG = "W/\"5f3c-1a2b\""
        const val SMALL_LIMIT = 4096
        const val CHUNK_BYTES = 64
    }
}
