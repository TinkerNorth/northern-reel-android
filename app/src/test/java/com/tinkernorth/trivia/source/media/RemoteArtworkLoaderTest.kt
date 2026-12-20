// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.media

import android.graphics.Bitmap
import com.tinkernorth.trivia.core.net.BYTES_PER_MB
import com.tinkernorth.trivia.core.net.urlOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RemoteArtworkLoaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()

    @Before
    fun setUp() {
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun fakeBitmap(bytes: Int = 1024): Bitmap =
        mockk {
            every { allocationByteCount } returns bytes
            every { isRecycled } returns false
        }

    @Test
    fun `memory cache stays capped at 48 MiB and scales on smaller heaps`() {
        assertEquals(48 * BYTES_PER_MB, artworkCacheBytes(512))
        assertEquals(48 * BYTES_PER_MB, artworkCacheBytes(0))
        assertEquals(128 * BYTES_PER_MB / 6, artworkCacheBytes(128))
    }

    @Test
    fun `asset path helper strips prefix and blocks traversal`() {
        assertEquals("demo_movies/chrono_drift_poster.webp", assetPathFromUrl("asset:///demo_movies/chrono_drift_poster.webp"))
        assertNull(assetPathFromUrl("asset:///../secret.txt"))
        assertNull(assetPathFromUrl("asset:///"))
        assertNull(assetPathFromUrl("https://example.com/poster.jpg"))
        assertTrue(isRemoteArtworkUrl("http://192.168.1.5:8096/Items/1/Images/Primary"))
        assertTrue(isRemoteArtworkUrl("https://media.example.com/Items/1/Images/Backdrop"))
        assertFalse(isRemoteArtworkUrl("asset:///demo_movies/poster.webp"))
        assertFalse(isRemoteArtworkUrl("file:///etc/hosts"))
    }

    @Test
    fun `remote artwork downloads to disk cache, reuses memory and disk caches, and deduplicates in flight`() =
        runTest {
            val cacheDir = File(folder.root, "jellyfin_art")
            val requests = AtomicInteger()
            val arrived = CountDownLatch(1)
            val release = CountDownLatch(1)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        requests.incrementAndGet()
                        arrived.countDown()
                        release.await(5, TimeUnit.SECONDS)
                        return MockResponse.Builder().body(Buffer().write("fake-image-bytes".toByteArray())).build()
                    }
                }
            val url = server.urlOf("/Items/42/Images/Backdrop")
            val bitmap = fakeBitmap()
            val loader =
                RemoteArtworkLoader(
                    memoryCacheBytes = 4 * BYTES_PER_MB,
                    io = Dispatchers.IO,
                    diskCacheDir = { cacheDir },
                    decodeAsset = { _, _, _ -> null },
                    decodeFile = { file, _, _ -> if (file.readText() == "fake-image-bytes") bitmap else null },
                )

            val first = async(Dispatchers.IO) { loader.load(url, 1920, 1080) }
            val second = async(Dispatchers.IO) { loader.load(url, 1920, 1080) }
            assertTrue(arrived.await(5, TimeUnit.SECONDS))
            release.countDown()
            val results = listOf(first, second).awaitAll()

            assertSame(bitmap, results[0])
            assertSame(bitmap, results[1])
            assertEquals(1, requests.get())
            assertTrue(File(cacheDir, artworkDiskCacheName(url)).isFile)
            assertSame(bitmap, loader.peek(url, 1920, 1080))

            // A fresh loader with empty memory cache hits the disk cache without another HTTP request.
            val freshLoader =
                RemoteArtworkLoader(
                    memoryCacheBytes = 4 * BYTES_PER_MB,
                    io = Dispatchers.IO,
                    diskCacheDir = { cacheDir },
                    decodeAsset = { _, _, _ -> null },
                    decodeFile = { file, _, _ -> if (file.readText() == "fake-image-bytes") bitmap else null },
                )
            assertSame(bitmap, freshLoader.load(url, 1920, 1080))
            assertEquals(1, requests.get())
        }

    @Test
    fun `asset urls decode through the asset decoder and invalid or missing urls return null without throwing`() =
        runTest {
            val demoBitmap = fakeBitmap()
            val askedAssets = mutableListOf<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(404).build()
                }
            val loader =
                RemoteArtworkLoader(
                    memoryCacheBytes = 4 * BYTES_PER_MB,
                    io = Dispatchers.IO,
                    diskCacheDir = { File(folder.root, "jellyfin_art") },
                    decodeAsset = { path, _, _ ->
                        askedAssets += path
                        demoBitmap
                    },
                    decodeFile = { _, _, _ -> null },
                )

            assertSame(demoBitmap, loader.load("asset:///demo_movies/chrono_drift_poster.webp", 600, 900))
            assertSame(demoBitmap, loader.load("asset:///demo_movies/chrono_drift_poster.webp", 600, 900))
            assertEquals(listOf("demo_movies/chrono_drift_poster.webp"), askedAssets)

            assertNull(loader.load(null))
            assertNull(loader.load("   "))
            assertNull(loader.load("ftp://example.com/poster.png"))
            assertNull(loader.load("http://[::1"))
            assertNull(loader.load(server.urlOf("/missing.jpg")))
        }

    @Test
    fun `registered url headers are sent on matching requests, respect path boundaries, and stop when cleared`() =
        runTest {
            val cacheDir = File(folder.root, "auth_art")
            val recordedHeaders = mutableListOf<Pair<String?, String?>>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        recordedHeaders += request.headers["Authorization"] to request.headers["X-Plex-Token"]
                        return MockResponse.Builder().body(Buffer().write("auth-bytes".toByteArray())).build()
                    }
                }
            val basePrefix = server.urlOf("").trimEnd('/')
            val bitmap = fakeBitmap()
            val loader =
                RemoteArtworkLoader(
                    memoryCacheBytes = 4 * BYTES_PER_MB,
                    io = Dispatchers.IO,
                    diskCacheDir = { cacheDir },
                    decodeAsset = { _, _, _ -> null },
                    decodeFile = { file, _, _ -> if (file.readText() == "auth-bytes") bitmap else null },
                )

            // Boundary check prevents leaking credentials to another host sharing a prefix string.
            loader.registerUrlHeaders("http://192.168.1.1", mapOf("Authorization" to "Basic secret"))
            assertEquals(mapOf("Authorization" to "Basic secret"), loader.headersForUrl("http://192.168.1.1/image/1"))
            assertEquals(emptyMap<String, String>(), loader.headersForUrl("http://192.168.1.100/image/1"))

            // More specific prefix overrides broader prefix header.
            loader.registerUrlHeaders(basePrefix, mapOf("Authorization" to "Basic base", "X-Plex-Token" to "base-tok"))
            loader.registerUrlHeaders("$basePrefix/image", mapOf("Authorization" to "Basic kodi-specific"))

            assertSame(bitmap, loader.load("$basePrefix/image/poster1.jpg", 600, 900))
            assertEquals(listOf("Basic kodi-specific" to "base-tok"), recordedHeaders)

            loader.clearUrlHeaders("$basePrefix/image")
            loader.clearUrlHeaders(basePrefix)
            assertSame(bitmap, loader.load("$basePrefix/image/poster2.jpg", 600, 900))
            assertEquals(null to null, recordedHeaders.last())
        }

    @Test
    fun `video-thumb and content video urls decode via video thumbnail callback and reuse memory cache`() =
        runTest {
            val cacheDir = File(folder.root, "video_thumb_art")
            val thumbBitmap =
                mockk<Bitmap> {
                    every { allocationByteCount } returns 1024
                    every { isRecycled } returns false
                    every { compress(any(), any(), any()) } answers {
                        thirdArg<java.io.OutputStream>().write("cached-thumb".toByteArray())
                        true
                    }
                }
            val requestedTargets = mutableListOf<String>()
            val loader =
                RemoteArtworkLoader(
                    memoryCacheBytes = 4 * BYTES_PER_MB,
                    io = Dispatchers.IO,
                    diskCacheDir = { cacheDir },
                    decodeAsset = { _, _, _ -> null },
                    decodeFile = { file, _, _ -> if (file.readText() == "cached-thumb") thumbBitmap else null },
                    decodeVideoThumbnail = { target, _, _, _ ->
                        requestedTargets += target
                        thumbBitmap
                    },
                )

            assertTrue(LocalVideoThumbnailDecoder.isVideoThumbUrl("video-thumb://content://media/external/video/media/7"))
            assertEquals(
                "content://media/external/video/media/7",
                LocalVideoThumbnailDecoder.videoTargetFromUrl("video-thumb://content://media/external/video/media/7"),
            )
            assertTrue(LocalVideoThumbnailDecoder.isLocalVideoUrl("content://media/external/video/media/7"))
            assertTrue(LocalVideoThumbnailDecoder.isLocalVideoUrl("file:///storage/usb/Movie.mkv"))
            assertFalse(LocalVideoThumbnailDecoder.isLocalVideoUrl("file:///etc/hosts"))
            assertTrue(LocalVideoThumbnailDecoder.isLocalImageUrl("file:///storage/usb/poster.jpg"))
            assertFalse(LocalVideoThumbnailDecoder.isLocalImageUrl("file:///storage/usb/Movie.mkv"))

            val thumbUrl = "video-thumb://content://media/external/video/media/7"
            assertSame(thumbBitmap, loader.load(thumbUrl, 600, 900))
            assertSame(thumbBitmap, loader.load(thumbUrl, 600, 900))
            assertEquals(listOf("content://media/external/video/media/7"), requestedTargets)
            assertSame(thumbBitmap, loader.peek(thumbUrl, 600, 900))
            assertTrue(File(cacheDir, artworkDiskCacheName(thumbUrl)).isFile)

            // Fresh loader hits disk cache without re-running MediaMetadataRetriever.
            val freshLoader =
                RemoteArtworkLoader(
                    memoryCacheBytes = 4 * BYTES_PER_MB,
                    io = Dispatchers.IO,
                    diskCacheDir = { cacheDir },
                    decodeAsset = { _, _, _ -> null },
                    decodeFile = { file, _, _ -> if (file.readText() == "cached-thumb") thumbBitmap else null },
                    decodeVideoThumbnail = { _, _, _, _ -> error("disk cache should have satisfied thumbnail load") },
                )
            assertSame(thumbBitmap, freshLoader.load(thumbUrl, 600, 900))

            // Non-media file URLs remain rejected safely.
            assertNull(loader.load("file:///etc/hosts", 600, 900))
        }
}
