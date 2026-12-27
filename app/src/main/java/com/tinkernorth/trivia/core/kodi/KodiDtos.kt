// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.kodi

import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceMovie
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
internal data class KodiRpcRequest<T>(
    val jsonrpc: String = JSON_RPC_VERSION,
    val id: Int,
    val method: String,
    val params: T,
)

@Serializable
internal data class KodiRpcNoParamsRequest(
    val jsonrpc: String = JSON_RPC_VERSION,
    val id: Int,
    val method: String,
)

@Serializable
internal data class KodiRpcErrorDto(
    val code: Int = 0,
    val message: String? = null,
)

@Serializable
internal data class KodiRpcResponse<T>(
    val jsonrpc: String? = null,
    val id: JsonElement? = null,
    val result: T? = null,
    val error: KodiRpcErrorDto? = null,
)

@Serializable
internal data class ApplicationPropertiesParamsDto(
    val properties: List<String>,
)

@Serializable
internal data class ApplicationPropertiesResultDto(
    val name: String? = null,
    val version: KodiVersionDto? = null,
)

@Serializable
internal data class KodiVersionDto(
    val major: Int = 0,
    val minor: Int = 0,
)

internal data class KodiSortSpec(
    val method: String,
    val order: String,
    val ignoreArticle: Boolean = true,
)

@Serializable
internal data class KodiLimitsReturnedDto(
    val start: Int? = null,
    val end: Int? = null,
    val total: Int? = null,
)

@Serializable
internal data class GetMoviesResultDto(
    val limits: KodiLimitsReturnedDto? = null,
    val movies: List<KodiMovieDto> = emptyList(),
)

@Serializable
internal data class KodiMovieDto(
    val movieid: Int? = null,
    val label: String? = null,
    val title: String? = null,
    val year: Int? = null,
    val runtime: Long? = null,
    val mpaa: String? = null,
    val rating: Double? = null,
    val plot: String? = null,
    val genre: List<String>? = null,
    val art: Map<String, String>? = null,
    val playcount: Int? = null,
    val dateadded: String? = null,
    val uniqueid: Map<String, String>? = null,
    val imdbnumber: String? = null,
    val streamdetails: KodiStreamDetailsDto? = null,
)

@Serializable
internal data class KodiStreamDetailsDto(
    val video: List<KodiVideoStreamDto>? = null,
    val audio: List<KodiAudioStreamDto>? = null,
)

@Serializable
internal data class KodiVideoStreamDto(
    val codec: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val hdrtype: String? = null,
)

@Serializable
internal data class KodiAudioStreamDto(
    val codec: String? = null,
    val channels: Int? = null,
    val language: String? = null,
)

@Serializable
internal data class PlayerOpenParamsDto(
    val item: PlayerOpenMovieItemDto,
)

@Serializable
internal data class PlayerOpenMovieItemDto(
    @SerialName("movieid") val movieId: Int,
)

internal fun KodiMovieDto.toSourceMovie(
    baseUrl: String,
    encodePathSegment: (String) -> String,
): SourceMovie? {
    val resolvedId = movieid?.takeIf { it > 0 } ?: return null
    val resolvedTitle =
        title?.trim()?.takeIf { it.isNotEmpty() }
            ?: label?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
    val posterArt =
        art?.get(ART_POSTER)?.trim()?.takeIf { it.isNotEmpty() }
            ?: art?.get(ART_THUMB)?.trim()?.takeIf { it.isNotEmpty() }
    val fanart = art?.get(ART_FANART)?.trim()?.takeIf { it.isNotEmpty() }
    return SourceMovie(
        id = resolvedId.toString(),
        sourceKind = MediaSourceKind.KODI,
        name = resolvedTitle,
        year = year?.takeIf { it > 0 },
        runtimeTicks = runtime?.takeIf { it > 0L }?.let { seconds -> seconds * SourceMovie.TICKS_PER_SECOND },
        officialRating = mpaa?.trim()?.takeIf { it.isNotEmpty() },
        communityRating = rating?.takeIf { it.isFinite() && it > 0.0 },
        overview = plot?.trim()?.takeIf { it.isNotEmpty() },
        genres = genre.orEmpty().map { it.trim() }.filter { it.isNotEmpty() },
        primaryImageUrl = posterArt?.let { "$baseUrl/image/${encodePathSegment(it)}" },
        backdropImageUrl = fanart?.let { "$baseUrl/image/${encodePathSegment(it)}" },
        videoBadge = KodiMediaBadges.extractVideoBadge(streamdetails?.video),
        audioBadge = KodiMediaBadges.extractAudioBadge(streamdetails?.audio),
        played = (playcount ?: 0) > 0,
        isDemo = false,
        serverIdentifier = baseUrl,
        imdbId = resolveImdbId(uniqueid, imdbnumber),
    )
}

internal object KodiMediaBadges {
    fun extractVideoBadge(videoStreams: List<KodiVideoStreamDto>?): String? {
        val video = videoStreams?.firstOrNull() ?: return null
        val resolution = resolveVideoResolution(video)
        val dynamicRange = resolveDynamicRange(video.hdrtype)
        return when {
            resolution != null && dynamicRange != null -> "$resolution $dynamicRange"
            resolution != null -> resolution
            else -> dynamicRange
        }
    }

