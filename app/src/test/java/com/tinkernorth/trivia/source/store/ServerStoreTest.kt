// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.store

import com.tinkernorth.trivia.core.net.AddressProblem
import com.tinkernorth.trivia.core.net.DEFAULT_SERVER_ADDRESS
import com.tinkernorth.trivia.core.net.ServerAddress
import com.tinkernorth.trivia.core.net.normaliseServerAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerStoreTest {
    @Test
    fun `the default server is northern_reel_tinkernorth_com with its v1 catalog`() {
        assertEquals("https://northern-reel.tinkernorth.com", DEFAULT_SERVER.address)
        assertEquals("https://northern-reel.tinkernorth.com/v1/catalog.json", DEFAULT_SERVER.catalogUrl)
    }

    @Test
    fun `the default server is what the address rules make of the default address`() {
        val normalised = normaliseServerAddress(DEFAULT_SERVER_ADDRESS, allowCleartext = false) as ServerAddress.Valid

        assertEquals(DEFAULT_SERVER, ServerState(normalised.address, normalised.catalogUrl))
    }

    @Test
    fun `a fresh install uses the default server`() {
        val (context, _) = mapBackedPrefs()

        val store = ServerStore(context, allowCleartext = false)

        assertEquals(DEFAULT_SERVER, store.state.value)
        assertTrue(store.isDefault)
    }

    @Test
    fun `a typed address is stored normalised and published with its catalog url`() {
        val (context, backing) = mapBackedPrefs()
        val store = ServerStore(context, allowCleartext = false)

        val result = store.setAddress("  Example.COM/trivia \n")

        assertEquals(ServerAddress.Valid(CUSTOM_ADDRESS, CUSTOM_CATALOG), result)
        assertEquals(ServerState(CUSTOM_ADDRESS, CUSTOM_CATALOG), store.state.value)
        assertEquals(CUSTOM_ADDRESS, backing[SERVER_KEY])
        assertFalse(store.isDefault)
    }

    @Test
    fun `the stored server comes back when the app starts again`() {
        val (context, _) = mapBackedPrefs()
        ServerStore(context, allowCleartext = false).setAddress("example.com/trivia")

        val reopened = ServerStore(context, allowCleartext = false)

        assertEquals(ServerState(CUSTOM_ADDRESS, CUSTOM_CATALOG), reopened.state.value)
    }

    @Test
    fun `an address the app cannot use changes nothing and says why`() {
        val (context, backing) = mapBackedPrefs()
        val store = ServerStore(context, allowCleartext = false)
        store.setAddress("example.com/trivia")

        val result = store.setAddress("ftp://example.com")

        assertEquals(ServerAddress.Invalid(AddressProblem.UnsupportedScheme), result)
        assertEquals(CUSTOM_CATALOG, store.state.value.catalogUrl)
        assertEquals(CUSTOM_ADDRESS, backing[SERVER_KEY])
    }

    @Test
    fun `plain http is kept only where cleartext is allowed`() {
        val (debugContext, debugBacking) = mapBackedPrefs()
        val (releaseContext, releaseBacking) = mapBackedPrefs()

        val debug = ServerStore(debugContext, allowCleartext = true).setAddress(LOCAL_ADDRESS)
        val release = ServerStore(releaseContext, allowCleartext = false).setAddress(LOCAL_ADDRESS)

        assertEquals(ServerAddress.Valid(LOCAL_ADDRESS, "$LOCAL_ADDRESS/v1/catalog.json"), debug)
        assertEquals(LOCAL_ADDRESS, debugBacking[SERVER_KEY])
        assertEquals(ServerAddress.Invalid(AddressProblem.CleartextNotAllowed), release)
        assertFalse(releaseBacking.containsKey(SERVER_KEY))
    }

    @Test
    fun `resetting forgets the stored server`() {
        val (context, backing) = mapBackedPrefs()
        val store = ServerStore(context, allowCleartext = false)
        store.setAddress("example.com/trivia")

        store.resetToDefault()

        assertEquals(DEFAULT_SERVER, store.state.value)
        assertFalse(backing.containsKey(SERVER_KEY))
    }

    @Test
    fun `the default server typed in any form is the default, and nothing is stored`() {
        val forms =
            listOf(
                "northern-reel.tinkernorth.com",
                "HTTPS://Northern-Reel.TinkerNorth.com/",
                "https://northern-reel.tinkernorth.com/v1/catalog.json",
            )
        for (typed in forms) {
            val (context, backing) = mapBackedPrefs()
            val store = ServerStore(context, allowCleartext = false)
            store.setAddress("example.com/trivia")

            store.setAddress(typed)

            assertEquals(typed, DEFAULT_SERVER, store.state.value)
            assertTrue(typed, store.isDefault)
            assertFalse(typed, backing.containsKey(SERVER_KEY))
        }
    }

    @Test
    fun `a stored value this build cannot use reads as the default`() {
        val unusable = listOf("", "   ", "ftp://example.com", "https://me@example.com", "https://example.com/?pack=1", "a b")
        for (stored in unusable) {
            val (context, _) = mapBackedPrefs(mutableMapOf(SERVER_KEY to stored))

            assertEquals(stored, DEFAULT_SERVER, ServerStore(context, allowCleartext = false).state.value)
        }
    }

    @Test
    fun `a debug build's plain http server reads as the default in a release build`() {
        val (context, _) = mapBackedPrefs(mutableMapOf(SERVER_KEY to LOCAL_ADDRESS))

        assertEquals(DEFAULT_SERVER, ServerStore(context, allowCleartext = false).state.value)
        assertEquals(LOCAL_ADDRESS, ServerStore(context, allowCleartext = true).state.value.address)
    }

    @Test
    fun `a stored value that is not text reads as the default`() {
        val (context, _) = mapBackedPrefs(mutableMapOf(SERVER_KEY to 8787))

        assertEquals(DEFAULT_SERVER, ServerStore(context, allowCleartext = false).state.value)
    }

    @Test
    fun `the server lives in the cloud-backed user preferences under its schema key`() {
        val (context, backing) = mapBackedPrefs()

        ServerStore(context, allowCleartext = false).setAddress("example.com/trivia")

        assertEquals(setOf("server_address"), backing.keys)
        verifyOnlyPrefsFile(context, USER_PREFERENCES_FILE)
    }

    private companion object {
        const val SERVER_KEY = ServerStore.KEY_SERVER_ADDRESS
        const val CUSTOM_ADDRESS = "https://example.com/trivia"
        const val CUSTOM_CATALOG = "https://example.com/trivia/v1/catalog.json"
        const val LOCAL_ADDRESS = "http://127.0.0.1:8787"
    }
}
