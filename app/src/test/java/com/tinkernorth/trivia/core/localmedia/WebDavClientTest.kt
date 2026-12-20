// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.localmedia

import com.tinkernorth.trivia.core.sources.MediaSourceKind
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class WebDavClientTest {
    private val server = MockWebServer()
    private lateinit var client: WebDavClient
    private lateinit var folderUrl: String

    @Before
    fun setUp() {
        server.start()
        folderUrl = server.url("/movies").toString().trimEnd('/')
        client =
            WebDavClient(
                appVersion = "1.0.0-test",
                localNetworkAllowed = { true },
                connectTimeoutMs = 2_000,
                readTimeoutMs = 2_000,
            )
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `url normalizer normalizes LAN and HTTPS WebDAV urls and rejects invalid inputs`() {
        assertEquals(
            WebDavResult.Success("http://192.168.1.50:5005/movies"),
            WebDavUrlNormalizer.normalize("192.168.1.50:5005/movies/"),
        )
        assertEquals(
            WebDavResult.Success("http://nas.local/Movies"),
            WebDavUrlNormalizer.normalize("nas.local/Movies/"),
        )
        assertEquals(
            WebDavResult.Success("https://cloud.example.com/dav/movies"),
            WebDavUrlNormalizer.normalize("cloud.example.com/dav/movies/"),
        )
        assertTrue(WebDavUrlNormalizer.requiresLocalNetworkPermission("http://192.168.1.50:5005/movies"))
        assertFalse(WebDavUrlNormalizer.requiresLocalNetworkPermission("http://127.0.0.1:5005/movies"))
        assertFalse(WebDavUrlNormalizer.requiresLocalNetworkPermission("https://cloud.example.com/dav"))

        assertEquals(WebDavResult.Error(WebDavFailure.InvalidUrl), WebDavUrlNormalizer.normalize(""))
        assertEquals(WebDavResult.Error(WebDavFailure.InvalidUrl), WebDavUrlNormalizer.normalize("ftp://nas.local/movies"))
        assertEquals(
            WebDavResult.Error(WebDavFailure.InvalidUrl),
            WebDavUrlNormalizer.normalize("http://user:pass@192.168.1.50:5005/movies"),
        )
    }

    @Test
    fun `basic auth encodes pure Kotlin Base64 and omits header when blank`() {
        assertEquals("Zm9vYmFy", WebDavBasicAuth.encodeBase64("foobar".toByteArray()))
        assertNull(WebDavBasicAuth.encodeHeaderOrNull("", ""))
        assertEquals("Basic bmFzOnNlY3JldA==", WebDavBasicAuth.encodeHeaderOrNull("nas", "secret"))
    }

    @Test
    fun `fetchMovies sends PROPFIND Depth 1 with Basic Auth, parses 207 XML, and pairs sibling artwork`() {
        server.enqueue(
            MockResponse
                .Builder()
                .code(207)
                .addHeader("Content-Type", "application/xml; charset=utf-8")
                .body(SAMPLE_MULTISTATUS_XML)
                .build(),
        )

        val config =
            LocalMediaConfig(
                deviceScanEnabled = false,
                webDavUrl = folderUrl,
                webDavUsername = "nas",
                webDavPassword = "secret",
            )
        val result = client.fetchMovies(config)

        assertTrue("Expected WebDavResult.Success but got $result", result is WebDavResult.Success)
        val movies = (result as WebDavResult.Success).value
        assertEquals(3, movies.size)

        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("PROPFIND", request.method)
        assertEquals("/movies/", request.target)
        assertEquals("1", request.headers["Depth"])
        assertEquals("NorthernReel/1.0.0-test", request.headers["User-Agent"])
        assertEquals("Basic bmFzOnNlY3JldA==", request.headers["Authorization"])

        val bttf = movies.first { it.name == "Back to the Future" }
        assertEquals(MediaSourceKind.LOCAL_MEDIA, bttf.sourceKind)
        assertEquals(1985, bttf.year)
        assertEquals("4K HDR", bttf.videoBadge)
        assertEquals("Dolby Atmos", bttf.audioBadge)
        assertEquals(
            "$folderUrl/Back.to.the.Future.1985.2160p.UHD.BluRay.HDR.TrueHD.Atmos.x265.mkv",
            bttf.externalPlaybackUri,
        )
        assertEquals(
            "$folderUrl/Back.to.the.Future.1985.2160p.UHD.BluRay.HDR.TrueHD.Atmos.x265-poster.jpg",
            bttf.primaryImageUrl,
        )
        assertEquals(
            "$folderUrl/Back.to.the.Future.1985.2160p.UHD.BluRay.HDR.TrueHD.Atmos.x265-fanart.jpg",
            bttf.backdropImageUrl,
        )

        val inception = movies.first { it.name == "Inception" }
        assertEquals(2010, inception.year)
        assertEquals("1080p", inception.videoBadge)
        assertEquals("DTS-HD", inception.audioBadge)
        assertEquals("$folderUrl/Inception%20(2010)%201080p%20DTS-HD.mp4", inception.externalPlaybackUri)
        assertEquals("$folderUrl/Inception%20(2010)%201080p%20DTS-HD.jpg", inception.primaryImageUrl)
        assertNull(inception.backdropImageUrl)

        val alien = movies.first { it.name == "Alien" }
        assertEquals(1979, alien.year)
        assertEquals("$folderUrl/Alien.1979.m4v", alien.externalPlaybackUri)
        assertEquals("video-thumb://$folderUrl/Alien.1979.m4v", alien.primaryImageUrl)
        assertNull(alien.backdropImageUrl)
    }

    @Test
    fun `probeFolder accepts 207 and 200 responses and maps 401, 404, and 500 errors`() {
        server.enqueue(
            MockResponse
                .Builder()
                .code(207)
                .body(SAMPLE_MULTISTATUS_XML)
                .build(),
        )
        val probe207 = client.probeFolder(folderUrl, username = "nas", password = "secret")
        assertTrue(probe207 is WebDavResult.Success)
        val info = (probe207 as WebDavResult.Success).value
        assertEquals(folderUrl, info.normalizedUrl)
        assertEquals(3, info.videoCount)

        server.enqueue(mockResponse(200, ""))
        val probe200 = client.probeFolder(folderUrl)
        assertTrue(probe200 is WebDavResult.Success)
        assertEquals(0, (probe200 as WebDavResult.Success).value.videoCount)

        server.enqueue(mockResponse(401, "Unauthorized"))
        assertEquals(WebDavResult.Error(WebDavFailure.Unauthorized), client.probeFolder(folderUrl))

        server.enqueue(mockResponse(404, "Not Found"))
        assertEquals(WebDavResult.Error(WebDavFailure.NotFound), client.probeFolder(folderUrl))

        server.enqueue(mockResponse(500, "Server Error"))
        assertEquals(WebDavResult.Error(WebDavFailure.Http(500)), client.probeFolder(folderUrl))
    }

    @Test
    fun `handles unprefixed DAV XML, chunked responses, relative hrefs, and redirects`() {
        server.enqueue(
            MockResponse
                .Builder()
                .code(301)
                .addHeader("Location", "/library/")
                .build(),
        )
        val unprefixedXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <multistatus xmlns="DAV:">
              <response>
                <href>/library/</href>
                <propstat><prop><resourcetype><collection/></resourcetype></prop></propstat>
              </response>
              <response>
                <href>Blade.Runner.2049.2017.2160p.DV.Atmos.mkv</href>
                <propstat>
                  <prop>
                    <resourcetype/>
                    <getcontentlength>12345678</getcontentlength>
                    <getlastmodified>Tue, 10 Dec 2024 18:30:00 GMT</getlastmodified>
                  </prop>
                </propstat>
              </response>
              <response>
                <href>poster.jpg</href>
                <propstat><prop><resourcetype/></prop></propstat>
              </response>
              <response>
                <href>fanart.webp</href>
                <propstat><prop><resourcetype/></prop></propstat>
              </response>
            </multistatus>
            """.trimIndent()
        server.enqueue(
            MockResponse
                .Builder()
                .code(207)
                .chunkedBody(unprefixedXml, maxChunkSize = 32)
                .build(),
        )

        val result = client.fetchMovies(LocalMediaConfig(deviceScanEnabled = false, webDavUrl = folderUrl))
        assertTrue(result is WebDavResult.Success)
        val movies = (result as WebDavResult.Success).value
        assertEquals(1, movies.size)
        val bladeRunner = movies.single()
        val libraryBase = server.url("/library").toString().trimEnd('/')
        assertEquals("Blade Runner 2049", bladeRunner.name)
        assertEquals(2017, bladeRunner.year)
        assertEquals("4K Dolby Vision", bladeRunner.videoBadge)
        assertEquals("Dolby Atmos", bladeRunner.audioBadge)
        assertEquals("$libraryBase/Blade.Runner.2049.2017.2160p.DV.Atmos.mkv", bladeRunner.externalPlaybackUri)
        assertEquals("$libraryBase/poster.jpg", bladeRunner.primaryImageUrl)
        assertEquals("$libraryBase/fanart.webp", bladeRunner.backdropImageUrl)
    }

    @Test
    fun `blocks LAN WebDAV requests when local network permission is denied`() {
        val blockedClient =
            WebDavClient(
                appVersion = "1.0.0-test",
                localNetworkAllowed = { false },
            )
        assertEquals(
            WebDavResult.Error(WebDavFailure.LocalNetworkRequired),
            blockedClient.probeFolder("http://192.168.1.50:5005/movies"),
        )
    }

    private fun mockResponse(
        code: Int,
        body: String,
    ): MockResponse =
        MockResponse
            .Builder()
            .code(code)
            .body(body)
            .build()

    private companion object {
        val SAMPLE_MULTISTATUS_XML =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/movies/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Extras/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Back.to.the.Future.1985.2160p.UHD.BluRay.HDR.TrueHD.Atmos.x265.mkv</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>4294967296</D:getcontentlength>
                    <D:getlastmodified>Mon, 01 Jan 2024 12:00:00 GMT</D:getlastmodified>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Back.to.the.Future.1985.2160p.UHD.BluRay.HDR.TrueHD.Atmos.x265-poster.jpg</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>245760</D:getcontentlength>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Back.to.the.Future.1985.2160p.UHD.BluRay.HDR.TrueHD.Atmos.x265-fanart.jpg</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>512000</D:getcontentlength>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Inception%20(2010)%201080p%20DTS-HD.mp4</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>2147483648</D:getcontentlength>
                    <D:getlastmodified>Wed, 15 May 2024 09:00:00 GMT</D:getlastmodified>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Inception%20(2010)%201080p%20DTS-HD.jpg</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>128000</D:getcontentlength>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Alien.1979.m4v</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>1500000000</D:getcontentlength>
                    <D:getlastmodified>Fri, 10 Nov 2023 20:00:00 GMT</D:getlastmodified>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/readme.txt</D:href>
                <D:propstat>
                  <D:prop><D:resourcetype/></D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
            </D:multistatus>
            """.trimIndent()
    }
}
