// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.stremio

import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceMovie
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

@Serializable
internal data class StremioManifestDto(
    val id: String? = null,
    val name: String? = null,
    val description: String? = null,
    val catalogs: List<StremioCatalogDescriptorDto>? = null,
)

@Serializable
internal data class StremioCatalogExtraDto(
    val name: String? = null,
    val isRequired: Boolean? = null,
)

@Serializable
internal data class StremioCatalogDescriptorDto(
    val type: String? = null,
    val id: String? = null,
    val name: String? = null,
    val extra: List<StremioCatalogExtraDto>? = null,
    val extraRequired: List<String>? = null,
    val extraSupported: List<String>? = null,
) {
    fun requiredExtraNames(): Set<String> =
        buildSet {
            extra
                .orEmpty()
                .filter { it.isRequired == true }
                .mapNotNull { normalizeExtraName(it.name) }
                .forEach(::add)
            extraRequired
                .orEmpty()
                .mapNotNull(::normalizeExtraName)
                .forEach(::add)
        }

    fun supportedExtraNames(): Set<String> =
        buildSet {
            extra
                .orEmpty()
                .mapNotNull { normalizeExtraName(it.name) }
                .forEach(::add)
            extraSupported
                .orEmpty()
                .mapNotNull(::normalizeExtraName)
                .forEach(::add)
            addAll(requiredExtraNames())
        }

    private fun normalizeExtraName(raw: String?): String? =
        raw
            ?.trim()
            ?.lowercase(Locale.US)
            ?.takeIf(String::isNotEmpty)

    fun hasRequiredExtra(): Boolean = requiredExtraNames().isNotEmpty()

    fun supportsSkip(): Boolean = EXTRA_SKIP in supportedExtraNames()

    fun supportsSearch(): Boolean {
        val required = requiredExtraNames()
        return EXTRA_SEARCH in supportedExtraNames() &&
            (required.isEmpty() || required == SEARCH_ONLY_REQUIRED_EXTRAS)
    }
}

@Serializable
internal data class StremioCatalogResponseDto(
    val metas: List<StremioMetaDto>? = null,
)

@Serializable
internal data class StremioMetaDto(
    val id: String? = null,
    @SerialName("imdb_id") val imdbId: String? = null,
    val type: String? = null,
    val name: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val description: String? = null,
    val releaseInfo: JsonPrimitive? = null,
    val year: JsonPrimitive? = null,
    val runtime: JsonPrimitive? = null,
    val imdbRating: JsonPrimitive? = null,
    val genres: List<String>? = null,
    val genre: List<String>? = null,
)

internal fun StremioMetaDto.toSourceMovie(addonBaseUrl: String): SourceMovie? {
    val cleanType = type.trimmedOrNull()
    if (cleanType != null && !cleanType.equals(STREMIO_MOVIE_TYPE, ignoreCase = true)) return null

    val cleanImdbField = imdbId.trimmedOrNull()
    val cleanIdField = id.trimmedOrNull()
    val resolvedId = cleanImdbField ?: cleanIdField ?: return null
    val resolvedName = name.trimmedOrNull() ?: return null
    val deepLink = StremioDeepLinks.movieDetailUriOrNull(resolvedId) ?: return null

    val resolvedImdbId =
        cleanImdbField?.takeIf(::isImdbIdentifier)
            ?: cleanIdField?.takeIf(::isImdbIdentifier)

    val resolvedGenres =
        (genres?.takeIf { it.isNotEmpty() } ?: genre.orEmpty())
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    val primaryImage =
        poster.validImageUrlOrNull()
            ?: resolvedImdbId?.let { "$METAHUB_POSTER_PREFIX$it$METAHUB_IMAGE_SUFFIX" }
    val backdropImage =
        background.validImageUrlOrNull()
            ?: resolvedImdbId?.let { "$METAHUB_BACKGROUND_PREFIX$it$METAHUB_IMAGE_SUFFIX" }

    return SourceMovie(
        id = resolvedId,
        sourceKind = MediaSourceKind.STREMIO,
        name = resolvedName,
        year = StremioMetaParser.parseYear(releaseInfo.primitiveTextOrNull(), year.primitiveTextOrNull()),
        runtimeTicks = StremioMetaParser.parseRuntimeMinutes(runtime.primitiveTextOrNull())?.let(SourceMovie::minutesToTicks),
        officialRating = null,
        communityRating = StremioMetaParser.parseImdbRating(imdbRating.primitiveTextOrNull()),
        overview = description.trimmedOrNull(),
        genres = resolvedGenres,
        primaryImageUrl = primaryImage,
        backdropImageUrl = backdropImage,
        videoBadge = null,
        audioBadge = null,
        played = false,
        isDemo = false,
        externalPlaybackUri = deepLink,
        serverIdentifier = addonBaseUrl,
        imdbId = resolvedImdbId,
    )
}

