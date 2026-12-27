// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.plex

import com.tinkernorth.trivia.core.net.AddressScope
import com.tinkernorth.trivia.core.net.addressScopeOf
import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.isWellFormedAuthority
import com.tinkernorth.trivia.core.net.splitUriReference
import kotlinx.serialization.Serializable
import java.net.URLEncoder

/** Persisted connection details for an authenticated Plex Media Server session. */
@Serializable
data class PlexServerConfig(
    val serverUrl: String,
    val serverName: String,
    val machineIdentifier: String,
    val authToken: String,
    val clientIdentifier: String,
    val movieSectionKeys: List<String> = emptyList(),
)

/** Active plex.tv 4-character PIN OAuth pairing state. */
data class PlexPinState(
    val pinId: Long,
    val code: String,
    val authToken: String?,
    val expiresAt: String?,
)

/** A Plex Media Server resource returned by `plex.tv/api/v2/resources`. */
data class PlexResourceServer(
    val name: String,
    val machineIdentifier: String,
    val accessToken: String,
    val bestUri: String,
    val allUris: List<String>,
    val owned: Boolean,
    val hasLocalConnection: Boolean = false,
)

/** A Plex Media Server announced over LAN GDM discovery (UDP port 32414). */
data class DiscoveredPlexServer(
    val name: String,
    val machineIdentifier: String,
    val address: String,
    val port: Int,
) {
    /** Canonical HTTP base URL targeting this discovered server. */
    fun serverUrl(): String {
        val cleanHost = address.trim()
        val formattedHost = if (':' in cleanHost && !cleanHost.startsWith('[')) "[$cleanHost]" else cleanHost
        return "http://$formattedHost:$port"
    }
}

/** Server identity metadata returned by Plex `/` or `/identity`. */
data class PlexServerIdentity(
    val machineIdentifier: String,
    val friendlyName: String,
    val version: String = "",
)

/** A single library section returned by `/library/sections`. */
data class PlexLibrarySection(
    val key: String,
    val title: String,
    val type: String,
)

/** Structured failure modes returned by Plex URL validation, OAuth PIN, and API calls. */
sealed interface PlexFailure {
    data object InvalidUrl : PlexFailure

    data object LocalNetworkRequired : PlexFailure

    data class Unreachable(
        val detail: String,
    ) : PlexFailure

    data object Unauthorized : PlexFailure

    data object PinExpired : PlexFailure

    data object NoMovieLibraries : PlexFailure

    data class Http(
        val code: Int,
    ) : PlexFailure

    data object InvalidResponse : PlexFailure

    data object Timeout : PlexFailure
}

/** Outcome of a Plex operation that never throws across layer boundaries. */
sealed interface PlexResult<out T> {
    data class Success<out T>(
        val value: T,
    ) : PlexResult<T>

    data class Error(
        val failure: PlexFailure,
    ) : PlexResult<Nothing>
}

/**
 * Normalizes and validates Plex Media Server addresses.
 *
 * Bare local addresses such as `192.168.1.50`, `localhost`, or `nas.local` default to
 * `http://<host>:32400`; public domain names such as `plex.example.com` default to
 * `https://<host>`. Explicit schemes (`http` or `https`), ports, and base paths are preserved
 * with trailing slashes stripped.
 */
object PlexUrlNormalizer {
    const val DEFAULT_HTTP_PORT = 32400

    /** Normalizes [input] into a canonical base URL without a trailing slash, or [PlexFailure.InvalidUrl]. */
    fun normalize(input: String): PlexResult<String> {
        val trimmed = input.trim()
        val candidate = prepareCandidate(trimmed) ?: return PlexResult.Error(PlexFailure.InvalidUrl)
        val parsed = parseNormalized(candidate.url, candidate.hadExplicitScheme)
        return if (parsed != null) {
            PlexResult.Success(parsed)
        } else {
            PlexResult.Error(PlexFailure.InvalidUrl)
        }
    }

