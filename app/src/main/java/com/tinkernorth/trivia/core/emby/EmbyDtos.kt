// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.emby

import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceMovie
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class EmbyPublicServerInfoDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("ServerName") val serverName: String? = null,
    @SerialName("Version") val version: String? = null,
)

@Serializable
internal data class EmbyPasswordAuthRequestDto(
    @SerialName("Username") val username: String,
    @SerialName("Pw") val password: String,
)

@Serializable
internal data class EmbyAuthResultDto(
    @SerialName("User") val user: EmbyUserDto? = null,
    @SerialName("AccessToken") val accessToken: String? = null,
    @SerialName("ServerId") val serverId: String? = null,
    @SerialName("ServerName") val serverName: String? = null,
)

@Serializable
internal data class EmbyUserDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("ServerId") val serverId: String? = null,
    @SerialName("Policy") val policy: EmbyUserPolicyDto? = null,
)

@Serializable
internal data class EmbyUserPolicyDto(
    @SerialName("IsDisabled") val isDisabled: Boolean? = null,
    @SerialName("IsAdministrator") val isAdministrator: Boolean? = null,
)

@Serializable
internal data class EmbyItemsResponseDto(
    @SerialName("Items") val items: List<EmbyMovieItemDto> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int? = null,
    @SerialName("StartIndex") val startIndex: Int? = null,
)

@Serializable
internal data class EmbyMovieItemDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("OfficialRating") val officialRating: String? = null,
    @SerialName("CommunityRating") val communityRating: Double? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("Genres") val genres: List<String>? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String?>? = null,
    @SerialName("BackdropImageTags") val backdropImageTags: List<String>? = null,
    @SerialName("UserData") val userData: EmbyMovieUserDataDto? = null,
    @SerialName("MediaStreams") val mediaStreams: List<EmbyMediaStreamDto>? = null,
    @SerialName("MediaSources") val mediaSources: List<EmbyMediaSourceDto>? = null,
    @SerialName("ProviderIds") val providerIds: Map<String, String?>? = null,
)

@Serializable
internal data class EmbyMovieUserDataDto(
    @SerialName("Played") val played: Boolean? = null,
    @SerialName("IsFavorite") val isFavorite: Boolean? = null,
)

@Serializable
internal data class EmbyMediaSourceDto(
    @SerialName("MediaStreams") val mediaStreams: List<EmbyMediaStreamDto>? = null,
)

@Serializable
internal data class EmbyMediaStreamDto(
    @SerialName("Type") val type: String? = null,
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
    @SerialName("VideoRange") val videoRange: String? = null,
    @SerialName("VideoRangeType") val videoRangeType: String? = null,
    @SerialName("ExtendedVideoType") val extendedVideoType: String? = null,
    @SerialName("VideoDoViTitle") val videoDoViTitle: String? = null,
    @SerialName("Codec") val codec: String? = null,
    @SerialName("Profile") val profile: String? = null,
    @SerialName("Channels") val channels: Int? = null,
    @SerialName("ChannelLayout") val channelLayout: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("IsDefault") val isDefault: Boolean? = null,
)

@Serializable
internal data class EmbySessionDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Client") val client: String? = null,
    @SerialName("DeviceId") val deviceId: String? = null,
    @SerialName("DeviceName") val deviceName: String? = null,
    @SerialName("UserId") val userId: String? = null,
    @SerialName("RemoteEndPoint") val remoteEndPoint: String? = null,
    @SerialName("LastActivityDate") val lastActivityDate: String? = null,
    @SerialName("SupportsRemoteControl") val supportsRemoteControl: Boolean? = null,
    @SerialName("NowPlayingItem") val nowPlayingItem: EmbyNowPlayingItemDto? = null,
)

@Serializable
internal data class EmbyNowPlayingItemDto(
    @SerialName("Id") val id: String? = null,
)

