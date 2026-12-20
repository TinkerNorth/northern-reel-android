// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.slideshow

import com.tinkernorth.trivia.core.content.APP_JSON
import com.tinkernorth.trivia.core.model.SlideSeconds
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionSnapshotTest {
    private val snapshot = snapshotAt(SessionStatus.Paused, 23, 12_500, 45, 15, questionCount = 60)
    private val stored = encodeSessionSnapshot(snapshot, APP_JSON)

    // ── Storage ─────────────────────────────────────────────────────────────

    @Test
    fun `a snapshot comes back whole through the app's json, whatever its status`() {
        for (status in SessionStatus.entries) {
            val kept = snapshot.copy(status = status)
            assertEquals(status.name, kept, decodeSessionSnapshot(encodeSessionSnapshot(kept, APP_JSON), APP_JSON))
        }
    }

    @Test
    fun `the stored names of every field and status stay as they are`() {
        assertEquals(STORED_FIELDS + setOf("movieStartsAtMs", "questionCycle", "slideLimitMs", "featuredMovie"), storedObject().keys)
        val words =
            SessionStatus.entries.map { status ->
                storedObject(snapshot.copy(status = status)).getValue("status").jsonPrimitive.content
            }
        assertEquals(listOf("READY", "PLAYING", "PAUSED", "FINISHED"), words)
    }

    @Test
    fun `already installed builds keep their authored sessions across the upgrade`() {
        val legacy = JsonObject(storedObject() - "movieStartsAtMs" - "questionCycle" - "slideLimitMs" - "featuredMovie").toString()
        assertEquals(snapshot, decodeSessionSnapshot(legacy, APP_JSON))
        val timed = snapshot.copy(movieStartsAtMs = 1_800_000_000_000L, questionCycle = 3)
        assertEquals(timed, decodeSessionSnapshot(encodeSessionSnapshot(timed, APP_JSON), APP_JSON))
    }

    @Test
    fun `featured movie metadata round-trips through snapshots and session metadata`() {
        val movie =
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
        val withMovie = snapshot.copy(movieStartsAtMs = 1_800_000_000_000L, featuredMovie = movie)
        val decoded = decodeSessionSnapshot(encodeSessionSnapshot(withMovie, APP_JSON), APP_JSON)
        assertEquals(withMovie, decoded)
        val metadata = metadataOf(checkNotNull(decoded))
        assertEquals(movie, metadata.featuredMovie)
        val state = SlideshowState(SlideshowPhase.Playing, SLIDES, index = 0, elapsedBeforeMs = 0, session = metadata)
        assertEquals(movie, snapshotFrom(state)?.featuredMovie)
    }

    @Test
    fun `multi-source featured movie metadata round-trips and legacy featured movie json decodes with jellyfin defaults`() {
        val multiSourceMovie =
            FeaturedMovieInfo(
                id = "4242",
                title = "Arrival",
                year = 2016,
                runtimeLabel = "1h 56m",
                officialRating = "PG-13",
                backdropUrl = "https://plex.local/library/metadata/4242/art",
                posterUrl = "https://plex.local/library/metadata/4242/thumb",
                isDemo = false,
                sourceKind = "plex",
                externalPlaybackUri = "plex://play/?metadataKey=%2Flibrary%2Fmetadata%2F4242&server=mach-1",
                serverIdentifier = "mach-1",
                imdbId = "tt2543164",
            )
        val withMulti = snapshot.copy(featuredMovie = multiSourceMovie)
        val decodedMulti = decodeSessionSnapshot(encodeSessionSnapshot(withMulti, APP_JSON), APP_JSON)
        assertEquals(withMulti, decodedMulti)
        assertEquals(multiSourceMovie, metadataOf(checkNotNull(decodedMulti)).featuredMovie)

        // Legacy featuredMovie JSON without sourceKind/externalPlaybackUri/serverIdentifier/imdbId still decodes.
        val legacyFeatured =
            JsonObject(
                mapOf(
                    "id" to JsonPrimitive("jf-1"),
                    "title" to JsonPrimitive("Legacy Movie"),
                    "year" to JsonPrimitive(1999),
                    "isDemo" to JsonPrimitive(false),
                ),
            )
        val legacySnapshotJson = JsonObject(storedObject() + ("featuredMovie" to legacyFeatured)).toString()
        val decodedLegacy = checkNotNull(decodeSessionSnapshot(legacySnapshotJson, APP_JSON))
        assertEquals(
            FeaturedMovieInfo(
                id = "jf-1",
                title = "Legacy Movie",
                year = 1999,
                isDemo = false,
                sourceKind = "jellyfin",
                externalPlaybackUri = null,
                serverIdentifier = null,
                imdbId = null,
            ),
            decodedLegacy.featuredMovie,
        )
    }

    @Test
    fun `text that is not a whole snapshot reads as none`() {
        val notASnapshot =
            listOf(
                "",
                "   ",
                "not json",
                "{",
                "[]",
                "null",
                "42",
                stored.dropLast(1),
                stored.take(stored.length / 2),
                "[".repeat(100_000),
                stored.replace("\"PAUSED\"", "\"WAITING\""),
            )
        for (text in notASnapshot) {
            assertNull(text.take(40), decodeSessionSnapshot(text, APP_JSON))
        }
    }

    @Test
    fun `a snapshot missing any field or holding one of the wrong type reads as none`() {
        for (field in STORED_FIELDS) {
            assertNull("without $field", decodeSessionSnapshot(JsonObject(storedObject() - field).toString(), APP_JSON))
            val wrongType = JsonObject(storedObject() + (field to JsonArray(emptyList())))
            assertNull("$field as a list", decodeSessionSnapshot(wrongType.toString(), APP_JSON))
        }
    }

    @Test
    fun `fields a newer build adds are ignored`() {
        val newer = JsonObject(storedObject() + ("musicPositionMs" to JsonPrimitive(42)))
        assertEquals(snapshot, decodeSessionSnapshot(newer.toString(), APP_JSON))
    }

    @Test
    fun `a session id that could lead out of the sessions folder reads as none`() {
        for (id in listOf("", "..", "../other", "a/b", "a\\b", "a b", "x".repeat(65), "caf" + Char(0xE9))) {
            val text = encodeSessionSnapshot(snapshot.copy(sessionId = id), APP_JSON)
            assertNull(id, decodeSessionSnapshot(text, APP_JSON))
        }
    }

    @Test
    fun `session ids are 1 to 64 letters, digits, dashes and underscores`() {
        assertTrue(isValidSessionId(SESSION.sessionId))
        assertTrue(isValidSessionId("a_B-9"))
        assertTrue(isValidSessionId("x".repeat(64)))
        assertFalse(isValidSessionId(""))
        assertFalse(isValidSessionId("x".repeat(65)))
        assertFalse(isValidSessionId("sessions/x"))
    }

    // ── From the slideshow ──────────────────────────────────────────────────

    @Test
    fun `each phase with a session keeps its status and position, and the others keep nothing`() {
        val base = SlideshowState(slides = SLIDES, index = 2, elapsedBeforeMs = 7_000, session = SESSION)
        val kept =
            mapOf(
                SlideshowPhase.Ready to SessionStatus.Ready,
                SlideshowPhase.Playing to SessionStatus.Playing,
                SlideshowPhase.Paused to SessionStatus.Paused,
                SlideshowPhase.Finished to SessionStatus.Finished,
            )
        for (phase in SlideshowPhase.entries) {
            val expected = kept[phase]?.let { status -> snapshotAt(status, 2, 7_000, 45, 15) }
            assertEquals(phase.name, expected, snapshotFrom(base.copy(phase = phase)))
        }
        assertNull(snapshotFrom(base.copy(phase = SlideshowPhase.Paused, session = null)))
    }

    @Test
    fun `a playing snapshot keeps the time banked when the run began, never a clock reading`() {
        val playing =
            SlideshowState(
                SlideshowPhase.Playing,
                SLIDES,
                index = 1,
                elapsedBeforeMs = 4_000,
                runningSinceMs = T0 + 99_000,
                session = SESSION,
            )
        assertEquals(snapshotAt(SessionStatus.Playing, 1, 4_000, 30, 20), snapshotFrom(playing))
    }

    @Test
    fun `the seconds kept are the current question's two slides, and the count is the show's questions`() {
        val pack = SlideSeconds(30, 30)
        val slides = timelineFor(listOf(QuestionDurations(pack), QuestionDurations(pack, questionSeconds = 50, answerSeconds = 25)), null)
        for (index in listOf(2, 3)) {
            val kept = checkNotNull(snapshotFrom(SlideshowState(SlideshowPhase.Paused, slides, index = index, session = SESSION)))
            assertEquals(listOf(2, 50, 25), listOf(kept.questionCount, kept.questionSeconds, kept.answerSeconds))
        }
    }

    @Test
    fun `the session read back from a snapshot is the one it was taken from`() {
        assertEquals(SESSION, metadataOf(snapshot))
    }

    private fun storedObject(kept: SessionSnapshot = snapshot): JsonObject =
        APP_JSON.parseToJsonElement(encodeSessionSnapshot(kept, APP_JSON)).jsonObject

    private companion object {
        val STORED_FIELDS =
            setOf(
                "sessionId",
                "packId",
                "packTitle",
                "packVersionHash",
                "questionCount",
                "slideIndex",
                "slideElapsedMs",
                "status",
                "questionSeconds",
                "answerSeconds",
                "createdAtMs",
                "themeChoice",
            )
    }
}