    /** Convenience wrapper returning the normalized URL string or null when [input] is invalid. */
    fun normalizeOrNull(input: String): String? = (normalize(input) as? PlexResult.Success)?.value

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
     * `.home.arpa`, `.lan`, `.home`, `.internal`, single-label LAN hostnames, and private-IP
     * `*.plex.direct` hostnames, excluding loopback on this device).
     */
    fun requiresLocalNetworkPermission(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        if (isLoopbackHost(host)) return false
        return isPrivateOrLocalHost(host) || isLocalDnsName(host) || plexDirectAddressScope(host) == AddressScope.LocalNetwork
    }

    /** True when [url] strictly targets this device's loopback interface (`127.0.0.0/8`, `::1`, or `localhost`). */
    fun isLoopbackUrl(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        return isLoopbackHost(host)
    }

    internal fun extractNormalizedHost(url: String): String? {
        val authority = splitUriReference(url).authority ?: return null
        return hostOf(authority)?.lowercase()?.removeSuffix(".")
    }

    internal fun extractSchemeAndPort(url: String): Pair<String, Int>? {
        val parts = splitUriReference(url)
        val scheme = parts.scheme?.lowercase() ?: return null
        if (scheme != HTTP_SCHEME && scheme != HTTPS_SCHEME) return null
        val authority = parts.authority ?: return null
        val explicitPort = extractValidPort(authority) ?: return null
        val resolvedPort =
            when {
                explicitPort != NO_PORT -> explicitPort
                scheme == HTTPS_SCHEME -> DEFAULT_HTTPS_PORT
                else -> DEFAULT_EXPLICIT_HTTP_PORT
            }
        return scheme to resolvedPort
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

    private fun extractValidPort(authority: String): Int? {
        val afterHost = if (authority.startsWith('[')) authority.substringAfter(']') else authority
        if (':' !in afterHost) return NO_PORT
        val rawPort = afterHost.substringAfter(':')
        if (rawPort.isEmpty() || !rawPort.all { it in '0'..'9' }) return null
        val parsed = rawPort.toIntOrNull() ?: return null
        return parsed.takeIf { it in MIN_PORT..MAX_PORT }
    }

    private fun isPrivateOrLocalHost(host: String): Boolean =
        isLoopbackName(host) || host.endsWith(MDNS_SUFFIX) || addressScopeOf(host) in LOCAL_SCOPES

    private fun isLocalDnsName(host: String): Boolean = '.' !in host || LOCAL_DNS_SUFFIXES.any { host.endsWith(it) }

    private fun isLoopbackHost(host: String): Boolean = isLoopbackName(host) || addressScopeOf(host) == AddressScope.Loopback

    private fun plexDirectAddressScope(host: String): AddressScope? {
        if (!host.endsWith(PLEX_DIRECT_SUFFIX)) return null
        val leadingLabel = host.substringBefore('.')
        if ('-' !in leadingLabel) return null
        return addressScopeOf(leadingLabel.replace('-', '.'))
            ?: addressScopeOf(leadingLabel.replace('-', ':'))
    }

    private data class PreparedInput(
        val url: String,
        val hadExplicitScheme: Boolean,
    )

    private val LOCAL_SCOPES = setOf(AddressScope.Loopback, AddressScope.LocalNetwork)
    private val LOCAL_DNS_SUFFIXES = listOf(".home.arpa", ".lan", ".home", ".internal")
    private const val HTTP_SCHEME = "http"
    private const val HTTPS_SCHEME = "https"
    private const val MDNS_SUFFIX = ".local"
    private const val PLEX_DIRECT_SUFFIX = ".plex.direct"
    private const val NO_PORT = -1
    private const val DEFAULT_EXPLICIT_HTTP_PORT = 80
    private const val DEFAULT_HTTPS_PORT = 443
    private const val MIN_PORT = 1
    private const val MAX_PORT = 65_535
    private const val MAX_URL_LENGTH = 2048
}

private fun isValidDnsLabel(label: String): Boolean {
    if (label.isEmpty() || label.length > MAX_DNS_LABEL_LENGTH) return false
    if (label.startsWith('-') || label.endsWith('-')) return false
    return label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
}

private fun hasForbiddenChars(value: String): Boolean = value.any { it <= ' ' || it == '\u007F' }

private fun isBareIpv6Literal(value: String): Boolean =
    !value.startsWith('[') &&
        '/' !in value &&
        value.count { it == ':' } >= 2 &&
        addressScopeOf(value) != null

// Distinguishes "javascript:alert(1)" or "file:/etc/passwd" from "host:32400/path".
private fun hasNonHttpSchemePrefix(value: String): Boolean {
    if (value.startsWith('[')) return false
    val firstSlash = value.indexOf('/').let { if (it < 0) value.length else it }
    val colon = value.indexOf(':')
    if (colon < 0 || colon >= firstSlash) return false
    val portCandidate = value.substring(colon + 1, firstSlash)
    return portCandidate.isEmpty() || !portCandidate.all { it in '0'..'9' }
}

