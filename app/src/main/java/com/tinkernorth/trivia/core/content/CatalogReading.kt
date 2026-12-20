// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.content

import com.tinkernorth.trivia.core.model.AppVersion
import com.tinkernorth.trivia.core.model.AudioTrack
import com.tinkernorth.trivia.core.model.AudioTrackDto
import com.tinkernorth.trivia.core.model.Catalog
import com.tinkernorth.trivia.core.model.CatalogDto
import com.tinkernorth.trivia.core.model.PackEntry
import com.tinkernorth.trivia.core.model.PackEntryDto
import com.tinkernorth.trivia.core.model.Parsed
import com.tinkernorth.trivia.core.model.RejectReason
import com.tinkernorth.trivia.core.model.SkipReason
import com.tinkernorth.trivia.core.model.TINKERNORTH_SLIDE_THEME
import com.tinkernorth.trivia.core.model.ThemeDto
import com.tinkernorth.trivia.core.model.parseAppVersion
import com.tinkernorth.trivia.core.net.MAX_ATTRIBUTION_LENGTH
import com.tinkernorth.trivia.core.net.MAX_AUDIENCE_LENGTH
import com.tinkernorth.trivia.core.net.MAX_AUDIO_PLAYLIST_TRACKS
import com.tinkernorth.trivia.core.net.MAX_AUDIO_TEXT_LENGTH
import com.tinkernorth.trivia.core.net.MAX_CATALOG_AUDIO_TRACKS
import com.tinkernorth.trivia.core.net.MAX_CATALOG_THEMES
import com.tinkernorth.trivia.core.net.MAX_DESCRIPTION_LENGTH
import com.tinkernorth.trivia.core.net.MAX_ENTRY_TITLE_LENGTH
import com.tinkernorth.trivia.core.net.MAX_LANGUAGE_TAG_LENGTH
import com.tinkernorth.trivia.core.net.MAX_PACK_ENTRIES
import com.tinkernorth.trivia.core.net.MAX_QUESTIONS
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** A catalog entry that passed its checks, with its required URL already resolved. */
internal class EntryCandidate(
    val dto: PackEntryDto,
    val url: String,
)

/** An audio track that passed its checks, with its required URL already resolved. */
internal class AudioCandidate(
    val dto: AudioTrackDto,
    val url: String,
)

/** The catalog's lists read item by item once its schemaVersion is known to be 1. */
internal fun readCatalog(
    root: JsonObject,
    reader: DocumentReader,
    appVersion: AppVersion,
): Parsed<Catalog> {
    val packs = root["packs"] as? JsonArray ?: return Parsed.Rejected(RejectReason.PacksNotArray)
    val fields = reader.fieldReader()
    val dto = reader.screenAndDecode(root, CatalogDto.serializer(), "", fields) ?: CatalogDto()
    val catalog =
        Catalog(
            packs =
                reader.readItems(
                    "packs",
                    packs,
                    MAX_PACK_ENTRIES,
                    SLUG,
                    reader::checkEntry,
                ) { entry, entryFields, at -> buildEntry(entry, entryFields, at, appVersion) },
            themes =
                reader
                    .readItems(
                        "themes",
                        dto.themes,
                        MAX_CATALOG_THEMES,
                        SLUG,
                        reader::checkTheme,
                        ::buildCatalogTheme,
                    ).associateBy { it.id },
            audio =
                reader
                    .readItems(
                        "audio",
                        dto.audio,
                        MAX_CATALOG_AUDIO_TRACKS,
                        SLUG,
                        reader::checkAudioTrack,
                        ::buildAudioTrack,
                    ).associateBy {
                        it.id
                    },
            defaultTheme = fields.matching(dto.defaults?.theme, SLUG, "/defaults/theme"),
            defaultAudio = fields.matching(dto.defaults?.audio, SLUG, "/defaults/audio"),
            defaultAudioPlaylist = audioPlaylistOf(dto.defaults?.audioPlaylist, fields, "/defaults/audioPlaylist"),
        )
    reader.keep(fields)
    return Parsed.Ok(catalog, reader.report())
}

// Required: `title`, then `url` (an unusable one counts as missing), then the title's length.
internal fun DocumentReader.checkEntry(
    item: JsonObject,
    fields: FieldReader,
    at: String,
): ItemCheck<EntryCandidate> {
    val missing = requiredFieldsProblem(item, ENTRY_REQUIRED)
    if (missing != null) return ItemCheck.Failed(missing)
    val url = fields.resolvedOrNull(item.getValue(URL)) ?: return ItemCheck.Failed(SkipReason.MissingField)
    val dto = screenAndDecode(item, PackEntryDto.serializer(), at, fields) ?: return ItemCheck.Failed(SkipReason.WrongFieldType)
    val fits = dto.title.codePointLength() <= MAX_ENTRY_TITLE_LENGTH
    return if (fits) ItemCheck.Passed(EntryCandidate(dto, url)) else ItemCheck.Failed(SkipReason.TooLong)
}

internal fun DocumentReader.checkTheme(
    item: JsonObject,
    fields: FieldReader,
    at: String,
): ItemCheck<ThemeDto> =
    screenAndDecode(item, ThemeDto.serializer(), at, fields)?.let { ItemCheck.Passed(it) } ?: ItemCheck.Failed(SkipReason.WrongFieldType)