internal object StremioMetaParser {
    /**
     * Extracts a 4-digit release year from Stremio's `releaseInfo` (such as `"2024"` or
     * `"1999–2003"`) with fallback to the `year` field.
     */
    fun parseYear(
        releaseInfo: String?,
        year: String?,
    ): Int? = extractFourDigitYear(releaseInfo) ?: extractFourDigitYear(year)

    /**
     * Parses whole minutes from Stremio runtime strings such as `"116 min"`, `"1h 56m"`, `"2h 18m"`,
     * `"2h"`, `"95m"`, or bare minute integers like `"136"`.
     */
    fun parseRuntimeMinutes(raw: String?): Int? {
        val clean = raw.trimmedOrNull()?.lowercase() ?: return null
        val parsed = parseHoursMinutes(clean) ?: parseMinutesOnly(clean)
        return parsed?.takeIf { it in 1..MAX_RUNTIME_MINUTES }
    }

    fun parseImdbRating(raw: String?): Double? {
        val clean = raw.trimmedOrNull() ?: return null
        return clean.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    }

    private fun extractFourDigitYear(raw: String?): Int? {
        val clean = raw.trimmedOrNull() ?: return null
        val match = YEAR_REGEX.find(clean) ?: return null
        return match.groupValues[1].toIntOrNull()
    }

    private fun parseHoursMinutes(clean: String): Int? {
        val match = HOURS_MINUTES_REGEX.matchEntire(clean) ?: return null
        val hours = match.groupValues[1].toIntOrNull() ?: return null
        val minutes = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        return hours * MINUTES_PER_HOUR + minutes
    }

    private fun parseMinutesOnly(clean: String): Int? {
        val match = MINUTES_ONLY_REGEX.matchEntire(clean) ?: return null
        return match.groupValues[1].toIntOrNull()
    }
}

private fun JsonPrimitive?.primitiveTextOrNull(): String? {
    if (this == null || this is JsonNull) return null
    return content.trimmedOrNull()
}

private fun String?.trimmedOrNull(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

private fun String?.validImageUrlOrNull(): String? {
    val clean = trimmedOrNull() ?: return null
    return clean.takeIf {
        it.startsWith(HTTPS_PREFIX, ignoreCase = true) ||
            it.startsWith(HTTP_PREFIX, ignoreCase = true)
    }
}

private fun isImdbIdentifier(value: String): Boolean = value.startsWith(IMDB_PREFIX, ignoreCase = true) && value.length > IMDB_PREFIX.length

internal const val STREMIO_MOVIE_TYPE = "movie"
internal const val METAHUB_POSTER_PREFIX = "https://images.metahub.space/poster/medium/"
internal const val METAHUB_BACKGROUND_PREFIX = "https://images.metahub.space/background/medium/"
internal const val METAHUB_IMAGE_SUFFIX = "/img"

private const val EXTRA_SKIP = "skip"
private const val EXTRA_SEARCH = "search"
private val SEARCH_ONLY_REQUIRED_EXTRAS = setOf(EXTRA_SEARCH)

private const val IMDB_PREFIX = "tt"
private const val HTTPS_PREFIX = "https://"
private const val HTTP_PREFIX = "http://"
private const val MINUTES_PER_HOUR = 60
private const val MAX_RUNTIME_MINUTES = 2_400

private val YEAR_REGEX = Regex("""(?:^|\D)((?:18|19|20|21)\d{2})(?:\D|$)""")
private val HOURS_MINUTES_REGEX =
    Regex("""^(\d+)\s*(?:h|hr|hrs|hour|hours)(?:\s*(\d+)\s*(?:m|min|mins|minute|minutes)?)?\.?$""")
private val MINUTES_ONLY_REGEX =
    Regex("""^(\d+)\s*(?:m|min|mins|minute|minutes)?\.?$""")
