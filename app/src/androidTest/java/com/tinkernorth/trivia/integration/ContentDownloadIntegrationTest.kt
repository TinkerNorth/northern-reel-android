// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.integration

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.trivia.BuildConfig
import com.tinkernorth.trivia.core.content.parseCatalog
import com.tinkernorth.trivia.core.content.parsePack
import com.tinkernorth.trivia.core.model.Catalog
import com.tinkernorth.trivia.core.model.Pack
import com.tinkernorth.trivia.core.model.Parsed
import com.tinkernorth.trivia.core.model.appVersionOf
import com.tinkernorth.trivia.core.net.DocumentGateway
import com.tinkernorth.trivia.core.net.DocumentReply
import com.tinkernorth.trivia.core.net.FetchFailure
import com.tinkernorth.trivia.core.net.MAX_DOCUMENT_BYTES
import com.tinkernorth.trivia.core.net.MAX_IMAGE_BYTES
import com.tinkernorth.trivia.core.net.TriviaHttpClient
import com.tinkernorth.trivia.di.AppModule
import com.tinkernorth.trivia.source.catalog.CatalogFetch
import com.tinkernorth.trivia.source.catalog.HttpCatalogGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress

/**
 * The HTTP client on a device, against a server running in this process on 127.0.0.1: Android's own
 * HttpURLConnection rather than the JDK's that the JVM tests use, the debug build's network security
 * config (plain HTTP to 127.0.0.1 and localhost only) and the device's file system. A catalog, the pack
 * it lists and a picture the pack shows are fetched the way preparing a pack fetches them.
 */
