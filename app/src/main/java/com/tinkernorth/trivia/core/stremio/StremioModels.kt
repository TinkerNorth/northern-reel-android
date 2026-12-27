// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.stremio

import com.tinkernorth.trivia.core.net.AddressScope
import com.tinkernorth.trivia.core.net.addressScopeOf
import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.isWellFormedAuthority
import com.tinkernorth.trivia.core.net.splitUriReference
import kotlinx.serialization.Serializable

/** Advertised pagination and search capabilities for one movie catalog in a Stremio manifest. */
@Serializable
data class StremioCatalogCapability(
    val id: String,
    val supportsSkip: Boolean = false,
    val supportsSearch: Boolean = false,
    val searchOnly: Boolean = false,
)

/**
 * Persisted configuration for a Stremio Addon Protocol catalog source.
 *
 * Defaults to Stremio's official Cinemeta movie catalog so hosts can connect with a single click.
 */
@Serializable
data class StremioConfig(
    val addonManifestUrl: String = DEFAULT_CINEMETA_MANIFEST_URL,
    val addonName: String = DEFAULT_ADDON_NAME,
    val catalogId: String = DEFAULT_CATALOG_ID,
    val availableMovieCatalogIds: List<String> = emptyList(),
    val catalogCapabilities: List<StremioCatalogCapability> = emptyList(),
) {
    internal fun isCinemeta(): Boolean {
        val host = StremioUrlNormalizer.extractNormalizedHost(addonManifestUrl)
        return host == CINEMETA_HOST || addonName.equals(DEFAULT_ADDON_NAME, ignoreCase = true)
    }

    companion object {
        const val DEFAULT_CINEMETA_MANIFEST_URL = "https://v3-cinemeta.strem.io/manifest.json"
        const val DEFAULT_ADDON_NAME = "Cinemeta"
        const val DEFAULT_CATALOG_ID = "top"
        const val CATALOG_ID_YEAR = "year"
        const val CATALOG_ID_IMDB_RATING = "imdbRating"

        val DEFAULT_CINEMETA_CAPABILITIES: List<StremioCatalogCapability> =
            listOf(
                StremioCatalogCapability(
                    id = DEFAULT_CATALOG_ID,
                    supportsSkip = true,
                    supportsSearch = true,
                    searchOnly = false,
                ),
                StremioCatalogCapability(
                    id = CATALOG_ID_YEAR,
                    supportsSkip = true,
                    supportsSearch = false,
                    searchOnly = false,
                ),
                StremioCatalogCapability(
                    id = CATALOG_ID_IMDB_RATING,
                    supportsSkip = true,
                    supportsSearch = false,
                    searchOnly = false,
                ),
            )

        private const val CINEMETA_HOST = "v3-cinemeta.strem.io"
    }
}

/** Addon identity and movie catalogs parsed from a Stremio `manifest.json` document. */
data class StremioAddonInfo(
    val manifestUrl: String,
    val baseUrl: String,
    val id: String,
    val name: String,
    val description: String?,
    val movieCatalogIds: List<String>,
    val catalogCapabilities: List<StremioCatalogCapability> = emptyList(),
)

/** Canonicalized manifest and base URLs for a Stremio addon. */
data class NormalizedStremioAddonUrl(
    val manifestUrl: String,
    val addonBaseUrl: String,
)

/** Structured failure modes returned by Stremio URL validation and addon HTTP calls. */
sealed interface StremioFailure {
    data object InvalidUrl : StremioFailure

    data object LocalNetworkRequired : StremioFailure

    data class Unreachable(
        val detail: String,
    ) : StremioFailure

    data class Http(
        val code: Int,
    ) : StremioFailure

    data object NoMovieCatalogs : StremioFailure

    data object InvalidResponse : StremioFailure

    data object Timeout : StremioFailure
}

/** Outcome of a Stremio operation that never throws across layer boundaries. */
sealed interface StremioResult<out T> {
    data class Success<out T>(
        val value: T,
    ) : StremioResult<T>

