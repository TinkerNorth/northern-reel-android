// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.plex

import com.tinkernorth.trivia.core.net.AddressScope
import com.tinkernorth.trivia.core.net.addressScopeOf
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceMovie
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class PlexPinDto(
    val id: Long? = null,
    val code: String? = null,
    val authToken: String? = null,
    val expiresAt: String? = null,
    val expiresIn: Int? = null,
)

@Serializable
internal data class PlexResourceDto(
    val name: String? = null,
    val provides: String? = null,
    val clientIdentifier: String? = null,
    val accessToken: String? = null,
    val owned: Boolean? = null,
    val presence: Boolean? = null,
    val connections: List<PlexResourceConnectionDto> = emptyList(),
)

@Serializable
internal data class PlexResourceConnectionDto(
    val protocol: String? = null,
    val address: String? = null,
    val port: Int? = null,
    val uri: String? = null,
    val local: Boolean? = null,
    val relay: Boolean? = null,
)

@Serializable
internal data class PlexIdentityResponseDto(
    @SerialName("MediaContainer") val container: PlexIdentityContainerDto? = null,
)

@Serializable
internal data class PlexIdentityContainerDto(
    val machineIdentifier: String? = null,
    val friendlyName: String? = null,
    val version: String? = null,
)

@Serializable
internal data class PlexSectionsResponseDto(
    @SerialName("MediaContainer") val container: PlexSectionsContainerDto? = null,
)

@Serializable
internal data class PlexSectionsContainerDto(
    @SerialName("Directory") val directories: List<PlexDirectoryDto> = emptyList(),
)

@Serializable
internal data class PlexDirectoryDto(
    val key: String? = null,
    val type: String? = null,
    val title: String? = null,
)

@Serializable
internal data class PlexMoviesResponseDto(
    @SerialName("MediaContainer") val container: PlexMoviesContainerDto? = null,
)

@Serializable
internal data class PlexMoviesContainerDto(
    val size: Int? = null,
    val totalSize: Int? = null,
    val offset: Int? = null,
    @SerialName("Metadata") val metadata: List<PlexMovieMetadataDto> = emptyList(),
)

@Serializable
internal data class PlexMovieMetadataDto(
    val ratingKey: String? = null,
    val title: String? = null,
    val titleSort: String? = null,
    val year: Int? = null,
    val duration: Long? = null,
    val contentRating: String? = null,
    val rating: Double? = null,
    val audienceRating: Double? = null,
    val summary: String? = null,
    val thumb: String? = null,
    val art: String? = null,
    val addedAt: Long? = null,
    val viewCount: Int? = null,
    @SerialName("Genre") val genres: List<PlexTagDto> = emptyList(),
    @SerialName("Guid") val guids: List<PlexGuidDto> = emptyList(),
    @SerialName("Media") val media: List<PlexMediaDto> = emptyList(),
)

@Serializable
internal data class PlexTagDto(
    val tag: String? = null,
)

@Serializable
internal data class PlexGuidDto(
    val id: String? = null,
)

@Serializable
internal data class PlexMediaDto(
    val duration: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    val videoResolution: String? = null,
    val videoCodec: String? = null,
    val audioChannels: Int? = null,
    val audioCodec: String? = null,
    val audioProfile: String? = null,
    @SerialName("Part") val parts: List<PlexPartDto> = emptyList(),
)

@Serializable
internal data class PlexPartDto(
    @SerialName("Stream") val streams: List<PlexStreamDto> = emptyList(),
)

@Serializable
internal data class PlexStreamDto(
    val streamType: Int? = null,
    val codec: String? = null,
    val displayTitle: String? = null,
    val extendedDisplayTitle: String? = null,
    val title: String? = null,
    val profile: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val colorTrc: String? = null,
    @SerialName("DOVIPresent") val doviPresent: Boolean? = null,
    val channels: Int? = null,
    val audioChannelLayout: String? = null,
    val selected: Boolean? = null,
    val default: Boolean? = null,
)

