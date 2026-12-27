// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.localmedia

import com.tinkernorth.trivia.core.net.AddressScope
import com.tinkernorth.trivia.core.net.addressScopeOf
import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.isWellFormedAuthority
import com.tinkernorth.trivia.core.net.splitUriReference
import kotlinx.serialization.Serializable

/**
 * Persisted Local Storage / USB / WebDAV NAS source configuration.
 *
 * Stored in a dedicated `local_media_connection` SharedPreferences file excluded from cloud backup
 * so NAS credentials remain local to the TV.
 */
@Serializable
data class LocalMediaConfig(
    val deviceScanEnabled: Boolean = true,
    val webDavUrl: String? = null,
    val webDavUsername: String = "",
    val webDavPassword: String = "",
    val webDavLabel: String? = null,
) {
    /** True when a WebDAV NAS folder URL has been configured. */
    fun hasWebDav(): Boolean = !webDavUrl.isNullOrBlank()

    /** True when HTTP Basic Auth credentials are configured for the WebDAV folder. */
    fun hasWebDavCredentials(): Boolean = webDavUsername.isNotBlank() || webDavPassword.isNotBlank()

    /** Display label for the configured WebDAV folder, or null when WebDAV is not configured. */
    fun resolvedWebDavLabel(): String? {
        val url = webDavUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return webDavLabel?.trim()?.takeIf { it.isNotEmpty() }
            ?: WebDavUrlNormalizer.defaultLabelFor(url)
    }
}

/** Connectivity check summary returned by [WebDavClient.probeFolder]. */
data class WebDavProbeInfo(
    val normalizedUrl: String,
    val label: String,
    val videoCount: Int,
)

/** One parsed resource returned from a WebDAV `PROPFIND` `207 Multi-Status` XML response. */
data class WebDavEntry(
    val href: String,
    val resolvedUrl: String,
    val fileName: String,
    val contentLength: Long?,
    val lastModified: String?,
    val lastModifiedEpochMs: Long?,
    val isCollection: Boolean,
)

/** Structured failure modes returned by WebDAV URL validation and `PROPFIND` requests. */
sealed interface WebDavFailure {
    data object InvalidUrl : WebDavFailure

    data object LocalNetworkRequired : WebDavFailure

    data object Unauthorized : WebDavFailure

    data object NotFound : WebDavFailure

    data class Http(
        val code: Int,
    ) : WebDavFailure

    data class Unreachable(
        val detail: String,
    ) : WebDavFailure

    data object InvalidResponse : WebDavFailure

    data object Timeout : WebDavFailure
}

/** Outcome of a WebDAV operation that never throws across layer boundaries. */
sealed interface WebDavResult<out T> {
    data class Success<out T>(
        val value: T,
    ) : WebDavResult<T>

    data class Error(
        val failure: WebDavFailure,
    ) : WebDavResult<Nothing>
}

/**
 * Normalizes and validates user-entered WebDAV NAS folder URLs (Synology, QNAP, TrueNAS, Nextcloud,
 * Apache/Nginx WebDAV, rclone, etc.).
 */
object WebDavUrlNormalizer {
    /** Normalizes [input] into a canonical folder URL without trailing slash, or [WebDavFailure.InvalidUrl]. */
    fun normalize(input: String): WebDavResult<String> {
        val trimmed = input.trim()
        val candidate = prepareCandidate(trimmed) ?: return WebDavResult.Error(WebDavFailure.InvalidUrl)
        val parsed = parseNormalized(candidate)
        return if (parsed != null) {
            WebDavResult.Success(parsed)
        } else {
            WebDavResult.Error(WebDavFailure.InvalidUrl)
        }
    }

    /** Convenience wrapper returning the normalized URL or null when [input] is invalid. */
    fun normalizeOrNull(input: String): String? = (normalize(input) as? WebDavResult.Success)?.value

    /** True when [url] targets a local/private LAN host that may be contacted over plain HTTP. */
    fun isCleartextHostAllowed(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        return isPrivateOrLocalHost(host) || isLocalDnsName(host)
    }

    /** True when reaching [url] crosses onto a non-loopback LAN device (Android 17 `ACCESS_LOCAL_NETWORK`). */
    fun requiresLocalNetworkPermission(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        val isLoopback = isLoopbackName(host) || addressScopeOf(host) == AddressScope.Loopback
        return !isLoopback && (isPrivateOrLocalHost(host) || isLocalDnsName(host))
    }

    /** Derives a short human-readable label (e.g. `"nas.local/Movies"`) from [url]. */
    fun defaultLabelFor(url: String): String {
        val stripped =
            url
                .removePrefix("https://")
                .removePrefix("http://")
                .trimEnd('/')
        return stripped.ifEmpty { DEFAULT_WEBDAV_LABEL }
    }

    /** Ensures a trailing slash on [normalizedUrl] for directory `PROPFIND` and RFC 3986 relative resolution. */
    fun folderRequestUrl(normalizedUrl: String): String = if (normalizedUrl.endsWith('/')) normalizedUrl else "$normalizedUrl/"

