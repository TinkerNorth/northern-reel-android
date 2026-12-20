// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.content

import com.tinkernorth.trivia.core.model.AppVersion
import com.tinkernorth.trivia.core.model.AudioTrack
import com.tinkernorth.trivia.core.model.Catalog
import com.tinkernorth.trivia.core.model.Pack
import com.tinkernorth.trivia.core.model.PackDto
import com.tinkernorth.trivia.core.model.Parsed
import com.tinkernorth.trivia.core.model.RejectReason
import com.tinkernorth.trivia.core.model.SlideSeconds
import com.tinkernorth.trivia.core.model.SlideTheme
import com.tinkernorth.trivia.core.net.MAX_CREDITS
import com.tinkernorth.trivia.core.net.MAX_CREDIT_LENGTH
import com.tinkernorth.trivia.core.net.MAX_DOCUMENT_BYTES
import com.tinkernorth.trivia.core.net.MAX_PACK_TITLE_LENGTH
import com.tinkernorth.trivia.core.net.MAX_QUESTIONS
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.CharBuffer

// Documents from a server are read here and nowhere else (docs/api.md, Validation): every rule of
// the contract is applied once, so everything downstream may trust a parsed model completely. No
// exception escapes: whatever a server sends ends as Ok with a report, or Rejected with a reason.

/**
 * A catalog as the app reads it. Rejected when the body is over 2 MB, is not a JSON object, has a
 * `schemaVersion` other than 1 or has no `packs` list; otherwise Ok with every usable entry, theme and
 * audio track, entries newer than [appVersion] shown disabled. URLs in the catalog's own themes and
 * tracks resolve against [finalUrl] too.
 */
fun parseCatalog(
    bytes: ByteArray,
    finalUrl: String,
    appVersion: AppVersion,
    json: Json,
    allowCleartext: Boolean,
): Parsed<Catalog> =
    when (val document = readVersionedDocument(bytes)) {
        is DocumentRead.Refused -> document.rejection
        is DocumentRead.Accepted -> readCatalog(document.root, DocumentReader(finalUrl, json, allowCleartext), appVersion)
    }

/**
 * A pack as the app reads it. Rejected when the body is over 2 MB, is not a JSON object, has a
 * `schemaVersion` other than 1, has no `questions` list, or keeps no question; otherwise Ok with the
 * usable questions in order. [finalUrl], the URL the body came from after redirects, is the base of
 * its relative URLs; [allowCleartext] lets http URLs count as usable (debug builds only).
 */
fun parsePack(
    bytes: ByteArray,
    finalUrl: String,
    json: Json,
    allowCleartext: Boolean,
): Parsed<Pack> =
    when (val document = readVersionedDocument(bytes)) {
        is DocumentRead.Refused -> document.rejection
        is DocumentRead.Accepted -> readPack(document.root, DocumentReader(finalUrl, json, allowCleartext))
    }

/**
 * A theme stored on its own, as the app's bundled themes are, read with the rules of a theme in a
 * catalog and merged over [base]; the report's paths start at the theme. Null when [bytes] is not a
 * JSON object of at most 2 MB with a usable `id`: such a theme has nothing to fall back on but [base].
 */
fun parseThemeDocument(
    bytes: ByteArray,
    finalUrl: String,
    base: SlideTheme,
    json: Json,
    allowCleartext: Boolean,
): Parsed.Ok<SlideTheme>? {
    val root = (readJsonDocument(bytes) as? DocumentRead.Accepted)?.root ?: return null
    val reader = DocumentReader(finalUrl, json, allowCleartext)
    val theme = reader.readAlone(root, SLUG, reader::checkTheme) { dto, fields, at -> mergeTheme(dto, base, fields, at) }
    return theme?.let { Parsed.Ok(it, reader.report()) }
}

/** An audio track stored on its own, read with the rules of a track in a catalog; null when it fails them. */
internal fun parseAudioTrackDocument(
    bytes: ByteArray,
    finalUrl: String,
    json: Json,
    allowCleartext: Boolean,
): Parsed.Ok<AudioTrack>? {
    val root = (readJsonDocument(bytes) as? DocumentRead.Accepted)?.root ?: return null
    val reader = DocumentReader(finalUrl, json, allowCleartext)
    val track = reader.readAlone(root, SLUG, reader::checkAudioTrack, ::buildAudioTrack)
    return track?.let { Parsed.Ok(it, reader.report()) }
}

/** Ids of packs, themes and audio tracks. */
internal val SLUG = Regex("[a-z0-9-]{1,64}")

