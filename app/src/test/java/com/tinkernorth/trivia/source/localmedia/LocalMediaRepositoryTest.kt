// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.localmedia

import android.content.Context
import com.tinkernorth.trivia.core.localmedia.WebDavBasicAuth
import com.tinkernorth.trivia.core.localmedia.WebDavClient
import com.tinkernorth.trivia.core.localmedia.WebDavFailure
import com.tinkernorth.trivia.core.localmedia.WebDavResult
import com.tinkernorth.trivia.core.net.BYTES_PER_MB
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceMoviesState
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.sources.MediaSourceHub
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import com.tinkernorth.trivia.source.store.verifyOnlyPrefsFile
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class LocalMediaRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
        }
    private val server = MockWebServer()
    private lateinit var webDavFolderUrl: String

    @Before
    fun setUp() {
        server.start()
        webDavFolderUrl = server.url("/nas/movies").toString().trimEnd('/')
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `store persists enabled flag and config in local_media_connection prefs and recovers from corrupt data`() {
        val (context, backing) = mapBackedPrefs()
        val store = LocalMediaStore(context, json)
        assertFalse(store.state.value.isConnected)

        store.enableDeviceLibrary()
        assertTrue(store.state.value.isConnected)
        assertTrue(store.state.value.config.deviceScanEnabled)
        verifyOnlyPrefsFile(context, LocalMediaStore.PREFS_NAME)

        store.saveWebDav(
            normalizedUrl = webDavFolderUrl,
            username = "nas",
            password = "secret",
            label = "Living Room NAS",
        )
        val reopened = LocalMediaStore(context, json)
        assertTrue(reopened.state.value.isConnected)
        assertEquals(webDavFolderUrl, reopened.state.value.config.webDavUrl)
        assertEquals("Living Room NAS", reopened.state.value.config.webDavLabel)

        reopened.disconnect()
        assertFalse(reopened.state.value.isConnected)
        assertFalse(backing.containsKey(LocalMediaStore.KEY_ENABLED))
        assertFalse(backing.containsKey(LocalMediaStore.KEY_CONFIG))

        val (corruptCtx, _) =
            mapBackedPrefs(
                mutableMapOf(
                    LocalMediaStore.KEY_ENABLED to true,
                    LocalMediaStore.KEY_CONFIG to "{corrupt",
                ),
            )
        val recovered = LocalMediaStore(corruptCtx, json)
        assertTrue(recovered.state.value.isConnected)
        assertNull(recovered.state.value.config.webDavUrl)

        val (wrongTypeCtx, _) =
            mapBackedPrefs(
                mutableMapOf(
                    LocalMediaStore.KEY_ENABLED to "not-a-bool",
                    LocalMediaStore.KEY_CONFIG to 42,
                ),
            )
        assertFalse(LocalMediaStore(wrongTypeCtx, json).state.value.isConnected)
    }

    @Test
    fun `merges device and WebDAV movies, supports search and RECENTLY_ADDED filter, and clears headers on disconnect`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val usbMovie =
                ScannedDeviceVideo(
                    movie =
                        SourceMovie(
                            id = "device:101",
                            sourceKind = MediaSourceKind.LOCAL_MEDIA,
                            name = "Interstellar",
                            year = 2014,
                            runtimeTicks = SourceMovie.minutesToTicks(169),
                            officialRating = null,
                            communityRating = null,
                            overview = null,
                            genres = emptyList(),
                            primaryImageUrl = "video-thumb://content://media/external/video/media/101",
                            backdropImageUrl = null,
                            videoBadge = "4K HDR",
                            audioBadge = "Dolby Atmos",
                            played = false,
                            externalPlaybackUri = "content://media/external/video/media/101",
                        ),
                    dateAddedEpochMs = 1_710_000_000_000L, // March 2024
                )
            val env = createEnv(dispatcher = dispatcher, deviceVideos = listOf(usbMovie))

            assertFalse(env.repository.connectionSummary.value.connected)
            assertTrue(env.repository.loadMovies().isFailure)

            env.repository.enableDeviceLibrary()
            runCurrent()
            assertTrue(env.repository.connectionSummary.value.connected)
            assertEquals("Device & USB", env.repository.connectionSummary.value.serverName)

            // Reject invalid WebDAV credentials without persisting WebDAV config.
            server.enqueue(mockResponse(401, "Unauthorized"))
            val failedConnect = env.repository.connectWebDav(webDavFolderUrl, username = "bad", password = "wrong")
            assertEquals(WebDavResult.Error(WebDavFailure.Unauthorized), failedConnect)
            assertNull(env.store.state.value.config.webDavUrl)

            // Probe & connect WebDAV successfully, registering Basic Auth headers on RemoteArtworkLoader.
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val connected = env.repository.connectWebDav(webDavFolderUrl, username = "nas", password = "secret")
            assertTrue(connected is WebDavResult.Success)
            runCurrent()
            assertEquals(
                mapOf(WebDavBasicAuth.HEADER_AUTHORIZATION to "Basic bmFzOnNlY3JldA=="),
                env.artworkLoader.headersForUrl("$webDavFolderUrl/Alien.1979.jpg"),
            )

            // Load ALL: merges USB + WebDAV movies alphabetically.
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val allMovies = env.repository.loadMovies(filter = MediaFilter.ALL).getOrThrow()
            assertEquals(listOf("Alien", "Dune Part Two", "Interstellar"), allMovies.map(SourceMovie::name))

            // Load RECENTLY_ADDED: Dune (Jun 2024) -> Interstellar USB (Mar 2024) -> Alien (Jan 2024).
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val recentMovies = env.repository.loadMovies(filter = MediaFilter.RECENTLY_ADDED).getOrThrow()
            assertEquals(listOf("Dune Part Two", "Interstellar", "Alien"), recentMovies.map(SourceMovie::name))

            // Search query matches both title and year across merged library.
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val titleSearch = env.repository.loadMovies(searchQuery = "dune").getOrThrow()
            assertEquals(listOf("Dune Part Two"), titleSearch.map(SourceMovie::name))

            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val yearSearch = env.repository.loadMovies(searchQuery = "2014").getOrThrow()
            assertEquals(listOf("Interstellar"), yearSearch.map(SourceMovie::name))

            // Disconnect wipes config, disables source, and clears artwork headers.
            env.repository.disconnect()
            runCurrent()
            assertFalse(env.repository.connectionSummary.value.connected)
            assertTrue(env.artworkLoader.headersForUrl("$webDavFolderUrl/Alien.1979.jpg").isEmpty())
            assertTrue(env.repository.loadMovies().isFailure)
        }

    @Test
    fun `dispatches built-in ExoPlayer with WebDAV auth header only for NAS uris and routes external players cleanly`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env =
                createEnv(
                    dispatcher = dispatcher,
                    installedPackages = setOf("org.videolan.vlc", "com.brouken.player"),
                )
            env.repository.enableDeviceLibrary()
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            assertTrue(env.repository.connectWebDav(webDavFolderUrl, "nas", "secret") is WebDavResult.Success)
            runCurrent()

            val launchContext = mockk<Context>(relaxed = true)
            val usbMovie =
                SourceMovie(
                    id = "device:1",
                    sourceKind = MediaSourceKind.LOCAL_MEDIA,
                    name = "Interstellar",
                    year = 2014,
                    runtimeTicks = null,
                    officialRating = null,
                    communityRating = null,
                    overview = null,
                    genres = emptyList(),
                    primaryImageUrl = null,
                    backdropImageUrl = null,
                    videoBadge = "4K",
                    audioBadge = null,
                    played = false,
                    externalPlaybackUri = "content://media/external/video/media/1",
                )
            val nasMovie =
                usbMovie.copy(
                    id = "webdav:1",
                    name = "Dune Part Two",
                    externalPlaybackUri = "$webDavFolderUrl/Dune.Part.Two.2024.2160p.mkv",
                    serverIdentifier = webDavFolderUrl,
                )

            // Default preference is BUILT_IN: USB movie gets null auth header; NAS movie gets Basic Auth header.
            val usbBuiltIn = env.repository.launchMovie(launchContext, usbMovie, remoteAutoPlay = true)
            assertEquals(
                SourceLaunchResult.Launched(MediaSourceKind.LOCAL_MEDIA, LocalPlayerTarget.BUILT_IN.displayLabel),
                usbBuiltIn,
            )
            assertEquals("content://media/external/video/media/1", env.launchDelegate.lastBuiltInUri)
            assertNull(env.launchDelegate.lastBuiltInAuthHeader)

            val nasBuiltIn = env.repository.launchMovie(launchContext, nasMovie, remoteAutoPlay = true)
            assertEquals(
                SourceLaunchResult.Launched(MediaSourceKind.LOCAL_MEDIA, LocalPlayerTarget.BUILT_IN.displayLabel),
                nasBuiltIn,
            )
            assertEquals("$webDavFolderUrl/Dune.Part.Two.2024.2160p.mkv", env.launchDelegate.lastBuiltInUri)
            assertEquals("Basic bmFzOnNlY3JldA==", env.launchDelegate.lastBuiltInAuthHeader)

            // Switch preference to VLC (installed): routes via openExternalMediaIntent with video/* and VLC package.
            env.preferencesStore.setLocalPlayerTarget(LocalPlayerTarget.VLC)
            val vlcLaunch = env.repository.launchMovie(launchContext, usbMovie, remoteAutoPlay = true)
            assertEquals(
                SourceLaunchResult.Launched(MediaSourceKind.LOCAL_MEDIA, LocalPlayerTarget.VLC.displayLabel),
                vlcLaunch,
            )
            assertEquals("org.videolan.vlc", env.launchDelegate.lastExternalPackage)
            assertEquals(LocalMediaLauncher.VIDEO_MIME_TYPE, env.launchDelegate.lastExternalMimeType)

            // Switch preference to MPV (not installed): returns AppNotInstalled cleanly.
            env.preferencesStore.setLocalPlayerTarget(LocalPlayerTarget.MPV)
            val mpvLaunch = env.repository.launchMovie(launchContext, usbMovie, remoteAutoPlay = true)
            assertEquals(
                SourceLaunchResult.AppNotInstalled(MediaSourceKind.LOCAL_MEDIA, LocalPlayerTarget.MPV.displayLabel),
                mpvLaunch,
            )

            // System chooser passes null package name.
            env.preferencesStore.setLocalPlayerTarget(LocalPlayerTarget.SYSTEM_CHOOSER)
            val chooserLaunch = env.repository.launchMovie(launchContext, usbMovie, remoteAutoPlay = true)
            assertEquals(
                SourceLaunchResult.Launched(MediaSourceKind.LOCAL_MEDIA, LocalPlayerTarget.SYSTEM_CHOOSER.displayLabel),
                chooserLaunch,
            )
            assertNull(env.launchDelegate.lastExternalPackage)

            // Installed external player discovery reports only VLC and Just Player.
            assertEquals(
                listOf(LocalPlayerTarget.VLC, LocalPlayerTarget.JUST_PLAYER),
                env.repository.installedExternalPlayers(launchContext),
            )
        }

    @Test
    fun `plugs cleanly into MediaSourceHub for selection, loading, and launch`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val usbMovie =
                ScannedDeviceVideo(
                    movie =
                        SourceMovie(
                            id = "device:55",
                            sourceKind = MediaSourceKind.LOCAL_MEDIA,
                            name = "Arrival",
                            year = 2016,
                            runtimeTicks = SourceMovie.minutesToTicks(116),
                            officialRating = null,
                            communityRating = null,
                            overview = null,
                            genres = emptyList(),
                            primaryImageUrl = "video-thumb://content://media/external/video/media/55",
                            backdropImageUrl = null,
                            videoBadge = "4K",
                            audioBadge = "Dolby Atmos",
                            played = false,
                            externalPlaybackUri = "content://media/external/video/media/55",
                        ),
                    dateAddedEpochMs = 1_700_000_000_000L,
                )
            val env = createEnv(dispatcher = dispatcher, deviceVideos = listOf(usbMovie))
            env.repository.enableDeviceLibrary()

            val (hubCtx, _) = mapBackedPrefs()
            val hub = MediaSourceHub(hubCtx, setOf(env.repository), backgroundScope)
            hub.selectSource(MediaSourceKind.LOCAL_MEDIA)
            runCurrent()

            val state = hub.loadMovies()
            assertTrue(state is SourceMoviesState.Ready)
            val loaded = (state as SourceMoviesState.Ready).movies
            assertEquals(1, loaded.size)
            assertEquals("Arrival", loaded.single().name)

            val launchResult = hub.launchMovie(mockk(relaxed = true), loaded.single())
            assertEquals(
                SourceLaunchResult.Launched(MediaSourceKind.LOCAL_MEDIA, LocalPlayerTarget.BUILT_IN.displayLabel),
                launchResult,
            )
        }

    @Test
    fun `connecting only WebDAV leaves device scan disabled, uses NAS label, and surfaces WebDAV errors`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val usbMovie =
                ScannedDeviceVideo(
                    movie =
                        SourceMovie(
                            id = "device:201",
                            sourceKind = MediaSourceKind.LOCAL_MEDIA,
                            name = "Local USB Film",
                            year = 2022,
                            runtimeTicks = SourceMovie.minutesToTicks(110),
                            officialRating = null,
                            communityRating = null,
                            overview = null,
                            genres = emptyList(),
                            primaryImageUrl = "video-thumb://content://media/external/video/media/201",
                            backdropImageUrl = null,
                            videoBadge = "1080p",
                            audioBadge = null,
                            played = false,
                            externalPlaybackUri = "content://media/external/video/media/201",
                        ),
                    dateAddedEpochMs = 1_710_000_000_000L,
                )
            val env = createEnv(dispatcher = dispatcher, deviceVideos = listOf(usbMovie))

            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val connectResult =
                env.repository.connectWebDav(
                    url = webDavFolderUrl,
                    username = "nas",
                    password = "secret",
                    label = "Living Room NAS",
                )
            val connectedConfig = (connectResult as WebDavResult.Success).value
            assertFalse(connectedConfig.deviceScanEnabled)
            assertFalse(env.store.state.value.config.deviceScanEnabled)

            val summary = env.repository.connectionSummary.value
            assertTrue(summary.connected)
            assertEquals("Living Room NAS", summary.serverName)
            assertFalse(summary.serverName == "Local & NAS")

            server.enqueue(mockResponse(500, "Server Error"))
            val loadResult = env.repository.loadMovies(filter = MediaFilter.ALL)
            assertTrue("Expected WebDAV error to surface, got $loadResult", loadResult.isFailure)
        }

    @Test
    fun `launchMovie attaches WebDAV auth header across host case and explicit default port variations`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher = dispatcher)
            val launchContext = mockk<Context>(relaxed = true)
            val expectedAuth = WebDavBasicAuth.encodeHeaderOrNull("nas", "secret")

            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            assertTrue(env.repository.connectWebDav(webDavFolderUrl, "nas", "secret") is WebDavResult.Success)

            val upperHostUri = "HTTP://LOCALHOST:${server.port}/nas/movies/Dune.Part.Two.2024.2160p.mkv"
            val caseVariantMovie = sampleWebDavMovie(id = "webdav:case", playbackUri = upperHostUri)
            val caseResult = env.repository.launchMovie(launchContext, caseVariantMovie, remoteAutoPlay = true)
            assertEquals(
                SourceLaunchResult.Launched(MediaSourceKind.LOCAL_MEDIA, LocalPlayerTarget.BUILT_IN.displayLabel),
                caseResult,
            )
            assertEquals(expectedAuth, env.launchDelegate.lastBuiltInAuthHeader)

            env.store.saveWebDav(
                normalizedUrl = "http://nas.local/nas/movies",
                username = "nas",
                password = "secret",
                label = "Living Room NAS",
            )
            val explicitHttpPortMovie =
                sampleWebDavMovie(
                    id = "webdav:http-port",
                    playbackUri = "http://NAS.LOCAL:80/nas/movies/Alien.1979.mkv",
                )
            env.repository.launchMovie(launchContext, explicitHttpPortMovie, remoteAutoPlay = true)
            assertEquals(expectedAuth, env.launchDelegate.lastBuiltInAuthHeader)

            env.store.saveWebDav(
                normalizedUrl = "http://nas.local:80/nas/movies",
                username = "nas",
                password = "secret",
                label = "Living Room NAS",
            )
            val implicitHttpPortMovie =
                sampleWebDavMovie(
                    id = "webdav:http-implicit",
                    playbackUri = "http://nas.local/nas/movies/Alien.1979.mkv",
                )
            env.repository.launchMovie(launchContext, implicitHttpPortMovie, remoteAutoPlay = true)
            assertEquals(expectedAuth, env.launchDelegate.lastBuiltInAuthHeader)

            env.store.saveWebDav(
                normalizedUrl = "https://nas.example.com/nas/movies",
                username = "nas",
                password = "secret",
                label = "Cloud NAS",
            )
            val explicitHttpsPortMovie =
                sampleWebDavMovie(
                    id = "webdav:https-port",
                    playbackUri = "HTTPS://NAS.EXAMPLE.COM:443/nas/movies/Alien.1979.mkv",
                )
            env.repository.launchMovie(launchContext, explicitHttpsPortMovie, remoteAutoPlay = true)
            assertEquals(expectedAuth, env.launchDelegate.lastBuiltInAuthHeader)

            val wrongHostMovie =
                sampleWebDavMovie(
                    id = "webdav:other-host",
                    playbackUri = "https://other.example.com:443/nas/movies/Alien.1979.mkv",
                )
            env.repository.launchMovie(launchContext, wrongHostMovie, remoteAutoPlay = true)
            assertNull(env.launchDelegate.lastBuiltInAuthHeader)
        }

    @Test
    fun `device-only library returns StoragePermissionRequired SourceLoadException when storage permission is denied`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher = dispatcher, hasStoragePermission = false)
            env.repository.enableDeviceLibrary()

            val result = env.repository.loadMovies(filter = MediaFilter.ALL)

            assertTrue("Expected failure when storage permission is denied", result.isFailure)
            val error = result.exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.StoragePermissionRequired, error?.reason)
        }

    @Test
    fun `loadMovies wraps WebDAV Unauthorized failure in typed SourceLoadException`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher = dispatcher)

            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            assertTrue(env.repository.connectWebDav(webDavFolderUrl, "nas", "secret") is WebDavResult.Success)

            server.enqueue(mockResponse(401, "Unauthorized"))
            val result = env.repository.loadMovies(filter = MediaFilter.ALL)

            assertTrue("Expected failure on 401", result.isFailure)
            val error = result.exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Unauthorized, error?.reason)
        }

    @Test
    fun `loadMoviesPage caches scan across filter switches, search, and pagination without rescanning`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scanCount = AtomicInteger(0)
            val usbMovie = sampleDeviceVideo(id = "device:101", name = "Interstellar", year = 2014, dateAddedEpochMs = 1_710_000_000_000L)
            val env =
                createEnv(
                    dispatcher = dispatcher,
                    deviceVideos = listOf(usbMovie),
                    onScan = { scanCount.incrementAndGet() },
                )
            env.repository.enableDeviceLibrary()
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            assertTrue(env.repository.connectWebDav(webDavFolderUrl, "nas", "secret") is WebDavResult.Success)
            val requestsAfterConnect = server.requestCount

            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val page0 = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 2).getOrThrow()
            assertEquals(listOf("Alien", "Dune Part Two"), page0.items.map(SourceMovie::name))
            assertEquals(3, page0.totalCount)
            assertTrue(page0.hasMore)
            assertEquals("2", page0.nextCursor)
            assertEquals(1, scanCount.get())
            assertEquals(requestsAfterConnect + 1, server.requestCount)

            val page1 = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = page0.nextCursor, pageSize = 2).getOrThrow()
            assertEquals(listOf("Interstellar"), page1.items.map(SourceMovie::name))
            assertEquals(3, page1.totalCount)
            assertFalse(page1.hasMore)
            assertNull(page1.nextCursor)

            val recent = env.repository.loadMoviesPage(filter = MediaFilter.RECENTLY_ADDED, cursor = null, pageSize = 50).getOrThrow()
            assertEquals(listOf("Dune Part Two", "Interstellar", "Alien"), recent.items.map(SourceMovie::name))

            val searched = env.repository.loadMoviesPage(filter = MediaFilter.ALL, searchQuery = "dune", pageSize = 50).getOrThrow()
            assertEquals(listOf("Dune Part Two"), searched.items.map(SourceMovie::name))
            assertEquals(1, searched.totalCount)
            assertFalse(searched.hasMore)

            assertEquals(1, scanCount.get())
            assertEquals(requestsAfterConnect + 1, server.requestCount)

            for (badCursor in listOf("", " ", "abc", "-1", "+5", " 0 ", "99999999999999999999")) {
                val empty = env.repository.loadMoviesPage(cursor = badCursor).getOrThrow()
                assertTrue(empty.items.isEmpty())
                assertNull(empty.totalCount)
                assertFalse(empty.hasMore)
                assertNull(empty.nextCursor)
            }
            assertEquals(1, scanCount.get())
            assertEquals(requestsAfterConnect + 1, server.requestCount)
        }

    @Test
    fun `loadMoviesPage respects forceRefresh, invalidateCache, TTL on page 0 only, and permission upgrade`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val nowMs = AtomicLong(1_000L)
            val scanCount = AtomicInteger(0)
            val hasPermission = AtomicBoolean(false)
            val usbMovie = sampleDeviceVideo(id = "device:1", name = "Interstellar", year = 2014, dateAddedEpochMs = 1_710_000_000_000L)
            val env =
                createEnv(
                    dispatcher = dispatcher,
                    deviceVideos = listOf(usbMovie),
                    hasStoragePermissionProvider = { hasPermission.get() },
                    onScan = { scanCount.incrementAndGet() },
                    clockMs = { nowMs.get() },
                )
            env.repository.enableDeviceLibrary()
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            assertTrue(env.repository.connectWebDav(webDavFolderUrl, "nas", "secret") is WebDavResult.Success)
            val requestsAfterConnect = server.requestCount

            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val initial = env.repository.loadMoviesPage(filter = MediaFilter.ALL, pageSize = 1).getOrThrow()
            assertEquals(2, initial.totalCount)
            assertEquals(listOf("Alien"), initial.items.map(SourceMovie::name))
            assertEquals("1", initial.nextCursor)
            assertEquals(0, scanCount.get())
            assertEquals(requestsAfterConnect + 1, server.requestCount)

            nowMs.addAndGet(5 * 60 * 1_000L + 1_000L)
            val page1AfterTtl =
                env.repository
                    .loadMoviesPage(
                        filter = MediaFilter.ALL,
                        cursor = initial.nextCursor,
                        pageSize = 1,
                    ).getOrThrow()
            assertEquals(listOf("Dune Part Two"), page1AfterTtl.items.map(SourceMovie::name))
            assertEquals(requestsAfterConnect + 1, server.requestCount)

            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val page0AfterTtl = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 50).getOrThrow()
            assertEquals(2, page0AfterTtl.totalCount)
            assertEquals(requestsAfterConnect + 2, server.requestCount)

            hasPermission.set(true)
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val afterPermission = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 50).getOrThrow()
            assertEquals(3, afterPermission.totalCount)
            assertEquals(1, scanCount.get())
            assertEquals(requestsAfterConnect + 3, server.requestCount)

            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 50, forceRefresh = true).getOrThrow()
            assertEquals(2, scanCount.get())
            assertEquals(requestsAfterConnect + 4, server.requestCount)

            env.repository.invalidateCache()
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 50).getOrThrow()
            assertEquals(3, scanCount.get())
            assertEquals(requestsAfterConnect + 5, server.requestCount)

            hasPermission.set(false)
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val afterRevocation = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 50).getOrThrow()
            assertEquals(2, afterRevocation.totalCount)
            assertEquals(3, scanCount.get())
            assertEquals(requestsAfterConnect + 6, server.requestCount)
        }

    @Test
    fun `loadMoviesPage does not cache errors or partial WebDAV degradation`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scanCount = AtomicInteger(0)
            val usbMovie = sampleDeviceVideo(id = "device:7", name = "Interstellar", year = 2014, dateAddedEpochMs = 1_710_000_000_000L)
            val env =
                createEnv(
                    dispatcher = dispatcher,
                    deviceVideos = listOf(usbMovie),
                    onScan = { scanCount.incrementAndGet() },
                )
            env.repository.enableDeviceLibrary()
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            assertTrue(env.repository.connectWebDav(webDavFolderUrl, "nas", "secret") is WebDavResult.Success)

            server.enqueue(mockResponse(500, "Server Error"))
            val degraded = env.repository.loadMoviesPage(filter = MediaFilter.ALL).getOrThrow()
            assertEquals(listOf("Interstellar"), degraded.items.map(SourceMovie::name))
            assertEquals(1, scanCount.get())

            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val recovered = env.repository.loadMoviesPage(filter = MediaFilter.ALL).getOrThrow()
            assertEquals(listOf("Alien", "Dune Part Two", "Interstellar"), recovered.items.map(SourceMovie::name))
            assertEquals(2, scanCount.get())

            val webDavOnlyEnv = createEnv(dispatcher = dispatcher)
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            assertTrue(webDavOnlyEnv.repository.connectWebDav(webDavFolderUrl, "nas", "secret") is WebDavResult.Success)
            server.enqueue(mockResponse(500, "Server Error"))
            assertTrue(webDavOnlyEnv.repository.loadMoviesPage(filter = MediaFilter.ALL).isFailure)
            server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
            val retrySuccess = webDavOnlyEnv.repository.loadMoviesPage(filter = MediaFilter.ALL).getOrThrow()
            assertEquals(2, retrySuccess.items.size)
        }

    @Test
    fun `loadMoviesPage returns honest empty MoviePage for FAVORITES without scanning`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scanCount = AtomicInteger(0)
            val usbMovie = sampleDeviceVideo(id = "device:9", name = "Interstellar", year = 2014, dateAddedEpochMs = 1_710_000_000_000L)
            val env =
                createEnv(
                    dispatcher = dispatcher,
                    deviceVideos = listOf(usbMovie),
                    onScan = { scanCount.incrementAndGet() },
                )

            assertTrue(env.repository.loadMoviesPage(filter = MediaFilter.FAVORITES).isFailure)

            env.repository.enableDeviceLibrary()
            val favoritesPage = env.repository.loadMoviesPage(filter = MediaFilter.FAVORITES).getOrThrow()
            assertTrue(favoritesPage.items.isEmpty())
            assertEquals(0, favoritesPage.totalCount)
            assertFalse(favoritesPage.hasMore)
            assertNull(favoritesPage.nextCursor)
            assertEquals(0, scanCount.get())

            val blankQueryFavorites = env.repository.loadMoviesPage(filter = MediaFilter.FAVORITES, searchQuery = "   ").getOrThrow()
            assertTrue(blankQueryFavorites.items.isEmpty())
            assertEquals(0, blankQueryFavorites.totalCount)
            assertEquals(0, scanCount.get())

            val searchFavorites = env.repository.loadMoviesPage(filter = MediaFilter.FAVORITES, searchQuery = "Interstellar").getOrThrow()
            assertTrue(searchFavorites.items.isEmpty())
            assertEquals(0, searchFavorites.totalCount)
            assertFalse(searchFavorites.hasMore)
            assertNull(searchFavorites.nextCursor)
            assertEquals(0, scanCount.get())
        }

    @Test
    fun `loadMoviesPage discovers 1-level WebDAV movie subfolders when root has zero direct videos`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher = dispatcher)
            val nestedRootXml =
                """
                <?xml version="1.0" encoding="utf-8"?>
                <D:multistatus xmlns:D="DAV:">
                  <D:response>
                    <D:href>/nas/movies/</D:href>
                    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/nas/movies/Extras/</D:href>
                    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/nas/movies/@eaDir/</D:href>
                    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/nas/movies/Inception%20(2010)/</D:href>
                    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/nas/movies/Broken%20Folder/</D:href>
                    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/nas/movies/The%20Matrix%20(1999)/</D:href>
                    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                  </D:response>
                </D:multistatus>
                """.trimIndent()
            val inceptionFolderXml =
                """
                <?xml version="1.0" encoding="utf-8"?>
                <D:multistatus xmlns:D="DAV:">
                  <D:response>
                    <D:href>/nas/movies/Inception%20(2010)/</D:href>
                    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/nas/movies/Inception%20(2010)/Inception.2010.2160p.mkv</D:href>
                    <D:propstat>
                      <D:prop>
                        <D:resourcetype/>
                        <D:getlastmodified>Sat, 15 Jun 2024 18:00:00 GMT</D:getlastmodified>
                      </D:prop>
                    </D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/nas/movies/Inception%20(2010)/poster.jpg</D:href>
                    <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
                  </D:response>
                </D:multistatus>
                """.trimIndent()
            val matrixFolderXml =
                """
                <?xml version="1.0" encoding="utf-8"?>
                <D:multistatus xmlns:D="DAV:">
                  <D:response>
                    <D:href>/nas/movies/The%20Matrix%20(1999)/</D:href>
                    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/nas/movies/The%20Matrix%20(1999)/The.Matrix.1999.1080p.mkv</D:href>
                    <D:propstat>
                      <D:prop>
                        <D:resourcetype/>
                        <D:getlastmodified>Mon, 01 Jan 2024 12:00:00 GMT</D:getlastmodified>
                      </D:prop>
                    </D:propstat>
                  </D:response>
                </D:multistatus>
                """.trimIndent()

            server.enqueue(mockResponse(207, nestedRootXml))
            assertTrue(env.repository.connectWebDav(webDavFolderUrl, "nas", "secret") is WebDavResult.Success)
            server.takeRequest()

            server.enqueue(mockResponse(207, nestedRootXml))
            server.enqueue(mockResponse(207, inceptionFolderXml))
            server.enqueue(mockResponse(500, "Broken subfolder"))
            server.enqueue(mockResponse(207, matrixFolderXml))

            val page = env.repository.loadMoviesPage(filter = MediaFilter.ALL).getOrThrow()
            assertEquals(listOf("Inception", "The Matrix"), page.items.map(SourceMovie::name))
            val inception = page.items.first { it.name == "Inception" }
            assertEquals("$webDavFolderUrl/Inception%20(2010)/poster.jpg", inception.primaryImageUrl)
            assertEquals(2, page.totalCount)

            val requestedTargets = buildList { repeat(4) { add(server.takeRequest().target) } }
            assertEquals("/nas/movies/", requestedTargets.first())
            assertTrue(requestedTargets.none { it.contains("Extras") || it.contains("@eaDir") })
        }

    @Test
    fun `loadMoviesPage coalesces concurrent first-page scans behind scanMutex`() =
        runTest {
            val scanCount = AtomicInteger(0)
            val scanStarted = CountDownLatch(1)
            val secondScanQueued = CountDownLatch(1)
            val allowScanFinish = CountDownLatch(1)
            val dispatchCount = AtomicInteger(0)
            val trackingIo =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        val index = dispatchCount.incrementAndGet()
                        Dispatchers.IO.dispatch(context) {
                            block.run()
                            if (index == 2) {
                                secondScanQueued.countDown()
                            }
                        }
                    }
                }
            val usbMovie = sampleDeviceVideo(id = "device:44", name = "Interstellar", year = 2014, dateAddedEpochMs = 1_710_000_000_000L)
            val env =
                createEnv(
                    dispatcher = trackingIo,
                    deviceVideos = listOf(usbMovie),
                    onScan = {
                        scanCount.incrementAndGet()
                        scanStarted.countDown()
                        allowScanFinish.await(5, TimeUnit.SECONDS)
                    },
                )
            env.repository.enableDeviceLibrary()

            try {
                val browseDeferred = async(Dispatchers.Default) { env.repository.loadMoviesPage(filter = MediaFilter.ALL) }
                assertTrue(scanStarted.await(5, TimeUnit.SECONDS))
                val searchDeferred =
                    async(Dispatchers.Default) {
                        env.repository.loadMoviesPage(filter = MediaFilter.ALL, searchQuery = "Interstellar")
                    }
                assertTrue(secondScanQueued.await(5, TimeUnit.SECONDS))
                assertFalse(searchDeferred.isCompleted)
                allowScanFinish.countDown()

                val (browseResult, searchResult) = listOf(browseDeferred, searchDeferred).awaitAll()
                assertEquals(listOf("Interstellar"), browseResult.getOrThrow().items.map(SourceMovie::name))
                assertEquals(listOf("Interstellar"), searchResult.getOrThrow().items.map(SourceMovie::name))
                assertEquals(1, scanCount.get())
            } finally {
                allowScanFinish.countDown()
            }
        }

    @Test
    fun `loadMoviesPage never sends Basic Auth to foreign server after cross-origin root redirect`() =
        runTest {
            val foreignServer = MockWebServer()
            foreignServer.start()
            try {
                val dispatcher = StandardTestDispatcher(testScheduler)
                val env = createEnv(dispatcher = dispatcher)
                server.enqueue(mockResponse(207, WEBDAV_MOVIES_XML))
                assertTrue(env.repository.connectWebDav(webDavFolderUrl, "nas", "secret") is WebDavResult.Success)
                server.takeRequest()

                val foreignRootUrl = foreignServer.url("/nas/movies/").toString()
                server.enqueue(
                    MockResponse
                        .Builder()
                        .code(302)
                        .addHeader("Location", foreignRootUrl)
                        .build(),
                )
                foreignServer.enqueue(mockResponse(207, twoSubfoldersRootXml()))

                val page = env.repository.loadMoviesPage(filter = MediaFilter.ALL).getOrThrow()
                assertTrue(page.items.isEmpty())
                assertEquals(1, foreignServer.requestCount)
                val foreignRequest = foreignServer.takeRequest(1, TimeUnit.SECONDS)!!
                assertNull(foreignRequest.headers["Authorization"])
            } finally {
                foreignServer.close()
            }
        }

    @Test
    fun `loadMoviesPage does not cache partial subfolder failures, fails when all fail, and surfaces Unauthorized`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher = dispatcher)
            server.enqueue(mockResponse(207, twoSubfoldersRootXml()))
            assertTrue(env.repository.connectWebDav(webDavFolderUrl, "nas", "secret") is WebDavResult.Success)
            server.takeRequest()

            server.enqueue(mockResponse(207, twoSubfoldersRootXml()))
            server.enqueue(mockResponse(207, singleSubfolderMovieXml("Alpha", "Alpha.2020.1080p.mkv")))
            server.enqueue(mockResponse(500, "Server Error"))

            val partialPage = env.repository.loadMoviesPage(filter = MediaFilter.ALL).getOrThrow()
            assertEquals(listOf("Alpha"), partialPage.items.map(SourceMovie::name))
            val requestsAfterPartial = server.requestCount

            server.enqueue(mockResponse(207, twoSubfoldersRootXml()))
            server.enqueue(mockResponse(207, singleSubfolderMovieXml("Alpha", "Alpha.2020.1080p.mkv")))
            server.enqueue(mockResponse(207, singleSubfolderMovieXml("Beta", "Beta.2021.1080p.mkv")))

            val healedPage = env.repository.loadMoviesPage(filter = MediaFilter.ALL).getOrThrow()
            assertEquals(listOf("Alpha", "Beta"), healedPage.items.map(SourceMovie::name))
            assertEquals(requestsAfterPartial + 3, server.requestCount)

            val cachedAfterHeal = env.repository.loadMoviesPage(filter = MediaFilter.ALL).getOrThrow()
            assertEquals(listOf("Alpha", "Beta"), cachedAfterHeal.items.map(SourceMovie::name))
            assertEquals(requestsAfterPartial + 3, server.requestCount)

            env.repository.invalidateCache()
            server.enqueue(mockResponse(207, twoSubfoldersRootXml()))
            server.enqueue(mockResponse(500, "Server Error"))
            server.enqueue(mockResponse(503, "Unavailable"))

            val allFailed = env.repository.loadMoviesPage(filter = MediaFilter.ALL)
            assertTrue(allFailed.isFailure)

            server.enqueue(mockResponse(207, twoSubfoldersRootXml()))
            server.enqueue(mockResponse(207, singleSubfolderMovieXml("Alpha", "Alpha.2020.1080p.mkv")))
            server.enqueue(mockResponse(401, "Unauthorized"))

            val unauthorized = env.repository.loadMoviesPage(filter = MediaFilter.ALL)
            assertTrue(unauthorized.isFailure)
            val unauthorizedError = unauthorized.exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Unauthorized, unauthorizedError?.reason)
        }

    @Test
    fun `loadMoviesPage skips subfolder probes after deadline and avoids caching partial timeout results`() =
        runTest {
            val env = createEnv(dispatcher = Dispatchers.IO, subfolderScanTimeoutMs = 200L)
            server.enqueue(mockResponse(207, twoSubfoldersRootXml()))
            assertTrue(env.repository.connectWebDav(webDavFolderUrl, "nas", "secret") is WebDavResult.Success)
            server.takeRequest()

            server.enqueue(mockResponse(207, twoSubfoldersRootXml()))
            server.enqueue(
                MockResponse
                    .Builder()
                    .code(207)
                    .headersDelay(500, TimeUnit.MILLISECONDS)
                    .body(singleSubfolderMovieXml("Alpha", "Alpha.2020.1080p.mkv"))
                    .build(),
            )
            server.enqueue(
                MockResponse
                    .Builder()
                    .code(207)
                    .headersDelay(500, TimeUnit.MILLISECONDS)
                    .body(singleSubfolderMovieXml("Beta", "Beta.2021.1080p.mkv"))
                    .build(),
            )

            val timedOutResult = env.repository.loadMoviesPage(filter = MediaFilter.ALL)
            assertTrue(timedOutResult.isFailure)

            server.enqueue(mockResponse(207, twoSubfoldersRootXml()))
            server.enqueue(mockResponse(207, singleSubfolderMovieXml("Alpha", "Alpha.2020.1080p.mkv")))
            server.enqueue(mockResponse(207, singleSubfolderMovieXml("Beta", "Beta.2021.1080p.mkv")))

            val recovered = env.repository.loadMoviesPage(filter = MediaFilter.ALL).getOrThrow()
            assertEquals(listOf("Alpha", "Beta"), recovered.items.map(SourceMovie::name))
        }

    @Test
    fun `invalidateCache mid-scan prevents in-flight stale scan from repopulating cache`() =
        runTest {
            val scanCount = AtomicInteger(0)
            val scanStarted = CountDownLatch(1)
            val allowScanFinish = CountDownLatch(1)
            val usbMovie = sampleDeviceVideo(id = "device:99", name = "Dune", year = 2021, dateAddedEpochMs = 1_710_000_000_000L)
            val env =
                createEnv(
                    dispatcher = Dispatchers.IO,
                    deviceVideos = listOf(usbMovie),
                    onScan = {
                        if (scanCount.incrementAndGet() == 1) {
                            scanStarted.countDown()
                            allowScanFinish.await(5, TimeUnit.SECONDS)
                        }
                    },
                )
            env.repository.enableDeviceLibrary()

            try {
                val firstLoad = async(Dispatchers.Default) { env.repository.loadMoviesPage(filter = MediaFilter.ALL) }
                assertTrue(scanStarted.await(5, TimeUnit.SECONDS))
                env.repository.invalidateCache()
                allowScanFinish.countDown()

                val firstPage = firstLoad.await().getOrThrow()
                assertEquals(listOf("Dune"), firstPage.items.map(SourceMovie::name))
                assertEquals(1, scanCount.get())

                val secondLoad = env.repository.loadMoviesPage(filter = MediaFilter.ALL).getOrThrow()
                assertEquals(listOf("Dune"), secondLoad.items.map(SourceMovie::name))
                assertEquals(2, scanCount.get())
            } finally {
                allowScanFinish.countDown()
            }
        }

    @Test
    fun `loadMoviesPage breaks identical title and timestamp ties deterministically by movie id`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env =
                createEnv(
                    dispatcher = dispatcher,
                    deviceVideos =
                        listOf(
                            sampleDeviceVideo(id = "device:b", name = "Dune", year = 2021, dateAddedEpochMs = 1_710_000_000_000L),
                            sampleDeviceVideo(id = "device:a", name = "Dune", year = 1984, dateAddedEpochMs = 1_710_000_000_000L),
                        ),
                )
            env.repository.enableDeviceLibrary()

            val allPage = env.repository.loadMoviesPage(filter = MediaFilter.ALL).getOrThrow()
            val recentPage = env.repository.loadMoviesPage(filter = MediaFilter.RECENTLY_ADDED).getOrThrow()
            assertEquals(listOf("device:a", "device:b"), allPage.items.map(SourceMovie::id))
            assertEquals(listOf("device:a", "device:b"), recentPage.items.map(SourceMovie::id))
        }

    private fun twoSubfoldersRootXml(): String =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <D:multistatus xmlns:D="DAV:">
          <D:response>
            <D:href>/nas/movies/</D:href>
            <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
          </D:response>
          <D:response>
            <D:href>/nas/movies/Alpha/</D:href>
            <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
          </D:response>
          <D:response>
            <D:href>/nas/movies/Beta/</D:href>
            <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
          </D:response>
        </D:multistatus>
        """.trimIndent()

    private fun singleSubfolderMovieXml(
        folderName: String,
        fileName: String,
    ): String =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <D:multistatus xmlns:D="DAV:">
          <D:response>
            <D:href>/nas/movies/$folderName/</D:href>
            <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
          </D:response>
          <D:response>
            <D:href>/nas/movies/$folderName/$fileName</D:href>
            <D:propstat>
              <D:prop>
                <D:resourcetype/>
                <D:getlastmodified>Sat, 15 Jun 2024 18:00:00 GMT</D:getlastmodified>
              </D:prop>
            </D:propstat>
          </D:response>
        </D:multistatus>
        """.trimIndent()

    private fun sampleDeviceVideo(
        id: String,
        name: String,
        year: Int,
        dateAddedEpochMs: Long,
    ): ScannedDeviceVideo =
        ScannedDeviceVideo(
            movie =
                SourceMovie(
                    id = id,
                    sourceKind = MediaSourceKind.LOCAL_MEDIA,
                    name = name,
                    year = year,
                    runtimeTicks = SourceMovie.minutesToTicks(120),
                    officialRating = null,
                    communityRating = null,
                    overview = null,
                    genres = emptyList(),
                    primaryImageUrl = "video-thumb://content://media/external/video/media/$id",
                    backdropImageUrl = null,
                    videoBadge = "4K",
                    audioBadge = null,
                    played = false,
                    externalPlaybackUri = "content://media/external/video/media/$id",
                ),
            dateAddedEpochMs = dateAddedEpochMs,
        )

    private fun sampleWebDavMovie(
        id: String,
        playbackUri: String,
    ): SourceMovie =
        SourceMovie(
            id = id,
            sourceKind = MediaSourceKind.LOCAL_MEDIA,
            name = "Feature Film",
            year = 2024,
            runtimeTicks = null,
            officialRating = null,
            communityRating = null,
            overview = null,
            genres = emptyList(),
            primaryImageUrl = null,
            backdropImageUrl = null,
            videoBadge = "4K",
            audioBadge = null,
            played = false,
            externalPlaybackUri = playbackUri,
        )

    private fun TestScope.createEnv(
        dispatcher: CoroutineDispatcher,
        deviceVideos: List<ScannedDeviceVideo> = emptyList(),
        installedPackages: Set<String> = emptySet(),
        hasStoragePermission: Boolean = true,
        hasStoragePermissionProvider: () -> Boolean = { hasStoragePermission },
        onScan: () -> Unit = {},
        clockMs: () -> Long = System::currentTimeMillis,
        subfolderScanTimeoutMs: Long = 8_000L,
    ): TestEnv {
        val (storeCtx, _) = mapBackedPrefs()
        val (prefsCtx, _) = mapBackedPrefs()
        val store = LocalMediaStore(storeCtx, json)
        val preferencesStore = SlideshowPreferencesStore(prefsCtx)
        val launchDelegate = FakeLaunchDelegate(installedPackages)
        val launcher = LocalMediaLauncher(preferencesStore, launchDelegate)
        val webDavClient =
            WebDavClient(
                appVersion = "1.0.0-test",
                localNetworkAllowed = { true },
                connectTimeoutMs = 2_000,
                readTimeoutMs = 2_000,
            )
        val artworkLoader =
            RemoteArtworkLoader(
                memoryCacheBytes = 4 * BYTES_PER_MB,
                io = dispatcher,
                diskCacheDir = { File(tempFolder.root, "art_cache") },
                decodeAsset = { _, _, _ -> null },
                decodeFile = { _, _, _ -> null },
            )
        val scanner =
            object : DeviceVideoScannerGateway {
                override fun hasStoragePermission(): Boolean = hasStoragePermissionProvider()

                override fun scanVideos(): List<ScannedDeviceVideo> {
                    onScan()
                    return deviceVideos
                }
            }
        val repository =
            LocalMediaRepository(
                store = store,
                deviceVideoScanner = scanner,
                webDavClient = webDavClient,
                launcher = launcher,
                artworkLoader = artworkLoader,
                appScope = backgroundScope,
                io = dispatcher,
                clockMs = clockMs,
                subfolderScanTimeoutMs = subfolderScanTimeoutMs,
            )
        return TestEnv(
            store = store,
            preferencesStore = preferencesStore,
            launchDelegate = launchDelegate,
            artworkLoader = artworkLoader,
            repository = repository,
        )
    }

    private data class TestEnv(
        val store: LocalMediaStore,
        val preferencesStore: SlideshowPreferencesStore,
        val launchDelegate: FakeLaunchDelegate,
        val artworkLoader: RemoteArtworkLoader,
        val repository: LocalMediaRepository,
    )

    private class FakeLaunchDelegate(
        private val installedPackages: Set<String>,
    ) : LocalMediaLauncher.LaunchDelegate {
        var lastBuiltInUri: String? = null
        var lastBuiltInTitle: String? = null
        var lastBuiltInAuthHeader: String? = null
        var lastExternalUri: String? = null
        var lastExternalMimeType: String? = null
        var lastExternalPackage: String? = null

        override fun launchBuiltIn(
            context: Context,
            mediaUri: String,
            title: String,
            authHeader: String?,
        ): Result<Unit> {
            lastBuiltInUri = mediaUri
            lastBuiltInTitle = title
            lastBuiltInAuthHeader = authHeader
            return Result.success(Unit)
        }

        override fun launchExternalMedia(
            context: Context,
            mediaUri: String,
            mimeType: String,
            targetPackage: String?,
        ): Boolean {
            lastExternalUri = mediaUri
            lastExternalMimeType = mimeType
            lastExternalPackage = targetPackage
            return targetPackage == null || targetPackage in installedPackages
        }

        override fun isPackageInstalled(
            context: Context,
            packageName: String,
        ): Boolean = packageName in installedPackages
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
        val WEBDAV_MOVIES_XML =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/nas/movies/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/nas/movies/Alien.1979.1080p.mkv</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getlastmodified>Mon, 01 Jan 2024 12:00:00 GMT</D:getlastmodified>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/nas/movies/Dune.Part.Two.2024.2160p.DV.Atmos.mkv</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getlastmodified>Sat, 15 Jun 2024 18:00:00 GMT</D:getlastmodified>
                  </D:prop>
                </D:propstat>
              </D:response>
            </D:multistatus>
            """.trimIndent()
    }
}
