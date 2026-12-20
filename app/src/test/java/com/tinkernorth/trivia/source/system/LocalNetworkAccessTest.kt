// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.system

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkAccessTest {
    private val context = mockk<Context>(relaxed = true)

    @After
    fun tearDown() {
        unmockkStatic(ContextCompat::class)
    }

    // ── The permission ──────────────────────────────────────────────────────

    @Test
    fun `the permission is the platform's ACCESS_LOCAL_NETWORK`() {
        assertEquals("android.permission.ACCESS_LOCAL_NETWORK", LOCAL_NETWORK_PERMISSION)
    }

    @Test
    fun `the permission is enforced from API 37`() {
        assertFalse(isLocalNetworkPermissionEnforced(24))
        assertFalse(isLocalNetworkPermissionEnforced(36))
        assertTrue(isLocalNetworkPermissionEnforced(37))
        assertTrue(isLocalNetworkPermissionEnforced(40))
    }

    @Test
    fun `before enforcement the app has access without asking the platform`() {
        mockkStatic(ContextCompat::class)

        assertTrue(hasLocalNetworkPermission(context, sdkInt = 36))
        verify(exactly = 0) { ContextCompat.checkSelfPermission(any(), any()) }
    }

    @Test
    fun `where it is enforced the app has access when the permission is granted`() {
        mockkStatic(ContextCompat::class)
        every { ContextCompat.checkSelfPermission(context, LOCAL_NETWORK_PERMISSION) } returns PackageManager.PERMISSION_GRANTED

        assertTrue(hasLocalNetworkPermission(context, sdkInt = 37))
    }

    @Test
    fun `where it is enforced the app has no access when the permission is denied`() {
        mockkStatic(ContextCompat::class)
        every { ContextCompat.checkSelfPermission(context, LOCAL_NETWORK_PERMISSION) } returns PackageManager.PERMISSION_DENIED

        assertFalse(hasLocalNetworkPermission(context, sdkInt = 37))
    }

    // ── Local hosts ─────────────────────────────────────────────────────────

    @Test
    fun `every host in the table is local or not as it says`() {
        val table =
            mapOf(
                // Private IPv4 blocks and their edges.
                "10.0.0.1" to true,
                "10.255.255.255" to true,
                "172.16.0.1" to true,
                "172.31.255.254" to true,
                "172.15.255.255" to false,
                "172.32.0.1" to false,
                "192.168.1.20" to true,
                "192.169.1.20" to false,
                // Link-local and loopback IPv4.
                "169.254.10.1" to true,
                "169.253.10.1" to false,
                "127.0.0.1" to true,
                "127.8.8.8" to true,
                // Public IPv4, the carrier's shared block included.
                "8.8.8.8" to false,
                "100.64.0.1" to false,
                // IPv6: loopback, unique local, link-local (with or without brackets and a zone).
                "::1" to true,
                "[::1]" to true,
                "fd12:3456::1" to true,
                "fc00::1" to true,
                "fe80::1" to true,
                "febf::1" to true,
                "[fe80::1%25en0]" to true,
                "fe80::1%wlan0" to true,
                "fec0::1" to false,
                "2001:4860:4860::8888" to false,
                // Local IPv4 written as IPv6, and a public one.
                "::ffff:192.168.1.5" to true,
                "::ffff:8.8.8.8" to false,
                // Names.
                "localhost" to true,
                "LOCALHOST" to true,
                "localhost." to true,
                "dev.localhost" to true,
                "trivia.local" to true,
                "Trivia-Pi.LOCAL." to true,
                "localhost.example.com" to false,
                "trivia.local.example.com" to false,
                "local" to false,
                "nas" to false,
                "northern-reel.tinkernorth.com" to false,
                // Text that is not an address.
                "256.1.1.1" to false,
                "10.0.0" to false,
                "10.0.0.1.5" to false,
                "1::2::3" to false,
                "1:2:3:4:5:6:7:8:9" to false,
                "12345::1" to false,
                "fe80::g" to false,
                "" to false,
            )
        table.forEach { (host, isLocal) -> assertEquals(host, isLocal, isLocalNetworkHost(host)) }
    }

    @Test
    fun `only a server elsewhere on the local network takes the permission`() {
        val table =
            mapOf(
                "http://192.168.1.20:8787/v1/catalog.json" to true,
                "http://[fd00::5]:8080/v1/catalog.json" to true,
                "https://trivia-pi.local/v1/catalog.json" to true,
                "https://Trivia-Pi.LOCAL./v1/catalog.json" to true,
                // This device: Android does not gate loopback.
                "http://127.0.0.1:8787/v1/catalog.json" to false,
                "http://localhost:8787/v1/catalog.json" to false,
                "http://dev.localhost/v1/catalog.json" to false,
                "http://[::1]:8787/v1/catalog.json" to false,
                "http://[::ffff:127.0.0.1]/v1/catalog.json" to false,
                // The internet, and text that names no host.
                "https://northern-reel.tinkernorth.com/v1/catalog.json" to false,
                "https://8.8.8.8/v1/catalog.json" to false,
                "not a url" to false,
            )
        table.forEach { (url, needsIt) -> assertEquals(url, needsIt, needsLocalNetworkPermission(url)) }
    }
}