/** Ids of questions. */
internal val QUESTION_ID = Regex("[A-Za-z0-9_-]{1,64}")

private sealed interface DocumentRead {
    data class Accepted(
        val root: JsonObject,
    ) : DocumentRead

    data class Refused(
        val rejection: Parsed.Rejected,
    ) : DocumentRead
}

// The size first, so nothing over the limit is ever decoded; then UTF-8 and JSON syntax.
private fun readJsonDocument(bytes: ByteArray): DocumentRead {
    if (bytes.size > MAX_DOCUMENT_BYTES) return DocumentRead.Refused(Parsed.Rejected(RejectReason.TooLarge))
    val root = decodeUtf8(bytes)?.let(::readStrictJson) as? JsonObject
    return if (root != null) DocumentRead.Accepted(root) else DocumentRead.Refused(Parsed.Rejected(RejectReason.NotJson))
}

private fun readVersionedDocument(bytes: ByteArray): DocumentRead =
    when (val document = readJsonDocument(bytes)) {
        is DocumentRead.Refused -> document
        is DocumentRead.Accepted -> schemaVersionRejection(document.root)?.let(DocumentRead::Refused) ?: document
    }

// 1.0 is the number 1. A number above 1 comes from a newer contract, so the app is what needs updating.
private fun schemaVersionRejection(root: JsonObject): Parsed.Rejected? {
    val version = root["schemaVersion"].numberOrNull() ?: return Parsed.Rejected(RejectReason.MissingSchemaVersion)
    val isSupported = version.compareTo(BigDecimal.ONE) == 0
    return if (isSupported) null else Parsed.Rejected(RejectReason.UnsupportedSchemaVersion, needsNewerApp = version > BigDecimal.ONE)
}

// Strict UTF-8: malformed bytes, overlong forms and encoded surrogates make the body not JSON. A
// decoder reports them as results, so no exception is thrown for a bad body.
private fun decodeUtf8(bytes: ByteArray): String? {
    val output = CharBuffer.allocate(bytes.size)
    val decoder = Charsets.UTF_8.newDecoder()
    val decoded = decoder.decode(ByteBuffer.wrap(bytes), output, true)
    val flushed = decoder.flush(output)
    return if (decoded.isError || flushed.isError) null else String(output.array(), 0, output.position())
}

private fun readPack(
    root: JsonObject,
    reader: DocumentReader,
): Parsed<Pack> {
    val items = root["questions"] as? JsonArray ?: return Parsed.Rejected(RejectReason.MissingQuestions)
    val questions = reader.readItems("questions", items, MAX_QUESTIONS, QUESTION_ID, reader::checkQuestion, ::buildQuestion)
    if (questions.isEmpty()) return Parsed.Rejected(RejectReason.NoValidQuestions)
    val fields = reader.fieldReader()
    val dto = reader.screenAndDecode(root, PackDto.serializer(), "", fields) ?: PackDto()
    val pack =
        Pack(
            id = fields.matching(dto.id, SLUG, "/id"),
            title = fields.text(dto.title, MAX_PACK_TITLE_LENGTH, "/title"),
            seconds =
                SlideSeconds(
                    question = fields.seconds(dto.questionSeconds, "/questionSeconds") ?: DEFAULT_SLIDE_SECONDS,
                    answer = fields.seconds(dto.answerSeconds, "/answerSeconds") ?: DEFAULT_SLIDE_SECONDS,
                ),
            theme = fields.matching(dto.theme, SLUG, "/theme"),
            audio = fields.matching(dto.audio, SLUG, "/audio"),
            credits = creditsOf(dto.credits, fields),
            questions = questions,
            audioPlaylist = audioPlaylistOf(dto.audioPlaylist, fields, "/audioPlaylist"),
        )
    reader.keep(fields)
    return Parsed.Ok(pack, reader.report())
}

// Credits past the 50th are dropped, and so is an item that is not text or is empty; a null item
// counts as no item at all.
private fun creditsOf(
    credits: List<JsonElement>,
    fields: FieldReader,
): List<String> {
    if (credits.size > MAX_CREDITS) fields.noteTruncated("/credits")
    return credits.take(MAX_CREDITS).mapIndexedNotNull { index, item ->
        val credit = item.textOrNull()?.ifEmpty { null }
        if (credit == null && !item.isAbsent()) fields.noteDefaulted("/credits/$index")
        credit?.let { fields.text(it, MAX_CREDIT_LENGTH, "/credits/$index") }
    }
}