private fun isLoopbackName(host: String): Boolean = host == LOCALHOST || host.endsWith(".$LOCALHOST")

private const val LOCALHOST = "localhost"
private const val MAX_DNS_LABEL_LENGTH = 63

/** Pure deep link and strictly local Companion URL builders for Plex Android TV. */
object PlexDeepLinks {
    const val PLEX_ANDROID_PACKAGE = "com.plexapp.android"
    const val LOCAL_COMPANION_BASE_URL = "http://127.0.0.1:32500"

    /** Builds the `plex://preplay/` deep link targeting [ratingKey] on server [machineIdentifier]. */
    fun preplayUri(
        ratingKey: String,
        machineIdentifier: String,
    ): String {
        val cleanKey = stripMetadataPrefix(ratingKey)
        val encodedMetadataKey = encodeQueryParam("$METADATA_PATH_PREFIX$cleanKey")
        val encodedServer = encodeQueryParam(machineIdentifier.trim())
        return "plex://preplay/?metadataKey=$encodedMetadataKey&server=$encodedServer"
    }

    /**
     * Builds the Plex Companion `playMedia` URL pinned strictly to `http://127.0.0.1:32500` on
     * this TV so remote auto-play can never start playback on another Plex client on the network.
     */
    fun localCompanionPlayMediaUrl(
        serverUrl: String,
        machineIdentifier: String,
        ratingKey: String,
        authToken: String,
        commandId: Int,
    ): String =
        requireNotNull(
            buildLocalCompanionPlayMediaUrl(
                companionBaseUrl = LOCAL_COMPANION_BASE_URL,
                serverUrl = serverUrl,
                machineIdentifier = machineIdentifier,
                ratingKey = ratingKey,
                authToken = authToken,
                commandId = commandId,
            ),
        ) { "Invalid Plex server parameters for local Companion playback" }

    internal fun buildLocalCompanionPlayMediaUrl(
        companionBaseUrl: String,
        serverUrl: String,
        machineIdentifier: String,
        ratingKey: String,
        authToken: String,
        commandId: Int,
    ): String? {
        val normalizedCompanion =
            PlexUrlNormalizer
                .normalizeOrNull(companionBaseUrl)
                ?.takeIf(PlexUrlNormalizer::isLoopbackUrl)
                ?: return null
        val target = parseCompanionServerTarget(serverUrl) ?: return null
        val cleanKey = stripMetadataPrefix(ratingKey)
        val cleanMachineId = machineIdentifier.trim()
        val cleanToken = authToken.trim()
        val hasRequiredParts = cleanKey.isNotEmpty() && cleanMachineId.isNotEmpty() && cleanToken.isNotEmpty() && commandId > 0
        if (!hasRequiredParts) return null

        return "$normalizedCompanion/player/playback/playMedia" +
            "?key=$METADATA_PATH_PREFIX${encodeQueryParam(cleanKey)}" +
            "&machineIdentifier=${encodeQueryParam(cleanMachineId)}" +
            "&protocol=${target.protocol}" +
            "&address=${encodeQueryParam(target.host)}" +
            "&port=${target.port}" +
            "&token=${encodeQueryParam(cleanToken)}" +
            "&commandID=$commandId" +
            "&type=video"
    }

    private fun parseCompanionServerTarget(serverUrl: String): CompanionServerTarget? {
        val normalized = PlexUrlNormalizer.normalizeOrNull(serverUrl) ?: return null
        val host = PlexUrlNormalizer.extractNormalizedHost(normalized) ?: return null
        val (protocol, port) = PlexUrlNormalizer.extractSchemeAndPort(normalized) ?: return null
        return CompanionServerTarget(protocol = protocol, host = host, port = port)
    }

    private data class CompanionServerTarget(
        val protocol: String,
        val host: String,
        val port: Int,
    )

    private fun stripMetadataPrefix(ratingKey: String): String {
        val trimmed = ratingKey.trim()
        return trimmed.removePrefix(METADATA_PATH_PREFIX).trimStart('/')
    }

    private fun encodeQueryParam(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private const val METADATA_PATH_PREFIX = "/library/metadata/"
}
