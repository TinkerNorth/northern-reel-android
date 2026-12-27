// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.jellyfin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyfinUrlNormalizerTest {
    @Test
    fun `bare private ipv4 addresses default to http on port 8096`() {
        assertSuccess("http://192.168.1.50:8096", JellyfinUrlNormalizer.normalize("192.168.1.50"))
        assertSuccess("http://10.0.0.12:8096", JellyfinUrlNormalizer.normalize("  10.0.0.12/  "))
        assertSuccess("http://172.16.4.8:8096", JellyfinUrlNormalizer.normalize("172.16.4.8"))
        assertSuccess("http://169.254.10.20:8096", JellyfinUrlNormalizer.normalize("169.254.10.20"))
    }

    @Test
    fun `bare loopback and mdns hosts default to http on port 8096`() {
        assertSuccess("http://127.0.0.1:8096", JellyfinUrlNormalizer.normalize("127.0.0.1"))
        assertSuccess("http://localhost:8096", JellyfinUrlNormalizer.normalize("LOCALHOST"))
        assertSuccess("http://jellyfin.local:8096", JellyfinUrlNormalizer.normalize("Jellyfin.LOCAL/"))
        assertSuccess("http://[::1]:8096", JellyfinUrlNormalizer.normalize("::1"))
        assertSuccess("http://[fd00::5]:8096", JellyfinUrlNormalizer.normalize("[fd00::5]"))
    }

    @Test
    fun `domain names without a scheme default to https without a default port`() {
        assertSuccess("https://jellyfin.home.arpa", JellyfinUrlNormalizer.normalize("jellyfin.home.arpa"))
        assertSuccess("https://movies.example.com", JellyfinUrlNormalizer.normalize("MOVIES.EXAMPLE.COM/"))
        assertSuccess(
            "https://movies.example.com/Jellyfin",
            JellyfinUrlNormalizer.normalize("Movies.Example.Com/Jellyfin///"),
        )
    }

    @Test
    fun `explicit scheme, explicit port, and subpath are preserved while trailing slashes are stripped`() {
        assertSuccess("http://192.168.1.50", JellyfinUrlNormalizer.normalize("http://192.168.1.50/"))
        assertSuccess("http://192.168.1.50:8097", JellyfinUrlNormalizer.normalize("192.168.1.50:8097/"))
        assertSuccess("https://192.168.1.50:8920", JellyfinUrlNormalizer.normalize("HTTPS://192.168.1.50:8920///"))
        assertSuccess("http://jellyfin.home.arpa:8096", JellyfinUrlNormalizer.normalize("http://jellyfin.home.arpa:8096/"))
        assertSuccess(
            "https://media.example.com:8443/jf",
            JellyfinUrlNormalizer.normalize("https://media.example.com:8443/jf/"),
        )
        assertSuccess("http://[fd00::5]:8097", JellyfinUrlNormalizer.normalize("[fd00::5]:8097/"))
    }

    @Test
    fun `non-http schemes and malformed inputs fail with InvalidUrl`() {
        val invalidInputs =
            listOf(
                "",
                "   ",
                "ftp://192.168.1.50:8096",
                "file:///etc/passwd",
                "ws://192.168.1.50:8096",
                "javascript:alert(1)",
                "mailto:user@example.com",
                "http://",
                "https://",
                "https:///jellyfin",
                "http://user:pass@192.168.1.50:8096",
                "http://192.168.1.50:8096?api_key=123",
                "http://192.168.1.50:8096#home",
                "192.168.1.50:0",
                "192.168.1.50:65536",
                "192.168.1.50:abc",
                "http://bad host:8096",
                "http://[::1",
                "http://.example.com",
                "http://example..com",
                "http://-bad.example.com",
            )
        invalidInputs.forEach { input ->
            assertEquals(input, JellyfinResult.Error(JellyfinFailure.InvalidUrl), JellyfinUrlNormalizer.normalize(input))
            assertNull(input, JellyfinUrlNormalizer.normalizeOrNull(input))
        }
    }

    @Test
    fun `cleartext policy permits local and lan hosts while blocking public domains and ips`() {
        assertTrue(JellyfinUrlNormalizer.isCleartextHostAllowed("http://192.168.1.50:8096"))
        assertTrue(JellyfinUrlNormalizer.isCleartextHostAllowed("http://10.0.0.5:8096"))
        assertTrue(JellyfinUrlNormalizer.isCleartextHostAllowed("http://127.0.0.1:8096"))
        assertTrue(JellyfinUrlNormalizer.isCleartextHostAllowed("http://localhost:8096"))
        assertTrue(JellyfinUrlNormalizer.isCleartextHostAllowed("http://media.local:8096"))
        assertTrue(JellyfinUrlNormalizer.isCleartextHostAllowed("http://jellyfin.home.arpa:8096"))
        assertTrue(JellyfinUrlNormalizer.isCleartextHostAllowed("http://nas:8096"))

        assertFalse(JellyfinUrlNormalizer.isCleartextHostAllowed("http://example.com:8096"))
        assertFalse(JellyfinUrlNormalizer.isCleartextHostAllowed("http://8.8.8.8:8096"))
    }

    @Test
    fun `local network permission is required only for non-loopback lan servers`() {
        assertTrue(JellyfinUrlNormalizer.requiresLocalNetworkPermission("http://192.168.1.50:8096"))
        assertTrue(JellyfinUrlNormalizer.requiresLocalNetworkPermission("http://[fd00::1]:8096"))
        assertTrue(JellyfinUrlNormalizer.requiresLocalNetworkPermission("https://media.local"))
        assertTrue(JellyfinUrlNormalizer.requiresLocalNetworkPermission("http://jellyfin.lan:8096"))
        assertTrue(JellyfinUrlNormalizer.requiresLocalNetworkPermission("https://jellyfin.home.arpa"))
        assertTrue(JellyfinUrlNormalizer.requiresLocalNetworkPermission("http://jellyfin.home:8096"))
        assertTrue(JellyfinUrlNormalizer.requiresLocalNetworkPermission("https://jellyfin.internal"))
        assertTrue(JellyfinUrlNormalizer.requiresLocalNetworkPermission("http://nas:8096"))

        assertFalse(JellyfinUrlNormalizer.requiresLocalNetworkPermission("http://127.0.0.1:8096"))
        assertFalse(JellyfinUrlNormalizer.requiresLocalNetworkPermission("http://localhost:8096"))
        assertFalse(JellyfinUrlNormalizer.requiresLocalNetworkPermission("http://[::1]:8096"))
        assertFalse(JellyfinUrlNormalizer.requiresLocalNetworkPermission("https://movies.example.com"))
    }

    @Test
    fun `movie runtime helpers convert ticks into minutes and formatted strings`() {
        assertEquals(116, movieWithTicks(116L * JellyfinMovie.TICKS_PER_MINUTE).runtimeMinutes())
        assertEquals("1h 56m", movieWithTicks(116L * JellyfinMovie.TICKS_PER_MINUTE).formattedRuntime())
        assertEquals("2h", movieWithTicks(120L * JellyfinMovie.TICKS_PER_MINUTE).formattedRuntime())
        assertEquals("48m", movieWithTicks(48L * JellyfinMovie.TICKS_PER_MINUTE).formattedRuntime())
        assertNull(movieWithTicks(null).runtimeMinutes())
        assertNull(movieWithTicks(0L).formattedRuntime())
        assertNull(movieWithTicks(-600_000_000L).formattedRuntime())
    }

    @Test
    fun `remote session selector targets strictly the local android tv and never another tv on the network`() {
        val ownTrivia = sessionFixture("s-trivia", "Northern Reel", "Shield", false, "trivia-dev-1", "192.168.1.42")
        val otherRoomTv = sessionFixture("s-other-tv", "Jellyfin for Android TV", "Bedroom TV", true, "other-tv-dev", "192.168.1.99")
        val webSession = sessionFixture("s-web", "Jellyfin Web", "Shield", true, "web-dev", "192.168.1.42")
        val nonRemoteTv = sessionFixture("s-no-rc", "Android TV", "Shield", false, "no-rc-dev", "192.168.1.42")
        val localReadyTv =
            sessionFixture("s-local-tv", "Jellyfin for Android TV", "Shield", true, "jf-tv-dev", "192.168.1.42", "other-movie")
        val localRenamed =
            sessionFixture("s-local-renamed", "Jellyfin for Android TV", "Custom Name", true, "jf-tv-dev-2", "192.168.1.42")

        assertNull(
            JellyfinIntents.selectLocalAndroidTvSession(
                sessions = listOf(ownTrivia, otherRoomTv, webSession, nonRemoteTv),
                targetMovieId = "movie-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
                userId = "u1",
            ),
        )
        assertEquals(
            localReadyTv,
            JellyfinIntents.selectLocalAndroidTvSession(
                sessions = listOf(ownTrivia, otherRoomTv, webSession, nonRemoteTv, localReadyTv),
                targetMovieId = "movie-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
                userId = "u1",
            ),
        )
        assertEquals(
            localRenamed,
            JellyfinIntents.selectLocalAndroidTvSession(
                sessions = listOf(ownTrivia, otherRoomTv, localRenamed),
                targetMovieId = "movie-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
                userId = "u1",
            ),
        )
    }

    @Test
    fun `already playing check applies strictly to the local tv and ignores other rooms`() {
        val ownTrivia = sessionFixture("s-trivia", "Northern Reel", "Shield", false, "trivia-dev-1", "192.168.1.42")
        val otherPlaying =
            sessionFixture("s-other", "Jellyfin for Android TV", "Bedroom TV", true, "other-tv-dev", "192.168.1.99", "movie-42")
        val localReady = sessionFixture("s-local", "Jellyfin for Android TV", "Shield", true, "jf-tv-dev", "192.168.1.42")
        val localPlaying = localReady.copy(sessionId = "s-local-2", nowPlayingItemId = "movie-42")

        assertEquals(
            localReady,
            JellyfinIntents.selectLocalAndroidTvSession(
                sessions = listOf(ownTrivia, otherPlaying, localReady),
                targetMovieId = "movie-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
                userId = "u1",
            ),
        )
        assertNull(
            JellyfinIntents.selectLocalAndroidTvSession(
                sessions = listOf(ownTrivia, localReady, localPlaying),
                targetMovieId = "movie-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
                userId = "u1",
            ),
        )
        assertTrue(
            JellyfinIntents.isAlreadyPlayingTarget(
                sessions = listOf(ownTrivia, localPlaying),
                targetMovieId = "movie-42",
                ownDeviceId = "trivia-dev-1",
                localDeviceName = "Shield",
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
    ): JellyfinSession =
        JellyfinSession(
            sessionId = sessionId,
            client = client,
            deviceName = deviceName,
            supportsRemoteControl = supportsRemoteControl,
            nowPlayingItemId = nowPlayingItemId,
            deviceId = deviceId,
            userId = "u1",
            remoteEndPoint = remoteEndPoint,
            lastActivityDate = "2026-12-19T18:01:00Z",
        )

    private fun assertSuccess(
        expected: String,
        actual: JellyfinResult<String>,
    ) {
        assertEquals(JellyfinResult.Success(expected), actual)
    }

    private fun movieWithTicks(ticks: Long?): JellyfinMovie =
        JellyfinMovie(
            id = "m1",
            name = "Test",
            year = 2024,
            runtimeTicks = ticks,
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
}
