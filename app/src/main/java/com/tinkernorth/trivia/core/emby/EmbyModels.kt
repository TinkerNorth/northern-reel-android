// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.emby

import com.tinkernorth.trivia.core.net.AddressScope
import com.tinkernorth.trivia.core.net.addressScopeOf
import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.isWellFormedAuthority
import com.tinkernorth.trivia.core.net.splitUriReference
import kotlinx.serialization.Serializable

/** Persisted connection details for an authenticated Emby server session. */
@Serializable
data class EmbyServerConfig(
    val serverUrl: String,
    val serverName: String,
    val serverId: String,
    val userId: String,
    val userName: String,
    val accessToken: String,
    val deviceId: String,
)

/** An Emby server announced over UDP LAN discovery (port 7359). */
data class DiscoveredEmbyServer(
    val id: String,
    val name: String,
    val address: String,
)

/** Unauthenticated server identity returned by `/emby/System/Info/Public`. */
data class EmbyPublicServerInfo(
    val id: String,
    val serverName: String,
    val version: String = "",
)

/** A connected Emby client session reported by `/emby/Sessions`. */
data class EmbySession(
    val sessionId: String,
    val client: String,
    val deviceName: String,
    val supportsRemoteControl: Boolean,
    val nowPlayingItemId: String?,
    val deviceId: String = "",
    val userId: String? = null,
    val remoteEndPoint: String? = null,
    val lastActivityDate: String? = null,
)

/** Structured failure modes returned by Emby URL validation and API calls. */
sealed interface EmbyFailure {
    data object InvalidUrl : EmbyFailure

    data object LocalNetworkRequired : EmbyFailure

    data class Unreachable(
        val detail: String,
    ) : EmbyFailure

    data object Unauthorized : EmbyFailure

    data class Http(
        val code: Int,
    ) : EmbyFailure

    data object InvalidResponse : EmbyFailure

    data object Timeout : EmbyFailure
}

/** Outcome of an Emby operation that never throws across layer boundaries. */
sealed interface EmbyResult<out T> {
    data class Success<out T>(
        val value: T,
    ) : EmbyResult<T>

    data class Error(
        val failure: EmbyFailure,
    ) : EmbyResult<Nothing>
}

/**
 * Normalizes and validates user-entered Emby server addresses.
 *
 * Bare local addresses such as `192.168.1.50`, `localhost`, or `emby.local` default to
 * `http://<host>:8096`; domain names such as `emby.example.com` default to `https://<host>`.
 * Explicit schemes (`http` or `https`), ports, and reverse-proxy base paths are preserved with
 * trailing slashes stripped.
 */
object EmbyUrlNormalizer {
    const val DEFAULT_HTTP_PORT = 8096

    /** Normalizes [input] into a canonical base URL without a trailing slash, or [EmbyFailure.InvalidUrl]. */
    fun normalize(input: String): EmbyResult<String> {
        val trimmed = input.trim()
        val candidate = prepareCandidate(trimmed) ?: return EmbyResult.Error(EmbyFailure.InvalidUrl)
        val parsed = parseNormalized(candidate.url, candidate.hadExplicitScheme)
        return if (parsed != null) {
            EmbyResult.Success(parsed)
        } else {
            EmbyResult.Error(EmbyFailure.InvalidUrl)
        }
    }

    /** Convenience wrapper returning the normalized URL string or null when [input] is invalid. */
    fun normalizeOrNull(input: String): String? = (normalize(input) as? EmbyResult.Success)?.value

    /**
     * True when [url] may be contacted over plain HTTP: private/loopback/link-local IP literals,
     * `localhost`, `.local`, `.home.arpa`, `.lan`, `.home`, `.internal`, or single-label LAN hostnames.
     */
    fun isCleartextHostAllowed(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        return isPrivateOrLocalHost(host) || isLocalDnsName(host)
    }

    /**
     * True when reaching [url] crosses onto another device on the local network and therefore
     * requires `ACCESS_LOCAL_NETWORK` on Android 17+ (private/link-local IPs, `.local`,
     * `.home.arpa`, `.lan`, `.home`, `.internal`, and single-label LAN hostnames, excluding
     * loopback on this device).
     */
    fun requiresLocalNetworkPermission(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        val isLoopback = isLoopbackName(host) || addressScopeOf(host) == AddressScope.Loopback
        return !isLoopback && (isPrivateOrLocalHost(host) || isLocalDnsName(host))
    }

    internal fun extractNormalizedHost(url: String): String? {
        val authority = splitUriReference(url).authority ?: return null
        return hostOf(authority)?.lowercase()?.removeSuffix(".")
    }