// Required: `url`, where an unusable one counts as missing.
internal fun DocumentReader.checkAudioTrack(
    item: JsonObject,
    fields: FieldReader,
    at: String,
): ItemCheck<AudioCandidate> {
    val missing = requiredFieldsProblem(item, AUDIO_REQUIRED)
    if (missing != null) return ItemCheck.Failed(missing)
    val url = fields.resolvedOrNull(item.getValue(URL)) ?: return ItemCheck.Failed(SkipReason.MissingField)
    val dto = screenAndDecode(item, AudioTrackDto.serializer(), at, fields) ?: return ItemCheck.Failed(SkipReason.WrongFieldType)
    return ItemCheck.Passed(AudioCandidate(dto, url))
}

/** A catalog theme: merged over the built-in `tinkernorth` theme, whatever the catalog calls its own. */
internal fun buildCatalogTheme(
    theme: ThemeDto,
    fields: FieldReader,
    at: String,
) = mergeTheme(theme, TINKERNORTH_SLIDE_THEME, fields, at)

internal fun buildAudioTrack(
    candidate: AudioCandidate,
    fields: FieldReader,
    at: String,
): AudioTrack {
    val track = candidate.dto
    return AudioTrack(
        id = track.id,
        url = candidate.url,
        title = fields.text(track.title, MAX_AUDIO_TEXT_LENGTH, "$at/title"),
        artist = fields.text(track.artist, MAX_AUDIO_TEXT_LENGTH, "$at/artist"),
        license = fields.text(track.license, MAX_AUDIO_TEXT_LENGTH, "$at/license"),
        attribution = fields.text(track.attribution, MAX_ATTRIBUTION_LENGTH, "$at/attribution"),
        gainDb = fields.clamp(track.gainDb, GAIN_DB_RANGE, "$at/gainDb")?.toFloat() ?: 0f,
    )
}

private fun buildEntry(
    candidate: EntryCandidate,
    fields: FieldReader,
    at: String,
    appVersion: AppVersion,
): PackEntry {
    val entry = candidate.dto
    val minAppVersion = fields.parsed(entry.minAppVersion, "$at/minAppVersion", ::parseAppVersion)
    return PackEntry(
        id = entry.id,
        title = entry.title,
        url = candidate.url,
        description = fields.text(entry.description, MAX_DESCRIPTION_LENGTH, "$at/description"),
        questionCount = fields.wholeNumberIn(entry.questionCount, 0..MAX_QUESTIONS, "$at/questionCount"),
        language = fields.parsed(entry.language, "$at/language") { it.takeIf(::isLanguageTag) },
        audience = fields.text(entry.audience, MAX_AUDIENCE_LENGTH, "$at/audience"),
        cover = fields.url(entry.cover, "$at/cover"),
        theme = fields.matching(entry.theme, SLUG, "$at/theme"),
        audio = fields.matching(entry.audio, SLUG, "$at/audio"),
        updated = fields.parsed(entry.updated, "$at/updated") { it.takeIf(::isCalendarDate) },
        minAppVersion = minAppVersion,
        disabled = minAppVersion != null && minAppVersion > appVersion,
        audioPlaylist = audioPlaylistOf(entry.audioPlaylist, fields, "$at/audioPlaylist"),
    )
}

/** Optional ordered audio track ids, truncated past 16 and dropping non-slug entries. */
internal fun audioPlaylistOf(
    playlist: List<JsonElement>?,
    fields: FieldReader,
    at: String,
): List<String> {
    if (playlist == null) return emptyList()
    if (playlist.size > MAX_AUDIO_PLAYLIST_TRACKS) fields.noteTruncated(at)
    return playlist.take(MAX_AUDIO_PLAYLIST_TRACKS).mapIndexedNotNull { index, item ->
        if (item.isAbsent()) {
            null
        } else {
            val slug = item.textOrNull()?.takeIf(SLUG::matches)
            if (slug == null) fields.noteDefaulted("$at/$index")
            slug
        }
    }
}

private fun isLanguageTag(text: String): Boolean = text.length <= MAX_LANGUAGE_TAG_LENGTH && LANGUAGE_TAG.matches(text)

// YYYY-MM-DD naming a day that exists, from year 1, as check_trivia_server.py's date check reads it.
private fun isCalendarDate(text: String): Boolean {
    val (year, month, day) =
        DATE
            .matchEntire(text)
            ?.destructured
            ?.toList()
            ?.map(String::toInt) ?: return false
    val isLeapYear = year % LEAP_EVERY == 0 && (year % CENTURY != 0 || year % LEAP_CENTURY_EVERY == 0)
    val daysInMonth =
        when (month) {
            FEBRUARY -> if (isLeapYear) LEAP_FEBRUARY_DAYS else FEBRUARY_DAYS
            in SHORT_MONTHS -> SHORT_MONTH_DAYS
            else -> LONG_MONTH_DAYS
        }
    return year >= 1 && day <= daysInMonth
}

private const val URL = "url"
private val ENTRY_REQUIRED = listOf(RequiredField("title", FieldShape.Text), RequiredField(URL, FieldShape.Text))
private val AUDIO_REQUIRED = listOf(RequiredField(URL, FieldShape.Text))
private val GAIN_DB_RANGE = -20.0..0.0

// Two or three letters, then parts of 1 to 8 letters or digits after a hyphen: en, fr-CA, pt-BR;
// 35 characters at most.
private val LANGUAGE_TAG = Regex("[A-Za-z]{2,3}(?:-[A-Za-z0-9]{1,8})*")
private val DATE = Regex("([0-9]{4})-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])")
private const val LEAP_EVERY = 4
private const val CENTURY = 100
private const val LEAP_CENTURY_EVERY = 400
private const val FEBRUARY = 2
private const val FEBRUARY_DAYS = 28
private const val LEAP_FEBRUARY_DAYS = 29
private val SHORT_MONTHS = setOf(4, 6, 9, 11)
private const val SHORT_MONTH_DAYS = 30
private const val LONG_MONTH_DAYS = 31
