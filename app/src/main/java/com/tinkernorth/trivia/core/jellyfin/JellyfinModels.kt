// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.jellyfin

import com.tinkernorth.trivia.core.net.AddressScope
import com.tinkernorth.trivia.core.net.addressScopeOf
import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.isWellFormedAuthority
import com.tinkernorth.trivia.core.net.splitUriReference
import kotlinx.serialization.Serializable

/** Persisted connection details for an authenticated Jellyfin server session. */
@Serializable
data class JellyfinServerConfig(
    val serverUrl: String,
    val serverName: String,
    val serverId: String,
    val userId: String,
    val userName: String,
    val accessToken: String,
    val deviceId: String,
)

/** Unauthenticated server identity returned by `/System/Info/Public`. */
data class PublicServerInfo(
    val id: String,
    val serverName: String,
    val version: String = "",
    val localAddress: String? = null,
    val startupWizardCompleted: Boolean = true,
)

/** A Jellyfin server announced over UDP LAN discovery (port 7359). */
data class DiscoveredJellyfinServer(
    val id: String,
    val name: String,
    val address: String,
)

/** A movie item ready for browsing and launch from either a live Jellyfin library or demo catalog. */
data class JellyfinMovie(
    val id: String,
    val name: String,
    val year: Int?,
    val runtimeTicks: Long?,
    val officialRating: String?,
    val communityRating: Double?,
    val overview: String?,
    val genres: List<String>,
    val primaryImageUrl: String?,
    val backdropImageUrl: String?,
    val videoBadge: String?,
    val audioBadge: String?,
    val played: Boolean,
    val isDemo: Boolean = false,
) {
    /** Whole runtime minutes derived from Jellyfin ticks (10,000,000 ticks/sec), or null when unknown. */
    fun runtimeMinutes(): Int? {
        val ticks = runtimeTicks ?: return null
        if (ticks <= 0L) return null
        return (ticks / TICKS_PER_MINUTE).toInt().takeIf { it > 0 }
    }

    /** Human-readable runtime such as `"1h 56m"`, `"2h"`, or `"48m"`, or null when unknown. */
    fun formattedRuntime(): String? {
        val minutes = runtimeMinutes() ?: return null
        val hours = minutes / MINUTES_PER_HOUR
        val remaining = minutes % MINUTES_PER_HOUR
        return when {
            hours > 0 && remaining > 0 -> "${hours}h ${remaining}m"
            hours > 0 -> "${hours}h"
            else -> "${remaining}m"
        }
    }

    companion object {
        const val TICKS_PER_MINUTE: Long = 600_000_000L
        private const val MINUTES_PER_HOUR = 60
    }
}

/** Library browse filters supported when querying movies from Jellyfin. */
enum class JellyfinMovieFilter {
    ALL,
    RECENTLY_ADDED,
    UNWATCHED,
    FAVORITES,
}

/** One incremental page of movies returned by [JellyfinClient.fetchMoviesPage]. */
data class JellyfinMoviesPage(
    val movies: List<JellyfinMovie>,
    val totalRecordCount: Int?,
    val nextStartIndex: Int?,
    val hasMore: Boolean,
)

/** Active Quick Connect pairing code and authorization state. */
data class QuickConnectState(
    val secret: String,
    val code: String,
    val authenticated: Boolean,
)

/** A connected Jellyfin client session reported by `/Sessions`. */
data class JellyfinSession(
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

/** Structured failure modes returned by Jellyfin URL validation and API calls. */
sealed interface JellyfinFailure {
    data object InvalidUrl : JellyfinFailure

    data object LocalNetworkRequired : JellyfinFailure

    data class Unreachable(
        val detail: String,
    ) : JellyfinFailure

    data object Unauthorized : JellyfinFailure

    data object QuickConnectDisabled : JellyfinFailure

    data class Http(
        val code: Int,
    ) : JellyfinFailure

    data object InvalidResponse : JellyfinFailure

    data object Timeout : JellyfinFailure
}

/** Outcome of a Jellyfin operation that never throws across layer boundaries. */
sealed interface JellyfinResult<out T> {
    data class Success<out T>(
        val value: T,
    ) : JellyfinResult<T>

    data class Error(
        val failure: JellyfinFailure,
    ) : JellyfinResult<Nothing>
}

/**
 * Normalizes and validates user-entered Jellyfin server addresses.
 *
 * Bare local addresses such as `192.168.1.50`, `localhost`, or `media.local` default to
 * `http://<host>:8096`; domain names such as `jellyfin.home.arpa` default to `https://<host>`.
 * Explicit schemes (`http` or `https`), ports, and reverse-proxy base paths are preserved with
 * trailing slashes stripped.
 */
object JellyfinUrlNormalizer {
    const val DEFAULT_HTTP_PORT = 8096

    /** Normalizes [input] into a canonical base URL without a trailing slash, or [JellyfinFailure.InvalidUrl]. */
    fun normalize(input: String): JellyfinResult<String> {
        val trimmed = input.trim()
        val candidate = prepareCandidate(trimmed) ?: return JellyfinResult.Error(JellyfinFailure.InvalidUrl)
        val parsed = parseNormalized(candidate.url, candidate.hadExplicitScheme)
        return if (parsed != null) {
            JellyfinResult.Success(parsed)
        } else {
            JellyfinResult.Error(JellyfinFailure.InvalidUrl)
        }
    }

    /** Convenience wrapper returning the normalized URL string or null when [input] is invalid. */
    fun normalizeOrNull(input: String): String? = (normalize(input) as? JellyfinResult.Success)?.value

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
        val labels = stripped.split('.')
        return labels.all(::isValidDnsLabel)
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
