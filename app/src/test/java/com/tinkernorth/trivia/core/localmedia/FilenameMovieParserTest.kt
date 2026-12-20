// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.localmedia

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilenameMovieParserTest {
    @Test
    fun `isSupportedVideoFile accepts supported movie extensions case-insensitively and rejects non-video or hidden files`() {
        val supported =
            listOf(
                "Back.to.the.Future.1985.mkv",
                "Inception.MP4",
                "Interstellar.m4v",
                "Clip.MOV",
                "Trailer.webm",
                "Classic.AVI",
                "Broadcast.ts",
                "/movies/usb/Dune.2024.MKV",
            )
        for (name in supported) {
            assertTrue("Expected supported video file: $name", FilenameMovieParser.isSupportedVideoFile(name))
        }

        val rejected =
            listOf(
                "",
                "   ",
                "poster.jpg",
                "movie-fanart.png",
                "subtitles.srt",
                "movie.nfo",
                "notes.txt",
                "noextension",
                ".hidden.mkv",
                "._Back.to.the.Future.mkv",
                "/movies/._Dune.2024.mp4",
                ".mkv",
            )
        for (name in rejected) {
            assertFalse("Expected rejected file: $name", FilenameMovieParser.isSupportedVideoFile(name))
        }
    }

    @Test
    fun `parses full 4K UHD HDR TrueHD Atmos release filename into clean title, year, and badges`() {
        val parsed =
            FilenameMovieParser.parseFilename(
                "Back.to.the.Future.1985.2160p.UHD.BluRay.HDR.TrueHD.Atmos.x265.mkv",
            )

        assertEquals("Back to the Future", parsed.title)
        assertEquals(1985, parsed.year)
        assertEquals("4K HDR", parsed.videoBadge)
        assertEquals("Dolby Atmos", parsed.audioBadge)
    }

    @Test
    fun `detects 4K Dolby Vision over HDR10 and cleans parenthesized and bracketed years`() {
        val dvWithHdr =
            FilenameMovieParser.parseFilename(
                "Dune.Part.Two.2024.WEB-DL.2160p.DV.HDR10.DDP.5.1.H265.mkv",
            )
        assertEquals("Dune Part Two", dvWithHdr.title)
        assertEquals(2024, dvWithHdr.year)
        assertEquals("4K Dolby Vision", dvWithHdr.videoBadge)
        assertEquals("5.1", dvWithHdr.audioBadge)

        val explicitDolbyVision =
            FilenameMovieParser.parseFilename(
                "Mad Max Fury Road (2015) [4K Dolby.Vision REMUX TrueHD 7.1 HEVC 10bit].mkv",
            )
        assertEquals("Mad Max Fury Road", explicitDolbyVision.title)
        assertEquals(2015, explicitDolbyVision.year)
        assertEquals("4K Dolby Vision", explicitDolbyVision.videoBadge)
        assertEquals("TrueHD 7.1", explicitDolbyVision.audioBadge)
    }

    @Test
    fun `detects 1080p, 720p, DTS-HD, DTS-X, TrueHD, and 7_1 audio badges`() {
        val dtsHd = FilenameMovieParser.parseFilename("Inception (2010) [1080p BluRay DTS-HD MA 5.1].mp4")
        assertEquals("Inception", dtsHd.title)
        assertEquals(2010, dtsHd.year)
        assertEquals("1080p", dtsHd.videoBadge)
        assertEquals("DTS-HD", dtsHd.audioBadge)

        val dtsX = FilenameMovieParser.parseFilename("Jurassic.Park.1993.2160p.HDR10.DTS-X.HEVC.mkv")
        assertEquals("Jurassic Park", dtsX.title)
        assertEquals(1993, dtsX.year)
        assertEquals("4K HDR", dtsX.videoBadge)
        assertEquals("DTS:X", dtsX.audioBadge)

        val trueHdPlain = FilenameMovieParser.parseFilename("Interstellar.2014.1080p.REMUX.TrueHD.mkv")
        assertEquals("Interstellar", trueHdPlain.title)
        assertEquals(2014, trueHdPlain.year)
        assertEquals("1080p", trueHdPlain.videoBadge)
        assertEquals("TrueHD", trueHdPlain.audioBadge)

        val surround71 = FilenameMovieParser.parseFilename("Avatar.2009.720p.WEB-DL.7.1.x264.avi")
        assertEquals("Avatar", surround71.title)
        assertEquals(2009, surround71.year)
        assertEquals("720p", surround71.videoBadge)
        assertEquals("7.1", surround71.audioBadge)
    }

    @Test
    fun `cleans underscore and dash separators and preserves years that belong to movie titles`() {
        val underscored = FilenameMovieParser.parseFilename("The_Matrix_1999_1080p_BluRay_5.1.m4v")
        assertEquals("The Matrix", underscored.title)
        assertEquals(1999, underscored.year)
        assertEquals("1080p", underscored.videoBadge)
        assertEquals("5.1", underscored.audioBadge)

        val dashed = FilenameMovieParser.parseFilename("The-Dark-Knight-2008-4K-HDR.mkv")
        assertEquals("The Dark Knight", dashed.title)
        assertEquals(2008, dashed.year)
        assertEquals("4K HDR", dashed.videoBadge)
        assertNull(dashed.audioBadge)

        val bladeRunner = FilenameMovieParser.parseFilename("Blade.Runner.2049.2017.2160p.UHD.DV.Atmos.mkv")
        assertEquals("Blade Runner 2049", bladeRunner.title)
        assertEquals(2017, bladeRunner.year)
        assertEquals("4K Dolby Vision", bladeRunner.videoBadge)
        assertEquals("Dolby Atmos", bladeRunner.audioBadge)

        val spaceOdyssey = FilenameMovieParser.parseFilename("2001.A.Space.Odyssey.1968.2160p.HDR.mkv")
        assertEquals("2001 A Space Odyssey", spaceOdyssey.title)
        assertEquals(1968, spaceOdyssey.year)

        val yearAsTitleOnly = FilenameMovieParser.parseFilename("1917.2160p.UHD.BluRay.mkv")
        assertEquals("1917", yearAsTitleOnly.title)
        assertNull(yearAsTitleOnly.year)
        assertEquals("4K", yearAsTitleOnly.videoBadge)
    }

    @Test
    fun `handles plain filenames without year or tags and leading release groups`() {
        val plain = FilenameMovieParser.parseFilename("Family_Movie_Night.mp4")
        assertEquals("Family Movie Night", plain.title)
        assertNull(plain.year)
        assertNull(plain.videoBadge)
        assertNull(plain.audioBadge)

        val grouped = FilenameMovieParser.parseFilename("[CinemaClub] Spirited Away (2001) [1080p].mkv")
        assertEquals("Spirited Away", grouped.title)
        assertEquals(2001, grouped.year)
        assertEquals("1080p", grouped.videoBadge)
    }

    @Test
    fun `mergeVideoBadge combines MediaStore dimensions with parsed dynamic range`() {
        assertEquals("4K HDR", FilenameMovieParser.mergeVideoBadge("HDR", width = 3840, height = 2160))
        assertEquals("4K Dolby Vision", FilenameMovieParser.mergeVideoBadge("1080p Dolby Vision", width = 3840, height = 2160))
        assertEquals("1080p", FilenameMovieParser.mergeVideoBadge(null, width = 1920, height = 1080))
        assertEquals("720p", FilenameMovieParser.mergeVideoBadge(null, width = 1280, height = 720))
        assertEquals("4K HDR", FilenameMovieParser.mergeVideoBadge("4K HDR", width = 0, height = 0))
        assertNull(FilenameMovieParser.mergeVideoBadge(null, width = 0, height = 0))
    }
}