    fun extractAudioBadge(audioStreams: List<KodiAudioStreamDto>?): String? {
        val audio = audioStreams?.firstOrNull() ?: return null
        val codec =
            audio.codec
                ?.trim()
                ?.lowercase()
                .orEmpty()
        val channels = audio.channels ?: 0
        return when {
            codec == CODEC_TRUEHD -> formatTrueHdBadge(channels)
            isDtsHdCodec(codec) -> BADGE_DTS_HD
            codec == CODEC_EAC3 -> formatEac3Badge(channels)
            codec == CODEC_DTS -> formatDtsBadge(channels)
            else -> formatChannelBadge(channels)
        }
    }

    private fun resolveVideoResolution(video: KodiVideoStreamDto): String? {
        val width = video.width ?: 0
        val height = video.height ?: 0
        return when {
            width >= MIN_4K_WIDTH || height >= MIN_4K_HEIGHT -> BADGE_4K
            width >= MIN_1080P_WIDTH || height >= MIN_1080P_HEIGHT -> BADGE_1080P
            width >= MIN_720P_WIDTH || height >= MIN_720P_HEIGHT -> BADGE_720P
            else -> null
        }
    }

    private fun resolveDynamicRange(hdrType: String?): String? {
        val normalized = hdrType?.trim()?.lowercase().orEmpty()
        if (normalized.isEmpty()) return null
        return when {
            "dolbyvision" in normalized || "dovi" in normalized -> BADGE_DOLBY_VISION
            "hdr" in normalized || "hlg" in normalized -> BADGE_HDR
            else -> null
        }
    }

    private fun formatTrueHdBadge(channels: Int): String =
        when {
            channels >= CHANNELS_7_1 -> BADGE_TRUEHD_7_1
            channels >= CHANNELS_5_1 -> BADGE_TRUEHD_5_1
            else -> BADGE_TRUEHD
        }

    private fun formatEac3Badge(channels: Int): String =
        when {
            channels >= CHANNELS_7_1 -> BADGE_EAC3_7_1
            channels >= CHANNELS_5_1 -> BADGE_EAC3_5_1
            else -> BADGE_EAC3
        }

    private fun formatDtsBadge(channels: Int): String =
        when {
            channels >= CHANNELS_7_1 -> BADGE_DTS_7_1
            channels >= CHANNELS_5_1 -> BADGE_DTS_5_1
            else -> formatChannelBadge(channels) ?: BADGE_DTS
        }

    private fun isDtsHdCodec(codec: String): Boolean = codec == "dts-hd" || codec.startsWith("dtshd")

    private fun formatChannelBadge(channels: Int): String? =
        when {
            channels >= CHANNELS_7_1 -> BADGE_7_1
            channels >= CHANNELS_5_1 -> BADGE_5_1
            channels == CHANNELS_STEREO -> BADGE_STEREO
            channels == CHANNELS_MONO -> BADGE_MONO
            else -> null
        }
}

internal fun resolveImdbId(
    uniqueId: Map<String, String>?,
    imdbNumber: String?,
): String? {
    val fromUniqueId =
        uniqueId
            ?.entries
            ?.firstOrNull { (key, _) -> key.equals(UNIQUE_ID_IMDB_KEY, ignoreCase = true) }
            ?.value
            ?.let(::sanitizeImdbId)
    if (fromUniqueId != null) return fromUniqueId
    return imdbNumber?.let(::sanitizeImdbId)
}

private fun sanitizeImdbId(raw: String): String? {
    val clean = raw.trim()
    return clean.takeIf { it.startsWith(IMDB_PREFIX, ignoreCase = true) && it.length > IMDB_PREFIX.length }
}

internal const val JSON_RPC_VERSION = "2.0"

private const val ART_POSTER = "poster"
private const val ART_THUMB = "thumb"
private const val ART_FANART = "fanart"
private const val UNIQUE_ID_IMDB_KEY = "imdb"
private const val IMDB_PREFIX = "tt"

private const val MIN_4K_WIDTH = 3800
private const val MIN_4K_HEIGHT = 2100
private const val MIN_1080P_WIDTH = 1900
private const val MIN_1080P_HEIGHT = 1000
private const val MIN_720P_WIDTH = 1200
private const val MIN_720P_HEIGHT = 700

private const val BADGE_4K = "4K"
private const val BADGE_1080P = "1080p"
private const val BADGE_720P = "720p"
private const val BADGE_DOLBY_VISION = "Dolby Vision"
private const val BADGE_HDR = "HDR"

private const val CODEC_TRUEHD = "truehd"
private const val CODEC_EAC3 = "eac3"
private const val CODEC_DTS = "dts"

private const val BADGE_TRUEHD_7_1 = "TrueHD 7.1"
private const val BADGE_TRUEHD_5_1 = "TrueHD 5.1"
private const val BADGE_TRUEHD = "TrueHD"
private const val BADGE_DTS_HD = "DTS-HD"
private const val BADGE_DTS_7_1 = "DTS 7.1"
private const val BADGE_DTS_5_1 = "DTS 5.1"
private const val BADGE_DTS = "DTS"
private const val BADGE_EAC3_7_1 = "DD+ 7.1"
private const val BADGE_EAC3_5_1 = "DD+ 5.1"
private const val BADGE_EAC3 = "DD+"
private const val BADGE_7_1 = "7.1"
private const val BADGE_5_1 = "5.1"
private const val BADGE_STEREO = "Stereo"
private const val BADGE_MONO = "Mono"

private const val CHANNELS_7_1 = 8
private const val CHANNELS_5_1 = 6
private const val CHANNELS_STEREO = 2
private const val CHANNELS_MONO = 1
