// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.model

/** How long a question's two slides show, in whole seconds. */
data class SlideSeconds(
    val question: Int,
    val answer: Int,
)

/**
 * A pack ready to prepare: every kept question in the order sent, the pack's own slide durations
 * (30 seconds each unless it set valid ones), and the ids of the theme and music it asks for.
 * [id] and [title] are the document's own: the catalog entry's id wins over [id], while [title] names
 * the pack in a session, with the entry's title standing in when it is absent (docs/api.md, Pack).
 */
data class Pack(
    val id: String?,
    val title: String?,
    val seconds: SlideSeconds,
    val theme: String?,
    val audio: String?,
    val credits: List<String>,
    val questions: List<Question>,
    val audioPlaylist: List<String> = emptyList(),
)
