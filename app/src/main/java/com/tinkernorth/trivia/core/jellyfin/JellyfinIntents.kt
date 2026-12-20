// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.jellyfin

/** Pure launch parameters for starting playback in a Jellyfin client app on Android. */
data class JellyfinLaunchSpec(
    val packageName: String,
    val activityClassName: String?,
    val itemId: String,
    val playNow: Boolean,
    val userId: String?,
)

/**
 * Pure intent specifications and remote-session selection helpers for Jellyfin Android TV playback.
 */
object JellyfinIntents {
    const val JELLYFIN_TV_PACKAGE = "org.jellyfin.androidtv"
    const val JELLYFIN_TV_STARTUP_ACTIVITY = "org.jellyfin.androidtv.ui.startup.StartupActivity"
    const val JELLYFIN_MOBILE_PACKAGE = "org.jellyfin.mobile"

    const val EXTRA_ITEM_ID = "ItemId"
    const val EXTRA_PLAY_NOW = "PlayNow"
    const val EXTRA_USER_ID = "UserId"

    /** Builds the explicit component launch specification for Jellyfin Android TV's StartupActivity. */
    fun androidTvSpec(
        movieId: String,
        userId: String?,
    ): JellyfinLaunchSpec =
        JellyfinLaunchSpec(
            packageName = JELLYFIN_TV_PACKAGE,
            activityClassName = JELLYFIN_TV_STARTUP_ACTIVITY,
            itemId = movieId,
            playNow = true,
            userId = userId?.trim()?.takeIf { it.isNotEmpty() },
        )

    /** True when [session] identifies a Jellyfin Android TV client capable of receiving PlayNow commands. */
    fun isRemoteAndroidTvSession(session: JellyfinSession): Boolean =
        session.supportsRemoteControl &&
            (
                session.client.contains(CLIENT_ANDROID_TV_SPACED, ignoreCase = true) ||
                    session.client.contains(CLIENT_ANDROID_TV_COMPACT, ignoreCase = true)
            )

    /** True when any local-device Android TV session is already playing [targetMovieId]. */
    fun isAlreadyPlayingTarget(
        sessions: List<JellyfinSession>,
        targetMovieId: String,
        ownDeviceId: String = "",
        localDeviceName: String? = null,
    ): Boolean =
        matchingLocalAndroidTvSessions(sessions, ownDeviceId, localDeviceName)
            .any { it.nowPlayingItemId == targetMovieId }

    /**
     * Selects the Jellyfin Android TV session belonging strictly to **this** TV device so remote
     * `PlayNow` never starts playback on another TV on the network.
     *
     * Matches by:
     * 1. Both [localDeviceName] and the same `RemoteEndPoint` IP as this app's own session (`ownDeviceId`).
     * 2. Exact [localDeviceName] match (matching Jellyfin SDK's `Settings.Global.DEVICE_NAME` / model formula).
     * 3. Exact `RemoteEndPoint` IP match with this app's own session (handles custom dashboard device renames).
     *
     * Returns `null` when no session matches this device or when this device is already playing [targetMovieId].
     */
    fun selectLocalAndroidTvSession(
        sessions: List<JellyfinSession>,
        targetMovieId: String,
        ownDeviceId: String,
        localDeviceName: String?,
        userId: String? = null,
    ): JellyfinSession? {
        val localCandidates = matchingLocalAndroidTvSessions(sessions, ownDeviceId, localDeviceName)
        if (localCandidates.isEmpty()) return null
        if (localCandidates.any { it.nowPlayingItemId == targetMovieId }) return null
        return localCandidates
            .sortedWith(
                compareByDescending<JellyfinSession> { !userId.isNullOrBlank() && it.userId == userId }
                    .thenByDescending { it.lastActivityDate.orEmpty() },
            ).firstOrNull()
    }

    private fun matchingLocalAndroidTvSessions(
        sessions: List<JellyfinSession>,
        ownDeviceId: String,
        localDeviceName: String?,
    ): List<JellyfinSession> {
        val trimmedOwnId = ownDeviceId.trim()
        val trimmedLocalName = localDeviceName?.trim()?.takeIf { it.isNotEmpty() }
        val ownEndPoint =
            trimmedOwnId
                .takeIf { it.isNotEmpty() }
                ?.let { ownId ->
                    sessions
                        .firstOrNull { it.deviceId.equals(ownId, ignoreCase = true) }
                        ?.remoteEndPoint
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                }

        val tvSessions =
            sessions.filter { session ->
                isRemoteAndroidTvSession(session) &&
                    (trimmedOwnId.isEmpty() || !session.deviceId.equals(trimmedOwnId, ignoreCase = true))
            }
        if (tvSessions.isEmpty()) return emptyList()

        fun matchesName(session: JellyfinSession): Boolean =
            trimmedLocalName != null && session.deviceName.trim().equals(trimmedLocalName, ignoreCase = true)

        fun matchesIp(session: JellyfinSession): Boolean =
            ownEndPoint != null &&
                !session.remoteEndPoint.isNullOrBlank() &&
                session.remoteEndPoint.trim().equals(ownEndPoint, ignoreCase = true)

        val both = tvSessions.filter { matchesName(it) && matchesIp(it) }
        if (both.isNotEmpty()) return both

        val byName = tvSessions.filter(::matchesName)
        if (byName.isNotEmpty()) return byName

        return tvSessions.filter(::matchesIp)
    }

    private const val CLIENT_ANDROID_TV_SPACED = "Android TV"
    private const val CLIENT_ANDROID_TV_COMPACT = "AndroidTV"
}
