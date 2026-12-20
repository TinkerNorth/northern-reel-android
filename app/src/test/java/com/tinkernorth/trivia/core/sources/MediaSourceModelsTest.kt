// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.sources

import com.tinkernorth.trivia.core.jellyfin.JellyfinMovie
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovieFilter
import com.tinkernorth.trivia.core.slideshow.FeaturedMovieInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSourceModelsTest {
    @Test
    fun `every media source kind has a unique storage key that round-trips case-insensitively`() {
        val keys = MediaSourceKind.entries.map { it.storageKey }
        assertEquals(7, keys.size)
        assertEquals(keys.size, keys.toSet().size)
        for (kind in MediaSourceKind.entries) {
            assertEquals(kind, MediaSourceKind.fromStorageKey(kind.storageKey))
            assertEquals(kind, MediaSourceKind.fromStorageKey(" ${kind.storageKey.uppercase()} "))
        }
        assertNull(MediaSourceKind.fromStorageKey(null))
        assertNull(MediaSourceKind.fromStorageKey("   "))
        assertNull(MediaSourceKind.fromStorageKey("unknown_source"))
    }

    @Test
    fun `media filter converts losslessly to and from jellyfin filter`() {
        for (filter in MediaFilter.entries) {
            assertEquals(filter, filter.toJellyfinFilter().toMediaFilter())
        }
        for (jfFilter in JellyfinMovieFilter.entries) {
            assertEquals(jfFilter, jfFilter.toMediaFilter().toJellyfinFilter())
        }
    }

    @Test
    fun `local player target storage keys and android packages are pinned and default safely`() {
        val expectedPackages =
            mapOf(
                LocalPlayerTarget.BUILT_IN to null,
                LocalPlayerTarget.VLC to "org.videolan.vlc",
                LocalPlayerTarget.MPV to "is.xyz.mpv",
                LocalPlayerTarget.NOVA to "org.courville.nova",
                LocalPlayerTarget.JUST_PLAYER to "com.brouken.player",
                LocalPlayerTarget.MX_PLAYER to "com.mxtech.videoplayer.ad",
                LocalPlayerTarget.SYSTEM_CHOOSER to null,
            )
        assertEquals(expectedPackages.keys, LocalPlayerTarget.entries.toSet())
        for ((target, expectedPkg) in expectedPackages) {
            assertEquals(expectedPkg, target.packageName)
            assertEquals(target, LocalPlayerTarget.fromStorageKey(target.storageKey))
        }
        assertEquals(LocalPlayerTarget.BUILT_IN, LocalPlayerTarget.fromStorageKey(null))
        assertEquals(LocalPlayerTarget.BUILT_IN, LocalPlayerTarget.fromStorageKey("unknown_player"))
    }

    @Test
    fun `source movie runtime helpers format hours and minutes consistently`() {
        val base = sampleSourceMovie(runtimeTicks = SourceMovie.minutesToTicks(116))
        assertEquals(116, base.runtimeMinutes())
        assertEquals("1h 56m", base.formattedRuntime())

        assertEquals("2h", base.copy(runtimeTicks = SourceMovie.minutesToTicks(120)).formattedRuntime())
        assertEquals("48m", base.copy(runtimeTicks = SourceMovie.minutesToTicks(48)).formattedRuntime())
        assertEquals(90, base.copy(runtimeTicks = SourceMovie.millisToTicks(90L * 60_000L)).runtimeMinutes())
        assertNull(base.copy(runtimeTicks = null).runtimeMinutes())
        assertNull(base.copy(runtimeTicks = 0L).formattedRuntime())
        assertNull(base.copy(runtimeTicks = -100L).runtimeMinutes())
    }

    @Test
    fun `jellyfin movie bridges cleanly to source movie and featured movie info`() {
        val jellyfin =
            JellyfinMovie(
                id = "jf-42",
                name = "Cinema Paradiso",
                year = 1988,
                runtimeTicks = JellyfinMovie.TICKS_PER_MINUTE * 124,
                officialRating = "PG",
                communityRating = 8.5,
                overview = "A projectionist mentors a young film lover.",
                genres = listOf("Drama", "Classic"),
                primaryImageUrl = "https://jf.local/Items/jf-42/Images/Primary",
                backdropImageUrl = "https://jf.local/Items/jf-42/Images/Backdrop",
                videoBadge = "4K HDR",
                audioBadge = "5.1",
                played = true,
                isDemo = false,
            )

        val source = jellyfin.toSourceMovie(serverIdentifier = "srv-1")
        assertEquals(MediaSourceKind.JELLYFIN, source.sourceKind)
        assertEquals("srv-1", source.serverIdentifier)
        assertFalse(source.isDemo)
        assertEquals(jellyfin, source.toJellyfinMovie())

        val demoSource = jellyfin.copy(id = "demo:1", isDemo = true).toSourceMovie()
        assertEquals(MediaSourceKind.DEMO, demoSource.sourceKind)
        assertTrue(demoSource.isDemo)

        val plexMovie =
            sampleSourceMovie(
                sourceKind = MediaSourceKind.PLEX,
                externalPlaybackUri = "plex://play/?metadataKey=%2Flibrary%2Fmetadata%2F99&server=mach-1",
                serverIdentifier = "mach-1",
                imdbId = "tt0133093",
            )
        val featured = plexMovie.toFeaturedMovieInfo()
        assertEquals("plex", featured.sourceKind)
        assertEquals(plexMovie.externalPlaybackUri, featured.externalPlaybackUri)
        assertEquals("mach-1", featured.serverIdentifier)
        assertEquals("tt0133093", featured.imdbId)
        assertEquals("1h 56m", featured.runtimeLabel)
        assertEquals(MediaSourceKind.PLEX, featured.resolvedSourceKind())

        assertEquals(
            MediaSourceKind.DEMO,
            FeaturedMovieInfo(id = "d1", title = "Demo", isDemo = true, sourceKind = "jellyfin").resolvedSourceKind(),
        )
        assertEquals(
            MediaSourceKind.JELLYFIN,
            FeaturedMovieInfo(id = "j1", title = "Legacy", sourceKind = "unknown").resolvedSourceKind(),
        )
    }

    private fun sampleSourceMovie(
        sourceKind: MediaSourceKind = MediaSourceKind.JELLYFIN,
        runtimeTicks: Long? = SourceMovie.minutesToTicks(116),
        externalPlaybackUri: String? = null,
        serverIdentifier: String? = null,
        imdbId: String? = null,
    ): SourceMovie =
        SourceMovie(
            id = "m-1",
            sourceKind = sourceKind,
            name = "Chrono Drift",
            year = 1985,
            runtimeTicks = runtimeTicks,
            officialRating = "PG",
            communityRating = 8.5,
            overview = "A sci-fi adventure.",
            genres = listOf("Sci-Fi"),
            primaryImageUrl = "https://example.com/poster.jpg",
            backdropImageUrl = "https://example.com/backdrop.jpg",
            videoBadge = "4K HDR",
            audioBadge = "5.1",
            played = false,
            isDemo = sourceKind == MediaSourceKind.DEMO,
            externalPlaybackUri = externalPlaybackUri,
            serverIdentifier = serverIdentifier,
            imdbId = imdbId,
        )
}
