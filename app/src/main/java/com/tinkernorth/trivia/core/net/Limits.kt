// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.net

// Every limit the app enforces on what a server sends (docs/api.md, "Limits"), so no server can fill a
// TV's memory or storage. Lengths count Unicode code points, as JSON Schema's maxLength does.

// ── Bytes (1 MB is 1,048,576 bytes) ────────────────────────────────────────

const val BYTES_PER_MB = 1024 * 1024
const val MAX_DOCUMENT_BYTES = 2 * BYTES_PER_MB
const val MAX_IMAGE_BYTES = 8 * BYTES_PER_MB
const val MAX_FONT_BYTES = 2 * BYTES_PER_MB
const val MAX_AUDIO_BYTES = 25 * BYTES_PER_MB
const val MAX_PACK_DOWNLOAD_BYTES = 250L * BYTES_PER_MB

// Room the device must have on top of a pack's download before preparing starts.
const val FREE_SPACE_MARGIN_BYTES = 50L * BYTES_PER_MB

// ── Pixels ──────────────────────────────────────────────────────────────────

const val MAX_IMAGE_SIDE_PX = 4096
const val MAX_IMAGE_PIXELS = 16_000_000

// ── Documents and URLs ──────────────────────────────────────────────────────

// Arrays and objects nested deeper than this make a document NotJson.
const val MAX_JSON_DEPTH = 1000
const val MAX_URL_LENGTH = 2048
const val MAX_REDIRECTS = 5

// ── Counts ──────────────────────────────────────────────────────────────────

const val MAX_PACK_ENTRIES = 200
const val MAX_CATALOG_THEMES = 32
const val MAX_CATALOG_AUDIO_TRACKS = 32
const val MAX_AUDIO_PLAYLIST_TRACKS = 16
const val MAX_QUESTIONS = 500
const val MIN_OPTIONS = 2
const val MAX_OPTIONS = 4
const val MIN_CLUES = 1
const val MAX_CLUES = 3
const val MIN_EMOJI_IMAGES = 1
const val MAX_EMOJI_IMAGES = 8
const val MAX_DECORATIONS = 4
const val MAX_CREDITS = 50

// ── Required text: longer skips the question or hides the catalog entry ─────

const val MAX_PROMPT_LENGTH = 200
const val MAX_STATEMENT_LENGTH = 200
const val MAX_LINE_LENGTH = 200
const val MAX_OPTION_LENGTH = 60
const val MAX_ANSWER_LENGTH = 60
const val MAX_NAME_LENGTH = 60
const val MAX_CLUE_LENGTH = 120
const val MAX_EMOJI_LENGTH = 64
const val MAX_ENTRY_TITLE_LENGTH = 60

// A mixed-up title: characters other than spaces, and words (runs of characters without a space).
const val MAX_MIXED_UP_TITLE_CHARACTERS = 32
const val MAX_MIXED_UP_TITLE_WORDS = 5

// ── Optional text: longer is shortened to the limit, ending in "…" ──────────

const val MAX_FUN_FACT_LENGTH = 240
const val MAX_REVEAL_LENGTH = 120
const val MAX_HINT_LENGTH = 120
const val MAX_FULL_LINE_LENGTH = 260
const val MAX_SPEAKER_LENGTH = 60
const val MAX_MOVIE_LENGTH = 60
const val MAX_PACK_TITLE_LENGTH = 60
const val MAX_THEME_NAME_LENGTH = 60
const val MAX_AUDIO_TEXT_LENGTH = 60
const val MAX_ATTRIBUTION_LENGTH = 240
const val MAX_DESCRIPTION_LENGTH = 200
const val MAX_AUDIENCE_LENGTH = 40
const val MAX_CREDIT_LENGTH = 200
const val MAX_PORTRAIT_CREDIT_LENGTH = 200

// A longer language tag is ignored, like any other invalid one.
const val MAX_LANGUAGE_TAG_LENGTH = 35
