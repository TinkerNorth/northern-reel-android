// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.localmedia

import com.tinkernorth.trivia.core.net.TestTls
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.tls.HandshakeCertificates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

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

    @Test
    fun `url normalizer requires local network permission for local DNS suffixes and single-label hosts`() {
        val localLanUrls =
            listOf(
                "http://nas.lan/movies",
                "http://nas.home.arpa/movies",
                "http://nas.home/movies",
                "http://nas.internal/movies",
                "http://synology/movies",
            )
        for (url in localLanUrls) {
            assertTrue(
                "Expected requiresLocalNetworkPermission to be true for $url",
                WebDavUrlNormalizer.requiresLocalNetworkPermission(url),
            )
        }

        assertFalse(WebDavUrlNormalizer.requiresLocalNetworkPermission("http://localhost:5005/movies"))
        assertFalse(WebDavUrlNormalizer.requiresLocalNetworkPermission("http://127.0.0.1:5005/movies"))
    }

    @Test
    fun `blocks https to http redirect downgrades with InvalidUrl`() {
        val secureServer = MockWebServer()
        secureServer.useHttps(TestTls.server.sslSocketFactory())
        secureServer.start()
        try {
            val secureFolderUrl = secureServer.url("/movies").toString().trimEnd('/')
            val plainTargetUrl = server.url("/movies/").toString()
            secureServer.enqueue(
                MockResponse
                    .Builder()
                    .code(302)
                    .addHeader("Location", plainTargetUrl)
                    .build(),
            )
            server.enqueue(mockResponse(207, SAMPLE_MULTISTATUS_XML))

            val tlsClient = createTlsClient()
            val result = tlsClient.probeFolder(secureFolderUrl, username = "nas", password = "secret")

            assertEquals(WebDavResult.Error(WebDavFailure.InvalidUrl), result)
            assertEquals(0, server.requestCount)
        } finally {
            secureServer.close()
        }
    }

    @Test
    fun `preserves Authorization header across same-host http to https redirect upgrade`() {
        val secureServer = MockWebServer()
        secureServer.useHttps(TestTls.server.sslSocketFactory())
        secureServer.start()
        try {
            val secureTargetUrl = secureServer.url("/movies/").toString()
            server.enqueue(
                MockResponse
                    .Builder()
                    .code(301)
                    .addHeader("Location", secureTargetUrl)
                    .build(),
            )
            secureServer.enqueue(mockResponse(207, SAMPLE_MULTISTATUS_XML))

            val tlsClient = createTlsClient()
            val result = tlsClient.probeFolder(folderUrl, username = "nas", password = "secret")

            assertTrue("Expected WebDavResult.Success but got $result", result is WebDavResult.Success)
            val expectedAuth = WebDavBasicAuth.encodeHeaderOrNull("nas", "secret")
            val initialRequest = server.takeRequest(1, TimeUnit.SECONDS)!!
            val upgradedRequest = secureServer.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals(expectedAuth, initialRequest.headers["Authorization"])
            assertEquals(expectedAuth, upgradedRequest.headers["Authorization"])
        } finally {
            secureServer.close()
        }
    }

    @Test
    fun `resolveHref percent-encodes unencoded square brackets for valid artwork URIs`() {
        val base = "http://192.168.1.50:5005/movies/"
        val expected = "http://192.168.1.50:5005/movies/%5BYTS%5D%20Movie%20%5B1080p%5D.jpg"

        val relativeResolved = WebDavClient.resolveHref(base, "[YTS] Movie [1080p].jpg")
        assertEquals(expected, relativeResolved)
        assertEquals(expected, URI(requireNotNull(relativeResolved)).toURL().toString())

        val absolutePathResolved = WebDavClient.resolveHref(base, "/movies/[YTS] Movie [1080p].jpg")
        assertEquals(expected, absolutePathResolved)
        assertEquals(expected, URI(requireNotNull(absolutePathResolved)).toURL().toString())
    }

    @Test
    fun `closes underlying raw and SSL sockets when TLS handshake fails`() {
        val secureServer = MockWebServer()
        secureServer.useHttps(TestTls.server.sslSocketFactory())
        secureServer.start()
        try {
            val secureFolderUrl = secureServer.url("/movies").toString().trimEnd('/')
            val untrustedFactory = HandshakeCertificates.Builder().build().sslSocketFactory()
            val trackingFactory = TrackingSslSocketFactory(untrustedFactory)
            val untrustedClient =
                WebDavClient(
                    appVersion = "1.0.0-test",
                    localNetworkAllowed = { true },
                    connectTimeoutMs = 2_000,
                    readTimeoutMs = 2_000,
                    sslSocketFactory = trackingFactory,
                    hostnameVerifier = HostnameVerifier { host, session -> acceptTestHost(host, session) },
                )

            val result = untrustedClient.probeFolder(secureFolderUrl)

            val isUnreachable = result is WebDavResult.Error && result.failure is WebDavFailure.Unreachable
            assertTrue("Expected Unreachable on TLS handshake failure, got $result", isUnreachable)
            assertEquals(1, trackingFactory.rawSockets.size)
            assertEquals(1, trackingFactory.sslSockets.size)
            assertTrue("Underlying raw socket must be closed", trackingFactory.rawSockets.single().isClosed)
            assertTrue("SSL socket must be closed", trackingFactory.sslSockets.single().isClosed)
        } finally {
            secureServer.close()
        }
    }

    @Test
    fun `fetchFolderListing filters noise directories, parent paths, and cross-origin collections`() {
        val otherOriginUrl = "http://other-nas.local:5005/movies/ExternalMovie/"
        val nestedRootXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/movies/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>$otherOriginUrl</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/.Spotlight-V100/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/@eaDir/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/%23recycle/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Extras/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Featurettes/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Trailers/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Subtitles/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Subs/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Sample/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Samples/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Bonus/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Deleted%20Scenes/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Behind%20the%20Scenes/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/System%20Volume%20Information/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/Inception%20(2010)/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/movies/The%20Matrix%20(1999)/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
            """.trimIndent()
        server.enqueue(mockResponse(207, nestedRootXml))

        val config = LocalMediaConfig(deviceScanEnabled = false, webDavUrl = folderUrl)
        val listing = (client.fetchFolderListing(config) as WebDavResult.Success).value
        assertTrue(listing.movies.isEmpty())
        assertEquals(
            listOf("$folderUrl/Inception%20(2010)", "$folderUrl/The%20Matrix%20(1999)"),
            listing.childCollectionUrls,
        )
    }

    @Test
    fun `fetchFolderListing strips auth and returns empty child collections on cross-origin root redirect`() {
        val foreignServer = MockWebServer()
        foreignServer.start()
        try {
            val foreignFolderUrl = foreignServer.url("/movies").toString().trimEnd('/')
            server.enqueue(
                MockResponse
                    .Builder()
                    .code(302)
                    .addHeader("Location", "$foreignFolderUrl/")
                    .build(),
            )
            val foreignSubfoldersXml =
                """
                <?xml version="1.0" encoding="utf-8"?>
                <D:multistatus xmlns:D="DAV:">
                  <D:response>
                    <D:href>/movies/</D:href>
                    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/movies/SecretMovie/</D:href>
                    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                  </D:response>
                </D:multistatus>
                """.trimIndent()
            foreignServer.enqueue(mockResponse(207, foreignSubfoldersXml))

            val config =
                LocalMediaConfig(
                    deviceScanEnabled = false,
                    webDavUrl = folderUrl,
                    webDavUsername = "nas",
                    webDavPassword = "secret",
                )
            val listing = (client.fetchFolderListing(config) as WebDavResult.Success).value

            assertTrue(listing.childCollectionUrls.isEmpty())
            val initialRequest = server.takeRequest(1, TimeUnit.SECONDS)!!
            val redirectedRequest = foreignServer.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("Basic bmFzOnNlY3JldA==", initialRequest.headers["Authorization"])
            assertNull(redirectedRequest.headers["Authorization"])

            assertTrue(client.isAuthCompatible(folderUrl, "$folderUrl/Inception"))
            assertTrue(client.isAuthCompatible("http://nas.local:5005/movies", "https://nas.local/movies/Inception"))
            assertFalse(client.isAuthCompatible(folderUrl, "$foreignFolderUrl/SecretMovie"))
            assertFalse(client.isAuthCompatible("https://nas.local/movies", "http://nas.local/movies/Inception"))
        } finally {
            foreignServer.close()
        }
    }

    private fun createTlsClient(): WebDavClient =
        WebDavClient(
            appVersion = "1.0.0-test",
            localNetworkAllowed = { true },
            connectTimeoutMs = 2_000,
            readTimeoutMs = 2_000,
            sslSocketFactory = TestTls.trustingClient.sslSocketFactory(),
            hostnameVerifier = HostnameVerifier { host, session -> acceptTestHost(host, session) },
        )

    private fun acceptTestHost(
        hostname: String,
        session: SSLSession,
    ): Boolean = hostname.equals("localhost", ignoreCase = true) && session.isValid

    private class TrackingSslSocketFactory(
        private val delegate: SSLSocketFactory,
    ) : SSLSocketFactory() {
        val rawSockets = mutableListOf<Socket>()
        val sslSockets = mutableListOf<SSLSocket>()

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(
            socket: Socket,
            host: String,
            port: Int,
            autoClose: Boolean,
        ): Socket {
            rawSockets += socket
            val created = delegate.createSocket(socket, host, port, autoClose) as SSLSocket
            sslSockets += created
            return created
        }

        override fun createSocket(
            host: String,
            port: Int,
        ): Socket = delegate.createSocket(host, port)

        override fun createSocket(
            host: String,
            port: Int,
            localHost: InetAddress,
            localPort: Int,
        ): Socket = delegate.createSocket(host, port, localHost, localPort)

        override fun createSocket(
            host: InetAddress,
            port: Int,
        ): Socket = delegate.createSocket(host, port)

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int,
        ): Socket = delegate.createSocket(address, port, localAddress, localPort)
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