internal fun PlexResourceDto.toDomainServer(fallbackToken: String): PlexResourceServer? {
    val roles =
        provides
            .orEmpty()
            .split(',')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
    if (ROLE_SERVER !in roles) return null
    val machineId = clientIdentifier?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val resolvedToken = accessToken?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackToken
    if (resolvedToken.isEmpty()) return null

    val prioritizedUris =
        connections
            .flatMap { conn -> conn.expandRankedConnections() }
            .sortedWith(
                compareBy<RankedConnection> { it.isRelay }
                    .thenByDescending { it.isLocal }
                    .thenByDescending { it.uri.startsWith(HTTPS_PREFIX) },
            ).map { it.uri }
            .distinct()
    val bestUri = prioritizedUris.firstOrNull() ?: return null
    val serverName = name?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_PLEX_SERVER_NAME
    val hasLocalConnection = connections.any { it.local == true && it.relay != true }
    return PlexResourceServer(
        name = serverName,
        machineIdentifier = machineId,
        accessToken = resolvedToken,
        bestUri = bestUri,
        allUris = prioritizedUris,
        owned = owned == true,
        hasLocalConnection = hasLocalConnection,
    )
}

private fun PlexResourceConnectionDto.expandRankedConnections(): List<RankedConnection> {
    val primaryUri = resolveUsableUri() ?: return emptyList()
    val isLocal = local == true
    val isRelay = relay == true
    val primary = RankedConnection(primaryUri, isLocal = isLocal, isRelay = isRelay)
    val fallbackUri = if (isLocal && !isRelay) synthesizeLocalHttpFallback(primaryUri) else null
    return if (fallbackUri != null) {
        listOf(primary, RankedConnection(fallbackUri, isLocal = true, isRelay = false))
    } else {
        listOf(primary)
    }
}

private fun PlexResourceConnectionDto.synthesizeLocalHttpFallback(primaryUri: String): String? {
    val cleanAddress = address?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val scope = addressScopeOf(cleanAddress)
    if (scope != AddressScope.LocalNetwork && scope != AddressScope.Loopback) return null
    val formattedAddress = if (':' in cleanAddress && !cleanAddress.startsWith('[')) "[$cleanAddress]" else cleanAddress
    val resolvedPort = port?.takeIf { it > 0 } ?: PlexUrlNormalizer.DEFAULT_HTTP_PORT
    val candidate = usableNormalizedUrl("$SCHEME_HTTP://$formattedAddress:$resolvedPort") ?: return null
    return candidate.takeIf { it != primaryUri }
}

private fun PlexResourceConnectionDto.resolveUsableUri(): String? {
    val directUri = uri?.trim()?.takeIf { it.isNotEmpty() }?.let(::usableNormalizedUrl)
    if (directUri != null) return directUri
    val cleanProtocol = protocol?.trim()?.lowercase()?.takeIf { it == SCHEME_HTTP || it == SCHEME_HTTPS } ?: return null
    val cleanAddress = address?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val formattedAddress = if (':' in cleanAddress && !cleanAddress.startsWith('[')) "[$cleanAddress]" else cleanAddress
    val rawCandidate =
        if (port != null && port > 0) {
            "$cleanProtocol://$formattedAddress:$port"
        } else {
            "$cleanProtocol://$formattedAddress"
        }
    return usableNormalizedUrl(rawCandidate)
}

private fun usableNormalizedUrl(raw: String): String? {
    val normalized = PlexUrlNormalizer.normalizeOrNull(raw) ?: return null
    val isCleartext = normalized.startsWith(HTTP_PREFIX)
    if (isCleartext && !PlexUrlNormalizer.isCleartextHostAllowed(normalized)) return null
    return normalized
}

private data class RankedConnection(
    val uri: String,
    val isLocal: Boolean,
    val isRelay: Boolean,
)

internal data class ParsedPlexMovie(
    val movie: SourceMovie,
    val sortTitle: String,
    val addedAt: Long,
    val audienceRating: Double?,
)