internal fun EmbyMovieItemDto.toSourceMovie(
    apiBaseUrl: String,
    serverId: String?,
    encodeParam: (String) -> String,
): SourceMovie? {
    val itemId = id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val title = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val encodedId = encodeParam(itemId)
    val primaryTag = imageTags?.get(PRIMARY_IMAGE_KEY)?.trim()?.takeIf { it.isNotEmpty() }
    val backdropTag = backdropImageTags?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    val streams = EmbyMediaBadges.collectStreams(this)
    val imdbId =
        providerIds
            ?.entries
            ?.firstOrNull { it.key.equals(PROVIDER_IMDB_KEY, ignoreCase = true) && !it.value.isNullOrBlank() }
            ?.value
            ?.trim()
    return SourceMovie(
        id = itemId,
        sourceKind = MediaSourceKind.EMBY,
        name = title,
        year = productionYear?.takeIf { it > 0 },
        runtimeTicks = runTimeTicks?.takeIf { it > 0L },
        officialRating = officialRating?.trim()?.takeIf { it.isNotEmpty() },
        communityRating = communityRating?.takeIf { it.isFinite() && it >= 0.0 },
        overview = overview?.trim()?.takeIf { it.isNotEmpty() },
        genres = genres.orEmpty().map { it.trim() }.filter { it.isNotEmpty() },
        primaryImageUrl =
            primaryTag?.let { "$apiBaseUrl/Items/$encodedId/Images/Primary?fillWidth=480&quality=90&tag=${encodeParam(it)}" },
        backdropImageUrl =
            backdropTag?.let { "$apiBaseUrl/Items/$encodedId/Images/Backdrop/0?maxWidth=1920&quality=92&tag=${encodeParam(it)}" },
        videoBadge = EmbyMediaBadges.extractVideoBadge(streams),
        audioBadge = EmbyMediaBadges.extractAudioBadge(streams),
        played = userData?.played == true,
        isDemo = false,
        serverIdentifier = serverId?.trim()?.takeIf { it.isNotEmpty() },
        imdbId = imdbId,
    )
}

internal fun EmbySessionDto.toDomainSession(): EmbySession? {
    val sessionId = id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return EmbySession(
        sessionId = sessionId,
        client = client?.trim().orEmpty(),
        deviceName = deviceName?.trim().orEmpty(),
        supportsRemoteControl = supportsRemoteControl == true,
        nowPlayingItemId = nowPlayingItem?.id?.trim()?.takeIf { it.isNotEmpty() },
        deviceId = deviceId?.trim().orEmpty(),
        userId = userId?.trim()?.takeIf { it.isNotEmpty() },
        remoteEndPoint = remoteEndPoint?.trim()?.takeIf { it.isNotEmpty() },
        lastActivityDate = lastActivityDate?.trim()?.takeIf { it.isNotEmpty() },
    )
}

internal object EmbyMediaBadges {
    fun collectStreams(item: EmbyMovieItemDto): List<EmbyMediaStreamDto> {
        val direct = item.mediaStreams.orEmpty()
        if (direct.isNotEmpty()) return direct
        return item.mediaSources.orEmpty().flatMap { it.mediaStreams.orEmpty() }
    }

    fun extractVideoBadge(streams: List<EmbyMediaStreamDto>): String? {
        val video = streams.firstOrNull { it.type.equals(STREAM_TYPE_VIDEO, ignoreCase = true) } ?: return null
        val resolution = resolveVideoResolution(video)
        val dynamicRange = resolveDynamicRange(video)
        return when {
            resolution != null && dynamicRange != null -> "$resolution $dynamicRange"
            resolution != null -> resolution
            else -> dynamicRange
        }
    }