    data class Error(
        val failure: StremioFailure,
    ) : StremioResult<Nothing>
}

/**
 * Normalizes and validates Stremio addon URLs.
 *
 * Accepts either a `.../manifest.json` URL or an addon base URL, converts the `stremio://`
 * installation scheme to `https://`, strips query parameters and fragments, enforces HTTPS for
 * public hosts, and allows plain HTTP for loopback (`127.0.0.1`, `localhost`, `[::1]`) or LAN
 * self-hosted addons when local network access is permitted.
 */
object StremioUrlNormalizer {
    const val MANIFEST_PATH = "/manifest.json"

    /**
     * Normalizes [input] into [NormalizedStremioAddonUrl] exposing both `manifestUrl` and
     * `addonBaseUrl`.
     *
     * Rejects public cleartext HTTP URLs with [StremioFailure.InvalidUrl], and returns
     * [StremioFailure.LocalNetworkRequired] when [input] targets a non-loopback LAN host while
     * [localNetworkAllowed] is `false`.
     */
    fun normalize(
        input: String,
        localNetworkAllowed: Boolean = true,
    ): StremioResult<NormalizedStremioAddonUrl> {
        val trimmed = input.trim()
        val candidate = prepareCandidate(trimmed) ?: return StremioResult.Error(StremioFailure.InvalidUrl)
        val parsed = parseNormalized(candidate) ?: return StremioResult.Error(StremioFailure.InvalidUrl)
        if (!isSchemeAllowedForHost(parsed.scheme, parsed.host)) {
            return StremioResult.Error(StremioFailure.InvalidUrl)
        }
        if (requiresLocalNetworkHost(parsed.host) && !localNetworkAllowed) {
            return StremioResult.Error(StremioFailure.LocalNetworkRequired)
        }
        return StremioResult.Success(
            NormalizedStremioAddonUrl(
                manifestUrl = "${parsed.addonBaseUrl}$MANIFEST_PATH",
                addonBaseUrl = parsed.addonBaseUrl,
            ),
        )
    }

    /** Convenience wrapper returning the normalized URL pair, or null when [input] is invalid. */
    fun normalizeOrNull(
        input: String,
        localNetworkAllowed: Boolean = true,
    ): NormalizedStremioAddonUrl? = (normalize(input, localNetworkAllowed) as? StremioResult.Success)?.value

    /** Convenience wrapper returning only the canonical `.../manifest.json` URL for [input]. */
    fun manifestUrl(
        input: String,
        localNetworkAllowed: Boolean = true,
    ): String? = normalizeOrNull(input, localNetworkAllowed)?.manifestUrl

    /** Convenience wrapper returning only the canonical addon base URL (without `/manifest.json`). */
    fun addonBaseUrl(
        input: String,
        localNetworkAllowed: Boolean = true,
    ): String? = normalizeOrNull(input, localNetworkAllowed)?.addonBaseUrl

    /**
     * True when [url] targets a loopback or local-network host permitted over plain HTTP for
     * self-hosted Stremio addons.
     */
    fun isCleartextHostAllowed(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        return isPrivateOrLocalHost(host) || isLocalDnsName(host)
    }

    /** True when [url] targets this same device via loopback (`127.0.0.0/8`, `::1`, `localhost`). */
    fun isLoopbackUrl(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        return isLoopbackHost(host)
    }

    /**
     * True when reaching [url] crosses onto another host on the LAN and therefore requires
     * `ACCESS_LOCAL_NETWORK` on Android 17+ (private/link-local IPs and `.local`, excluding
     * loopback on this device).
     */
    fun requiresLocalNetworkPermission(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        return requiresLocalNetworkHost(host)
    }

    internal fun extractNormalizedHost(url: String): String? {
        val authority = splitUriReference(url).authority ?: return null
        return hostOf(authority)?.lowercase()?.removeSuffix(".")
    }