internal fun PlexMovieMetadataDto.toParsedMovie(
    config: PlexServerConfig,
    baseUrl: String,
    encodeParam: (String) -> String,
): ParsedPlexMovie? {
    val key = ratingKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val movieTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val durationMs = (duration ?: media.firstOrNull()?.duration)?.takeIf { it > 0L }
    val primaryThumb = thumb?.trim()?.takeIf { it.isNotEmpty() }
    val backdropArt = art?.trim()?.takeIf { it.isNotEmpty() }
    val cleanAudienceRating = audienceRating?.takeIf { it.isFinite() && it >= 0.0 }
    val cleanCriticRating = rating?.takeIf { it.isFinite() && it >= 0.0 }
    val ratingValue = cleanAudienceRating ?: cleanCriticRating
    val movie =
        SourceMovie(
            id = key,
            sourceKind = MediaSourceKind.PLEX,
            name = movieTitle,
            year = year?.takeIf { it > 0 },
            runtimeTicks = durationMs?.let(SourceMovie::millisToTicks),
            officialRating = contentRating?.trim()?.takeIf { it.isNotEmpty() },
            communityRating = ratingValue,
            overview = summary?.trim()?.takeIf { it.isNotEmpty() },
            genres = genres.mapNotNull { it.tag?.trim()?.takeIf(String::isNotEmpty) },
            primaryImageUrl =
                primaryThumb?.let {
                    buildTranscodeUrl(baseUrl, it, POSTER_WIDTH, POSTER_HEIGHT, encodeParam)
                },
            backdropImageUrl =
                backdropArt?.let {
                    buildTranscodeUrl(baseUrl, it, BACKDROP_WIDTH, BACKDROP_HEIGHT, encodeParam)
                },
            videoBadge = PlexMediaBadges.extractVideoBadge(media),
            audioBadge = PlexMediaBadges.extractAudioBadge(media),
            played = (viewCount ?: 0) > 0,
            isDemo = false,
            externalPlaybackUri = PlexDeepLinks.preplayUri(key, config.machineIdentifier),
            serverIdentifier = config.machineIdentifier,
            imdbId = extractImdbId(guids),
        )
    return ParsedPlexMovie(
        movie = movie,
        sortTitle = titleSort?.trim()?.takeIf { it.isNotEmpty() } ?: movieTitle,
        addedAt = addedAt ?: 0L,
        audienceRating = cleanAudienceRating,
    )
}

internal fun buildTranscodeUrl(
    baseUrl: String,
    imagePath: String,
    width: Int,
    height: Int,
    encodeParam: (String) -> String,
): String =
    "$baseUrl/photo/:/transcode?width=$width&height=$height&minSize=1&upscale=1" +
        "&url=${encodeParam(imagePath)}"

internal fun extractImdbId(guids: List<PlexGuidDto>): String? =
    guids.firstNotNullOfOrNull { guid ->
        val raw = guid.id?.trim() ?: return@firstNotNullOfOrNull null
        if (raw.startsWith(IMDB_GUID_PREFIX, ignoreCase = true)) {
            raw.substring(IMDB_GUID_PREFIX.length).trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }
    }

internal object PlexMediaBadges {
    fun extractVideoBadge(mediaList: List<PlexMediaDto>): String? {
        val primary = mediaList.firstOrNull() ?: return null
        val streams =
            primary.parts
                .firstOrNull()
                ?.streams
                .orEmpty()
        val videoStream = streams.firstOrNull { it.streamType == STREAM_TYPE_VIDEO }
        val resolution = resolveVideoResolution(primary, videoStream)
        val dynamicRange = videoStream?.let(::resolveDynamicRange)
        return when {
            resolution != null && dynamicRange != null -> "$resolution $dynamicRange"
            resolution != null -> resolution
            else -> dynamicRange
        }
    }

    fun extractAudioBadge(mediaList: List<PlexMediaDto>): String? {
        val primary = mediaList.firstOrNull() ?: return null
        val audioStreams =
            primary.parts
                .firstOrNull()
                ?.streams
                .orEmpty()
                .filter { it.streamType == STREAM_TYPE_AUDIO }
        if (audioStreams.isNotEmpty()) {
            val preferred =
                audioStreams
                    .filter { it.selected == true || it.default == true }
                    .ifEmpty { audioStreams }
            val bestFromStreams =
                preferred
                    .mapNotNull { stream -> formatAudioStreamBadge(stream)?.let { badge -> badge to audioRank(badge) } }
                    .maxByOrNull { it.second }
                    ?.first
            if (bestFromStreams != null) return bestFromStreams
        }
        return formatMediaLevelAudioBadge(primary)
    }