    private fun prepareCandidate(trimmed: String): PreparedInput? {
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH || hasForbiddenChars(trimmed)) return null
        if ("://" in trimmed) return PreparedInput(trimmed, hadExplicitScheme = true)
        val wrapped = if (isBareIpv6Literal(trimmed)) "[$trimmed]" else trimmed
        if (hasNonHttpSchemePrefix(wrapped)) return null
        val provisional = "$HTTPS_SCHEME://$wrapped"
        val host = extractNormalizedHost(provisional) ?: return null
        val defaultScheme = if (isPrivateOrLocalHost(host)) HTTP_SCHEME else HTTPS_SCHEME
        return PreparedInput("$defaultScheme://$wrapped", hadExplicitScheme = false)
    }

    private fun parseNormalized(
        candidate: String,
        hadExplicitScheme: Boolean,
    ): String? {
        val parts = splitUriReference(candidate)
        val scheme = parts.scheme?.lowercase()
        val authority = parts.authority.orEmpty()
        val host = hostOf(authority)?.lowercase()
        if (!isValidParts(scheme, authority, host, parts.query, parts.fragment)) return null
        val resolvedHost = host ?: return null
        val port = extractValidPort(authority) ?: return null
        val shouldApplyDefaultPort = !hadExplicitScheme && scheme == HTTP_SCHEME && port == NO_PORT
        val finalPort = if (shouldApplyDefaultPort) DEFAULT_HTTP_PORT else port
        val formattedHost = if (':' in resolvedHost) "[$resolvedHost]" else resolvedHost
        val formattedAuthority = if (finalPort == NO_PORT) formattedHost else "$formattedHost:$finalPort"
        val cleanPath = parts.path.trimEnd('/')
        return "$scheme://$formattedAuthority$cleanPath"
    }

    private fun isValidParts(
        scheme: String?,
        authority: String,
        host: String?,
        query: String?,
        fragment: String?,
    ): Boolean {
        val validScheme = scheme == HTTP_SCHEME || scheme == HTTPS_SCHEME
        val validAuthority = '@' !in authority && isWellFormedAuthority(authority)
        val validHost = host != null && isValidHost(host)
        return validScheme && validAuthority && validHost && query == null && fragment == null
    }

    private fun isValidHost(host: String): Boolean {
        if (host.isEmpty()) return false
        if (addressScopeOf(host) != null) return true
        if (':' in host) return false
        val stripped = host.removeSuffix(".")
        if (stripped.isEmpty() || stripped.startsWith('.') || ".." in stripped) return false
        return stripped.split('.').all(::isValidDnsLabel)
    }

    private fun isValidDnsLabel(label: String): Boolean {
        if (label.isEmpty() || label.length > MAX_DNS_LABEL_LENGTH) return false
        if (label.startsWith('-') || label.endsWith('-')) return false
        return label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
    }

    private fun extractValidPort(authority: String): Int? {
        val afterHost = if (authority.startsWith('[')) authority.substringAfter(']') else authority
        if (':' !in afterHost) return NO_PORT
        val rawPort = afterHost.substringAfter(':')
        if (rawPort.isEmpty() || !rawPort.all { it in '0'..'9' }) return null
        val parsed = rawPort.toIntOrNull() ?: return null
        return parsed.takeIf { it in MIN_PORT..MAX_PORT }
    }

    private fun hasForbiddenChars(value: String): Boolean = value.any { it <= ' ' || it == '\u007F' }

    private fun isBareIpv6Literal(value: String): Boolean =
        !value.startsWith('[') &&
            '/' !in value &&
            value.count { it == ':' } >= 2 &&
            addressScopeOf(value) != null

    // Distinguishes "javascript:alert(1)" or "file:/etc/passwd" from "host:8096/path".
    private fun hasNonHttpSchemePrefix(value: String): Boolean {
        if (value.startsWith('[')) return false
        val firstSlash = value.indexOf('/').let { if (it < 0) value.length else it }
        val colon = value.indexOf(':')
        if (colon < 0 || colon >= firstSlash) return false
        val portCandidate = value.substring(colon + 1, firstSlash)
        return portCandidate.isEmpty() || !portCandidate.all { it in '0'..'9' }
    }

    private fun isPrivateOrLocalHost(host: String): Boolean =
        isLoopbackName(host) || host.endsWith(MDNS_SUFFIX) || addressScopeOf(host) in LOCAL_SCOPES

    private fun isLocalDnsName(host: String): Boolean = '.' !in host || LOCAL_DNS_SUFFIXES.any { host.endsWith(it) }

    private fun isLoopbackName(host: String): Boolean = host == LOCALHOST || host.endsWith(".$LOCALHOST")

    private data class PreparedInput(
        val url: String,
        val hadExplicitScheme: Boolean,
    )

    private val LOCAL_SCOPES = setOf(AddressScope.Loopback, AddressScope.LocalNetwork)
    private val LOCAL_DNS_SUFFIXES = listOf(".home.arpa", ".lan", ".home", ".internal")
    private const val HTTP_SCHEME = "http"
    private const val HTTPS_SCHEME = "https"
    private const val LOCALHOST = "localhost"
    private const val MDNS_SUFFIX = ".local"
    private const val NO_PORT = -1
    private const val MIN_PORT = 1
    private const val MAX_PORT = 65_535
    private const val MAX_DNS_LABEL_LENGTH = 63
    private const val MAX_URL_LENGTH = 2048
}

