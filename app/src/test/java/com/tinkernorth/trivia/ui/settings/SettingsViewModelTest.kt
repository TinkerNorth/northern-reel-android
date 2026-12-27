// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.settings

import com.tinkernorth.trivia.architecture.testing.MainDispatcherRule
import com.tinkernorth.trivia.core.net.AddressProblem
import com.tinkernorth.trivia.core.net.ServerAddress
import com.tinkernorth.trivia.source.catalog.CatalogFetch
import com.tinkernorth.trivia.source.catalog.CatalogGateway
import com.tinkernorth.trivia.source.catalog.CatalogProblem
import com.tinkernorth.trivia.source.catalog.CatalogSource
import com.tinkernorth.trivia.source.catalog.CatalogState
import com.tinkernorth.trivia.source.store.DEFAULT_SERVER
import com.tinkernorth.trivia.source.store.ServerStore
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import com.tinkernorth.trivia.ui.packs.catalogOf
import com.tinkernorth.trivia.ui.packs.entry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

// Settings' SERVER section over a real catalog source and server store, with the server answered by hand.
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val gateway = HeldGateway()
    private val servers = ServerStore(mapBackedPrefs().first, allowCleartext = false)

    private class Screen(
        val viewModel: SettingsViewModel,
        val catalog: CatalogSource,
    ) {
        val check: ConnectionCheck get() = viewModel.uiState.value.check
    }

    // A screen whose state is watched, as the Activity watches it while it is started.
    private fun TestScope.screen(withGateway: Boolean = false): Screen {
        val catalog = CatalogSource(servers, gateway, backgroundScope)
        val viewModel =
            if (withGateway) {
                SettingsViewModel(servers, catalog, catalogGateway = gateway, allowCleartext = false)
            } else {
                SettingsViewModel(servers, catalog)
            }
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        return Screen(viewModel, catalog)
    }

    @Test
    fun `a check asks the server afresh and reports how many packs it lists`() =
        runTest {
            val screen = screen()
            assertEquals(ConnectionCheck.Idle, screen.check)

            screen.viewModel.checkConnection()
            runCurrent()
            assertEquals(ConnectionCheck.Checking, screen.check)
            assertEquals(listOf(DEFAULT_URL), gateway.requested)

            gateway.answer(DEFAULT_URL, CatalogFetch.Fresh(catalogOf(entry("a"), entry("b"), entry("c"))))
            runCurrent()
            assertEquals(ConnectionCheck.Connected(packs = 3), screen.check)
        }

    @Test
    fun `a list already on show is not the answer, so the check waits for the server`() =
        runTest {
            val screen = screen()
            screen.catalog.refresh()
            runCurrent()
            gateway.answer(DEFAULT_URL, CatalogFetch.Fresh(catalogOf(entry("night"))))
            runCurrent()

            screen.viewModel.checkConnection()
            runCurrent()
            assertTrue((screen.catalog.state.value as CatalogState.Ready).refreshing)
            assertEquals(ConnectionCheck.Checking, screen.check)

            gateway.answer(DEFAULT_URL, CatalogFetch.Fresh(catalogOf(entry("night"), entry("space"))))
            runCurrent()
            assertEquals(ConnectionCheck.Connected(packs = 2), screen.check)
        }

    @Test
    fun `a server that fails is reported with why, even while its last list stays on show`() =
        runTest {
            val screen = screen()

            screen.viewModel.checkConnection()
            runCurrent()
            gateway.answer(DEFAULT_URL, CatalogFetch.Stale(catalogOf(entry("night")), CatalogProblem.Unreachable))
            runCurrent()
            assertEquals(ConnectionCheck.Failed(CatalogProblem.Unreachable), screen.check)

            screen.viewModel.checkConnection()
            runCurrent()
            gateway.answer(DEFAULT_URL, CatalogFetch.Failed(CatalogProblem.NoTriviaFound))
            runCurrent()
            assertEquals(ConnectionCheck.Failed(CatalogProblem.NoTriviaFound), screen.check)
        }

    @Test
    fun `picking another server drops a check under way, whose answer would be about the old one`() =
        runTest {
            val screen = screen()
            screen.viewModel.checkConnection()
            runCurrent()

            screen.viewModel.changeServer(OTHER_ADDRESS)
            runCurrent()
            assertEquals(ConnectionCheck.Idle, screen.check)

            // The switch loads the new server's list at once; its answer is no check's answer.
            gateway.answer(OTHER_URL, CatalogFetch.Fresh(catalogOf(entry("night"))))
            runCurrent()
            assertEquals(ConnectionCheck.Idle, screen.check)
        }

    @Test
    fun `an answer stays until the server changes`() =
        runTest {
            val screen = screen()
            screen.viewModel.checkConnection()
            runCurrent()
            gateway.answer(DEFAULT_URL, CatalogFetch.Fresh(catalogOf()))
            runCurrent()
            assertEquals(ConnectionCheck.Connected(packs = 0), screen.check)

            screen.viewModel.changeServer(OTHER_ADDRESS)
            runCurrent()
            assertEquals(ConnectionCheck.Idle, screen.check)
        }

    @Test
    fun `an address the app cannot use changes nothing and says why`() =
        runTest {
            val screen = screen()

            val refused = screen.viewModel.changeServer("http://trivia.example.com")

            assertEquals(ServerAddress.Invalid(AddressProblem.CleartextNotAllowed), refused)
            runCurrent()
            assertEquals(DEFAULT_SERVER, screen.viewModel.uiState.value.server)
            assertEquals(DEFAULT_SERVER, screen.viewModel.server)
        }

    @Test
    fun `a usable address becomes the server, and the default server is one step back`() =
        runTest {
            val screen = screen()

            val saved = screen.viewModel.changeServer("  trivia.example.com ")
            runCurrent()

            assertEquals(ServerAddress.Valid(OTHER_ADDRESS, OTHER_URL), saved)
            assertEquals(OTHER_ADDRESS, screen.viewModel.uiState.value.server.address)
            assertFalse(screen.viewModel.uiState.value.server.isDefault)

            screen.viewModel.useDefaultServer()
            runCurrent()
            assertEquals(DEFAULT_SERVER, screen.viewModel.uiState.value.server)
        }

    @Test
    fun `only a server elsewhere on the local network needs the host's permission`() =
        runTest {
            val screen = screen()
            assertFalse(screen.viewModel.serverNeedsLocalNetworkPermission)

            screen.viewModel.changeServer("192.168.1.20:8443")
            assertTrue(screen.viewModel.serverNeedsLocalNetworkPermission)

            screen.viewModel.changeServer("trivia.local")
            assertTrue(screen.viewModel.serverNeedsLocalNetworkPermission)

            screen.viewModel.changeServer("localhost:8787")
            assertFalse(screen.viewModel.serverNeedsLocalNetworkPermission)
        }

    @Test
    fun `the answer is read only once the server has answered the latest request`() {
        val night = catalogOf(entry("night"))
        assertNull(connectionCheckOf(CatalogState.Idle))
        assertNull(connectionCheckOf(CatalogState.Loading))
        assertNull(connectionCheckOf(CatalogState.Ready(night, refreshing = true)))
        assertNull(connectionCheckOf(CatalogState.Ready(night, staleBecause = CatalogProblem.Unreachable, refreshing = true)))
        assertEquals(ConnectionCheck.Connected(packs = 1), connectionCheckOf(CatalogState.Ready(night)))
        assertEquals(
            ConnectionCheck.Failed(CatalogProblem.AccessRefused),
            connectionCheckOf(CatalogState.Ready(night, staleBecause = CatalogProblem.AccessRefused)),
        )
        assertEquals(
            ConnectionCheck.Failed(CatalogProblem.InsecureConnection),
            connectionCheckOf(CatalogState.Failed(CatalogProblem.InsecureConnection)),
        )
    }

    @Test
    fun `checking a typed address probes that address via gateway without changing the saved server`() =
        runTest {
            val screen = screen(withGateway = true)

            screen.viewModel.checkConnection("trivia.example.com")
            runCurrent()

            assertEquals(ConnectionCheck.Checking, screen.check)
            assertEquals(listOf(OTHER_URL), gateway.requested)
            assertEquals(DEFAULT_SERVER, screen.viewModel.server)

            gateway.answer(OTHER_URL, CatalogFetch.Fresh(catalogOf(entry("a"), entry("b"))))
            runCurrent()

            assertEquals(ConnectionCheck.Connected(packs = 2), screen.check)
            assertEquals(DEFAULT_SERVER, screen.viewModel.server)

            screen.viewModel.checkConnection("http://trivia.example.com")
            runCurrent()
            assertEquals(listOf(OTHER_URL), gateway.requested)
            assertEquals(ConnectionCheck.Connected(packs = 2), screen.check)

            screen.viewModel.clearConnectionCheck()
            runCurrent()
            assertEquals(ConnectionCheck.Idle, screen.check)

            assertTrue(screen.viewModel.addressNeedsLocalNetworkPermission("192.168.1.20:8443"))
            assertFalse(screen.viewModel.addressNeedsLocalNetworkPermission("trivia.example.com"))
        }

    // A gateway that holds each request until the test answers it.
    private class HeldGateway : CatalogGateway {
        val requested = mutableListOf<String>()
        private val waiting = mutableMapOf<String, CompletableDeferred<CatalogFetch>>()

        override suspend fun fetchCatalog(catalogUrl: String): CatalogFetch {
            requested += catalogUrl
            val answer = CompletableDeferred<CatalogFetch>()
            waiting[catalogUrl] = answer
            return answer.await()
        }

        fun answer(
            catalogUrl: String,
            fetch: CatalogFetch,
        ) {
            checkNotNull(waiting.remove(catalogUrl)) { "nothing requested $catalogUrl" }.complete(fetch)
        }
    }

    private companion object {
        val DEFAULT_URL = DEFAULT_SERVER.catalogUrl
        const val OTHER_ADDRESS = "https://trivia.example.com"
        const val OTHER_URL = "https://trivia.example.com/v1/catalog.json"
    }
}