    private fun resolveVideoResolution(
        media: PlexMediaDto,
        videoStream: PlexStreamDto?,
    ): String? {
        val fromToken = resolveResolutionToken(media.videoResolution)
        if (fromToken != null) return fromToken
        val width = videoStream?.width ?: media.width ?: 0
        val height = videoStream?.height ?: media.height ?: 0
        val title = listOfNotNull(videoStream?.displayTitle, videoStream?.extendedDisplayTitle).joinToString(" ")
        return resolveResolutionFromDimensions(width, height, title)
    }

    private fun resolveResolutionToken(rawToken: String?): String? {
        val token =
            rawToken
                ?.trim()
                ?.lowercase()
                .orEmpty()
        return when (token) {
            "4k", "2160", "2160p" -> BADGE_4K
            "1080", "1080p" -> BADGE_1080P
            "720", "720p" -> BADGE_720P
            "480", "480p" -> BADGE_480P
            else -> null
        }
    }

    private fun resolveResolutionFromDimensions(
        width: Int,
        height: Int,
        title: String,
    ): String? =
        when {
            width >= MIN_4K_WIDTH || height >= MIN_4K_HEIGHT -> BADGE_4K
            width >= MIN_1080P_WIDTH || height >= MIN_1080P_HEIGHT -> BADGE_1080P
            width >= MIN_720P_WIDTH || height >= MIN_720P_HEIGHT -> BADGE_720P
            title.contains("4K", ignoreCase = true) || title.contains("2160p", ignoreCase = true) -> BADGE_4K
            title.contains("1080p", ignoreCase = true) -> BADGE_1080P
            else -> null
        }

    private fun resolveDynamicRange(video: PlexStreamDto): String? {
        val title = listOfNotNull(video.displayTitle, video.extendedDisplayTitle, video.title).joinToString(" ")
        val trc =
            video.colorTrc
                ?.trim()
                ?.lowercase()
                .orEmpty()
        val isDolbyVision =
            video.doviPresent == true ||
                title.contains("Dolby Vision", ignoreCase = true) ||
                title.contains("DoVi", ignoreCase = true)
        val isHdr =
            trc == TRC_PQ ||
                trc == TRC_HLG ||
                title.contains("HDR", ignoreCase = true) ||
                title.contains("HLG", ignoreCase = true)
        return when {
            isDolbyVision -> BADGE_DOLBY_VISION
            isHdr -> BADGE_HDR
            else -> null
        }
    }

    private fun formatAudioStreamBadge(stream: PlexStreamDto): String? {
        val combined =
            listOfNotNull(
                stream.profile,
                stream.displayTitle,
                stream.extendedDisplayTitle,
                stream.title,
            ).joinToString(" ")
        val codec = stream.codec.orEmpty()
        val channels = stream.channels ?: 0
        val layout = stream.audioChannelLayout.orEmpty()
        return classifyAudio(codec, combined, channels, layout)
    }

    private fun formatMediaLevelAudioBadge(media: PlexMediaDto): String? {
        val codec = media.audioCodec.orEmpty()
        val profile = media.audioProfile.orEmpty()
        val channels = media.audioChannels ?: 0
        return classifyAudio(codec, profile, channels, layout = "")
    }

    private fun classifyAudio(
        codec: String,
        combined: String,
        channels: Int,
        layout: String,
    ): String? =
        when {
            combined.contains("Atmos", ignoreCase = true) -> BADGE_DOLBY_ATMOS
            codec.equals("truehd", ignoreCase = true) || combined.contains("TrueHD", ignoreCase = true) ->
                formatTrueHdBadge(channels, layout)
            combined.contains("DTS:X", ignoreCase = true) || combined.contains("DTS-X", ignoreCase = true) -> BADGE_DTS_X
            isDtsHd(codec, combined) -> BADGE_DTS_HD
            else -> formatChannelBadge(channels, layout)
        }