/**
 * Pure package identifiers and strict local-device session selection helpers for Emby playback.
 */
object EmbyIntents {
    const val EMBY_TV_PACKAGE = "tv.emby.embyatv"
    const val EMBY_MOBILE_PACKAGE = "com.mb.android"

    const val EXTRA_ITEM_ID = "ItemId"
    const val EXTRA_USER_ID = "UserId"

    /**
     * True when [session] identifies a remote-controllable Emby or Android TV client
     * (excluding browser web sessions).
     */
    fun isRemoteEmbyTvSession(session: EmbySession): Boolean {
        if (!session.supportsRemoteControl) return false
        if (session.client.contains(CLIENT_WEB, ignoreCase = true)) return false
        return session.client.contains(CLIENT_EMBY, ignoreCase = true) ||
            session.client.contains(CLIENT_ANDROID_TV_SPACED, ignoreCase = true) ||
            session.client.contains(CLIENT_ANDROID_TV_COMPACT, ignoreCase = true)
    }

    /** True when any local-device Emby TV session is already playing [targetMovieId]. */
    fun isAlreadyPlayingTarget(
        sessions: List<EmbySession>,
        targetMovieId: String,
        ownDeviceId: String = "",
        localDeviceName: String? = null,
    ): Boolean =
        matchingLocalEmbyTvSessions(sessions, ownDeviceId, localDeviceName)
            .any { it.nowPlayingItemId == targetMovieId }

    /**
     * Selects the Emby TV session belonging strictly to **this** TV device so remote `PlayNow`
     * never starts playback on another TV on the network.
     *
     * Matches strictly in three tiers:
     * 1. Both [localDeviceName] and the same `RemoteEndPoint` IP as this app's own session (`ownDeviceId`).
     * 2. Exact [localDeviceName] match.
     * 3. Exact `RemoteEndPoint` IP match with this app's own session (handles custom device renames).
     *
     * Returns `null` when no session matches this device or when this device is already playing [targetMovieId].
     */
    fun selectLocalEmbyTvSession(
        sessions: List<EmbySession>,
        targetMovieId: String,
        ownDeviceId: String,
        localDeviceName: String?,
        userId: String? = null,
    ): EmbySession? {
        val localCandidates = matchingLocalEmbyTvSessions(sessions, ownDeviceId, localDeviceName)
        if (localCandidates.isEmpty()) return null
        if (localCandidates.any { it.nowPlayingItemId == targetMovieId }) return null
        return localCandidates
            .sortedWith(
                compareByDescending<EmbySession> { !userId.isNullOrBlank() && it.userId == userId }
                    .thenByDescending { it.lastActivityDate.orEmpty() },
            ).firstOrNull()
    }

    private fun matchingLocalEmbyTvSessions(
        sessions: List<EmbySession>,
        ownDeviceId: String,
        localDeviceName: String?,
    ): List<EmbySession> {
        val trimmedOwnId = ownDeviceId.trim()
        val trimmedLocalName = localDeviceName?.trim()?.takeIf { it.isNotEmpty() }
        val ownEndPoint =
            trimmedOwnId
                .takeIf { it.isNotEmpty() }
                ?.let { ownId ->
                    sessions
                        .firstOrNull { it.deviceId.equals(ownId, ignoreCase = true) }
                        ?.remoteEndPoint
                        ?.let(::normalizeEndPoint)
                }

        val tvSessions =
            sessions.filter { session ->
                isRemoteEmbyTvSession(session) &&
                    (trimmedOwnId.isEmpty() || !session.deviceId.equals(trimmedOwnId, ignoreCase = true))
            }
        if (tvSessions.isEmpty()) return emptyList()

        fun matchesName(session: EmbySession): Boolean =
            trimmedLocalName != null && session.deviceName.trim().equals(trimmedLocalName, ignoreCase = true)

        fun matchesIp(session: EmbySession): Boolean {
            val candidateIp = session.remoteEndPoint?.let(::normalizeEndPoint) ?: return false
            return ownEndPoint != null && candidateIp.equals(ownEndPoint, ignoreCase = true)
        }

        val both = tvSessions.filter { matchesName(it) && matchesIp(it) }
        if (both.isNotEmpty()) return both

        val byName = tvSessions.filter(::matchesName)
        if (byName.isNotEmpty()) return byName

        return tvSessions.filter(::matchesIp)
    }

    private fun normalizeEndPoint(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith(IPV4_MAPPED_PREFIX, ignoreCase = true)) {
            trimmed.substring(IPV4_MAPPED_PREFIX.length).takeIf { it.isNotEmpty() }
        } else {
            trimmed
        }
    }

    private const val CLIENT_EMBY = "Emby"
    private const val CLIENT_ANDROID_TV_SPACED = "Android TV"
    private const val CLIENT_ANDROID_TV_COMPACT = "AndroidTV"
    private const val CLIENT_WEB = "Web"
    private const val IPV4_MAPPED_PREFIX = "::ffff:"
}