@RunWith(AndroidJUnit4::class)
class ContentDownloadIntegrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val client = TriviaHttpClient(allowCleartext = BuildConfig.DEBUG)
    private val json = AppModule.provideJson()
    private val folder = File(context.cacheDir, "integration")

    // No local network permission is granted: Android does not gate loopback, so the server in this
    // process is reachable without it, on Android 17 too.
    @Before
    fun startServer() {
        folder.mkdirs()
        server.dispatcher = SampleServer()
        server.start(InetAddress.getByName(LOOPBACK), 0)
    }

    @After
    fun stopServer() {
        server.close()
        folder.deleteRecursively()
    }

    private fun url(path: String): String = "http://$LOOPBACK:${server.port}$path"

    private fun readCatalog(reply: DocumentReply): Catalog {
        val parsed = parseCatalog(reply.bytes!!, reply.finalUrl, appVersionOf(BuildConfig.VERSION_NAME), json, BuildConfig.DEBUG)
        return (parsed as Parsed.Ok).model
    }

    private fun readPack(reply: DocumentReply): Pack {
        val parsed = parsePack(reply.bytes!!, reply.finalUrl, json, BuildConfig.DEBUG)
        return (parsed as Parsed.Ok).model
    }

    @Test
    fun catalog_pack_and_picture_arrive_through_the_platform_http_stack() {
        val catalogReply = client.fetchDocument(url("/v1/catalog.json"), MAX_DOCUMENT_BYTES)
        assertNull(catalogReply.failure)
        assertEquals(url(CATALOG_PATH), catalogReply.finalUrl)
        val entry = readCatalog(catalogReply).packs.single()
        assertEquals(url(PACK_PATH), entry.url)

        val question = readPack(client.fetchDocument(entry.url, MAX_DOCUMENT_BYTES)).questions.single()
        val pictureUrl = question.common.image!!
        assertEquals(url(PICTURE_PATH), pictureUrl)

        val target = File(folder, "picture.png")
        val download = client.download(pictureUrl, target, MAX_IMAGE_BYTES.toLong())
        assertNull(download.failure)
        assertEquals(PICTURE.size.toLong(), download.bytesWritten)
        assertArrayEquals(PICTURE, target.readBytes())
        assertFalse(File(folder, "picture.png.tmp").exists())
    }

    @Test
    fun requests_name_the_app_and_ask_for_bodies_uncompressed() {
        client.fetchDocument(url(CATALOG_PATH), MAX_DOCUMENT_BYTES)

        val request = server.takeRequest()
        val userAgent = "NorthernReel/${BuildConfig.VERSION_NAME} (Android; +https://github.com/TinkerNorth/northern-reel-android)"
        assertEquals(userAgent, request.headers["User-Agent"])
        // Android's stack asks for gzip on its own unless the request says otherwise.
        assertEquals("identity", request.headers["Accept-Encoding"])
    }

    @Test
    fun the_catalog_gateway_revalidates_its_saved_copy_with_the_etag() {
        val gateway = HttpCatalogGateway(DocumentGateway(client, Dispatchers.IO), json, context, BuildConfig.DEBUG, Dispatchers.IO)

        val first = runBlocking { gateway.fetchCatalog(url(CATALOG_PATH)) }
        val second = runBlocking { gateway.fetchCatalog(url(CATALOG_PATH)) }

        assertEquals(listOf("night"), (first as CatalogFetch.Fresh).catalog.packs.map { it.id })
        assertEquals(first, second)
        assertNull(server.takeRequest().headers["If-None-Match"])
        assertEquals(ETAG, server.takeRequest().headers["If-None-Match"])
    }

    @Test
    fun a_download_past_its_limit_leaves_no_partial_file() {
        val target = File(folder, "huge.png")

        val download = client.download(url(HUGE_PATH), target, maxBytes = PICTURE.size.toLong())

        assertEquals(FetchFailure.TooLarge, download.failure)
        assertFalse(target.exists())
        assertFalse(File(folder, "huge.png.tmp").exists())
    }

    @Test
    fun a_body_cut_short_is_a_broken_connection() {
        val target = File(folder, "cut.png")

        val download = client.download(url(CUT_PATH), target, MAX_IMAGE_BYTES.toLong())

        assertEquals(FetchFailure.Io, download.failure)
        assertFalse(target.exists())
        assertFalse(File(folder, "cut.png.tmp").exists())
    }

    @Test
    fun plain_http_to_a_host_the_network_security_config_does_not_list_is_refused() {
        val reply = client.fetchDocument("http://$UNLISTED_LOOPBACK:${server.port}$CATALOG_PATH", MAX_DOCUMENT_BYTES)

        assertEquals(FetchFailure.SchemeNotAllowed, reply.failure)
        assertEquals(0, server.requestCount)
    }

    // A tiny trivia server: the catalog moved under /trivia, one pack, one picture, and two files that
    // go wrong in transit.
    private class SampleServer : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
            when (request.url.encodedPath) {
                "/v1/catalog.json" ->
                    MockResponse
                        .Builder()
                        .code(301)
                        .addHeader("Location", CATALOG_PATH)
                        .build()
                CATALOG_PATH -> catalog(request)
                PACK_PATH -> MockResponse.Builder().body(PACK_JSON).build()
                PICTURE_PATH -> MockResponse.Builder().body(Buffer().write(PICTURE)).build()
                HUGE_PATH -> MockResponse.Builder().chunkedBody(Buffer().write(PICTURE + PICTURE), maxChunkSize = CHUNK_BYTES).build()
                CUT_PATH ->
                    MockResponse
                        .Builder()
                        .body(Buffer().write(PICTURE))
                        .onResponseBody(SocketEffect.CloseSocket())
                        .build()
                else -> MockResponse.Builder().code(404).build()
            }

        private fun catalog(request: RecordedRequest): MockResponse =
            if (request.headers["If-None-Match"] == ETAG) {
                MockResponse
                    .Builder()
                    .code(304)
                    .addHeader("ETag", ETAG)
                    .build()
            } else {
                MockResponse
                    .Builder()
                    .body(CATALOG_JSON)
                    .addHeader("ETag", ETAG)
                    .build()
            }
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"

        // Loopback too, but not one of the two hosts the debug network security config lets plain HTTP reach.
        const val UNLISTED_LOOPBACK = "127.0.0.2"
        const val CATALOG_PATH = "/trivia/v1/catalog.json"
        const val PACK_PATH = "/trivia/v1/packs/night.json"
        const val PICTURE_PATH = "/trivia/v1/media/night/crown.png"
        const val HUGE_PATH = "/trivia/v1/media/night/huge.png"
        const val CUT_PATH = "/trivia/v1/media/night/cut.png"
        const val ETAG = "\"night-1\""
        const val CHUNK_BYTES = 4096
        const val CATALOG_JSON = """{"schemaVersion": 1, "packs": [{"id": "night", "title": "Movie night", "url": "packs/night.json"}]}"""
        const val PACK_JSON =
            """{"schemaVersion": 1, "questions": [{"id": "q1", "type": "true_false", "statement": "Nemo is a clownfish.",""" +
                """ "answer": true, "image": "../media/night/crown.png"}]}"""

        // Long enough to cross many reads of the copy buffer.
        val PICTURE = ByteArray(300_000) { index -> (index * 31 % 251).toByte() }
    }
}
