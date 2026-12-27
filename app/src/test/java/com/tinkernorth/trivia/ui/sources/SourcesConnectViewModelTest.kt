// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.tinkernorth.trivia.architecture.testing.MainDispatcherRule
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceMoviesState
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.source.catalog.CatalogFetch
import com.tinkernorth.trivia.source.catalog.CatalogGateway
import com.tinkernorth.trivia.source.catalog.CatalogSource
import com.tinkernorth.trivia.source.emby.EmbyRepository
import com.tinkernorth.trivia.source.jellyfin.JellyfinRepository
import com.tinkernorth.trivia.source.kodi.KodiRepository
import com.tinkernorth.trivia.source.localmedia.LocalMediaRepository
import com.tinkernorth.trivia.source.plex.PlexRepository
import com.tinkernorth.trivia.source.sources.MediaSourceHub
import com.tinkernorth.trivia.source.store.DEFAULT_SERVER
import com.tinkernorth.trivia.source.store.ServerStore
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import com.tinkernorth.trivia.source.stremio.StremioRepository
import com.tinkernorth.trivia.ui.packs.catalogOf
import com.tinkernorth.trivia.ui.packs.entry
import com.tinkernorth.trivia.ui.settings.ConnectionCheck
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SourcesConnectViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    @Test
    fun `connecting a source and cancelling viewModelScope still completes movie load on hub`() =
        runTest {
            val gate = CompletableDeferred<Result<List<SourceMovie>>>()
            val expectedMovie = fakeMovie("local-1", MediaSourceKind.LOCAL_MEDIA, "Metropolis")
            val localProvider = FakeSourceProvider(MediaSourceKind.LOCAL_MEDIA, deferredResult = gate)
            val localMediaRepo =
                mockk<LocalMediaRepository>(relaxed = true) {
                    every { enableDeviceLibrary() } answers { localProvider.markConnected("This TV") }
                }
            val rig = createRig(providers = setOf(localProvider), localMedia = localMediaRepo)

            rig.viewModel.enableLocalDevice()
            runCurrent()
            assertEquals(SourceMoviesState.Loading, rig.hub.moviesState.value)

            rig.viewModel.viewModelScope.cancel()
            assertFalse(rig.viewModel.viewModelScope.isActive)
            runCurrent()

            gate.complete(Result.success(listOf(expectedMovie)))
            runCurrent()

            val expectedReady =
                SourceMoviesState.Ready(
                    sourceKind = MediaSourceKind.LOCAL_MEDIA,
                    movies = listOf(expectedMovie),
                )
            assertEquals(expectedReady, rig.hub.moviesState.value)
        }

    @Test
    fun `checkTriviaServer with typed address probes typed url via gateway without changing saved server`() =
        runTest {
            val rig = createRig()

            rig.viewModel.checkTriviaServer("trivia.example.com")
            runCurrent()

            assertEquals(ConnectionCheck.Checking, rig.viewModel.triviaServerStatus.value)
            assertEquals(listOf(TYPED_CATALOG_URL), rig.gateway.requested)
            assertEquals(DEFAULT_SERVER, rig.servers.state.value)

            rig.gateway.answer(TYPED_CATALOG_URL, CatalogFetch.Fresh(catalogOf(entry("a"), entry("b"))))
            runCurrent()

            assertEquals(ConnectionCheck.Connected(packs = 2), rig.viewModel.triviaServerStatus.value)
            assertEquals(DEFAULT_SERVER, rig.servers.state.value)

            rig.viewModel.checkTriviaServer("http://insecure.example.com")
            runCurrent()
            assertEquals(listOf(TYPED_CATALOG_URL), rig.gateway.requested)
            assertEquals(ConnectionCheck.Connected(packs = 2), rig.viewModel.triviaServerStatus.value)

            rig.viewModel.clearTriviaServerCheck()
            assertEquals(ConnectionCheck.Idle, rig.viewModel.triviaServerStatus.value)

            assertTrue(rig.viewModel.triviaAddressNeedsLocalNetworkPermission("192.168.1.20:8443"))
            assertFalse(rig.viewModel.triviaAddressNeedsLocalNetworkPermission("trivia.example.com"))
            assertFalse(rig.viewModel.triviaAddressNeedsLocalNetworkPermission("localhost:8443"))
        }

    private fun TestScope.createRig(
        providers: Set<MediaSourceProvider> = emptySet(),
        localMedia: LocalMediaRepository = mockk(relaxed = true),
    ): Rig {
        val hub = MediaSourceHub(mapBackedPrefs().first, providers, backgroundScope)
        val repositories =
            MediaSourceRepositories(
                jellyfin = mockk<JellyfinRepository>(relaxed = true),
                emby = mockk<EmbyRepository>(relaxed = true),
                plex = mockk<PlexRepository>(relaxed = true),
                kodi = mockk<KodiRepository>(relaxed = true),
                localMedia = localMedia,
                stremio = mockk<StremioRepository>(relaxed = true),
            )
        val slideshowPreferences = SlideshowPreferencesStore(mapBackedPrefs().first)
        val servers = ServerStore(mapBackedPrefs().first, allowCleartext = false)
        val gateway = HeldCatalogGateway()
        val catalog = CatalogSource(servers, gateway, backgroundScope)
        val viewModel =
            SourcesConnectViewModel(
                hub = hub,
                repositories = repositories,
                slideshowPreferences = slideshowPreferences,
                servers = servers,
                catalog = catalog,
                catalogGateway = gateway,
                allowCleartext = false,
            )
        return Rig(viewModel, hub, servers, gateway)
    }

    private class Rig(
        val viewModel: SourcesConnectViewModel,
        val hub: MediaSourceHub,
        val servers: ServerStore,
        val gateway: HeldCatalogGateway,
    )

    private class HeldCatalogGateway : CatalogGateway {
        val requested = mutableListOf<String>()
        private val waiting = mutableMapOf<String, CompletableDeferred<CatalogFetch>>()

        override suspend fun fetchCatalog(catalogUrl: String): CatalogFetch {
            requested += catalogUrl
            val deferred = CompletableDeferred<CatalogFetch>()
            waiting[catalogUrl] = deferred
            return deferred.await()
        }

        fun answer(
            catalogUrl: String,
            fetch: CatalogFetch,
        ) {
            checkNotNull(waiting.remove(catalogUrl)) { "nothing requested $catalogUrl" }.complete(fetch)
        }
    }

    private class FakeSourceProvider(
        override val kind: MediaSourceKind,
        private val deferredResult: CompletableDeferred<Result<List<SourceMovie>>>,
    ) : MediaSourceProvider {
        private val summaryFlow =
            MutableStateFlow(
                SourceSummary(
                    kind = kind,
                    connected = false,
                    active = false,
                    subtitle = null,
                    serverName = null,
                ),
            )
        override val connectionSummary: StateFlow<SourceSummary> = summaryFlow.asStateFlow()

        fun markConnected(serverName: String) {
            summaryFlow.value =
                summaryFlow.value.copy(
                    connected = true,
                    subtitle = serverName,
                    serverName = serverName,
                )
        }

        override suspend fun loadMovies(
            filter: MediaFilter,
            searchQuery: String?,
        ): Result<List<SourceMovie>> = deferredResult.await()

        override fun launchMovie(
            context: Context,
            movie: SourceMovie,
            remoteAutoPlay: Boolean,
        ): SourceLaunchResult = SourceLaunchResult.Launched(kind, kind.storageKey)

        override fun disconnect() {
            summaryFlow.value = summaryFlow.value.copy(connected = false, subtitle = null, serverName = null)
        }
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

    private companion object {
        const val TYPED_CATALOG_URL = "https://trivia.example.com/v1/catalog.json"
    }
}