    fun extractAudioBadge(streams: List<EmbyMediaStreamDto>): String? {
        val audioStreams = streams.filter { it.type.equals(STREAM_TYPE_AUDIO, ignoreCase = true) }
        if (audioStreams.isEmpty()) return null
        val candidates = audioStreams.filter { it.isDefault == true }.ifEmpty { audioStreams }
        return candidates
            .mapNotNull { stream -> formatAudioBadge(stream)?.let { badge -> badge to audioRank(badge) } }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun resolveVideoResolution(video: EmbyMediaStreamDto): String? {
        val width = video.width ?: 0
        val height = video.height ?: 0
        val title = video.displayTitle.orEmpty()
        return when {
            width >= MIN_4K_WIDTH || height >= MIN_4K_HEIGHT -> BADGE_4K
            width >= MIN_1080P_WIDTH || height >= MIN_1080P_HEIGHT -> BADGE_1080P
            width >= MIN_720P_WIDTH || height >= MIN_720P_HEIGHT -> BADGE_720P
            title.contains("4K", ignoreCase = true) || title.contains("2160p", ignoreCase = true) -> BADGE_4K
            title.contains("1080p", ignoreCase = true) -> BADGE_1080P
            else -> null
        }
    }

    private fun resolveDynamicRange(video: EmbyMediaStreamDto): String? {
        val combined =
            listOfNotNull(
                video.videoRangeType,
                video.videoRange,
                video.extendedVideoType,
                video.displayTitle,
            ).joinToString(" ")
        val isDolbyVision =
            combined.contains("DOVI", ignoreCase = true) ||
                combined.contains("DolbyVision", ignoreCase = true) ||
                combined.contains("Dolby Vision", ignoreCase = true) ||
                !video.videoDoViTitle.isNullOrBlank()
        val isHdr =
            combined.contains("HDR", ignoreCase = true) ||
                combined.contains("HLG", ignoreCase = true) ||
                combined.contains("HyperLogGamma", ignoreCase = true)
        return when {
            isDolbyVision -> BADGE_DOLBY_VISION
            isHdr -> BADGE_HDR
            else -> null
        }
    }

    private fun formatAudioBadge(stream: EmbyMediaStreamDto): String? {
        val combined = listOfNotNull(stream.profile, stream.displayTitle, stream.title).joinToString(" ")
        val codec = stream.codec.orEmpty()
        val channels = stream.channels ?: 0
        val layout = stream.channelLayout.orEmpty()
        return when {
            combined.contains("Atmos", ignoreCase = true) -> BADGE_DOLBY_ATMOS
            codec.equals("truehd", ignoreCase = true) || combined.contains("TrueHD", ignoreCase = true) ->
                formatTrueHdBadge(channels, layout)
            combined.contains("DTS:X", ignoreCase = true) || combined.contains("DTS-X", ignoreCase = true) -> BADGE_DTS_X
            isDtsHd(codec, combined) -> BADGE_DTS_HD
            else -> formatChannelBadge(channels, layout)
        }
    }

    private fun formatTrueHdBadge(
        channels: Int,
        layout: String,
    ): String =
        when {
            channels >= CHANNELS_7_1 || layout.equals("7.1", ignoreCase = true) -> BADGE_TRUEHD_7_1
            channels >= CHANNELS_5_1 || layout.equals("5.1", ignoreCase = true) -> BADGE_TRUEHD_5_1
            else -> BADGE_TRUEHD
        }

    private fun isDtsHd(
        codec: String,
        combined: String,
    ): Boolean =
        combined.contains("DTS-HD", ignoreCase = true) ||
            (codec.equals("dts", ignoreCase = true) && combined.contains("MA", ignoreCase = true))

    private fun formatChannelBadge(
        channels: Int,
        layout: String,
    ): String? =
        when {
            channels >= CHANNELS_7_1 || layout.equals("7.1", ignoreCase = true) -> BADGE_7_1
            channels >= CHANNELS_5_1 || layout.equals("5.1", ignoreCase = true) -> BADGE_5_1
            channels == CHANNELS_STEREO ||
                layout.equals("stereo", ignoreCase = true) ||
                layout.equals("2.0", ignoreCase = true) -> BADGE_STEREO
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

private const val PRIMARY_IMAGE_KEY = "Primary"
private const val PROVIDER_IMDB_KEY = "Imdb"
private const val STREAM_TYPE_VIDEO = "Video"
private const val STREAM_TYPE_AUDIO = "Audio"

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