    internal fun isSchemeAllowedForUrl(
        url: String,
        localNetworkAllowed: Boolean,
    ): StremioFailure? {
        val parts = splitUriReference(url)
        val scheme = parts.scheme?.lowercase()
        val host =
            parts.authority
                ?.let(::hostOf)
                ?.lowercase()
                ?.removeSuffix(".")
        return when {
            scheme == null || host == null -> StremioFailure.InvalidUrl
            !isSchemeAllowedForHost(scheme, host) -> StremioFailure.InvalidUrl
            requiresLocalNetworkHost(host) && !localNetworkAllowed -> StremioFailure.LocalNetworkRequired
            else -> null
        }
    }

    private fun prepareCandidate(trimmed: String): String? {
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH || hasForbiddenChars(trimmed)) return null
        return when {
            trimmed.startsWith(STREMIO_SCHEME_PREFIX, ignoreCase = true) ->
                prepareSchemelessCandidate(trimmed.substring(STREMIO_SCHEME_PREFIX.length))
            "://" in trimmed -> trimmed
            else -> prepareSchemelessCandidate(trimmed)
        }
    }

    private fun prepareSchemelessCandidate(trimmed: String): String? {
        val wrapped = if (isBareIpv6Literal(trimmed)) "[$trimmed]" else trimmed
        if (hasNonHttpSchemePrefix(wrapped)) return null
        val host = extractNormalizedHost("$HTTPS_SCHEME://$wrapped") ?: return null
        val defaultScheme = if (isPrivateOrLocalHost(host) || isLocalDnsName(host)) HTTP_SCHEME else HTTPS_SCHEME
        return "$defaultScheme://$wrapped"
    }

    private fun parseNormalized(candidate: String): ParsedAddonUrl? {
        val parts = splitUriReference(candidate)
        val scheme = parts.scheme?.lowercase()
        val authority = parts.authority.orEmpty()
        val host = hostOf(authority)?.lowercase()
        if (!isValidParts(scheme, authority, host)) return null
        val resolvedScheme = scheme ?: return null
        val resolvedHost = host ?: return null
        val port = extractValidPort(authority) ?: return null
        val formattedHost = if (':' in resolvedHost) "[$resolvedHost]" else resolvedHost
        val formattedAuthority = if (port == NO_PORT) formattedHost else "$formattedHost:$port"
        val cleanPath = stripManifestPath(parts.path)
        return ParsedAddonUrl(
            scheme = resolvedScheme,
            host = resolvedHost.removeSuffix("."),
            addonBaseUrl = "$resolvedScheme://$formattedAuthority$cleanPath",
        )
    }

    private fun isValidParts(
        scheme: String?,
        authority: String,
        host: String?,
    ): Boolean {
        val validScheme = scheme == HTTP_SCHEME || scheme == HTTPS_SCHEME
        val validAuthority = '@' !in authority && isWellFormedAuthority(authority)
        val validHost = host != null && isValidAddonHost(host)
        return validScheme && validAuthority && validHost
    }

    private fun stripManifestPath(rawPath: String): String {
        var path = rawPath.trimEnd('/')
        if (path.endsWith(MANIFEST_PATH, ignoreCase = true)) {
            path = path.dropLast(MANIFEST_PATH.length).trimEnd('/')
        }
        return path
    }

    private fun isSchemeAllowedForHost(
        scheme: String,
        host: String,
    ): Boolean =
        when (scheme) {
            HTTPS_SCHEME -> true
            HTTP_SCHEME -> isPrivateOrLocalHost(host) || isLocalDnsName(host)
            else -> false
        }

    private fun requiresLocalNetworkHost(host: String): Boolean =
        !isLoopbackHost(host) && (isPrivateOrLocalHost(host) || isLocalDnsName(host))

    private data class ParsedAddonUrl(
        val scheme: String,
        val host: String,
        val addonBaseUrl: String,
    )

    private const val STREMIO_SCHEME_PREFIX = "stremio://"
    private const val HTTP_SCHEME = "http"
    private const val HTTPS_SCHEME = "https"
    private const val NO_PORT = -1
    private const val MAX_URL_LENGTH = 2048
}

