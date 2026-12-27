// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.kodi

import com.tinkernorth.trivia.core.net.AddressScope
import com.tinkernorth.trivia.core.net.addressScopeOf
import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.isWellFormedAuthority
import com.tinkernorth.trivia.core.net.splitUriReference
import kotlinx.serialization.Serializable

/**
 * Persisted connection details for a Kodi JSON-RPC 2.0 HTTP server.
 *
 * Defaults cleanly to `http://127.0.0.1:8080` when Kodi runs locally on the same Android TV box.
 */
@Serializable
data class KodiServerConfig(
    val serverUrl: String = DEFAULT_LOCAL_SERVER_URL,
    val serverName: String = DEFAULT_SERVER_NAME,
    val username: String = "",
    val password: String = "",
) {
    /** True when HTTP Basic Authentication credentials are configured for this server. */
    fun hasCredentials(): Boolean = username.isNotBlank() || password.isNotBlank()

    companion object {
        const val DEFAULT_LOCAL_SERVER_URL = KodiUrlNormalizer.DEFAULT_LOCAL_URL
        const val DEFAULT_SERVER_NAME = "Kodi"
    }
}

/** Server identity returned by Kodi's `Application.GetProperties` (`name`, `version`) RPC call. */
data class KodiServerInfo(
    val name: String,
    val versionMajor: Int,
    val versionMinor: Int,
) {
    /** Human-readable server title such as `"Kodi 21.1"`, or [name] when no version is reported. */
    fun displayName(): String {
        val cleanName = name.trim().ifEmpty { KodiServerConfig.DEFAULT_SERVER_NAME }
        return if (versionMajor > 0) "$cleanName $versionMajor.$versionMinor" else cleanName
    }
}

/** Structured failure modes returned by Kodi URL validation and JSON-RPC calls. */
sealed interface KodiFailure {
    data object InvalidUrl : KodiFailure

    data object LocalNetworkRequired : KodiFailure

    data class Unreachable(
        val detail: String,
    ) : KodiFailure

    data object Unauthorized : KodiFailure

    data class Http(
        val code: Int,
    ) : KodiFailure

    data class RpcError(
        val code: Int,
        val message: String,
    ) : KodiFailure

    data object InvalidResponse : KodiFailure

    data object Timeout : KodiFailure
}

/** Outcome of a Kodi operation that never throws across layer boundaries. */
sealed interface KodiResult<out T> {
    data class Success<out T>(
        val value: T,
    ) : KodiResult<T>

    data class Error(
        val failure: KodiFailure,
    ) : KodiResult<Nothing>
}

/**
 * Normalizes and validates user-entered Kodi HTTP JSON-RPC server addresses.
 *
 * Bare local addresses such as `127.0.0.1`, `192.168.1.50`, `localhost`, or `kodi.local` default to
 * `http://<host>:8080` (Kodi's default web server port). Trailing `/jsonrpc` path segments and
 * slashes are stripped so the canonical [KodiServerConfig.serverUrl] is always `http://<host>:<port>`
 * (or reverse-proxy base URL) and the JSON-RPC endpoint is `$serverUrl/jsonrpc`.
 */
object KodiUrlNormalizer {
    const val DEFAULT_HTTP_PORT = 8080
    const val DEFAULT_LOCAL_URL = "http://127.0.0.1:$DEFAULT_HTTP_PORT"
    const val JSONRPC_PATH = "/jsonrpc"

    /** Normalizes [input] into a canonical base URL without `/jsonrpc` or trailing slash, or [KodiFailure.InvalidUrl]. */
    fun normalize(input: String): KodiResult<String> {
        val trimmed = input.trim()
        val candidate = prepareCandidate(trimmed) ?: return KodiResult.Error(KodiFailure.InvalidUrl)
        val parsed = parseNormalized(candidate.url, candidate.hadExplicitScheme)
        return if (parsed != null) {
            KodiResult.Success(parsed)
        } else {
            KodiResult.Error(KodiFailure.InvalidUrl)
        }
    }

    /** Convenience wrapper returning the normalized base URL or null when [input] is invalid. */
    fun normalizeOrNull(input: String): String? = (normalize(input) as? KodiResult.Success)?.value

    /** Builds the canonical JSON-RPC 2.0 endpoint URL (`$serverUrl/jsonrpc`) for [serverUrl]. */
    fun jsonRpcEndpoint(serverUrl: String): String = "${serverUrl.trimEnd('/')}$JSONRPC_PATH"

    /**
     * True when [url] may be contacted over plain HTTP: private/loopback/link-local IP literals,
     * `localhost`, `.local`, `.home.arpa`, `.lan`, `.home`, `.internal`, or single-label LAN hostnames.
     */
    fun isCleartextHostAllowed(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        return isPrivateOrLocalHost(host) || isLocalDnsName(host)
    }

    /**
     * True when [url] targets this same device via loopback (`127.0.0.1`, `::1`, `localhost`).
     */
    fun isLoopbackUrl(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        return isLoopbackName(host) || addressScopeOf(host) == AddressScope.Loopback
    }

    /**
     * True when reaching [url] crosses onto another device on the local network and therefore
     * requires `ACCESS_LOCAL_NETWORK` on Android 17+ (private/link-local IPs, `.local`, local DNS
     * suffixes, and single-label LAN hostnames, excluding loopback on this device).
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
        val defaultScheme = if (isPrivateOrLocalHost(host) || isLocalDnsName(host)) HTTP_SCHEME else HTTPS_SCHEME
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
        val cleanPath = stripJsonRpcPath(parts.path)
        return "$scheme://$formattedAuthority$cleanPath"
    }

    private fun stripJsonRpcPath(rawPath: String): String {
        var path = rawPath.trimEnd('/')
        if (path.endsWith(JSONRPC_PATH, ignoreCase = true)) {
            path = path.dropLast(JSONRPC_PATH.length).trimEnd('/')
        }
        return path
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
        val validHost = host != null && isValidKodiHost(host)
        return validScheme && validAuthority && validHost && query == null && fragment == null
    }

    private data class PreparedInput(
        val url: String,
        val hadExplicitScheme: Boolean,
    )

    private const val HTTP_SCHEME = "http"
    private const val HTTPS_SCHEME = "https"
    private const val NO_PORT = -1
    private const val MAX_URL_LENGTH = 2048
}

private fun isValidKodiHost(host: String): Boolean {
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

// Distinguishes "javascript:alert(1)" or "file:/etc/passwd" from "host:8080/jsonrpc".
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

/**
 * Pure Kotlin RFC 4648 Base64 encoder for HTTP `Authorization: Basic ...` headers.
 *
 * Works identically on Android API 24+ and in pure JVM unit tests without `android.util.Base64`
 * or `java.util.Base64`.
 */
object KodiBasicAuth {
    const val HEADER_AUTHORIZATION = "Authorization"

    /**
     * Formats an HTTP `Authorization: Basic <base64>` header value when [username] or [password]
     * is non-blank, or returns null when Kodi web authentication is not configured.
     */
    fun encodeHeaderOrNull(
        username: String,
        password: String,
    ): String? {
        if (username.isBlank() && password.isBlank()) return null
        val credentials = "$username:$password".toByteArray(Charsets.UTF_8)
        return "Basic ${encodeBase64(credentials)}"
    }

    /** Returns HTTP headers to attach to Kodi JSON-RPC and `/image/...` requests for [config]. */
    fun headersFor(config: KodiServerConfig): Map<String, String> =
        encodeHeaderOrNull(config.username, config.password)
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
