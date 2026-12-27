// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.emby

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbyIntentsTest {
    // ── URL Normalization ────────────────────────────────────────────────────

    @Test
    fun `url normalizer defaults bare local addresses to http port 8096 and domains to https`() {
        assertEquals(EmbyResult.Success("http://192.168.1.50:8096"), EmbyUrlNormalizer.normalize("192.168.1.50"))
        assertEquals(EmbyResult.Success("http://10.0.0.12:8096"), EmbyUrlNormalizer.normalize("  10.0.0.12/  "))
        assertEquals(EmbyResult.Success("http://localhost:8096"), EmbyUrlNormalizer.normalize("LOCALHOST"))
        assertEquals(EmbyResult.Success("http://emby.local:8096"), EmbyUrlNormalizer.normalize("Emby.LOCAL/"))
        assertEquals(EmbyResult.Success("http://[::1]:8096"), EmbyUrlNormalizer.normalize("::1"))
        assertEquals(EmbyResult.Success("https://emby.example.com"), EmbyUrlNormalizer.normalize("EMBY.EXAMPLE.COM/"))
        assertEquals(
            EmbyResult.Success("https://media.example.com:8920/emby"),
            EmbyUrlNormalizer.normalize("https://media.example.com:8920/emby///"),
        )
        assertEquals(EmbyResult.Success("http://192.168.1.50:8097"), EmbyUrlNormalizer.normalize("192.168.1.50:8097/"))
        assertEquals(EmbyResult.Error(EmbyFailure.InvalidUrl), EmbyUrlNormalizer.normalize("ftp://192.168.1.50:8096"))
        assertEquals(EmbyResult.Error(EmbyFailure.InvalidUrl), EmbyUrlNormalizer.normalize("http://user:pass@192.168.1.50"))
        assertEquals(EmbyResult.Error(EmbyFailure.InvalidUrl), EmbyUrlNormalizer.normalize(""))
    }

    @Test
    fun `cleartext and local network helpers classify lan, loopback, and public hosts accurately`() {
        assertTrue(EmbyUrlNormalizer.isCleartextHostAllowed("http://192.168.1.50:8096"))
        assertTrue(EmbyUrlNormalizer.isCleartextHostAllowed("http://emby.local:8096"))
        assertTrue(EmbyUrlNormalizer.isCleartextHostAllowed("http://localhost:8096"))
        assertFalse(EmbyUrlNormalizer.isCleartextHostAllowed("http://emby.example.com:8096"))

        assertTrue(EmbyUrlNormalizer.requiresLocalNetworkPermission("http://192.168.1.50:8096"))
        assertTrue(EmbyUrlNormalizer.requiresLocalNetworkPermission("https://emby.local"))
        assertTrue(EmbyUrlNormalizer.requiresLocalNetworkPermission("http://emby.lan:8096"))
        assertTrue(EmbyUrlNormalizer.requiresLocalNetworkPermission("https://emby.home.arpa"))
        assertTrue(EmbyUrlNormalizer.requiresLocalNetworkPermission("http://emby.home:8096"))
        assertTrue(EmbyUrlNormalizer.requiresLocalNetworkPermission("https://emby.internal"))
        assertTrue(EmbyUrlNormalizer.requiresLocalNetworkPermission("http://nas:8096"))
        assertFalse(EmbyUrlNormalizer.requiresLocalNetworkPermission("http://127.0.0.1:8096"))
        assertFalse(EmbyUrlNormalizer.requiresLocalNetworkPermission("http://localhost:8096"))
        assertFalse(EmbyUrlNormalizer.requiresLocalNetworkPermission("https://emby.example.com"))
    }

    // ── Client Detection ─────────────────────────────────────────────────────

    @Test
    fun `isRemoteEmbyTvSession accepts remote-controllable Emby and Android TV clients only`() {
        assertTrue(EmbyIntents.isRemoteEmbyTvSession(sessionFixture("s1", "Emby for Android TV", "Shield", true, "d1", "192.168.1.42")))
        assertTrue(EmbyIntents.isRemoteEmbyTvSession(sessionFixture("s2", "AndroidTv", "Shield", true, "d2", "192.168.1.42")))
        assertTrue(EmbyIntents.isRemoteEmbyTvSession(sessionFixture("s3", "Android TV", "Shield", true, "d3", "192.168.1.42")))
        assertTrue(EmbyIntents.isRemoteEmbyTvSession(sessionFixture("s4", "Emby for Android", "Shield", true, "d4", "192.168.1.42")))

        assertFalse(EmbyIntents.isRemoteEmbyTvSession(sessionFixture("s5", "Emby for Android TV", "Shield", false, "d5", "192.168.1.42")))
        assertFalse(EmbyIntents.isRemoteEmbyTvSession(sessionFixture("s6", "Emby Web", "Shield", true, "d6", "192.168.1.42")))
        assertFalse(
            EmbyIntents.isRemoteEmbyTvSession(
                sessionFixture("s7", "Northern Reel", "Shield", true, "d7", "192.168.1.42"),
            ),
        )
        assertFalse(EmbyIntents.isRemoteEmbyTvSession(sessionFixture("s8", "Chrome", "Shield", true, "d8", "192.168.1.42")))
    }

    // ── Multi-TV Strict Local-Device Session Matching ────────────────────────

    @Test
    fun `selectLocalEmbyTvSession never hijacks another rooms tv when local tv session is absent`() {
        val ownTrivia = sessionFixture("s-trivia", "Northern Reel", "Living Room TV", false, "trivia-dev-1", "192.168.1.42")
        val bedroomTv = sessionFixture("s-bedroom", "Emby for Android TV", "Bedroom TV", true, "bed-dev", "192.168.1.99")
        val basementTv = sessionFixture("s-basement", "AndroidTv", "Basement Shield", true, "base-dev", "192.168.1.105")
        val localWeb = sessionFixture("s-web", "Emby Web", "Living Room TV", true, "web-dev", "192.168.1.42")
        val localNoRc = sessionFixture("s-norc", "Emby for Android TV", "Living Room TV", false, "norc-dev", "192.168.1.42")

        val selected =
            EmbyIntents.selectLocalEmbyTvSession(
                sessions = listOf(ownTrivia, bedroomTv, basementTv, localWeb, localNoRc),
                targetMovieId = "mov-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Living Room TV",
                userId = "u1",
            )

        assertNull(selected)
    }

    @Test
    fun `selectLocalEmbyTvSession prefers Tier 1 name plus ip match over Tier 2 name-only and Tier 3 ip-only`() {
        val ownTrivia = sessionFixture("s-trivia", "Northern Reel", "Shield", false, "trivia-dev-1", "192.168.1.42")
        val sameNameOtherIp = sessionFixture("s-other-shield", "AndroidTv", "Shield", true, "other-shield", "192.168.1.99")
        val sameIpRenamed = sessionFixture("s-ip-only", "Emby for Android TV", "Custom Den", true, "renamed-dev", "192.168.1.42")
        val exactLocal = sessionFixture("s-exact", "Emby for Android TV", "Shield", true, "local-emby", "192.168.1.42")

        // Tier 1: both name + IP match wins over name-only and IP-only candidates
        assertEquals(
            exactLocal,
            EmbyIntents.selectLocalEmbyTvSession(
                sessions = listOf(ownTrivia, sameNameOtherIp, sameIpRenamed, exactLocal),
                targetMovieId = "mov-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
                userId = "u1",
            ),
        )

        // Tier 2: exact localDeviceName match succeeds when own session IP is unavailable
        val localNameOnly = sessionFixture("s-name", "AndroidTv", "Living Room Shield", true, "local-2", "192.168.1.42")
        val bedroomTv = sessionFixture("s-bed", "AndroidTv", "Bedroom TV", true, "bed-2", "192.168.1.99")
        assertEquals(
            localNameOnly,
            EmbyIntents.selectLocalEmbyTvSession(
                sessions = listOf(bedroomTv, localNameOnly),
                targetMovieId = "mov-42",
                ownDeviceId = "trivia-dev-missing",
                localDeviceName = "Living Room Shield",
                userId = "u1",
            ),
        )

        // Tier 3: exact RemoteEndPoint IP match (including IPv4-mapped IPv6) handles custom renamed device
        val ipv4MappedRenamed =
            sessionFixture("s-renamed", "Emby for Android", "Theater Custom", true, "local-3", "::ffff:192.168.1.42")
        assertEquals(
            ipv4MappedRenamed,
            EmbyIntents.selectLocalEmbyTvSession(
                sessions = listOf(ownTrivia, bedroomTv, ipv4MappedRenamed),
                targetMovieId = "mov-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
                userId = "u1",
            ),
        )
    }

    @Test
    fun `already playing check and tie-breaking apply strictly to local tv sessions`() {
        val ownTrivia = sessionFixture("s-trivia", "Northern Reel", "Shield", false, "trivia-dev-1", "192.168.1.42")
        val otherRoomPlaying =
            sessionFixture("s-other", "Emby for Android TV", "Bedroom TV", true, "bed-dev", "192.168.1.99", nowPlayingItemId = "mov-42")
        val localOlder =
            sessionFixture(
                sessionId = "s-local-old",
                client = "AndroidTv",
                deviceName = "Shield",
                supportsRemoteControl = true,
                deviceId = "local-old",
                remoteEndPoint = "192.168.1.42",
                userId = "u-other",
                lastActivityDate = "2026-12-19T18:00:00Z",
            )
        val localMatchingUser =
            sessionFixture(
                sessionId = "s-local-user",
                client = "Emby for Android TV",
                deviceName = "Shield",
                supportsRemoteControl = true,
                deviceId = "local-new",
                remoteEndPoint = "192.168.1.42",
                userId = "u1",
                lastActivityDate = "2026-12-19T17:59:00Z",
            )

        // Another room playing the same movie does NOT block local TV selection.
        assertFalse(
            EmbyIntents.isAlreadyPlayingTarget(
                sessions = listOf(ownTrivia, otherRoomPlaying, localMatchingUser),
                targetMovieId = "mov-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
            ),
        )
        assertEquals(
            localMatchingUser,
            EmbyIntents.selectLocalEmbyTvSession(
                sessions = listOf(ownTrivia, otherRoomPlaying, localOlder, localMatchingUser),
                targetMovieId = "mov-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
                userId = "u1",
            ),
        )

        // Local TV already playing target movie suppresses redundant PlayNow.
        val localPlaying = localMatchingUser.copy(nowPlayingItemId = "mov-42")
        assertTrue(
            EmbyIntents.isAlreadyPlayingTarget(
                sessions = listOf(ownTrivia, localPlaying),
                targetMovieId = "mov-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
            ),
        )
        assertNull(
            EmbyIntents.selectLocalEmbyTvSession(
                sessions = listOf(ownTrivia, localOlder, localPlaying),
                targetMovieId = "mov-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
                userId = "u1",
            ),
        )
    }

    private fun sessionFixture(
        sessionId: String,
        client: String,
        deviceName: String,
        supportsRemoteControl: Boolean,
        deviceId: String,
        remoteEndPoint: String,
        nowPlayingItemId: String? = null,
        userId: String = "u1",
        lastActivityDate: String = "2026-12-19T18:01:00Z",
    ): EmbySession =
        EmbySession(
            sessionId = sessionId,
            client = client,
            deviceName = deviceName,
            supportsRemoteControl = supportsRemoteControl,
            nowPlayingItemId = nowPlayingItemId,
            deviceId = deviceId,
            userId = userId,
            remoteEndPoint = remoteEndPoint,
            lastActivityDate = lastActivityDate,
        )
}
