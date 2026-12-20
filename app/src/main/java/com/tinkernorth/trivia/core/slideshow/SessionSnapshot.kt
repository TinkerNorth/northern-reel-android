// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.slideshow

import com.tinkernorth.trivia.core.content.readStrictJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Where a kept session stands. The stored names are a schema: add values, never rename one. */
@Serializable
enum class SessionStatus {
    @SerialName("READY")
    Ready,

    @SerialName("PLAYING")
    Playing,

    @SerialName("PAUSED")
    Paused,

    @SerialName("FINISHED")
    Finished,
}

/** Featured movie metadata attached to a Movie Night session for overlays and Pre-Movie Transition. */
@Serializable
data class FeaturedMovieInfo(
    val id: String,
    val title: String,
    val year: Int? = null,
    val runtimeLabel: String? = null,
    val officialRating: String? = null,
    val backdropUrl: String? = null,
    val posterUrl: String? = null,
    val isDemo: Boolean = false,
    val sourceKind: String = "jellyfin",
    val externalPlaybackUri: String? = null,
    val serverIdentifier: String? = null,
    val imdbId: String? = null,
)

/** What a session is, fixed when it is prepared: everything its snapshot keeps besides the position. */
data class SessionMetadata(
    val sessionId: String,
    val packId: String,
    val packTitle: String,
    // sha256 (hex) of the pack.json the session archived.
    val packVersionHash: String,
    // Wall-clock time for display only; no timing reads it.
    val createdAtMs: Long,
    // The slide theme choice the session was prepared with.
    val themeChoice: String,
    val movieStartsAtMs: Long? = null,
    val featuredMovie: FeaturedMovieInfo? = null,
)

/**
 * A session as the session store keeps it. It holds durations only, never a monotonic timestamp:
 * that clock starts again with the device, so a stored one would mean nothing after a restart.
 */
@Serializable
data class SessionSnapshot(
    val sessionId: String,
    val packId: String,
    val packTitle: String,
    val packVersionHash: String,
    val questionCount: Int,
    val slideIndex: Int,
    val slideElapsedMs: Long,
    val status: SessionStatus,
    // The current question's two slide durations in effect.
    val questionSeconds: Int,
    val answerSeconds: Int,
    val createdAtMs: Long,
    val themeChoice: String,
    val movieStartsAtMs: Long? = null,
    val questionCycle: Int = 0,
    val slideLimitMs: Long? = null,
    val featuredMovie: FeaturedMovieInfo? = null,
)

/**
 * The snapshot of [state], or null while there is nothing to keep: before a session is prepared or
 * restored, and after it stops. While playing it holds the time banked when the current run began.
 */
fun snapshotFrom(state: SlideshowState): SessionSnapshot? {
    val session = state.session ?: return null
    val status = statusOf(state.phase) ?: return null
    if (state.index !in state.slides.indices) return null
    val questionSlide = questionIndexOfSlide(state.index) * SLIDES_PER_QUESTION
    return SessionSnapshot(
        sessionId = session.sessionId,
        packId = session.packId,
        packTitle = session.packTitle,
        packVersionHash = session.packVersionHash,
        questionCount = state.slides.questionCount(),
        slideIndex = state.index,
        slideElapsedMs = state.elapsedBeforeMs,
        status = status,
        questionSeconds = secondsAt(state.slides, questionSlide),
        answerSeconds = secondsAt(state.slides, questionSlide + 1),
        createdAtMs = session.createdAtMs,
        themeChoice = session.themeChoice,
        movieStartsAtMs = session.movieStartsAtMs,
        questionCycle = (state.slides as? MovieSlides)?.cycle ?: 0,
        slideLimitMs = state.slideLimitMs,
        featuredMovie = session.featuredMovie,
    )
}

/** The session [snapshot] belongs to. */
fun metadataOf(snapshot: SessionSnapshot): SessionMetadata =
    SessionMetadata(
        sessionId = snapshot.sessionId,
        packId = snapshot.packId,
        packTitle = snapshot.packTitle,
        packVersionHash = snapshot.packVersionHash,
        createdAtMs = snapshot.createdAtMs,
        themeChoice = snapshot.themeChoice,
        movieStartsAtMs = snapshot.movieStartsAtMs,
        featuredMovie = snapshot.featuredMovie,
    )

/** Whether [id] can name a session's folder: 1 to 64 ASCII letters, digits, '-' or '_', so never a path. */
fun isValidSessionId(id: String): Boolean = SESSION_ID.matches(id)

/** [snapshot] as the session store keeps it. */
fun encodeSessionSnapshot(
    snapshot: SessionSnapshot,
    json: Json,
): String = json.encodeToString(SessionSnapshot.serializer(), snapshot)

/**
 * The snapshot [text] holds, or null when it holds none: not JSON, cut short, a field missing or of
 * the wrong type, an unknown status, or a session id that cannot name a folder.
 */
fun decodeSessionSnapshot(
    text: String,
    json: Json,
): SessionSnapshot? {
    val element = readStrictJson(text) ?: return null
    val snapshot =
        try {
            json.decodeFromJsonElement(SessionSnapshot.serializer(), element)
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    return snapshot?.takeIf { isValidSessionId(it.sessionId) }
}

private fun statusOf(phase: SlideshowPhase): SessionStatus? =
    when (phase) {
        SlideshowPhase.Ready -> SessionStatus.Ready
        SlideshowPhase.Playing -> SessionStatus.Playing
        SlideshowPhase.Paused -> SessionStatus.Paused
        SlideshowPhase.Finished -> SessionStatus.Finished
        SlideshowPhase.Preparing, SlideshowPhase.Stopped -> null
    }

private fun secondsAt(
    slides: List<Slide>,
    index: Int,
): Int = ((slides.getOrNull(index)?.durationMs ?: 0L) / MS_PER_SECOND).toInt()

private val SESSION_ID = Regex("[A-Za-z0-9_-]{1,64}")