    internal fun extractNormalizedHost(url: String): String? {
        val authority = splitUriReference(url).authority ?: return null
        return hostOf(authority)?.lowercase()?.removeSuffix(".")
    }

    private fun prepareCandidate(trimmed: String): String? {
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH || hasForbiddenChars(trimmed)) return null
        if ("://" in trimmed) return trimmed
        val wrapped = if (isBareIpv6Literal(trimmed)) "[$trimmed]" else trimmed
        if (hasNonHttpSchemePrefix(wrapped)) return null
        val provisional = "$HTTPS_SCHEME://$wrapped"
        val host = extractNormalizedHost(provisional) ?: return null
        val defaultScheme = if (isPrivateOrLocalHost(host) || isLocalDnsName(host)) HTTP_SCHEME else HTTPS_SCHEME
        return "$defaultScheme://$wrapped"
    }

    private fun parseNormalized(candidate: String): String? {
        val parts = splitUriReference(candidate)
        val scheme = parts.scheme?.lowercase()
        val authority = parts.authority.orEmpty()
        val host = hostOf(authority)?.lowercase()
        if (!isValidParts(scheme, authority, host, parts.query, parts.fragment)) return null
        val resolvedHost = host ?: return null
        val port = extractValidPort(authority) ?: return null
        val formattedHost = if (':' in resolvedHost) "[$resolvedHost]" else resolvedHost
        val formattedAuthority = if (port == NO_PORT) formattedHost else "$formattedHost:$port"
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
        val validHost = host != null && isValidWebDavHost(host)
        return validScheme && validAuthority && validHost && query == null && fragment == null
    }

    private const val HTTP_SCHEME = "http"
    private const val HTTPS_SCHEME = "https"
    private const val NO_PORT = -1
    private const val MAX_URL_LENGTH = 2048
    private const val DEFAULT_WEBDAV_LABEL = "WebDAV NAS"
}

/**
 * Pure Kotlin RFC 4648 Base64 encoder for WebDAV HTTP `Authorization: Basic ...` headers.
 *
 * Works identically on Android API 24+ and in pure JVM unit tests without `android.util.Base64`.
 */
object WebDavBasicAuth {
    const val HEADER_AUTHORIZATION = "Authorization"

    /** Returns `"Basic <base64>"` when [username] or [password] is non-blank, or null otherwise. */
    fun encodeHeaderOrNull(
        username: String,
        password: String,
    ): String? {
        if (username.isBlank() && password.isBlank()) return null
        val credentials = "$username:$password".toByteArray(Charsets.UTF_8)
        return "Basic ${encodeBase64(credentials)}"
    }

    /** Returns HTTP auth headers map for [username]/[password], or an empty map when anonymous. */
    fun headersFor(
        username: String,
        password: String,
    ): Map<String, String> =
        encodeHeaderOrNull(username, password)
            ?.let { header -> mapOf(HEADER_AUTHORIZATION to header) }
            .orEmpty()

    /** Standard RFC 4648 Base64 encoder with `=` padding. */
    fun encodeBase64(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and BYTE_MASK
            out.append(BASE64_ALPHABET[b0 ushr 2])
            if (i + 1 < bytes.size) {
                val b1 = bytes[i + 1].toInt() and BYTE_MASK
                out.append(BASE64_ALPHABET[((b0 and LOW_2_BITS) shl 4) or (b1 ushr 4)])
                if (i + 2 < bytes.size) {
                    val b2 = bytes[i + 2].toInt() and BYTE_MASK
                    out.append(BASE64_ALPHABET[((b1 and LOW_4_BITS) shl 2) or (b2 ushr 6)])
                    out.append(BASE64_ALPHABET[b2 and LOW_6_BITS])
                } else {
                    out.append(BASE64_ALPHABET[(b1 and LOW_4_BITS) shl 2])
                    out.append(PADDING_CHAR)
                }
            } else {
                out.append(BASE64_ALPHABET[(b0 and LOW_2_BITS) shl 4])
                out.append(PADDING_CHAR)
                out.append(PADDING_CHAR)
            }
            i += 3
        }
        return out.toString()
    }

    private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val PADDING_CHAR = '='
    private const val BYTE_MASK = 0xFF
    private const val LOW_2_BITS = 0x03
    private const val LOW_4_BITS = 0x0F
    private const val LOW_6_BITS = 0x3F
}

private fun isValidWebDavHost(host: String): Boolean {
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

private val LOCAL_SCOPES = setOf(AddressScope.Loopback, AddressScope.LocalNetwork)
private val LOCAL_DNS_SUFFIXES = listOf(".home.arpa", ".lan", ".home", ".internal")
private const val LOCALHOST = "localhost"
private const val MDNS_SUFFIX = ".local"
private const val NO_PORT_VALUE = -1
private const val MIN_PORT = 1
private const val MAX_PORT = 65_535
private const val MAX_DNS_LABEL_LENGTH = 63
