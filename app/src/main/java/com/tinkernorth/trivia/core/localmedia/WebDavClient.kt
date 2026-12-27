// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.localmedia

import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.resolveReference
import com.tinkernorth.trivia.core.net.splitUriReference
import com.tinkernorth.trivia.core.net.toUriString
import com.tinkernorth.trivia.core.session.sha256Hex
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceMovie
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Movie mapped from a WebDAV folder alongside its server modification timestamp for sorting. */
internal data class WebDavMovieItem(
    val movie: SourceMovie,
    val lastModifiedEpochMs: Long,
)

/** Result of one Depth: 1 WebDAV folder listing: direct movies plus eligible child collection URLs. */
internal data class WebDavFolderListing(
    val movies: List<WebDavMovieItem>,
    val childCollectionUrls: List<String>,
)

/**
 * Pure Kotlin blocking WebDAV `PROPFIND` (`Depth: 1`) client with zero extra runtime dependencies.
 *
 * Uses raw HTTP/1.1 over [Socket] / [SSLSocketFactory] because `java.net.HttpURLConnection` rejects
 * the RFC 4918 `PROPFIND` method on JDK 17+ and Android, and parses `207 Multi-Status` XML purely
 * in Kotlin without `XmlPullParser` so it runs identically on Android TV and JVM unit tests.
 * Every method blocks and must be called off the main thread.
 */
