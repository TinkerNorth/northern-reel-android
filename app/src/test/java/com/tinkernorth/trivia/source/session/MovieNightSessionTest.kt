// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.session

import android.content.Context
import com.tinkernorth.trivia.architecture.testing.appModuleDir
import com.tinkernorth.trivia.core.content.APP_JSON
import com.tinkernorth.trivia.core.content.APP_VERSION
import com.tinkernorth.trivia.core.content.parseCatalog
import com.tinkernorth.trivia.core.model.AudioTrack
import com.tinkernorth.trivia.core.model.Catalog
import com.tinkernorth.trivia.core.model.PackEntry
import com.tinkernorth.trivia.core.model.Parsed
import com.tinkernorth.trivia.core.model.TINKERNORTH_SLIDE_THEME
import com.tinkernorth.trivia.core.net.BYTES_PER_MB
import com.tinkernorth.trivia.core.net.DocumentGateway
import com.tinkernorth.trivia.core.net.urlOf
import com.tinkernorth.trivia.core.session.ASSETS_FILE
import com.tinkernorth.trivia.core.session.PACK_FILE
import com.tinkernorth.trivia.core.session.keptSessionOf
import com.tinkernorth.trivia.core.slideshow.FeaturedMovieInfo
import com.tinkernorth.trivia.core.slideshow.MovieSlides
import com.tinkernorth.trivia.core.slideshow.SessionStatus
import com.tinkernorth.trivia.core.slideshow.SlideThemeChoice
import com.tinkernorth.trivia.source.catalog.BundledPack
import com.tinkernorth.trivia.source.music.MusicGateway
import com.tinkernorth.trivia.source.portrait.FakeSegmentation
import com.tinkernorth.trivia.source.portrait.HeaderMasks
import com.tinkernorth.trivia.source.portrait.PortraitMaker
import com.tinkernorth.trivia.source.store.SessionStore
import com.tinkernorth.trivia.source.store.SlideshowPreferences
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class MovieNightSessionTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val sample = SampleDispatcher()
    private val root: File get() = File(folder.root, "sessions")
    private val files by lazy { SessionFilesGateway({ root }) { 10_000L * BYTES_PER_MB } }
    private val saved by lazy { SavedPackStore({ File(folder.root, "saved") }, APP_JSON, { a, b -> a.copyTo(b) }) }
    private var sessions = 0

    private val preparation: PreparationCoordinator by lazy {
        PreparationCoordinator(
            documents = DocumentGateway(patientClient(), Dispatchers.IO) {},
            client = patientClient(),
            files = files,
            portraits = PortraitMaker(HeaderMasks(), FakeSegmentation()),
            glyphs = FakeGlyphs(missing = setOf("🐻🍯🎈")),
            json = APP_JSON,
            io = Dispatchers.IO,
            environment =
                PreparationEnvironment(
                    allowCleartext = true,
                    localNetworkAllowed = { true },
                    builtInTheme = ::allBuiltInThemes,
                    canPlay = { _, _ -> true },
                    newSessionId = { "session-${++sessions}" },
                    wallClockMs = { WALL_CLOCK_MS },
                    bundledPack = { File(appModuleDir(), "src/main/res/raw/movie_night_mix.json").readBytes() },
                ),
            savedPacks = saved,
        )
    }

    private val catalog: Catalog by lazy {
        val bytes = File(sampleDir(), "v1/catalog.json").readBytes()
        (parseCatalog(bytes, server.urlOf("/v1/catalog.json"), APP_VERSION, APP_JSON, allowCleartext = true) as Parsed.Ok).model
    }

    @Before
    fun startServer() {
        server.dispatcher = sample
        server.start()
    }

    @After
    fun stopServer() {
        server.close()
    }

    @Test
    fun `combined pack title formats two and three-or-more packs clearly`() {
        assertEquals("Pack A + Pack B", combinedPackTitle(listOf("Pack A", "Pack B")))
        assertEquals("Pack A + 2 more", combinedPackTitle(listOf("Pack A", "Pack B", "Pack C")))
        assertEquals("Pack A", combinedPackTitle(listOf("Pack A")))
    }

    @Test
    fun `multi-pack movie night merges bundled and server packs with unique ids, files, portraits, emoji and restores cleanly`() =
        runTest {
            val movieEntry = catalog.packs.single { it.id == "sample-movie-night" }
            val spaceEntry = catalog.packs.single { it.id == "sample-space-explorers" }
            val request =
                MovieNightPreparationRequest(
                    entries = listOf(BundledPack.entry, movieEntry, spaceEntry),
                    catalog = catalog,
                    movieStartsAtMs = WALL_CLOCK_MS + 120_000L,
                    featuredMovie = DEMO_MOVIE,
                )

            val result = preparation.prepareMovieNight(request) as PreparationResult.Prepared
            val prepared = result.session
            val session = prepared.session

            assertTrue(prepared.slides is MovieSlides)
            assertEquals("Movie night mix + 2 more", session.metadata.packTitle)
            assertEquals(DEMO_MOVIE, session.metadata.featuredMovie)
            assertEquals(request.movieStartsAtMs, session.metadata.movieStartsAtMs)
            // 12 (bundled) + 11 (movie night) + 7 (space) = 30 merged questions, all distinct IDs.
            val questionIds = session.pack.questions.map { it.id }
            assertEquals(30, questionIds.size)
            assertEquals(30, questionIds.distinct().size)
            assertTrue(session.assets.emojiWithoutGlyphs.contains("1_pooh-emoji"))
            assertNotNull(session.assets.portraits["2_star-armstrong"])
            assertTrue(File(session.folder, checkNotNull(session.assets.portraits["2_star-armstrong"]?.mask)).isFile)
            assertTrue(session.assets.files.isNotEmpty())
            assertEquals(setOf(session.metadata.sessionId), root.list().orEmpty().toSet())

            // Restoring the merged folder from pack.json + assets.json succeeds losslessly.
            val restored =
                keptSessionOf(
                    session.metadata,
                    File(session.folder, PACK_FILE).readBytes(),
                    File(session.folder, ASSETS_FILE).readBytes(),
                    session.folder,
                    APP_JSON,
                    allowCleartext = true,
                )
            assertNotNull(restored)
            assertEquals(session.pack.questions.size, restored?.pack?.questions?.size)
            assertEquals(DEMO_MOVIE, restored?.metadata?.featuredMovie)
            assertEquals(session.assets.portraits, restored?.assets?.portraits)
        }

    @Test
    fun `two packs with colliding question ids merge without overwriting each other`() =
        runTest {
            val packA =
                """{"schemaVersion":1,"title":"Alpha","credits":["Credit A"],""" +
                    """"questions":[{"id":"q1","type":"true_false","statement":"One?","answer":true}]}"""
            val packB =
                """{"schemaVersion":1,"title":"Beta","credits":["Credit B"],""" +
                    """"questions":[{"id":"q1","type":"true_false","statement":"Two?","answer":false}]}"""
            sample.extra["/v1/packs/alpha.json"] = MockResponse.Builder().body(packA).build()
            sample.extra["/v1/packs/beta.json"] = MockResponse.Builder().body(packB).build()
            val entryA = PackEntry("alpha", "Alpha", server.urlOf("/v1/packs/alpha.json"))
            val entryB = PackEntry("beta", "Beta", server.urlOf("/v1/packs/beta.json"))
            val miniCatalog = Catalog(listOf(entryA, entryB), emptyMap(), emptyMap(), null, null)

            val result =
                preparation.prepareMovieNight(
                    MovieNightPreparationRequest(
                        entries = listOf(entryA, entryB),
                        catalog = miniCatalog,
                        movieStartsAtMs = WALL_CLOCK_MS + 60_000L,
                        featuredMovie = DEMO_MOVIE,
                    ),
                ) as PreparationResult.Prepared

            val session = result.session.session
            assertEquals("Alpha + Beta", session.metadata.packTitle)
            assertEquals(listOf("0_q1", "1_q1"), session.pack.questions.map { it.id })
            assertEquals(listOf("Credit A", "Credit B"), session.pack.credits)
        }

    @Test
    fun `startMovieNight attaches featured movie, persists across restart, supports skipToMovieTime and fades out on expiry`() =
        runTest {
            val music = SpyMusic()
            val prefsFile = mapBackedPrefs().first
            val store = SessionStore(prefsFile, APP_JSON)
            val preferences = MutableStateFlow(SlideshowPreferences())
            val fakePrep = FakePreparations(files)
            val coordinator = makeCoordinator(store, fakePrep, music, preferences)
            val deadline = T0 + 30_000L

            coordinator.onHostStarted()
            coordinator.startMovieNight(listOf(NIGHT_ENTRY), NIGHT_CATALOG, deadline, DEMO_MOVIE)
            runCurrent()

            assertEquals(SessionPhase.Playing, coordinator.phase)
            assertEquals(DEMO_MOVIE, coordinator.state.value.featuredMovie)
            assertEquals(DEMO_MOVIE, store.state.value?.featuredMovie)

            // Verify new built-in themes switch dynamically during a live show.
            preferences.value = preferences.value.copy(slideTheme = SlideThemeChoice.CinemaMidnight)
            runCurrent()
            val liveTheme = coordinator.state.value.theme
            assertEquals("cinema-midnight", liveTheme?.id)

            // Verify featuredMovie survives a process restart.
            coordinator.onHostStopped()
            val restartedStore = SessionStore(prefsFile, APP_JSON)
            val restored = makeCoordinator(restartedStore, fakePrep, music, preferences)
            restored.restoreIfNeeded()
            runCurrent()
            assertEquals(SessionPhase.Paused, restored.phase)
            assertEquals(DEMO_MOVIE, restored.state.value.featuredMovie)

            // Skip straight from Paused -> Finished (no fade since already paused).
            music.calls.clear()
            restored.skipToMovieTime()
            assertEquals(SessionPhase.Finished, restored.phase)
            assertEquals(SessionStatus.Finished, restartedStore.state.value?.status)
            assertEquals(DEMO_MOVIE, restored.state.value.featuredMovie)
            assertEquals(listOf("stop"), music.calls)
        }

    @Test
    fun `movie deadline expiry and skipToMovieTime while playing call fadeOutAndStop`() =
        runTest {
            val music = SpyMusic()
            val store = SessionStore(mapBackedPrefs().first, APP_JSON)
            val preferences = MutableStateFlow(SlideshowPreferences())
            val fakePrep = FakePreparations(files)
            val coordinator = makeCoordinator(store, fakePrep, music, preferences)

            coordinator.onHostStarted()
            coordinator.startMovieNight(listOf(NIGHT_ENTRY), NIGHT_CATALOG, T0 + 20_000L, DEMO_MOVIE)
            runCurrent()
            assertEquals(SessionPhase.Playing, coordinator.phase)
            music.calls.clear()

            // Skip while playing fades out smoothly.
            coordinator.skipToMovieTime()
            assertEquals(SessionPhase.Finished, coordinator.phase)
            assertEquals(listOf("fadeOutAndStop"), music.calls)

            // Verify automatic deadline expiration while playing also fades out smoothly.
            val expiryCoordinator = makeCoordinator(SessionStore(mapBackedPrefs().first, APP_JSON), fakePrep, music, preferences)
            music.calls.clear()
            expiryCoordinator.onHostStarted()
            expiryCoordinator.startMovieNight(listOf(NIGHT_ENTRY), NIGHT_CATALOG, T0 + testScheduler.currentTime + 10_000L, DEMO_MOVIE)
            runCurrent()
            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals(SessionPhase.Finished, expiryCoordinator.phase)
            assertEquals(listOf("play", "fadeOutAndStop"), music.calls)
        }

    @Test
    fun `startMovieNight with multiple packs runs the multi-pack preparation and starts playing`() =
        runTest {
            val music = SpyMusic()
            val store = SessionStore(mapBackedPrefs().first, APP_JSON)
            val preferences = MutableStateFlow(SlideshowPreferences())
            val fakePrep = FakePreparations(files)
            val coordinator = makeCoordinator(store, fakePrep, music, preferences)
            val movieEntry = catalog.packs.single { it.id == "sample-movie-night" }

            coordinator.onHostStarted()
            coordinator.startMovieNight(
                entries = listOf(BundledPack.entry, movieEntry),
                catalog = catalog,
                movieStartsAtMs = T0 + 120_000L,
                featuredMovie = DEMO_MOVIE,
            )
            // Preparation runs on Dispatchers.IO inside PreparationCoordinator, wait briefly for completion.
            val deadlineNs = System.nanoTime() + 5_000_000_000L
            while (coordinator.phase == SessionPhase.Preparing && System.nanoTime() < deadlineNs) {
                runCurrent()
                Thread.sleep(10)
            }
            runCurrent()

            assertEquals(SessionPhase.Playing, coordinator.phase)
            val loadedSession = checkNotNull(coordinator.state.value.session)
            assertEquals("Movie night mix + Sample: movie night", loadedSession.metadata.packTitle)
            assertEquals(23, loadedSession.pack.questions.size)
            assertEquals(DEMO_MOVIE, coordinator.state.value.featuredMovie)
            assertEquals(DEMO_MOVIE, store.state.value?.featuredMovie)
        }

    @Test
    fun `untimed multi-pack prepareMovieNight uses finite timeline without movie deadline`() =
        runTest {
            val movieEntry = catalog.packs.single { it.id == "sample-movie-night" }
            val result =
                preparation.prepareMovieNight(
                    MovieNightPreparationRequest(
                        entries = listOf(BundledPack.entry, movieEntry),
                        catalog = catalog,
                        movieStartsAtMs = null,
                        featuredMovie = null,
                    ),
                ) as PreparationResult.Prepared

            val prepared = result.session
            assertFalse(prepared.slides is MovieSlides)
            assertNull(prepared.session.metadata.movieStartsAtMs)
            assertNull(prepared.session.metadata.featuredMovie)
            // 12 bundled + 11 sample-movie-night = 23 questions -> 46 slides (question + answer each).
            assertEquals(46, prepared.slides.size)
        }

    @Test
    fun `merging bundled default pack with a themed pack keeps the custom theme, decorations, and interleaves questions`() =
        runTest {
            val packA =
                """{"schemaVersion":1,"title":"Themed Pack","theme":"spooky","questions":[""" +
                    """{"id":"s1","type":"true_false","statement":"Spooky one?","answer":true},""" +
                    """{"id":"s2","type":"true_false","statement":"Spooky two?","answer":false}]}"""
            sample.extra["/v1/packs/spooky.json"] = MockResponse.Builder().body(packA).build()
            val spookyEntry = PackEntry("spooky", "Spooky Night", server.urlOf("/v1/packs/spooky.json"), theme = "spooky")
            val spookyTheme =
                TINKERNORTH_SLIDE_THEME.copy(
                    id = "spooky",
                    name = "Spooky Night",
                )
            val themedCatalog =
                Catalog(
                    packs = listOf(spookyEntry),
                    themes = mapOf("spooky" to spookyTheme),
                    audio = emptyMap(),
                    defaultTheme = null,
                    defaultAudio = null,
                    sourceUrl = server.urlOf("/v1/catalog.json"),
                )

            val result =
                preparation.prepareMovieNight(
                    MovieNightPreparationRequest(
                        entries = listOf(BundledPack.entry, spookyEntry),
                        catalog = themedCatalog,
                        movieStartsAtMs = null,
                        featuredMovie = null,
                    ),
                ) as PreparationResult.Prepared

            val session = result.session.session
            assertEquals("spooky", session.packTheme.id)
            assertEquals("spooky", session.assets.theme.id)
            // Questions interleave round-robin so themed questions appear immediately on slide 2.
            val mergedIds = session.pack.questions.map { it.id }
            assertTrue(mergedIds[0].startsWith("0_"))
            assertEquals("1_s1", mergedIds[1])
            assertTrue(mergedIds[2].startsWith("0_"))
            assertEquals("1_s2", mergedIds[3])
        }

    @Test
    fun `saved pack refreshes automatically when live catalog updates its theme`() =
        runTest {
            val packJson =
                """{"schemaVersion":1,"title":"Holiday","questions":[""" +
                    """{"id":"h1","type":"true_false","statement":"Snow is cold?","answer":true}]}"""
            sample.extra["/v1/packs/holiday.json"] = MockResponse.Builder().body(packJson).build()
            val entryV1 = PackEntry("holiday", "Holiday", server.urlOf("/v1/packs/holiday.json"))
            val catalogV1 =
                Catalog(
                    packs = listOf(entryV1),
                    themes = emptyMap(),
                    audio = emptyMap(),
                    defaultTheme = null,
                    defaultAudio = null,
                    sourceUrl = server.urlOf("/v1/catalog.json"),
                )
            val first =
                preparation.prepare(PreparationRequest(entryV1, catalogV1)) as PreparationResult.Prepared
            assertEquals("tinkernorth", first.session.session.packTheme.id)

            val festiveTheme = TINKERNORTH_SLIDE_THEME.copy(id = "festive", name = "Festive")
            val entryV2 = entryV1.copy(theme = "festive")
            val catalogV2 = catalogV1.copy(packs = listOf(entryV2), themes = mapOf("festive" to festiveTheme))

            val second =
                preparation.prepare(PreparationRequest(entryV2, catalogV2)) as PreparationResult.Prepared
            assertEquals("festive", second.session.session.packTheme.id)
            assertEquals("festive", second.session.session.assets.theme.id)
        }

    @Test
    fun `pack with audioPlaylist downloads, persists, restores and passes all songs in order`() =
        runTest {
            val oggBytes = File(sampleDir(), "v1/media/audio/sample-chime.ogg").readBytes()
            sample.extra["/v1/audio/song1.ogg"] = MockResponse.Builder().body(Buffer().write(oggBytes)).build()
            sample.extra["/v1/audio/song2.ogg"] = MockResponse.Builder().body(Buffer().write(oggBytes)).build()
            val packJson =
                """{"schemaVersion":1,"title":"Playlist Night","audio":"song-one","audioPlaylist":["song-one","song-two"],""" +
                    """"questions":[{"id":"p1","type":"true_false","statement":"Music loops?","answer":true}]}"""
            sample.extra["/v1/packs/playlist.json"] = MockResponse.Builder().body(packJson).build()
            val entry =
                PackEntry(
                    id = "playlist",
                    title = "Playlist Night",
                    url = server.urlOf("/v1/packs/playlist.json"),
                    audio = "song-one",
                    audioPlaylist = listOf("song-one", "song-two"),
                )
            val track1 =
                AudioTrack(
                    id = "song-one",
                    url = server.urlOf("/v1/audio/song1.ogg"),
                    title = "Song One",
                    gainDb = -2f,
                )
            val track2 =
                AudioTrack(
                    id = "song-two",
                    url = server.urlOf("/v1/audio/song2.ogg"),
                    title = "Song Two",
                    gainDb = -4f,
                )
            val playlistCatalog =
                Catalog(
                    packs = listOf(entry),
                    themes = emptyMap(),
                    audio = mapOf("song-one" to track1, "song-two" to track2),
                    defaultTheme = null,
                    defaultAudio = null,
                    sourceUrl = server.urlOf("/v1/catalog.json"),
                )

            val prepared = preparation.prepare(PreparationRequest(entry, playlistCatalog)) as PreparationResult.Prepared
            val session = prepared.session.session
            assertEquals(listOf("song-one", "song-two"), session.musicPlaylist.map { it.id })
            assertEquals(2, session.musicFiles.size)

            val restored =
                keptSessionOf(
                    session.metadata,
                    File(session.folder, PACK_FILE).readBytes(),
                    File(session.folder, ASSETS_FILE).readBytes(),
                    session.folder,
                    APP_JSON,
                    allowCleartext = true,
                )
            assertEquals(listOf("song-one", "song-two"), restored?.musicPlaylist?.map { it.id })
            assertEquals(2, restored?.musicFiles?.size)
        }

    @Test
    fun `startMovieNight with null movieStartsAtMs runs untimed trivia without a forced wall-clock end`() =
        runTest {
            val music = SpyMusic()
            val store = SessionStore(mapBackedPrefs().first, APP_JSON)
            val preferences = MutableStateFlow(SlideshowPreferences())
            val fakePrep = FakePreparations(files)
            val coordinator = makeCoordinator(store, fakePrep, music, preferences)

            coordinator.onHostStarted()
            coordinator.startMovieNight(
                entries = listOf(NIGHT_ENTRY),
                catalog = NIGHT_CATALOG,
                movieStartsAtMs = null,
                featuredMovie = null,
            )
            runCurrent()

            val loadedMetadata = checkNotNull(coordinator.state.value.session).metadata
            assertEquals(SessionPhase.Playing, coordinator.phase)
            assertNull(loadedMetadata.movieStartsAtMs)
            assertNull(store.state.value?.movieStartsAtMs)
            val slides = coordinator.state.value.slideshow.slides
            assertFalse(slides is MovieSlides)

            val totalDurationMs = slides.sumOf { it.durationMs }
            advanceTimeBy(totalDurationMs - 1_000L)
            runCurrent()
            assertEquals(SessionPhase.Playing, coordinator.phase)

            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(SessionPhase.Finished, coordinator.phase)
            assertEquals(listOf("play", "stop"), music.calls)
        }

    private fun TestScope.makeCoordinator(
        store: SessionStore,
        fakePrep: FakePreparations,
        music: MusicGateway,
        preferences: MutableStateFlow<SlideshowPreferences>,
    ): SessionCoordinator {
        val scope = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext.job))
        val environment =
            SessionEnvironment(
                nowMs = { T0 + testScheduler.currentTime },
                io = StandardTestDispatcher(testScheduler),
                json = APP_JSON,
                allowCleartext = true,
                builtInTheme = ::allBuiltInThemes,
                wallNowMs = { T0 + testScheduler.currentTime },
            )
        return SessionCoordinator(
            store = store,
            files = files,
            prepare = fakePrep::prepare,
            music = music,
            prefetch = { _, _ -> },
            preferences = preferences,
            scope = scope,
            environment = environment,
            prepareMulti = preparation::prepareMovieNight,
        )
    }

    private class SpyMusic : MusicGateway {
        val calls = mutableListOf<String>()

        override fun setTrack(file: File?) = Unit

        override fun setVolume(volume: Float) = Unit

        override fun play() {
            calls += "play"
        }

        override fun pause() {
            calls += "pause"
        }

        override fun restart() {
            calls += "restart"
        }

        override fun stop() {
            calls += "stop"
        }

        override fun fadeOutAndStop(durationMs: Long) {
            calls += "fadeOutAndStop"
        }

        override fun setFocusLossListener(listener: (() -> Unit)?) = Unit

        override fun setTrackFailureListener(listener: (File) -> Unit) = Unit

        override fun attach(context: Context) = Unit

        override fun detach() = Unit
    }

    private companion object {
        const val WALL_CLOCK_MS = 1_760_000_000_000L
        val DEMO_MOVIE =
            FeaturedMovieInfo(
                id = "demo:chrono-drift",
                title = "Chrono Drift",
                year = 1985,
                runtimeLabel = "1h 56m",
                officialRating = "PG",
                backdropUrl = "asset:///demo_movies/chrono_drift_backdrop.webp",
                posterUrl = "asset:///demo_movies/chrono_drift_poster.webp",
                isDemo = true,
            )

        fun allBuiltInThemes(id: String) =
            when (id) {
                "tinkernorth" -> TINKERNORTH_SLIDE_THEME
                "tinkernorth-light" -> TINKERNORTH_SLIDE_THEME.copy(id = "tinkernorth-light", name = "TinkerNorth light")
                "cinema-midnight" -> TINKERNORTH_SLIDE_THEME.copy(id = "cinema-midnight", name = "Cinema Midnight")
                "classic-starlight" -> TINKERNORTH_SLIDE_THEME.copy(id = "classic-starlight", name = "Classic Starlight")
                "halloween" -> TINKERNORTH_SLIDE_THEME.copy(id = "halloween", name = "Halloween Night")
                else -> null
            }
    }
}