/** Deep-link URI builder and validation helpers for Stremio Android / Android TV. */
object StremioDeepLinks {
    const val STREMIO_PACKAGE = "com.stremio.one"
    const val MOVIE_DETAIL_PREFIX = "stremio:///detail/movie/"

    /**
     * Builds the `stremio:///detail/movie/<id>` deep link for [imdbId] (or another clean Stremio
     * meta identifier), throwing [IllegalArgumentException] if the identifier is blank or unsafe.
     */
    fun movieDetailUri(imdbId: String): String =
        requireNotNull(movieDetailUriOrNull(imdbId)) {
            "Invalid Stremio movie identifier"
        }

    /**
     * Builds the `stremio:///detail/movie/<id>` deep link for [metaId], or returns null when
     * [metaId] is blank or contains unsafe path/query/fragment characters.
     */
    fun movieDetailUriOrNull(metaId: String): String? {
        val clean = metaId.trim()
        return if (isValidMetaId(clean)) "$MOVIE_DETAIL_PREFIX$clean" else null
    }

    /** True when [metaId] is a clean IMDb (`tt...`) or addon meta ID safe to embed in a deep link. */
    fun isValidMetaId(metaId: String): Boolean {
        val clean = metaId.trim()
        if (clean.isEmpty() || clean.length > MAX_META_ID_LENGTH) return false
        if (".." in clean) return false
        return META_ID_REGEX.matches(clean)
    }

    /** True when [uri] is a canonical `stremio:///detail/movie/<validId>` deep link. */
    fun isValidDetailUri(uri: String): Boolean {
        val clean = uri.trim()
        if (!clean.startsWith(MOVIE_DETAIL_PREFIX)) return false
        val idPart = clean.substring(MOVIE_DETAIL_PREFIX.length)
        return isValidMetaId(idPart)
    }

    private const val MAX_META_ID_LENGTH = 128
    private val META_ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_:\\-.]*$")
}

private fun isValidAddonHost(host: String): Boolean {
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
    if (':' !in afterHost) return NO_PORT_VALUE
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

// Distinguishes "javascript:alert(1)" or "file:/etc/passwd" from "host:7000/manifest.json".
private fun hasNonHttpSchemePrefix(value: String): Boolean {
    if (value.startsWith('[')) return false
    val firstSlash = value.indexOf('/').let { if (it < 0) value.length else it }
    val colon = value.indexOf(':')
    if (colon < 0 || colon >= firstSlash) return false
    val portCandidate = value.substring(colon + 1, firstSlash)
    return portCandidate.isEmpty() || !portCandidate.all { it in '0'..'9' }
}

private fun isPrivateOrLocalHost(host: String): Boolean =
    isLoopbackHost(host) || host.endsWith(MDNS_SUFFIX) || addressScopeOf(host) in LOCAL_SCOPES

private fun isLocalDnsName(host: String): Boolean = '.' !in host || LOCAL_DNS_SUFFIXES.any { host.endsWith(it) }

private fun isLoopbackHost(host: String): Boolean = isLoopbackName(host) || addressScopeOf(host) == AddressScope.Loopback

private fun isLoopbackName(host: String): Boolean = host == LOCALHOST || host.endsWith(".$LOCALHOST")

private val LOCAL_SCOPES = setOf(AddressScope.Loopback, AddressScope.LocalNetwork)
private val LOCAL_DNS_SUFFIXES = listOf(".home.arpa", ".lan", ".home", ".internal")
private const val LOCALHOST = "localhost"
private const val MDNS_SUFFIX = ".local"
private const val NO_PORT_VALUE = -1
private const val MIN_PORT = 1
private const val MAX_PORT = 65_535
private const val MAX_DNS_LABEL_LENGTH = 63