class WebDavClient internal constructor(
    private val appVersion: String = DEFAULT_APP_VERSION,
    private val localNetworkAllowed: () -> Boolean = { true },
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val sslSocketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val hostnameVerifier: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier(),
) {
    /**
     * Validates connectivity and credentials for a WebDAV folder at [url] (`200` / `207 Multi-Status`)
     * before persisting the connection.
     */
    fun probeFolder(
        url: String,
        username: String = "",
        password: String = "",
    ): WebDavResult<WebDavProbeInfo> {
        val normalized = validateTarget(url) ?: return failureForTarget(url)
        val authHeader = WebDavBasicAuth.encodeHeaderOrNull(username, password)
        val requestUrl = WebDavUrlNormalizer.folderRequestUrl(normalized)
        return when (val response = executePropfind(requestUrl, authHeader)) {
            is WebDavResult.Error -> response
            is WebDavResult.Success -> {
                val finalUrl = response.value.finalUrl
                val finalNormalized = finalUrl.trimEnd('/')
                val entries = parseMultiStatusXml(response.value.body, finalUrl)
                val videoCount = entries.count { !it.isCollection && FilenameMovieParser.isSupportedVideoFile(it.fileName) }
                WebDavResult.Success(
                    WebDavProbeInfo(
                        normalizedUrl = finalNormalized,
                        label = WebDavUrlNormalizer.defaultLabelFor(finalNormalized),
                        videoCount = videoCount,
                    ),
                )
            }
        }
    }

    /** Lists immediate children (`Depth: 1`) of the WebDAV folder at [url]. */
    fun listFolder(
        url: String,
        username: String = "",
        password: String = "",
    ): WebDavResult<List<WebDavEntry>> {
        val normalized = validateTarget(url) ?: return failureForTarget(url)
        val authHeader = WebDavBasicAuth.encodeHeaderOrNull(username, password)
        val requestUrl = WebDavUrlNormalizer.folderRequestUrl(normalized)
        return when (val response = executePropfind(requestUrl, authHeader)) {
            is WebDavResult.Error -> response
            is WebDavResult.Success -> WebDavResult.Success(parseMultiStatusXml(response.value.body, response.value.finalUrl))
        }
    }

    /** Fetches supported movie files from the configured WebDAV folder and pairs sibling artwork. */
    fun fetchMovies(config: LocalMediaConfig): WebDavResult<List<SourceMovie>> =
        when (val result = fetchMoviesWithTimestamps(config)) {
            is WebDavResult.Error -> result
            is WebDavResult.Success -> WebDavResult.Success(result.value.map(WebDavMovieItem::movie))
        }

    internal fun fetchMoviesWithTimestamps(config: LocalMediaConfig): WebDavResult<List<WebDavMovieItem>> {
        val rawUrl = config.webDavUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return WebDavResult.Success(emptyList())
        val normalized = validateTarget(rawUrl) ?: return failureForTarget(rawUrl)
        return when (val entriesResult = listFolder(normalized, config.webDavUsername, config.webDavPassword)) {
            is WebDavResult.Error -> entriesResult
            is WebDavResult.Success ->
                WebDavResult.Success(mapEntriesToMovies(entriesResult.value, normalized))
        }
    }

    /**
     * Executes one `Depth: 1` listing on the configured WebDAV root and returns direct movies
     * alongside eligible same-origin child collection URLs for bounded 1-level subfolder discovery.
     */
    internal fun fetchFolderListing(config: LocalMediaConfig): WebDavResult<WebDavFolderListing> {
        val rawUrl =
            config.webDavUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: return WebDavResult.Success(WebDavFolderListing(emptyList(), emptyList()))
        val normalized = validateTarget(rawUrl) ?: return failureForTarget(rawUrl)
        val authHeader = WebDavBasicAuth.encodeHeaderOrNull(config.webDavUsername, config.webDavPassword)
        val requestUrl = WebDavUrlNormalizer.folderRequestUrl(normalized)
        return when (val response = executePropfind(requestUrl, authHeader)) {
            is WebDavResult.Error -> response
            is WebDavResult.Success -> {
                val finalUrl = response.value.finalUrl
                val finalNormalized = finalUrl.trimEnd('/')
                val entries = parseMultiStatusXml(response.value.body, finalUrl)
                val movies = mapEntriesToMovies(entries, normalized)
                val children =
                    if (isAuthCompatible(originalUrl = normalized, targetUrl = finalNormalized)) {
                        extractEligibleChildFolders(entries, finalNormalized)
                    } else {
                        emptyList()
                    }
                WebDavResult.Success(WebDavFolderListing(movies = movies, childCollectionUrls = children))
            }
        }
    }

    /** Returns true when [targetUrl] shares origin with [originalUrl] or is a same-host HTTP->HTTPS upgrade. */
    internal fun isAuthCompatible(
        originalUrl: String,
        targetUrl: String,
    ): Boolean {
        val original = parseConnectionTarget(originalUrl.trim()) ?: return false
        val target = parseConnectionTarget(targetUrl.trim()) ?: return false
        return sameOrigin(original, target) || isSameHostHttpsUpgrade(original, target)
    }

    /** Lists movies directly inside one validated child [folderUrl] while tagging [serverIdentifier]. */
    internal fun fetchMoviesInFolder(
        folderUrl: String,
        username: String,
        password: String,
        serverIdentifier: String,
        connectTimeoutOverrideMs: Int? = null,
        readTimeoutOverrideMs: Int? = null,
    ): WebDavResult<List<WebDavMovieItem>> {
        val normalized = validateTarget(folderUrl) ?: return failureForTarget(folderUrl)
        val authHeader = WebDavBasicAuth.encodeHeaderOrNull(username, password)
        val requestUrl = WebDavUrlNormalizer.folderRequestUrl(normalized)
        val effectiveConnectMs = resolveTimeoutMs(connectTimeoutOverrideMs, connectTimeoutMs)
        val effectiveReadMs = resolveTimeoutMs(readTimeoutOverrideMs, readTimeoutMs)
        return when (val response = executePropfind(requestUrl, authHeader, effectiveConnectMs, effectiveReadMs)) {
            is WebDavResult.Error -> response
            is WebDavResult.Success ->
                WebDavResult.Success(
                    mapEntriesToMovies(
                        parseMultiStatusXml(response.value.body, response.value.finalUrl),
                        serverIdentifier,
                    ),
                )
        }
    }

    private fun resolveTimeoutMs(
        overrideMs: Int?,
        defaultMs: Int,
    ): Int = if (overrideMs != null) minOf(overrideMs.coerceAtLeast(1), defaultMs) else defaultMs

    private fun validateTarget(url: String): String? {
        val normalized = WebDavUrlNormalizer.normalizeOrNull(url) ?: return null
        val isCleartext = normalized.startsWith(HTTP_PREFIX)
        if (isCleartext && !WebDavUrlNormalizer.isCleartextHostAllowed(normalized)) return null
        if (WebDavUrlNormalizer.requiresLocalNetworkPermission(normalized) && !localNetworkAllowed()) return null
        return normalized
    }

    private fun failureForTarget(url: String): WebDavResult.Error {
        val normalized = WebDavUrlNormalizer.normalizeOrNull(url) ?: return WebDavResult.Error(WebDavFailure.InvalidUrl)
        val isCleartext = normalized.startsWith(HTTP_PREFIX)
        if (isCleartext && !WebDavUrlNormalizer.isCleartextHostAllowed(normalized)) {
            return WebDavResult.Error(WebDavFailure.InvalidUrl)
        }
        return if (WebDavUrlNormalizer.requiresLocalNetworkPermission(normalized) && !localNetworkAllowed()) {
            WebDavResult.Error(WebDavFailure.LocalNetworkRequired)
        } else {
            WebDavResult.Error(WebDavFailure.InvalidUrl)
        }
    }

    private fun executePropfind(
        initialUrl: String,
        authHeader: String?,
        effectiveConnectTimeoutMs: Int = connectTimeoutMs,
        effectiveReadTimeoutMs: Int = readTimeoutMs,
    ): WebDavResult<HttpResponse> {
        var currentUrl = initialUrl
        var currentAuth = authHeader
        for (hop in 0..MAX_REDIRECTS) {
            when (
                val step =
                    executePropfindHop(
                        url = currentUrl,
                        authHeader = currentAuth,
                        hop = hop,
                        effectiveConnectTimeoutMs = effectiveConnectTimeoutMs,
                        effectiveReadTimeoutMs = effectiveReadTimeoutMs,
                    )
            ) {
                is PropfindStep.Done -> return step.result
                is PropfindStep.Redirect -> {
                    currentUrl = step.nextUrl
                    currentAuth = step.nextAuth
                }
            }
        }
        return WebDavResult.Error(WebDavFailure.InvalidResponse)
    }

    private fun executePropfindHop(
        url: String,
        authHeader: String?,
        hop: Int,
        effectiveConnectTimeoutMs: Int,
        effectiveReadTimeoutMs: Int,
    ): PropfindStep {
        val target = parseConnectionTarget(url) ?: return PropfindStep.Done(WebDavResult.Error(WebDavFailure.InvalidUrl))
        val responseResult = sendSinglePropfind(target, authHeader, effectiveConnectTimeoutMs, effectiveReadTimeoutMs)
        if (responseResult !is WebDavResult.Success) {
            return PropfindStep.Done(responseResult)
        }
        val redirect = resolveRedirectIfNeeded(target, responseResult.value, hop)
        return when (redirect) {
            null -> PropfindStep.Done(mapPropfindResponse(responseResult.value))
            is WebDavResult.Error -> PropfindStep.Done(redirect)
            is WebDavResult.Success -> {
                val keepAuth = sameOrigin(target, redirect.value) || isSameHostHttpsUpgrade(target, redirect.value)
                PropfindStep.Redirect(
                    nextUrl = redirect.value.fullUrl,
                    nextAuth = if (keepAuth) authHeader else null,
                )
            }
        }
    }

    private sealed interface PropfindStep {
        data class Done(
            val result: WebDavResult<HttpResponse>,
        ) : PropfindStep

        data class Redirect(
            val nextUrl: String,
            val nextAuth: String?,
        ) : PropfindStep
    }

    private fun resolveRedirectIfNeeded(
        currentTarget: ConnectionTarget,
        response: HttpResponse,
        hop: Int,
    ): WebDavResult<ConnectionTarget>? {
        val location = response.headers[HEADER_LOCATION]
        if (response.statusCode !in REDIRECT_CODES || location.isNullOrBlank() || hop >= MAX_REDIRECTS) {
            return null
        }
        val nextUrl = resolveHref(currentTarget.fullUrl, location) ?: return WebDavResult.Error(WebDavFailure.InvalidResponse)
        val nextTarget = parseConnectionTarget(nextUrl) ?: return WebDavResult.Error(WebDavFailure.InvalidUrl)
        return when {
            currentTarget.isHttps && !nextTarget.isHttps ->
                WebDavResult.Error(WebDavFailure.InvalidUrl)
            !nextTarget.isHttps && !WebDavUrlNormalizer.isCleartextHostAllowed(nextUrl) ->
                WebDavResult.Error(WebDavFailure.InvalidUrl)
            WebDavUrlNormalizer.requiresLocalNetworkPermission(nextUrl) && !localNetworkAllowed() ->
                WebDavResult.Error(WebDavFailure.LocalNetworkRequired)
            else -> WebDavResult.Success(nextTarget.copy(fullUrl = nextUrl))
        }
    }

    private fun mapPropfindResponse(response: HttpResponse): WebDavResult<HttpResponse> =
        when (response.statusCode) {
            HTTP_OK, HTTP_MULTI_STATUS -> WebDavResult.Success(response)
            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> WebDavResult.Error(WebDavFailure.Unauthorized)
            HTTP_NOT_FOUND -> WebDavResult.Error(WebDavFailure.NotFound)
            else -> WebDavResult.Error(WebDavFailure.Http(response.statusCode))
        }

    private fun sendSinglePropfind(
        target: ConnectionTarget,
        authHeader: String?,
        effectiveConnectTimeoutMs: Int,
        effectiveReadTimeoutMs: Int,
    ): WebDavResult<HttpResponse> {
        var socket: Socket? = null
        return try {
            val activeSocket = openSocket(target, effectiveConnectTimeoutMs, effectiveReadTimeoutMs)
            socket = activeSocket
            writePropfindRequest(activeSocket, target, authHeader)
            readHttpResponse(BufferedInputStream(activeSocket.getInputStream()), target.fullUrl)
        } catch (_: SocketTimeoutException) {
            WebDavResult.Error(WebDavFailure.Timeout)
        } catch (e: SecurityException) {
            val failure =
                if (WebDavUrlNormalizer.requiresLocalNetworkPermission(target.fullUrl)) {
                    WebDavFailure.LocalNetworkRequired
                } else {
                    WebDavFailure.Unreachable(e.message ?: e::class.java.simpleName)
                }
            WebDavResult.Error(failure)
        } catch (e: IOException) {
            WebDavResult.Error(WebDavFailure.Unreachable(e.message ?: e::class.java.simpleName))
        } catch (e: IllegalArgumentException) {
            WebDavResult.Error(WebDavFailure.Unreachable(e.message ?: e::class.java.simpleName))
        } finally {
            closeQuietly(socket)
        }
    }

    private fun openSocket(
        target: ConnectionTarget,
        effectiveConnectTimeoutMs: Int,
        effectiveReadTimeoutMs: Int,
    ): Socket {
        val raw = Socket()
        var ssl: SSLSocket? = null
        var connected = false
        try {
            raw.connect(InetSocketAddress(target.host, target.port), effectiveConnectTimeoutMs)
            raw.soTimeout = effectiveReadTimeoutMs
            if (!target.isHttps) {
                connected = true
                return raw
            }
            val tlsSocket = sslSocketFactory.createSocket(raw, target.host, target.port, true) as SSLSocket
            ssl = tlsSocket
            tlsSocket.soTimeout = effectiveReadTimeoutMs
            tlsSocket.startHandshake()
            if (!hostnameVerifier.verify(target.host, tlsSocket.session)) {
                throw SSLPeerUnverifiedException("Hostname verification failed for ${target.host}")
            }
            connected = true
            return tlsSocket
        } finally {
            if (!connected) {
                closeQuietly(ssl)
                closeQuietly(raw)
            }
        }
    }

    private fun writePropfindRequest(
        socket: Socket,
        target: ConnectionTarget,
        authHeader: String?,
    ) {
        val bodyBytes = PROPFIND_BODY.toByteArray(Charsets.UTF_8)
        val requestText =
            buildString {
                append("PROPFIND ").append(target.requestPath).append(" HTTP/1.1\r\n")
                append("Host: ").append(target.hostHeader).append("\r\n")
                append("User-Agent: NorthernReel/").append(sanitizeHeaderValue(appVersion)).append("\r\n")
                append("Accept: application/xml, text/xml, */*\r\n")
                append("Accept-Encoding: identity\r\n")
                append("Depth: 1\r\n")
                append("Content-Type: application/xml; charset=utf-8\r\n")
                append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                if (!authHeader.isNullOrBlank()) {
                    append(WebDavBasicAuth.HEADER_AUTHORIZATION)
                        .append(": ")
                        .append(sanitizeHeaderValue(authHeader))
                        .append("\r\n")
                }
                append("Connection: close\r\n")
                append("\r\n")
            }
        val output = socket.getOutputStream()
        output.write(requestText.toByteArray(Charsets.ISO_8859_1))
        output.write(bodyBytes)
        output.flush()
    }

    private fun readHttpResponse(
        input: InputStream,
        finalUrl: String,
    ): WebDavResult<HttpResponse> {
        val head = readResponseHead(input) ?: return WebDavResult.Error(WebDavFailure.InvalidResponse)
        val rawBytes = readBodyBytes(input, head.headers) ?: return WebDavResult.Error(WebDavFailure.InvalidResponse)
        val decodedBytes = decodeBodyBytes(rawBytes, head.headers) ?: return WebDavResult.Error(WebDavFailure.InvalidResponse)
        return WebDavResult.Success(
            HttpResponse(
                statusCode = head.statusCode,
                headers = head.headers,
                body = decodedBytes.toString(Charsets.UTF_8),
                finalUrl = finalUrl,
            ),
        )
    }

    private fun readResponseHead(input: InputStream): ResponseHead? {
        while (true) {
            val statusLine = readAsciiLine(input) ?: return null
            val statusCode = parseStatusCode(statusLine) ?: return null
            val headers = readHeaders(input) ?: return null
            if (statusCode !in INTERIM_STATUS_MIN..INTERIM_STATUS_MAX) {
                return ResponseHead(statusCode = statusCode, headers = headers)
            }
        }
    }

    private fun decodeBodyBytes(
        rawBytes: ByteArray,
        headers: Map<String, String>,
    ): ByteArray? =
        if (headers[HEADER_CONTENT_ENCODING]?.contains(ENCODING_GZIP, ignoreCase = true) == true) {
            gunzipCapped(rawBytes)
        } else {
            rawBytes
        }

    private data class ResponseHead(
        val statusCode: Int,
        val headers: Map<String, String>,
    )

    private fun readHeaders(input: InputStream): Map<String, String>? {
        val headers = LinkedHashMap<String, String>()
        var count = 0
        while (true) {
            val line = readAsciiLine(input) ?: return null
            if (line.isEmpty()) return headers
            count += 1
            if (count > MAX_HEADER_COUNT) return null
            val colon = line.indexOf(':')
            if (colon > 0) {
                val name = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                headers[name] = value
            }
        }
    }

    private fun readBodyBytes(
        input: InputStream,
        headers: Map<String, String>,
    ): ByteArray? {
        val transferEncoding = headers[HEADER_TRANSFER_ENCODING]
        if (transferEncoding != null && transferEncoding.contains(ENCODING_CHUNKED, ignoreCase = true)) {
            return readChunkedBody(input)
        }
        val contentLength = headers[HEADER_CONTENT_LENGTH]?.toLongOrNull()
        return if (contentLength != null) {
            if (contentLength < 0L || contentLength > MAX_RESPONSE_BYTES) null else readExactBytes(input, contentLength.toInt())
        } else {
            readToEofCapped(input)
        }
    }

    private fun readChunkedBody(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val chunkSize = parseNextChunkSize(input) ?: return null
            if (chunkSize == 0) {
                drainChunkTrailers(input)
                return out.toByteArray()
            }
            if (total + chunkSize > MAX_RESPONSE_BYTES) return null
            val chunk = readExactBytes(input, chunkSize) ?: return null
            out.write(chunk)
            total += chunk.size
            // Consume CRLF after each chunk.
            readAsciiLine(input) ?: return null
        }
    }

    private fun parseNextChunkSize(input: InputStream): Int? {
        val sizeLine = readAsciiLine(input) ?: return null
        val sizeHex = sizeLine.substringBefore(';').trim()
        return sizeHex.toIntOrNull(HEX_RADIX)?.takeIf { it >= 0 }
    }

    private fun drainChunkTrailers(input: InputStream) {
        while (true) {
            val trailer = readAsciiLine(input) ?: break
            if (trailer.isEmpty()) break
        }
    }

    private fun readExactBytes(
        input: InputStream,
        length: Int,
    ): ByteArray? {
        if (length == 0) return ByteArray(0)
        val result = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(result, offset, length - offset)
            if (read < 0) return null
            offset += read
        }
        return result
    }

    private fun readToEofCapped(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_RESPONSE_BYTES) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun gunzipCapped(compressed: ByteArray): ByteArray? =
        try {
            GZIPInputStream(ByteArrayInputStream(compressed)).use(::readToEofCapped)
        } catch (_: IOException) {
            null
        }

    private fun readAsciiLine(input: InputStream): String? {
        val out = StringBuilder()
        while (true) {
            val next = input.read()
            if (next < 0) return if (out.isEmpty()) null else out.toString()
            if (next == '\n'.code) {
                if (out.isNotEmpty() && out.last() == '\r') out.setLength(out.length - 1)
                return out.toString()
            }
            if (out.length >= MAX_LINE_BYTES) return null
            out.append(next.toChar())
        }
    }

    private fun parseStatusCode(statusLine: String): Int? {
        val parts = statusLine.trim().split(' ')
        if (parts.size < 2 || !parts[0].startsWith("HTTP/", ignoreCase = true)) return null
        return parts[1].toIntOrNull()?.takeIf { it in 100..599 }
    }

    private fun parseConnectionTarget(url: String): ConnectionTarget? {
        val parts = splitUriReference(url)
        val scheme = parts.scheme?.lowercase() ?: return null
        val isHttps =
            when (scheme) {
                "https" -> true
                "http" -> false
                else -> return null
            }
        val authority = parts.authority ?: return null
        val host = hostOf(authority)?.takeIf { it.isNotEmpty() } ?: return null
        val defaultPort = if (isHttps) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
        val explicitPort = extractPortOrNull(authority)
        val port = explicitPort ?: defaultPort
        val formattedHost = if (':' in host) "[$host]" else host
        val hostHeader = if (explicitPort == null || port == defaultPort) formattedHost else "$formattedHost:$port"
        val rawPath = parts.path.ifEmpty { "/" }.replace(" ", "%20")
        val requestPath = if (parts.query != null) "$rawPath?${parts.query}" else rawPath
        return ConnectionTarget(
            fullUrl = url,
            isHttps = isHttps,
            host = host,
            port = port,
            hostHeader = hostHeader,
            requestPath = requestPath,
        )
    }

    private fun extractPortOrNull(authority: String): Int? {
        val afterHost = if (authority.startsWith('[')) authority.substringAfter(']') else authority
        if (':' !in afterHost) return null
        return afterHost.substringAfter(':').toIntOrNull()
    }

    private fun sameOrigin(
        a: ConnectionTarget,
        b: ConnectionTarget,
    ): Boolean = a.isHttps == b.isHttps && a.host.equals(b.host, ignoreCase = true) && a.port == b.port

    private fun isSameHostHttpsUpgrade(
        from: ConnectionTarget,
        to: ConnectionTarget,
    ): Boolean = !from.isHttps && to.isHttps && from.host.equals(to.host, ignoreCase = true)

    private fun closeQuietly(socket: Socket?) {
        if (socket == null) return
        try {
            socket.close()
        } catch (_: IOException) {
            // Best-effort socket cleanup.
        }
    }

    private data class ConnectionTarget(
        val fullUrl: String,
        val isHttps: Boolean,
        val host: String,
        val port: Int,
        val hostHeader: String,
        val requestPath: String,
    )

    private data class HttpResponse(
        val statusCode: Int,
        val headers: Map<String, String>,
        val body: String,
        val finalUrl: String,
    )

    companion object {
        internal const val DEFAULT_CONNECT_TIMEOUT_MS = 6_000
        internal const val DEFAULT_READ_TIMEOUT_MS = 12_000

        /**
         * Pure Kotlin WebDAV `207 Multi-Status` XML parser extracting `<response>`, `<href>`,
         * `<getcontentlength>`, `<getlastmodified>`, and `<collection/>` entries.
         */
        internal fun parseMultiStatusXml(
            xml: String,
            folderUrl: String,
        ): List<WebDavEntry> {
            val folderBase = WebDavUrlNormalizer.folderRequestUrl(folderUrl)
            val folderPath = normalizedComparePath(folderBase)
            return RESPONSE_BLOCK_REGEX
                .findAll(xml)
                .mapNotNull { match -> parseResponseBlock(match.groupValues[1], folderBase, folderPath) }
                .toList()
        }

        private fun parseResponseBlock(
            block: String,
            folderBase: String,
            folderPath: String,
        ): WebDavEntry? {
            val target = resolveResponseTarget(block, folderBase, folderPath) ?: return null
            val resourceType = extractTagText(block, RESOURCE_TYPE_TAG_REGEX).orEmpty()
            val isCollection =
                COLLECTION_TAG_REGEX.containsMatchIn(resourceType) ||
                    target.rawHref.endsWith('/')
            val contentLength = extractTagText(block, CONTENT_LENGTH_TAG_REGEX)?.trim()?.toLongOrNull()
            val lastModified = extractTagText(block, LAST_MODIFIED_TAG_REGEX)?.let(::unescapeXml)?.trim()?.takeIf { it.isNotEmpty() }
            return WebDavEntry(
                href = target.rawHref,
                resolvedUrl = target.resolvedUrl,
                fileName = target.fileName,
                contentLength = contentLength,
                lastModified = lastModified,
                lastModifiedEpochMs = lastModified?.let(::parseHttpOrIsoDate),
                isCollection = isCollection,
            )
        }

        private fun resolveResponseTarget(
            block: String,
            folderBase: String,
            folderPath: String,
        ): ResolvedResponseTarget? {
            val rawHref = extractTagText(block, HREF_TAG_REGEX)?.let(::unescapeXml)?.trim().orEmpty()
            val resolvedUrl = rawHref.takeIf { it.isNotEmpty() }?.let { resolveHref(folderBase, it) } ?: return null
            if (normalizedComparePath(resolvedUrl) == folderPath) return null
            val fileName = extractFileName(resolvedUrl) ?: return null
            return ResolvedResponseTarget(rawHref = rawHref, resolvedUrl = resolvedUrl, fileName = fileName)
        }

        private data class ResolvedResponseTarget(
            val rawHref: String,
            val resolvedUrl: String,
            val fileName: String,
        )

        internal fun mapEntriesToMovies(
            entries: List<WebDavEntry>,
            normalizedFolderUrl: String,
        ): List<WebDavMovieItem> {
            val files = entries.filterNot(WebDavEntry::isCollection)
            val videos = files.filter { FilenameMovieParser.isSupportedVideoFile(it.fileName) }
            if (videos.isEmpty()) return emptyList()
            val artworkIndex = buildArtworkIndex(files)
            val allowFolderDefaults = videos.size == 1
            return videos.map { entry ->
                val parsed = FilenameMovieParser.parseFilename(entry.fileName)
                val videoStem = FilenameMovieParser.stripVideoExtension(entry.fileName)
                val matched = artworkIndex.matchFor(videoStem, parsed.title, allowFolderDefaults)
                val movie =
                    SourceMovie(
                        id = "$WEBDAV_ID_PREFIX${sha256Hex(entry.resolvedUrl.toByteArray()).take(ID_HEX_LENGTH)}",
                        sourceKind = MediaSourceKind.LOCAL_MEDIA,
                        name = parsed.title.ifBlank { entry.fileName },
                        year = parsed.year,
                        runtimeTicks = null,
                        officialRating = null,
                        communityRating = null,
                        overview = null,
                        genres = emptyList(),
                        primaryImageUrl = matched.posterUrl ?: "$VIDEO_THUMB_PREFIX${entry.resolvedUrl}",
                        backdropImageUrl = matched.backdropUrl,
                        videoBadge = parsed.videoBadge,
                        audioBadge = parsed.audioBadge,
                        played = false,
                        isDemo = false,
                        externalPlaybackUri = entry.resolvedUrl,
                        serverIdentifier = normalizedFolderUrl,
                    )
                WebDavMovieItem(
                    movie = movie,
                    lastModifiedEpochMs = entry.lastModifiedEpochMs ?: 0L,
                )
            }
        }

        internal fun resolveHref(
            folderBaseUrl: String,
            rawHref: String,
        ): String? {
            val trimmed = rawHref.trim()
            if (trimmed.isEmpty()) return null
            val resolved = resolveReference(splitUriReference(folderBaseUrl), splitUriReference(trimmed))
            val scheme = resolved.scheme?.lowercase(Locale.US)
            val isHttpScheme = scheme == HTTP_SCHEME || scheme == HTTPS_SCHEME
            val normalizedAuthority = resolved.authority?.let(::normalizeResolvedAuthority)
            if (!isHttpScheme || normalizedAuthority == null) return null
            val normalized =
                resolved.copy(
                    scheme = scheme,
                    authority = normalizedAuthority,
                    path = encodeUnsafeUriChars(resolved.path),
                    query = resolved.query?.let(::encodeUnsafeUriChars),
                    fragment = null,
                )
            return normalized.toUriString()
        }

        private fun normalizeResolvedAuthority(authority: String): String? {
            if (authority.isEmpty() || '@' in authority) return null
            val host = hostOf(authority)?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
            val afterHost = if (authority.startsWith('[')) authority.substringAfter(']') else authority
            val rawPort = if (':' in afterHost) afterHost.substringAfter(':') else ""
            val formattedHost = if (':' in host) "[$host]" else host
            return if (rawPort.isEmpty()) formattedHost else "$formattedHost:$rawPort"
        }

        private fun encodeUnsafeUriChars(value: String): String =
            value
                .replace(" ", "%20")
                .replace("[", "%5B")
                .replace("]", "%5D")

        internal fun percentDecodePathSegment(encoded: String): String {
            if ('%' !in encoded) return encoded
            val out = ByteArrayOutputStream(encoded.length)
            var index = 0
            while (index < encoded.length) {
                val ch = encoded[index]
                if (ch == '%' && index + 2 < encoded.length) {
                    val high = encoded[index + 1].digitToIntOrNull(HEX_RADIX)
                    val low = encoded[index + 2].digitToIntOrNull(HEX_RADIX)
                    if (high != null && low != null) {
                        out.write((high shl 4) or low)
                        index += 3
                        continue
                    }
                }
                val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                out.write(bytes)
                index += 1
            }
            return out.toString(Charsets.UTF_8.name())
        }

        private fun normalizedComparePath(url: String): String {
            val rawPath = splitUriReference(url).path
            return percentDecodePathSegment(rawPath).trimEnd('/')
        }

        private fun extractFileName(resolvedUrl: String): String? {
            val path = splitUriReference(resolvedUrl).path.trimEnd('/')
            val lastSegment = path.substringAfterLast('/')
            if (lastSegment.isEmpty()) return null
            return percentDecodePathSegment(lastSegment).trim().takeIf { it.isNotEmpty() }
        }

        private fun extractTagText(
            xml: String,
            pattern: Regex,
        ): String? = pattern.find(xml)?.groupValues?.get(1)

        private fun unescapeXml(text: String): String {
            if ('&' !in text) return text
            return XML_ENTITY_REGEX.replace(text) { match ->
                val entity = match.groupValues[1]
                when {
                    entity == "amp" -> "&"
                    entity == "lt" -> "<"
                    entity == "gt" -> ">"
                    entity == "quot" -> "\""
                    entity == "apos" -> "'"
                    entity.startsWith("#x", ignoreCase = true) ->
                        entity.drop(2).toIntOrNull(HEX_RADIX)?.let { code -> String(Character.toChars(code)) } ?: match.value
                    entity.startsWith("#") ->
                        entity.drop(1).toIntOrNull()?.let { code -> String(Character.toChars(code)) } ?: match.value
                    else -> match.value
                }
            }
        }

        private fun parseHttpOrIsoDate(raw: String): Long? {
            val patterns =
                listOf(
                    "EEE, dd MMM yyyy HH:mm:ss zzz",
                    "EEE, dd-MMM-yy HH:mm:ss zzz",
                    "yyyy-MM-dd'T'HH:mm:ss'Z'",
                    "yyyy-MM-dd'T'HH:mm:ssXXX",
                )
            for (pattern in patterns) {
                val parsed =
                    try {
                        val fmt = SimpleDateFormat(pattern, Locale.US)
                        fmt.timeZone = TimeZone.getTimeZone("GMT")
                        fmt.parse(raw)?.time
                    } catch (_: ParseException) {
                        null
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                if (parsed != null) return parsed
            }
            return null
        }

        private fun buildArtworkIndex(files: List<WebDavEntry>): SiblingArtworkIndex {
            val explicitPosters = HashMap<String, String>()
            val defaultPosters = HashMap<String, String>()
            val backdrops = HashMap<String, String>()
            val normalizedPosters = HashMap<String, String>()
            val normalizedBackdrops = HashMap<String, String>()
            var folderPoster: String? = null
            var folderBackdrop: String? = null

            for (file in files) {
                val ext = extensionOf(file.fileName)
                if (ext !in SUPPORTED_IMAGE_EXTENSIONS) continue
                val stem = file.fileName.substring(0, file.fileName.length - ext.length - 1).lowercase(Locale.US)
                when {
                    stem in FOLDER_POSTER_NAMES -> if (folderPoster == null) folderPoster = file.resolvedUrl
                    stem in FOLDER_BACKDROP_NAMES -> if (folderBackdrop == null) folderBackdrop = file.resolvedUrl
                    else -> {
                        val backdropBase = stripSuffix(stem, BACKDROP_SUFFIXES)
                        val posterBase = if (backdropBase == null) stripSuffix(stem, POSTER_SUFFIXES) else null
                        when {
                            backdropBase != null -> {
                                backdrops.putIfAbsent(backdropBase, file.resolvedUrl)
                                normalizedBackdrops.putIfAbsent(normalizeArtworkKey(backdropBase), file.resolvedUrl)
                            }
                            posterBase != null -> {
                                explicitPosters.putIfAbsent(posterBase, file.resolvedUrl)
                                normalizedPosters.putIfAbsent(normalizeArtworkKey(posterBase), file.resolvedUrl)
                            }
                            else -> {
                                defaultPosters.putIfAbsent(stem, file.resolvedUrl)
                                normalizedPosters.putIfAbsent(normalizeArtworkKey(stem), file.resolvedUrl)
                            }
                        }
                    }
                }
            }
            return SiblingArtworkIndex(
                explicitPosters = explicitPosters,
                defaultPosters = defaultPosters,
                backdrops = backdrops,
                normalizedPosters = normalizedPosters,
                normalizedBackdrops = normalizedBackdrops,
                folderPoster = folderPoster,
                folderBackdrop = folderBackdrop,
            )
        }

        private fun extensionOf(fileName: String): String {
            val dot = fileName.lastIndexOf('.')
            if (dot <= 0 || dot == fileName.lastIndex) return ""
            return fileName.substring(dot + 1).lowercase(Locale.US)
        }

        private fun stripSuffix(
            stem: String,
            suffixes: List<String>,
        ): String? =
            suffixes
                .firstOrNull { suffix -> stem.endsWith(suffix) && stem.length > suffix.length }
                ?.let { suffix -> stem.dropLast(suffix.length) }

        private fun normalizeArtworkKey(value: String): String = value.lowercase(Locale.US).replace(NON_ALNUM_REGEX, "")

        private fun sanitizeHeaderValue(value: String): String = value.filter { it in ' '..'~' && it != '\r' && it != '\n' }

        private data class MatchedArtwork(
            val posterUrl: String?,
            val backdropUrl: String?,
        )

        private class SiblingArtworkIndex(
            private val explicitPosters: Map<String, String>,
            private val defaultPosters: Map<String, String>,
            private val backdrops: Map<String, String>,
            private val normalizedPosters: Map<String, String>,
            private val normalizedBackdrops: Map<String, String>,
            private val folderPoster: String?,
            private val folderBackdrop: String?,
        ) {
            fun matchFor(
                videoStem: String,
                cleanTitle: String,
                allowFolderDefaults: Boolean,
            ): MatchedArtwork {
                val exactStem = videoStem.lowercase(Locale.US)
                val normalizedStem = normalizeArtworkKey(videoStem)
                val normalizedTitle = normalizeArtworkKey(cleanTitle)
                val poster =
                    explicitPosters[exactStem]
                        ?: defaultPosters[exactStem]
                        ?: normalizedPosters[normalizedStem]
                        ?: normalizedPosters[normalizedTitle]
                        ?: if (allowFolderDefaults) folderPoster else null
                val backdrop =
                    backdrops[exactStem]
                        ?: normalizedBackdrops[normalizedStem]
                        ?: normalizedBackdrops[normalizedTitle]
                        ?: if (allowFolderDefaults) folderBackdrop else null
                return MatchedArtwork(posterUrl = poster, backdropUrl = backdrop)
            }
        }

        private const val PROPFIND_BODY =
            """<?xml version="1.0" encoding="utf-8"?>""" +
                """<d:propfind xmlns:d="DAV:"><d:prop>""" +
                """<d:resourcetype/><d:getcontentlength/><d:getlastmodified/><d:displayname/>""" +
                """</d:prop></d:propfind>"""

        private const val WEBDAV_ID_PREFIX = "webdav:"
        private const val VIDEO_THUMB_PREFIX = "video-thumb://"
        private const val ID_HEX_LENGTH = 16
        private const val HTTP_SCHEME = "http"
        private const val HTTPS_SCHEME = "https"
        private const val HTTP_PREFIX = "http://"
        private const val DEFAULT_HTTP_PORT = 80
        private const val DEFAULT_HTTPS_PORT = 443
        private const val HTTP_OK = 200
        private const val HTTP_MULTI_STATUS = 207
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val INTERIM_STATUS_MIN = 100
        private const val INTERIM_STATUS_MAX = 199
        private const val MAX_REDIRECTS = 3
        private const val MAX_HEADER_COUNT = 128
        private const val MAX_LINE_BYTES = 16 * 1024
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val COPY_BUFFER_BYTES = 16 * 1024
        private const val HEX_RADIX = 16
        private const val DEFAULT_APP_VERSION = "1.0.0"

        private const val HEADER_LOCATION = "location"
        private const val HEADER_CONTENT_LENGTH = "content-length"
        private const val HEADER_TRANSFER_ENCODING = "transfer-encoding"
        private const val HEADER_CONTENT_ENCODING = "content-encoding"
        private const val ENCODING_CHUNKED = "chunked"
        private const val ENCODING_GZIP = "gzip"

        private val REDIRECT_CODES = setOf(301, 302, 307, 308)
        private val SUPPORTED_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
        private val FOLDER_POSTER_NAMES = setOf("poster", "folder", "cover")
        private val FOLDER_BACKDROP_NAMES = setOf("fanart", "backdrop", "background")
        private val POSTER_SUFFIXES = listOf("-poster", "_poster", ".poster", "-cover", "_cover", "-thumb", "_thumb")
        private val BACKDROP_SUFFIXES =
            listOf("-fanart", "_fanart", ".fanart", "-backdrop", "_backdrop", ".backdrop", "-background", "_background")

        private val RESPONSE_BLOCK_REGEX =
            Regex(
                """<(?:[A-Za-z0-9_.-]+:)?response(?:\s[^>]*)?>(.*?)</(?:[A-Za-z0-9_.-]+:)?response>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            )
        private val HREF_TAG_REGEX =
            Regex(
                """<(?:[A-Za-z0-9_.-]+:)?href(?:\s[^>]*)?>(.*?)</(?:[A-Za-z0-9_.-]+:)?href>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            )
        private val CONTENT_LENGTH_TAG_REGEX =
            Regex(
                """<(?:[A-Za-z0-9_.-]+:)?getcontentlength(?:\s[^>]*)?>(.*?)</(?:[A-Za-z0-9_.-]+:)?getcontentlength>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            )
        private val LAST_MODIFIED_TAG_REGEX =
            Regex(
                """<(?:[A-Za-z0-9_.-]+:)?getlastmodified(?:\s[^>]*)?>(.*?)</(?:[A-Za-z0-9_.-]+:)?getlastmodified>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            )
        private val RESOURCE_TYPE_TAG_REGEX =
            Regex(
                """<(?:[A-Za-z0-9_.-]+:)?resourcetype(?:\s[^>]*)?>(.*?)</(?:[A-Za-z0-9_.-]+:)?resourcetype>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            )
        private val COLLECTION_TAG_REGEX =
            Regex("""<(?:[A-Za-z0-9_.-]+:)?collection(?:\s[^>]*)?/?>""", RegexOption.IGNORE_CASE)
        private val XML_ENTITY_REGEX = Regex("""&([A-Za-z]+|#\d+|#x[0-9A-Fa-f]+);""")
        private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")
    }
}

private fun extractEligibleChildFolders(
    entries: List<WebDavEntry>,
    parentNormalizedUrl: String,
): List<String> {
    val parentOrigin = normalizedOriginOf(parentNormalizedUrl) ?: return emptyList()
    val parentPath = normalizedFolderPathOf(parentNormalizedUrl)
    return entries
        .asSequence()
        .filter(WebDavEntry::isCollection)
        .filterNot { isNoiseDirectoryName(it.fileName) }
        .filter { isSameOriginDescendant(it.resolvedUrl, parentOrigin, parentPath) }
        .map { it.resolvedUrl.trimEnd('/') }
        .distinct()
        .toList()
}

private fun isSameOriginDescendant(
    candidateUrl: String,
    parentOrigin: String,
    parentPath: String,
): Boolean {
    if (normalizedOriginOf(candidateUrl) != parentOrigin) return false
    val candidatePath = normalizedFolderPathOf(candidateUrl)
    val expectedPrefix = "$parentPath/"
    return candidatePath.startsWith(expectedPrefix) && candidatePath.length > expectedPrefix.length
}

private fun normalizedOriginOf(url: String): String? {
    val parts = splitUriReference(url)
    val scheme = parts.scheme?.lowercase(Locale.US)
    val isHttp = scheme == WEBDAV_HTTP_SCHEME || scheme == WEBDAV_HTTPS_SCHEME
    val authority = parts.authority
    val host = authority?.let(::hostOf)?.lowercase(Locale.US)?.removeSuffix(".")
    if (!isHttp || authority == null || '@' in authority || host.isNullOrEmpty()) return null
    val afterHost = if (authority.startsWith('[')) authority.substringAfter(']') else authority
    val rawPort = if (':' in afterHost) afterHost.substringAfter(':') else ""
    val explicitPort = rawPort.takeIf { it.isNotEmpty() }?.toIntOrNull()
    val defaultPort = if (scheme == WEBDAV_HTTPS_SCHEME) WEBDAV_HTTPS_PORT else WEBDAV_HTTP_PORT
    val effectivePort = explicitPort ?: defaultPort
    val formattedHost = if (':' in host) "[$host]" else host
    return "$scheme://$formattedHost:$effectivePort"
}

private fun normalizedFolderPathOf(url: String): String = WebDavClient.percentDecodePathSegment(splitUriReference(url).path).trimEnd('/')

private fun isNoiseDirectoryName(fileName: String): Boolean {
    val trimmed = fileName.trim()
    if (trimmed.isEmpty()) return true
    if (trimmed[0] in NOISE_DIR_PREFIXES) return true
    val lowered = trimmed.lowercase(Locale.US)
    val spaced = lowered.replace('_', ' ').replace('-', ' ').replace('.', ' ')
    return lowered in NOISE_DIR_NAMES || spaced in NOISE_DIR_NAMES
}

private const val WEBDAV_HTTP_SCHEME = "http"
private const val WEBDAV_HTTPS_SCHEME = "https"
private const val WEBDAV_HTTP_PORT = 80
private const val WEBDAV_HTTPS_PORT = 443
private val NOISE_DIR_PREFIXES = setOf('.', '@', '#')
private val NOISE_DIR_NAMES =
    setOf(
        "extras",
        "featurettes",
        "trailers",
        "subtitles",
        "subs",
        "sample",
        "samples",
        "bonus",
        "deleted scenes",
        "behind the scenes",
        "system volume information",
    )
