// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import android.content.Context
import com.tinkernorth.trivia.architecture.testing.MainDispatcherRule
import com.tinkernorth.trivia.composer.MainMenuComposer
import com.tinkernorth.trivia.core.content.APP_JSON
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.MoviePage
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceMoviesState
import com.tinkernorth.trivia.core.sources.SourceRailContent
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.source.catalog.CatalogFetch
import com.tinkernorth.trivia.source.catalog.CatalogGateway
import com.tinkernorth.trivia.source.catalog.CatalogProblem
import com.tinkernorth.trivia.source.catalog.CatalogSource
import com.tinkernorth.trivia.source.catalog.CatalogState
import com.tinkernorth.trivia.source.session.CoordinatorRig
import com.tinkernorth.trivia.source.session.NIGHT_CATALOG
import com.tinkernorth.trivia.source.session.NIGHT_ENTRY
import com.tinkernorth.trivia.source.session.SavedPackStore
import com.tinkernorth.trivia.source.session.SessionCoordinator
import com.tinkernorth.trivia.source.session.SessionPhase
import com.tinkernorth.trivia.source.session.phase
import com.tinkernorth.trivia.source.session.slide
import com.tinkernorth.trivia.source.sources.MediaSourceHub
import com.tinkernorth.trivia.source.store.DonatePillStore
import com.tinkernorth.trivia.source.store.OnboardingStore
import com.tinkernorth.trivia.source.store.ServerStore
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import com.tinkernorth.trivia.source.update.FakeUpdateNotices
import com.tinkernorth.trivia.ui.common.EnglishStrings
import com.tinkernorth.trivia.ui.common.resolve
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// The main menu over a real session store and coordinator, on virtual time.
@OptIn(ExperimentalCoroutinesApi::class)
class MainMenuViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    @get:Rule val folder = TemporaryFolder()

    private val english = EnglishStrings()

    // The wall clock the menu decides the support reminder by.
    private var clockMs = 1_790_000_000_000L

    private val updates = FakeUpdateNotices()

    private class Menu(
        val viewModel: MainMenuViewModel,
        val rig: CoordinatorRig,
        val coordinator: SessionCoordinator,
        val composer: MainMenuComposer,
        val reminder: DonatePillStore,
    )

    // Whether the same menu's ViewModel, made again as a screen made again makes it, shows the reminder by
    // the clock as it stands now.
    private fun Menu.remindsWhenMadeAgain(): Boolean {
        val again = MainMenuViewModel(composer, coordinator, reminder, updates) { clockMs }
        return again.uiState.value.supportReminder
    }

    // The menu as the app opens it: with [setUp] having left a trivia kept for later, or not, and the
    // process then started again, so the kept session has to be read back from its folder.
    private fun TestScope.menu(setUp: CoordinatorRig.(SessionCoordinator) -> Unit = {}): Menu {
        val rig = CoordinatorRig(this, folder.newFolder())
        rig.setUp(rig.coordinator())
        runCurrent()
        val coordinator = rig.restarted()
        val reminder = DonatePillStore(mapBackedPrefs().first)
        val composer = MainMenuComposer(rig.store.state, backgroundScope, reminder.state)
        val viewModel = MainMenuViewModel(composer, coordinator, reminder, updates) { clockMs }
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        return Menu(viewModel, rig, coordinator, composer, reminder)
    }

    private fun CoordinatorRig.pausedAtSecondQuestion(coordinator: SessionCoordinator) {
        coordinator.start(NIGHT_ENTRY, NIGHT_CATALOG)
        advance(0)
        coordinator.startPrepared()
        coordinator.next()
        coordinator.next()
        coordinator.pause()
    }

    @Test
    fun `without a kept trivia the menu shows no Resume card`() =
        runTest {
            assertNull(
                menu()
                    .viewModel.uiState.value.resume,
            )
        }

    @Test
    fun `a kept trivia shows on the Resume card without being read back`() =
        runTest {
            val menu = menu { pausedAtSecondQuestion(it) }

            val card = checkNotNull(menu.viewModel.uiState.value.resume)
            assertEquals("Movie night", card.packTitle)
            assertEquals("Question${NBSP}2${NBSP}of${NBSP}3", card.position?.resolve(english))
            assertEquals("Paused", card.status.resolve(english))
            assertEquals(SessionPhase.None, menu.coordinator.phase)
        }

    @Test
    fun `a clock correction rechecks a paused movie and rearms its deadline`() =
        runTest {
            val menu = menu { pausedAtSecondQuestion(it) }
            val deadline = clockMs + 1_000L
            menu.rig.store.write(checkNotNull(menu.rig.stored).copy(movieStartsAtMs = deadline))
            runCurrent()
            assertFalse(checkNotNull(menu.viewModel.uiState.value.resume).canStartOver)

            clockMs -= 1_000L
            menu.viewModel.onClockChanged()
            menu.rig.advance(1_000L)
            assertFalse(checkNotNull(menu.viewModel.uiState.value.resume).canStartOver)

            clockMs = deadline
            menu.viewModel.onClockChanged()
            runCurrent()
            assertNull(menu.viewModel.uiState.value.resume)
        }

    @Test
    fun `a trivia still on its ready card is ready to start`() =
        runTest {
            val menu =
                menu {
                    it.start(NIGHT_ENTRY, NIGHT_CATALOG)
                    advance(0)
                }

            val card = checkNotNull(menu.viewModel.uiState.value.resume)
            assertEquals("Movie night", card.packTitle)
            assertNull(card.position)
            assertEquals("Ready${NBSP}to${NBSP}start", card.status.resolve(english))
        }

    @Test
    fun `Resume reads the kept trivia back and plays on from where it stood`() =
        runTest {
            val menu = menu { pausedAtSecondQuestion(it) }

            menu.viewModel.resume()
            runCurrent()

            assertEquals(SessionPhase.Playing, menu.coordinator.phase)
            assertEquals(2, menu.coordinator.slide)
        }

    @Test
    fun `Start over reads the kept trivia back and plays it from its first question`() =
        runTest {
            val menu = menu { pausedAtSecondQuestion(it) }

            menu.viewModel.startOver()
            runCurrent()

            assertEquals(SessionPhase.Playing, menu.coordinator.phase)
            assertEquals(0, menu.coordinator.slide)
        }

    @Test
    fun `Stop trivia deletes the kept trivia, and the Resume card goes`() =
        runTest {
            val menu = menu { pausedAtSecondQuestion(it) }
            val keptId = menu.rig.storedId!!

            menu.viewModel.stop()
            runCurrent()

            assertNull(menu.viewModel.uiState.value.resume)
            assertNull(menu.rig.stored)
            assertFalse(menu.rig.folderOf(keptId).exists())
        }

    @Test
    fun `not now takes the support reminder off the menu until a menu made a day later`() =
        runTest {
            val menu = menu()
            assertTrue(menu.viewModel.uiState.value.supportReminder)

            menu.viewModel.putOffSupportReminder()
            runCurrent()
            assertFalse(menu.viewModel.uiState.value.supportReminder)
            assertEquals(clockMs, menu.reminder.state.value)

            clockMs += 24L * 60 * 60 * 1000 - 1
            assertFalse(menu.remindsWhenMadeAgain())
            clockMs += 1
            assertTrue(menu.remindsWhenMadeAgain())
        }

    @Test
    fun `skip this version goes to the update notices`() =
        runTest {
            menu().viewModel.skipUpdate()

            assertEquals(1, updates.skips)
        }

    @Test
    fun `ensurePacksLoaded retries catalog refresh after a failed load`() =
        runTest {
            val gateway =
                ScriptedCatalogGateway(
                    ArrayDeque(
                        listOf(
                            CatalogFetch.Failed(CatalogProblem.Unreachable),
                            CatalogFetch.Fresh(NIGHT_CATALOG),
                        ),
                    ),
                )
            val rig = CoordinatorRig(this, folder.newFolder())
            val coordinator = rig.coordinator()
            val reminder = DonatePillStore(mapBackedPrefs().first)
            val composer = MainMenuComposer(rig.store.state, backgroundScope, reminder.state)
            val serverStore = ServerStore(mapBackedPrefs().first, allowCleartext = false)
            val catalogSource = CatalogSource(serverStore, gateway, backgroundScope)
            val dependencies =
                MainMenuDependencies(
                    mediaSourceHub = MediaSourceHub(mapBackedPrefs().first, emptySet(), backgroundScope),
                    catalogSource = catalogSource,
                    savedPackStore =
                        SavedPackStore(
                            directory = { folder.newFolder() },
                            json = APP_JSON,
                            holdFile = { source, target -> source.copyTo(target) },
                        ),
                    serverStore = serverStore,
                    slideshowPreferences = SlideshowPreferencesStore(mapBackedPrefs().first),
                    onboardingStore = OnboardingStore(mapBackedPrefs().first),
                )
            val viewModel = MainMenuViewModel(composer, coordinator, reminder, updates, dependencies) { clockMs }

            assertEquals(CatalogState.Idle, catalogSource.state.value)

            viewModel.ensurePacksLoaded()
            runCurrent()
            assertEquals(CatalogState.Failed(CatalogProblem.Unreachable), catalogSource.state.value)
            assertEquals(1, gateway.requested.size)

            viewModel.ensurePacksLoaded()
            runCurrent()
            assertEquals(2, gateway.requested.size)
            assertEquals(CatalogState.Ready(NIGHT_CATALOG), catalogSource.state.value)

            viewModel.ensurePacksLoaded()
            runCurrent()
            assertEquals(2, gateway.requested.size)
        }

    @Test
    fun `active connected source in Idle state automatically triggers movie loading`() =
        runTest {
            val expectedMovie = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val plex = FakeMovieProvider(MediaSourceKind.PLEX, Result.success(listOf(expectedMovie)))
            val hub = MediaSourceHub(mapBackedPrefs().first, setOf(plex), backgroundScope)
            assertEquals(SourceMoviesState.Idle, hub.moviesState.value)

            val viewModel = viewModelWithHub(hub)
            runCurrent()

            val expectedReady = SourceMoviesState.Ready(sourceKind = MediaSourceKind.PLEX, movies = listOf(expectedMovie))
            assertEquals(expectedReady, viewModel.sourceMoviesState.value)
            assertFalse(viewModel.activeSourceNeedsLocalNetworkPermission)
        }

    @Test
    fun `activeSourceNeedsLocalNetworkPermission reflects LocalNetworkRequired load failure`() =
        runTest {
            val failure = SourceLoadException("Allow local network", SourceLoadFailureReason.LocalNetworkRequired)
            val plex = FakeMovieProvider(MediaSourceKind.PLEX, Result.failure(failure))
            val hub = MediaSourceHub(mapBackedPrefs().first, setOf(plex), backgroundScope)

            val viewModel = viewModelWithHub(hub)
            runCurrent()

            assertTrue(viewModel.activeSourceNeedsLocalNetworkPermission)
        }

    @Test
    fun `browseRails sorts multiple connected sources in HUB_SOURCE_ORDER and auto-loads all`() =
        runTest {
            val emby = FakeMovieProvider(MediaSourceKind.EMBY, Result.success(listOf(fakeMovie("e1", MediaSourceKind.EMBY, "Emby Film"))))
            val plex = FakeMovieProvider(MediaSourceKind.PLEX, Result.success(listOf(fakeMovie("p1", MediaSourceKind.PLEX, "Plex Film"))))
            val jellyfin =
                FakeMovieProvider(MediaSourceKind.JELLYFIN, Result.success(listOf(fakeMovie("j1", MediaSourceKind.JELLYFIN, "JF Film"))))
            val hub = MediaSourceHub(mapBackedPrefs().first, setOf(emby, plex, jellyfin), backgroundScope)

            val viewModel = viewModelWithHub(hub)
            runCurrent()

            assertEquals(
                listOf(MediaSourceKind.JELLYFIN, MediaSourceKind.PLEX, MediaSourceKind.EMBY),
                viewModel.browseRails.value.map { it.kind },
            )
            assertTrue(viewModel.browseRails.value.all { it.content is SourceRailContent.Ready })
        }

    @Test
    fun `search query debounces at 300ms for 2+ chars, skips 1-char fan-out, and submits 1-char immediately`() =
        runTest {
            val provider =
                PagedMovieProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    pages =
                        mapOf(
                            null to MoviePage(listOf(fakeMovie("j1", MediaSourceKind.JELLYFIN, "M"))),
                        ),
                )
            val hub = MediaSourceHub(mapBackedPrefs().first, setOf(provider), backgroundScope)
            val viewModel = viewModelWithHub(hub)
            runCurrent()
            provider.queries.clear()

            viewModel.openSearch()
            assertTrue(viewModel.isSearchMode.value)

            viewModel.onSearchQueryChanged("M")
            advanceTimeBy(500L)
            runCurrent()
            assertEquals("M", viewModel.searchQuery.value)
            assertTrue(provider.queries.isEmpty())
            assertTrue(viewModel.searchRails.value.isEmpty())

            viewModel.submitSearch()
            runCurrent()
            assertEquals(listOf("M"), provider.queries)
            assertEquals(1, viewModel.searchRails.value.size)

            provider.queries.clear()
            viewModel.onSearchQueryChanged("Du")
            advanceTimeBy(250L)
            runCurrent()
            assertTrue(provider.queries.isEmpty())

            viewModel.onSearchQueryChanged("Dune")
            advanceTimeBy(299L)
            runCurrent()
            assertTrue(provider.queries.isEmpty())

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(listOf("Dune"), provider.queries)
        }

    @Test
    fun `voice search enters Search Mode immediately and clearSearchQuery stays in Search Mode while exitSearch keeps warm browse rails`() =
        runTest {
            val browseMovie = fakeMovie("j1", MediaSourceKind.JELLYFIN, "Arrival")
            val provider =
                PagedMovieProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    pages = mapOf(null to MoviePage(listOf(browseMovie))),
                )
            val hub = MediaSourceHub(mapBackedPrefs().first, setOf(provider), backgroundScope)
            val viewModel = viewModelWithHub(hub)
            runCurrent()
            val warmBrowse = viewModel.browseRails.value

            viewModel.onVoiceSearchFeedback(VoiceSearchFeedback.NoMatch)
            assertEquals(VoiceSearchFeedback.NoMatch, viewModel.voiceSearchError.value)

            viewModel.onVoiceSearchResult("  Dune  ")
            runCurrent()
            assertTrue(viewModel.isSearchMode.value)
            assertEquals("Dune", viewModel.searchQuery.value)
            assertNull(viewModel.voiceSearchError.value)
            assertEquals(1, viewModel.searchRails.value.size)

            viewModel.clearSearchQuery()
            runCurrent()
            assertTrue(viewModel.isSearchMode.value)
            assertEquals("", viewModel.searchQuery.value)
            assertTrue(viewModel.searchRails.value.isEmpty())

            viewModel.exitSearch()
            runCurrent()
            assertFalse(viewModel.isSearchMode.value)
            assertEquals(warmBrowse, viewModel.browseRails.value)
        }

    @Test
    fun `pending search debounce is cancelled by exitSearch, clearSearchQuery, submitSearch, and voice search`() =
        runTest {
            val provider =
                PagedMovieProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    pages = mapOf(null to MoviePage(listOf(fakeMovie("j1", MediaSourceKind.JELLYFIN, "Dune")))),
                )
            val hub = MediaSourceHub(mapBackedPrefs().first, setOf(provider), backgroundScope)
            val viewModel = viewModelWithHub(hub)
            runCurrent()
            provider.queries.clear()

            viewModel.openSearch()
            viewModel.onSearchQueryChanged("Du")
            advanceTimeBy(150L)
            viewModel.exitSearch()
            advanceTimeBy(400L)
            runCurrent()
            assertTrue(provider.queries.isEmpty())

            viewModel.openSearch()
            viewModel.onSearchQueryChanged("Du")
            advanceTimeBy(150L)
            viewModel.clearSearchQuery()
            advanceTimeBy(400L)
            runCurrent()
            assertTrue(provider.queries.isEmpty())

            viewModel.onSearchQueryChanged("Du")
            advanceTimeBy(150L)
            viewModel.submitSearch("Dune")
            advanceTimeBy(400L)
            runCurrent()
            assertEquals(listOf("Dune"), provider.queries)

            provider.queries.clear()
            viewModel.onSearchQueryChanged("Du")
            advanceTimeBy(150L)
            viewModel.onVoiceSearchResult("Arrival")
            advanceTimeBy(400L)
            runCurrent()
            assertEquals(listOf("Arrival"), provider.queries)
        }

    @Test
    fun `pendingFocusFirstSearchResult sets only on submit or voice result and clears on edits, exit, or consume`() =
        runTest {
            val provider =
                PagedMovieProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    pages = mapOf(null to MoviePage(listOf(fakeMovie("j1", MediaSourceKind.JELLYFIN, "Dune")))),
                )
            val hub = MediaSourceHub(mapBackedPrefs().first, setOf(provider), backgroundScope)
            val viewModel = viewModelWithHub(hub)
            runCurrent()

            assertFalse(viewModel.pendingFocusFirstSearchResult.value)

            viewModel.openSearch()
            assertFalse(viewModel.pendingFocusFirstSearchResult.value)

            viewModel.onSearchQueryChanged("Dune")
            assertFalse(viewModel.pendingFocusFirstSearchResult.value)

            viewModel.submitSearch()
            assertTrue(viewModel.pendingFocusFirstSearchResult.value)

            viewModel.consumePendingSearchResultFocus()
            assertFalse(viewModel.pendingFocusFirstSearchResult.value)

            viewModel.onVoiceSearchResult("Arrival")
            assertTrue(viewModel.pendingFocusFirstSearchResult.value)

            viewModel.onSearchQueryChanged("Arr")
            assertFalse(viewModel.pendingFocusFirstSearchResult.value)

            viewModel.submitSearch("Arr")
            assertTrue(viewModel.pendingFocusFirstSearchResult.value)

            viewModel.clearSearchQuery()
            assertFalse(viewModel.pendingFocusFirstSearchResult.value)

            viewModel.onVoiceSearchResult("Dune")
            assertTrue(viewModel.pendingFocusFirstSearchResult.value)

            viewModel.exitSearch()
            assertFalse(viewModel.pendingFocusFirstSearchResult.value)
        }

    @Test
    fun `onMovieFocused keeps browse and search focus separate without mutating activeSourceKind`() =
        runTest {
            val jfMovie = fakeMovie("j1", MediaSourceKind.JELLYFIN, "Dune")
            val plexMovie = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val jf = PagedMovieProvider(MediaSourceKind.JELLYFIN, mapOf(null to MoviePage(listOf(jfMovie))))
            val plex = PagedMovieProvider(MediaSourceKind.PLEX, mapOf(null to MoviePage(listOf(plexMovie))))
            val hub = MediaSourceHub(mapBackedPrefs().first, setOf(jf, plex), backgroundScope)
            val viewModel = viewModelWithHub(hub)
            runCurrent()
            val initialActiveKind = viewModel.activeSourceKind.value
            val loadsBefore = plex.loadCalls

            viewModel.onMovieFocused(plexMovie, inSearch = false)
            runCurrent()

            val expectedBrowseRef = FocusedMovieRef(MediaSourceKind.PLEX, "p1", inSearch = false)
            assertEquals(expectedBrowseRef, viewModel.browseFocusedMovieRef.value)
            assertEquals(expectedBrowseRef, viewModel.focusedMovieRef.value)
            assertNull(viewModel.searchFocusedMovieRef.value)
            assertEquals(initialActiveKind, viewModel.activeSourceKind.value)
            assertEquals(loadsBefore, plex.loadCalls)

            viewModel.openSearch()
            assertNull(viewModel.focusedMovieRef.value)
            assertEquals(expectedBrowseRef, viewModel.browseFocusedMovieRef.value)

            viewModel.onMovieFocused(jfMovie, inSearch = true)
            val expectedSearchRef = FocusedMovieRef(MediaSourceKind.JELLYFIN, "j1", inSearch = true)
            assertEquals(expectedSearchRef, viewModel.searchFocusedMovieRef.value)
            assertEquals(expectedSearchRef, viewModel.focusedMovieRef.value)
            assertEquals(expectedBrowseRef, viewModel.browseFocusedMovieRef.value)

            viewModel.clearSearchQuery()
            assertNull(viewModel.searchFocusedMovieRef.value)
            assertNull(viewModel.focusedMovieRef.value)
            assertEquals(expectedBrowseRef, viewModel.browseFocusedMovieRef.value)

            viewModel.onMovieFocused(jfMovie, inSearch = true)
            viewModel.exitSearch()
            assertNull(viewModel.searchFocusedMovieRef.value)
            assertEquals(expectedBrowseRef, viewModel.focusedMovieRef.value)
        }

    @Test
    fun `disconnecting all connected sources automatically exits Search Mode and clears focus ref`() =
        runTest {
            val plexMovie = fakeMovie("p1", MediaSourceKind.PLEX, "Arrival")
            val plex = FakeMovieProvider(MediaSourceKind.PLEX, Result.success(listOf(plexMovie)))
            val hub = MediaSourceHub(mapBackedPrefs().first, setOf(plex), backgroundScope)
            val viewModel = viewModelWithHub(hub)
            runCurrent()

            viewModel.onMovieFocused(plexMovie, inSearch = false)
            viewModel.onVoiceSearchResult("Arrival")
            runCurrent()
            assertTrue(viewModel.isSearchMode.value)

            hub.disconnect(MediaSourceKind.PLEX)
            runCurrent()

            assertFalse(viewModel.isSearchMode.value)
            assertEquals("", viewModel.searchQuery.value)
            assertNull(viewModel.focusedMovieRef.value)
            assertNull(viewModel.voiceSearchError.value)
        }

    @Test
    fun `loadMoreBrowse appends second page and retryFailedSources only retries failed permissions`() =
        runTest {
            val p1 = fakeMovie("j1", MediaSourceKind.JELLYFIN, "Dune")
            val p2 = fakeMovie("j2", MediaSourceKind.JELLYFIN, "Dune: Part Two")
            val jf =
                PagedMovieProvider(
                    kind = MediaSourceKind.JELLYFIN,
                    pages =
                        mapOf(
                            null to MoviePage(listOf(p1), totalCount = 2, nextCursor = "page2", hasMore = true),
                            "page2" to MoviePage(listOf(p2), totalCount = 2, nextCursor = null, hasMore = false),
                        ),
                )
            val plex =
                FakeMovieProvider(
                    MediaSourceKind.PLEX,
                    Result.failure(SourceLoadException("Allow local net", SourceLoadFailureReason.LocalNetworkRequired)),
                )
            val hub = MediaSourceHub(mapBackedPrefs().first, setOf(jf, plex), backgroundScope)
            val viewModel = viewModelWithHub(hub)
            runCurrent()

            assertEquals(setOf(MediaSourceKind.PLEX), viewModel.sourcesNeedingPermission(SourceLoadFailureReason.LocalNetworkRequired))
            assertTrue(viewModel.activeSourceNeedsLocalNetworkPermission)

            val jfLoadsBefore = jf.loadCalls
            viewModel.retryFailedSources(SourceLoadFailureReason.LocalNetworkRequired)
            runCurrent()
            assertEquals(jfLoadsBefore, jf.loadCalls)

            viewModel.loadMoreBrowse(MediaSourceKind.JELLYFIN)
            runCurrent()
            val jfReady =
                viewModel.browseRails.value
                    .first { it.kind == MediaSourceKind.JELLYFIN }
                    .content as SourceRailContent.Ready
            assertEquals(listOf(p1, p2), jfReady.movies)
        }

    private fun TestScope.viewModelWithHub(hub: MediaSourceHub): MainMenuViewModel {
        val rig = CoordinatorRig(this, folder.newFolder())
        val coordinator = rig.coordinator()
        val reminder = DonatePillStore(mapBackedPrefs().first)
        val composer = MainMenuComposer(rig.store.state, backgroundScope, reminder.state)
        val serverStore = ServerStore(mapBackedPrefs().first, allowCleartext = false)
        val gateway = ScriptedCatalogGateway(ArrayDeque())
        val catalogSource = CatalogSource(serverStore, gateway, backgroundScope)
        val dependencies =
            MainMenuDependencies(
                mediaSourceHub = hub,
                catalogSource = catalogSource,
                savedPackStore =
                    SavedPackStore(
                        directory = { folder.newFolder() },
                        json = APP_JSON,
                        holdFile = { source, target -> source.copyTo(target) },
                    ),
                serverStore = serverStore,
                slideshowPreferences = SlideshowPreferencesStore(mapBackedPrefs().first),
                onboardingStore = OnboardingStore(mapBackedPrefs().first),
            )
        return MainMenuViewModel(composer, coordinator, reminder, updates, dependencies) { clockMs }
    }

    private fun fakeMovie(
        id: String,
        kind: MediaSourceKind,
        name: String,
    ): SourceMovie =
        SourceMovie(
            id = id,
            sourceKind = kind,
            name = name,
            year = 2020,
            runtimeTicks = null,
            officialRating = null,
            communityRating = null,
            overview = null,
            genres = emptyList(),
            primaryImageUrl = null,
            backdropImageUrl = null,
            videoBadge = null,
            audioBadge = null,
            played = false,
        )

    private class FakeMovieProvider(
        override val kind: MediaSourceKind,
        private val result: Result<List<SourceMovie>>,
    ) : MediaSourceProvider {
        private val summaryFlow =
            MutableStateFlow(
                SourceSummary(
                    kind = kind,
                    connected = true,
                    active = false,
                    subtitle = "Plex",
                    serverName = "Living Room Plex",
                ),
            )
        override val connectionSummary: StateFlow<SourceSummary> = summaryFlow.asStateFlow()

        override suspend fun loadMovies(
            filter: MediaFilter,
            searchQuery: String?,
        ): Result<List<SourceMovie>> = result

        override fun launchMovie(
            context: Context,
            movie: SourceMovie,
            remoteAutoPlay: Boolean,
        ): SourceLaunchResult = SourceLaunchResult.Launched(kind, "Plex")

        override fun disconnect() {
            summaryFlow.value = summaryFlow.value.copy(connected = false, subtitle = null, serverName = null)
        }
    }

    private class PagedMovieProvider(
        override val kind: MediaSourceKind,
        private val pages: Map<String?, MoviePage>,
    ) : MediaSourceProvider {
        val queries = mutableListOf<String?>()
        var loadCalls = 0

        private val summaryFlow =
            MutableStateFlow(
                SourceSummary(
                    kind = kind,
                    connected = true,
                    active = false,
                    subtitle = kind.storageKey,
                    serverName = kind.storageKey,
                ),
            )
        override val connectionSummary: StateFlow<SourceSummary> = summaryFlow.asStateFlow()

        override suspend fun loadMovies(
            filter: MediaFilter,
            searchQuery: String?,
        ): Result<List<SourceMovie>> = Result.success(pages[null]?.items.orEmpty())

        override suspend fun loadMoviesPage(
            filter: MediaFilter,
            searchQuery: String?,
            cursor: String?,
            pageSize: Int,
            forceRefresh: Boolean,
        ): Result<MoviePage> {
            loadCalls += 1
            queries += searchQuery
            return Result.success(pages[cursor] ?: MoviePage(emptyList()))
        }

        override fun launchMovie(
            context: Context,
            movie: SourceMovie,
            remoteAutoPlay: Boolean,
        ): SourceLaunchResult = SourceLaunchResult.Launched(kind, kind.storageKey)

        override fun disconnect() {
            summaryFlow.value = summaryFlow.value.copy(connected = false, subtitle = null, serverName = null)
        }
    }

    private class ScriptedCatalogGateway(
        private val answers: ArrayDeque<CatalogFetch>,
    ) : CatalogGateway {
        val requested = mutableListOf<String>()

        override suspend fun fetchCatalog(catalogUrl: String): CatalogFetch {
            requested += catalogUrl
            return answers.removeFirst()
        }
    }
}

// The position's words are joined by non-breaking spaces (MainMenuUiStateTest pins why).
private val NBSP = Char(0xA0)