    private fun formatTrueHdBadge(
        channels: Int,
        layout: String,
    ): String =
        when {
            channels >= CHANNELS_7_1 || layout.startsWith("7.1") -> BADGE_TRUEHD_7_1
            channels >= CHANNELS_5_1 || layout.startsWith("5.1") -> BADGE_TRUEHD_5_1
            else -> BADGE_TRUEHD
        }

    private fun isDtsHd(
        codec: String,
        combined: String,
    ): Boolean {
        val isDtsCodec = codec.equals("dca", ignoreCase = true) || codec.equals("dts", ignoreCase = true)
        return combined.contains("DTS-HD", ignoreCase = true) ||
            (isDtsCodec && combined.contains("MA", ignoreCase = true))
    }

    private fun formatChannelBadge(
        channels: Int,
        layout: String,
    ): String? =
        when {
            channels >= CHANNELS_7_1 || layout.startsWith("7.1") -> BADGE_7_1
            channels >= CHANNELS_5_1 || layout.startsWith("5.1") -> BADGE_5_1
            channels == CHANNELS_STEREO ||
                layout.equals("stereo", ignoreCase = true) ||
                layout.startsWith("2.0") -> BADGE_STEREO
            channels == CHANNELS_MONO || layout.equals("mono", ignoreCase = true) -> BADGE_MONO
            else -> null
        }

    private fun audioRank(badge: String): Int =
        when (badge) {
            BADGE_DOLBY_ATMOS -> 7
            BADGE_DTS_X -> 6
            BADGE_TRUEHD_7_1 -> 5
            BADGE_TRUEHD_5_1, BADGE_TRUEHD -> 4
            BADGE_DTS_HD -> 4
            BADGE_7_1 -> 3
            BADGE_5_1 -> 2
            BADGE_STEREO -> 1
            else -> 0
        }
}

private const val ROLE_SERVER = "server"
private const val SCHEME_HTTP = "http"
private const val SCHEME_HTTPS = "https"
private const val HTTP_PREFIX = "http://"
private const val HTTPS_PREFIX = "https://"
private const val DEFAULT_PLEX_SERVER_NAME = "Plex Media Server"
private const val IMDB_GUID_PREFIX = "imdb://"

private const val POSTER_WIDTH = 480
private const val POSTER_HEIGHT = 720
private const val BACKDROP_WIDTH = 1920
private const val BACKDROP_HEIGHT = 1080

private const val STREAM_TYPE_VIDEO = 1
private const val STREAM_TYPE_AUDIO = 2

private const val MIN_4K_WIDTH = 3800
private const val MIN_4K_HEIGHT = 2100
private const val MIN_1080P_WIDTH = 1900
private const val MIN_1080P_HEIGHT = 1000
private const val MIN_720P_WIDTH = 1200
private const val MIN_720P_HEIGHT = 700

private const val TRC_PQ = "smpte2084"
private const val TRC_HLG = "arib-std-b67"

private const val BADGE_4K = "4K"
private const val BADGE_1080P = "1080p"
private const val BADGE_720P = "720p"
private const val BADGE_480P = "480p"
private const val BADGE_DOLBY_VISION = "Dolby Vision"
private const val BADGE_HDR = "HDR"

private const val BADGE_DOLBY_ATMOS = "Dolby Atmos"
private const val BADGE_DTS_X = "DTS:X"
private const val BADGE_TRUEHD_7_1 = "TrueHD 7.1"
private const val BADGE_TRUEHD_5_1 = "TrueHD 5.1"
private const val BADGE_TRUEHD = "TrueHD"
private const val BADGE_DTS_HD = "DTS-HD"
private const val BADGE_7_1 = "7.1"
private const val BADGE_5_1 = "5.1"
private const val BADGE_STEREO = "Stereo"
private const val BADGE_MONO = "Mono"

private const val CHANNELS_7_1 = 8
private const val CHANNELS_5_1 = 6
private const val CHANNELS_STEREO = 2
private const val CHANNELS_MONO = 1
