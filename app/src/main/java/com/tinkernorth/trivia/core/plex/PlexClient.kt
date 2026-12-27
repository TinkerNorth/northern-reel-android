// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.plex

import com.tinkernorth.trivia.core.net.UriParts
import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.resolveReference
import com.tinkernorth.trivia.core.net.splitUriReference
import com.tinkernorth.trivia.core.net.toUriString
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.SourceMovie
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder

/**
 * Pure blocking HTTP client for Plex Media Server, `plex.tv` PIN OAuth/resource discovery, and
 * strictly localhost Plex Companion auto-play, built directly on [HttpURLConnection] and [Json].
 *
 * Every method blocks and must be called off the main thread. All transport, HTTP, timeout,
 * permission, and parsing errors are returned as [PlexResult.Error] without throwing.
 */
class PlexClient internal constructor(
    private val json: Json = DEFAULT_PLEX_JSON,
    private val appVersion: String = DEFAULT_APP_VERSION,
    private val plexTvBaseUrl: String = DEFAULT_PLEX_TV_BASE_URL,
    private val localNetworkAllowed: () -> Boolean = { true },
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val companionTimeoutMs: Int = DEFAULT_COMPANION_TIMEOUT_MS,
) {
    /** Creates a 4-character Plex TV link PIN via `POST $plexTvBaseUrl/api/v2/pins?strong=false`. */
    fun createPin(clientId: String): PlexResult<PlexPinState> {
        val base = validateTarget(plexTvBaseUrl) ?: return failureForTarget(plexTvBaseUrl)
        val cleanClientId = clientId.trimmedOrNull() ?: return PlexResult.Error(PlexFailure.InvalidResponse)
        return executeJson<PlexPinDto>(
            url = "$base/api/v2/pins?strong=false",
            method = METHOD_POST,
            clientId = cleanClientId,
            authToken = null,
        ).flatMap(::toPinState)
    }

    /** Polls a Plex TV PIN via `GET $plexTvBaseUrl/api/v2/pins/$pinId`. */
    fun pollPin(
        pinId: Long,
        clientId: String,
    ): PlexResult<PlexPinState> {
        if (pinId <= 0L) return PlexResult.Error(PlexFailure.InvalidResponse)
        val base = validateTarget(plexTvBaseUrl) ?: return failureForTarget(plexTvBaseUrl)
        val cleanClientId = clientId.trimmedOrNull() ?: return PlexResult.Error(PlexFailure.InvalidResponse)
        return executeJson<PlexPinDto>(
            url = "$base/api/v2/pins/$pinId",
            method = METHOD_GET,
            clientId = cleanClientId,
            authToken = null,
            mapNotFoundAsPinExpired = true,
        ).flatMap { dto ->
            val token = dto.authToken.trimmedOrNull()
            if (token == null && dto.expiresIn != null && dto.expiresIn <= 0) {
                PlexResult.Error(PlexFailure.PinExpired)
            } else {
                toPinState(dto)
            }
        }
    }

    /** Fetches reachable Plex Media Servers for an account via `GET $plexTvBaseUrl/api/v2/resources`. */
    fun fetchServers(
        authToken: String,
        clientId: String,
    ): PlexResult<List<PlexResourceServer>> {
        val base = validateTarget(plexTvBaseUrl) ?: return failureForTarget(plexTvBaseUrl)
        val cleanToken = authToken.trimmedOrNull() ?: return PlexResult.Error(PlexFailure.Unauthorized)
        val cleanClientId = clientId.trimmedOrNull() ?: return PlexResult.Error(PlexFailure.InvalidResponse)
        return executeJson<List<PlexResourceDto>>(
            url = "$base/api/v2/resources?includeHttps=1&includeRelay=0",
            method = METHOD_GET,
            clientId = cleanClientId,
            authToken = cleanToken,
        ).flatMap { resources ->
            val servers =
                resources
                    .mapNotNull { it.toDomainServer(fallbackToken = cleanToken) }
                    .sortedWith(compareByDescending<PlexResourceServer> { it.owned }.thenBy { it.name.lowercase() })
            PlexResult.Success(servers)
        }
    }

    /**
     * Probes a Plex Media Server at [serverUrl] for its `machineIdentifier` and `friendlyName`.
     * Uses `GET /` when [authToken] is provided (falling back to `/identity` on 401/403/404), or
     * `GET /identity` for unauthenticated probes.
     */
    fun probeServer(
        serverUrl: String,
        authToken: String?,
        clientId: String,
    ): PlexResult<PlexServerIdentity> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        val cleanClientId = clientId.trimmedOrNull() ?: return PlexResult.Error(PlexFailure.InvalidResponse)
        val cleanToken = authToken.trimmedOrNull()
        val fallbackName = PlexUrlNormalizer.extractNormalizedHost(base) ?: DEFAULT_SERVER_NAME
        if (cleanToken == null) {
            return executeProbe("$base/identity", cleanClientId, authToken = null, fallbackName = fallbackName)
        }
        val rootResult = executeProbe("$base/", cleanClientId, authToken = cleanToken, fallbackName = fallbackName)
        val shouldFallback =
            rootResult is PlexResult.Error &&
                (
                    rootResult.failure == PlexFailure.Unauthorized ||
                        rootResult.failure == PlexFailure.Http(HttpURLConnection.HTTP_NOT_FOUND)
                )
        return if (shouldFallback) {
            executeProbe("$base/identity", cleanClientId, authToken = cleanToken, fallbackName = fallbackName)
        } else {
            rootResult
        }
    }

    /** Fetches movie library sections (`type == "movie"`) from `GET $serverUrl/library/sections`. */
    fun fetchMovieSections(
        serverUrl: String,
        authToken: String,
        clientId: String,
    ): PlexResult<List<PlexLibrarySection>> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        val cleanToken = authToken.trimmedOrNull() ?: return PlexResult.Error(PlexFailure.Unauthorized)
        val cleanClientId = clientId.trimmedOrNull() ?: return PlexResult.Error(PlexFailure.InvalidResponse)
        return executeJson<PlexSectionsResponseDto>(
            url = "$base/library/sections",
            method = METHOD_GET,
            clientId = cleanClientId,
            authToken = cleanToken,
        ).flatMap { response ->
            val container = response.container ?: return@flatMap PlexResult.Error(PlexFailure.InvalidResponse)
            val sections =
                container.directories.mapNotNull { dir ->
                    val key = dir.key.trimmedOrNull() ?: return@mapNotNull null
                    val type = dir.type.trimmedOrNull() ?: return@mapNotNull null
                    if (!type.equals(SECTION_TYPE_MOVIE, ignoreCase = true)) return@mapNotNull null
                    PlexLibrarySection(
                        key = key,
                        title = dir.title.trimmedOrNull() ?: DEFAULT_MOVIES_SECTION_TITLE,
                        type = SECTION_TYPE_MOVIE,
                    )
                }
            PlexResult.Success(sections)
        }
    }

    /**
     * Fetches movies across all configured movie library sections, deduplicating by `ratingKey`
     * and mapping Plex metadata, artwork transcode URLs, video/audio badges, and IMDb IDs into
     * unified [SourceMovie] entries.
     */
    fun fetchMovies(
        config: PlexServerConfig,
        filter: MediaFilter = MediaFilter.ALL,
        searchQuery: String? = null,
        limit: Int = DEFAULT_MOVIES_LIMIT,
    ): PlexResult<List<SourceMovie>> {
        val base = validateTarget(config.serverUrl) ?: return failureForTarget(config.serverUrl)
        val cleanToken = config.authToken.trimmedOrNull() ?: return PlexResult.Error(PlexFailure.Unauthorized)
        val safeLimit = limit.coerceIn(1, MAX_MOVIES_LIMIT)
        val sectionKeys = resolveMovieSectionKeys(base, cleanToken, config)
        return when (sectionKeys) {
            is PlexResult.Error -> sectionKeys
            is PlexResult.Success -> queryMovieSections(base, config, sectionKeys.value, filter, searchQuery, safeLimit)
        }
    }

    /**
     * Sends a Plex Companion `playMedia` command strictly to localhost (`127.0.0.1:32500` by
     * default) with a short 1.5s connect/read timeout so only Plex on this TV can be triggered.
     * Never throws.
     */
    fun sendLocalCompanionPlayMedia(
        config: PlexServerConfig,
        ratingKey: String,
        commandId: Int = 1,
        companionBaseUrl: String = PlexDeepLinks.LOCAL_COMPANION_BASE_URL,
    ): PlexResult<Unit> {
        val url =
            PlexDeepLinks.buildLocalCompanionPlayMediaUrl(
                companionBaseUrl = companionBaseUrl,
                serverUrl = config.serverUrl,
                machineIdentifier = config.machineIdentifier,
                ratingKey = ratingKey,
                authToken = config.authToken,
                commandId = commandId,
            ) ?: return PlexResult.Error(PlexFailure.InvalidUrl)
        return executeRaw(
            url = url,
            method = METHOD_GET,
            clientId = config.clientIdentifier,
            authToken = config.authToken,
            allowEmptyBody = true,
            allowRedirects = false,
            connectTimeout = companionTimeoutMs,
            readTimeout = companionTimeoutMs,
        ).flatMap { PlexResult.Success(Unit) }
    }

    private fun executeProbe(
        url: String,
        clientId: String,
        authToken: String?,
        fallbackName: String,
    ): PlexResult<PlexServerIdentity> =
        executeJson<PlexIdentityResponseDto>(
            url = url,
            method = METHOD_GET,
            clientId = clientId,
            authToken = authToken,
        ).flatMap { response ->
            val container = response.container
            val machineId = container?.machineIdentifier.trimmedOrNull()
            if (machineId == null) {
                PlexResult.Error(PlexFailure.InvalidResponse)
            } else {
                PlexResult.Success(
                    PlexServerIdentity(
                        machineIdentifier = machineId,
                        friendlyName = container?.friendlyName.trimmedOrNull() ?: fallbackName,
                        version = container?.version?.trim().orEmpty(),
                    ),
                )
            }
        }

    private fun resolveMovieSectionKeys(
        base: String,
        token: String,
        config: PlexServerConfig,
    ): PlexResult<List<String>> {
        val configured =
            config.movieSectionKeys
                .map(String::trim)
                .filter(String::isNotEmpty)
                .distinct()
        if (configured.isNotEmpty()) return PlexResult.Success(configured)
        return fetchMovieSections(base, token, config.clientIdentifier).flatMap { sections ->
            val keys = sections.map { it.key }.distinct()
            if (keys.isEmpty()) {
                PlexResult.Error(PlexFailure.NoMovieLibraries)
            } else {
                PlexResult.Success(keys)
            }
        }
    }

    private fun queryMovieSections(
        base: String,
        config: PlexServerConfig,
        sectionKeys: List<String>,
        filter: MediaFilter,
        searchQuery: String?,
        limit: Int,
    ): PlexResult<List<SourceMovie>> {
        val query = buildMoviesQuery(filter, searchQuery, limit)
        val merged = LinkedHashMap<String, ParsedPlexMovie>()
        var succeededSections = 0
        var firstError: PlexResult.Error? = null

        for (key in sectionKeys) {
            when (val sectionError = fetchSingleSectionInto(base, config, key, query, merged)) {
                null -> succeededSections++
                else -> {
                    if (sectionError.failure == PlexFailure.Unauthorized) return sectionError
                    if (firstError == null) firstError = sectionError
                }
            }
        }

        if (succeededSections == 0) {
            return firstError ?: PlexResult.Error(PlexFailure.NoMovieLibraries)
        }
        val ordered = orderParsedMovies(merged.values.toList(), filter, multipleSections = sectionKeys.size > 1)
        return PlexResult.Success(ordered.take(limit).map { it.movie })
    }

    private fun fetchSingleSectionInto(
        base: String,
        config: PlexServerConfig,
        sectionKey: String,
        query: String,
        merged: MutableMap<String, ParsedPlexMovie>,
    ): PlexResult.Error? {
        val url = "$base/library/sections/${urlEncode(sectionKey)}/all?$query"
        return when (val result = executeJson<PlexMoviesResponseDto>(url, METHOD_GET, config.clientIdentifier, config.authToken)) {
            is PlexResult.Error -> result
            is PlexResult.Success -> {
                val container = result.value.container ?: return PlexResult.Error(PlexFailure.InvalidResponse)
                for (item in container.metadata) {
                    val parsed = item.toParsedMovie(config, base, ::urlEncode) ?: continue
                    merged.putIfAbsent(parsed.movie.id, parsed)
                }
                null
            }
        }
    }

    private fun orderParsedMovies(
        items: List<ParsedPlexMovie>,
        filter: MediaFilter,
        multipleSections: Boolean,
    ): List<ParsedPlexMovie> {
        if (!multipleSections) return items
        return when (filter) {
            MediaFilter.ALL, MediaFilter.UNWATCHED -> items.sortedBy { it.sortTitle.lowercase() }
            MediaFilter.RECENTLY_ADDED -> items.sortedByDescending { it.addedAt }
            MediaFilter.FAVORITES -> items.sortedByDescending { it.movie.communityRating ?: -1.0 }
        }
    }

    private fun buildMoviesQuery(
        filter: MediaFilter,
        searchQuery: String?,
        limit: Int,
    ): String {
        val params =
            mutableListOf(
                "type=1",
                "includeGuids=1",
            )
        when (filter) {
            MediaFilter.ALL -> params += "sort=titleSort:asc"
            MediaFilter.RECENTLY_ADDED -> params += "sort=addedAt:desc"
            MediaFilter.UNWATCHED -> {
                params += "unwatched=1"
                params += "sort=titleSort:asc"
            }
            MediaFilter.FAVORITES -> params += "sort=audienceRating:desc"
        }
        val cleanSearch = searchQuery.trimmedOrNull()
        if (cleanSearch != null) {
            params += "title=${urlEncode(cleanSearch)}"
        }
        params += "X-Plex-Container-Start=0"
        params += "X-Plex-Container-Size=$limit"
        return params.joinToString("&")
    }

    private fun toPinState(dto: PlexPinDto): PlexResult<PlexPinState> {
        val pinId = dto.id?.takeIf { it > 0L }
        val code = dto.code.trimmedOrNull()
        return if (pinId == null || code == null) {
            PlexResult.Error(PlexFailure.InvalidResponse)
        } else {
            PlexResult.Success(
                PlexPinState(
                    pinId = pinId,
                    code = code,
                    authToken = dto.authToken.trimmedOrNull(),
                    expiresAt = dto.expiresAt.trimmedOrNull(),
                ),
            )
        }
    }

    private inline fun <reified T> executeJson(
        url: String,
        method: String,
        clientId: String,
        authToken: String?,
        mapNotFoundAsPinExpired: Boolean = false,
    ): PlexResult<T> =
        executeRaw(
            url = url,
            method = method,
            clientId = clientId,
            authToken = authToken,
            mapNotFoundAsPinExpired = mapNotFoundAsPinExpired,
        ).flatMap { body ->
            try {
                PlexResult.Success(json.decodeFromString<T>(body))
            } catch (_: SerializationException) {
                PlexResult.Error(PlexFailure.InvalidResponse)
            } catch (_: IllegalArgumentException) {
                PlexResult.Error(PlexFailure.InvalidResponse)
            }
        }

    private fun executeRaw(
        url: String,
        method: String,
        clientId: String,
        authToken: String?,
        allowEmptyBody: Boolean = false,
        mapNotFoundAsPinExpired: Boolean = false,
        allowRedirects: Boolean = true,
        connectTimeout: Int = connectTimeoutMs,
        readTimeout: Int = readTimeoutMs,
    ): PlexResult<String> {
        var request =
            RawRequest(
                url = url,
                method = method,
                clientId = clientId,
                authToken = authToken,
                allowEmptyBody = allowEmptyBody,
                mapNotFoundAsPinExpired = mapNotFoundAsPinExpired,
                allowRedirects = allowRedirects,
                connectTimeout = connectTimeout,
                readTimeout = readTimeout,
            )
        repeat(MAX_REDIRECTS + 1) { hop ->
            when (val step = executeSingleRaw(request)) {
                is RequestStep.Completed -> return step.result
                is RequestStep.Redirect -> {
                    val next =
                        if (hop >= MAX_REDIRECTS) {
                            PlexResult.Error(PlexFailure.Unreachable(ERROR_TOO_MANY_REDIRECTS))
                        } else {
                            resolveNextRedirect(request, step)
                        }
                    when (next) {
                        is PlexResult.Success -> request = next.value
                        is PlexResult.Error -> return next
                    }
                }
            }
        }
        return PlexResult.Error(PlexFailure.Unreachable(ERROR_TOO_MANY_REDIRECTS))
    }

    private fun executeSingleRaw(request: RawRequest): RequestStep {
        var connection: HttpURLConnection? = null
        return try {
            val targetUrl = URI(request.url).toURL()
            val conn = (targetUrl.openConnection() as HttpURLConnection)
            connection = conn
            prepareConnection(
                connection = conn,
                method = request.method,
                clientId = request.clientId,
                authToken = request.authToken,
                connectTimeout = request.connectTimeout,
                readTimeout = request.readTimeout,
            )
            readStep(conn, request.allowEmptyBody, request.mapNotFoundAsPinExpired, request.allowRedirects)
        } catch (_: SocketTimeoutException) {
            RequestStep.Completed(PlexResult.Error(PlexFailure.Timeout))
        } catch (_: URISyntaxException) {
            RequestStep.Completed(PlexResult.Error(PlexFailure.InvalidUrl))
        } catch (e: SecurityException) {
            val failure =
                if (PlexUrlNormalizer.requiresLocalNetworkPermission(request.url)) {
                    PlexFailure.LocalNetworkRequired
                } else {
                    PlexFailure.Unreachable(e.message ?: e::class.java.simpleName)
                }
            RequestStep.Completed(PlexResult.Error(failure))
        } catch (e: IOException) {
            RequestStep.Completed(PlexResult.Error(PlexFailure.Unreachable(e.message ?: e::class.java.simpleName)))
        } catch (e: IllegalArgumentException) {
            RequestStep.Completed(PlexResult.Error(PlexFailure.Unreachable(e.message ?: e::class.java.simpleName)))
        } finally {
            connection?.disconnect()
        }
    }

    private fun resolveNextRedirect(
        current: RawRequest,
        step: RequestStep.Redirect,
    ): PlexResult<RawRequest> {
        val resolved =
            resolveRedirectParts(current.url, step.location)
                ?: return PlexResult.Error(PlexFailure.InvalidUrl)
        val nextUrl = resolved.toUriString()
        if (isSchemeDowngrade(current.url, nextUrl)) {
            return PlexResult.Error(PlexFailure.InvalidUrl)
        }
        val validationUrl = resolved.copy(query = null, fragment = null).toUriString()
        if (validateTarget(validationUrl) == null) {
            return failureForTarget(validationUrl)
        }
        val preserveMethod = step.status == HTTP_TEMPORARY_REDIRECT || step.status == HTTP_PERMANENT_REDIRECT
        val nextMethod = if (preserveMethod) current.method else METHOD_GET
        val nextToken = if (shouldPreserveAuth(current.url, nextUrl)) current.authToken else null
        return PlexResult.Success(
            current.copy(
                url = nextUrl,
                method = nextMethod,
                authToken = nextToken,
            ),
        )
    }

    private fun resolveRedirectParts(
        currentUrl: String,
        location: String,
    ): UriParts? {
        if (location.any { it <= ' ' || it == '\u007F' }) return null
        val resolved = resolveReference(splitUriReference(currentUrl), splitUriReference(location))
        val scheme = resolved.scheme?.lowercase()
        val validScheme = scheme == HTTP_SCHEME || scheme == HTTPS_SCHEME
        return if (validScheme && !resolved.authority.isNullOrBlank()) resolved else null
    }

    private fun isSchemeDowngrade(
        fromUrl: String,
        toUrl: String,
    ): Boolean =
        fromUrl.startsWith(HTTPS_PREFIX, ignoreCase = true) &&
            toUrl.startsWith(HTTP_PREFIX, ignoreCase = true)

    private fun shouldPreserveAuth(
        fromUrl: String,
        toUrl: String,
    ): Boolean {
        val from = extractOrigin(fromUrl) ?: return false
        val to = extractOrigin(toUrl) ?: return false
        if (from.host != to.host) return false
        val sameOrigin = from.scheme == to.scheme && from.port == to.port
        val sameHostHttpsUpgrade = from.scheme == HTTP_SCHEME && to.scheme == HTTPS_SCHEME
        return sameOrigin || sameHostHttpsUpgrade
    }

    private fun extractOrigin(url: String): UrlOrigin? {
        val parts = splitUriReference(url)
        val scheme = parts.scheme?.lowercase()
        val authority = parts.authority
        val host = authority?.let(::hostOf)?.lowercase()?.removeSuffix(".")
        val port = if (scheme != null && authority != null) effectivePort(scheme, authority) else null
        return if (scheme != null && host != null && port != null) {
            UrlOrigin(scheme = scheme, host = host, port = port)
        } else {
            null
        }
    }

    private fun effectivePort(
        scheme: String,
        authority: String,
    ): Int? {
        val hostAndPort = authority.substringAfterLast('@')
        val afterHost = if (hostAndPort.startsWith('[')) hostAndPort.substringAfter(']') else hostAndPort
        val defaultPort = if (scheme == HTTPS_SCHEME) DEFAULT_HTTPS_PORT else DEFAULT_EXPLICIT_HTTP_PORT
        if (':' !in afterHost) return defaultPort
        val rawPort = afterHost.substringAfter(':')
        return if (rawPort.isEmpty()) defaultPort else rawPort.toIntOrNull()
    }

    private fun prepareConnection(
        connection: HttpURLConnection,
        method: String,
        clientId: String,
        authToken: String?,
        connectTimeout: Int,
        readTimeout: Int,
    ) {
        connection.requestMethod = method
        connection.connectTimeout = connectTimeout
        connection.readTimeout = readTimeout
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        for ((headerName, headerValue) in buildPlexHeaders(clientId, appVersion, authToken)) {
            connection.setRequestProperty(headerName, headerValue)
        }
        if (method == METHOD_POST) {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(0)
            connection.outputStream.use {}
        }
    }

    private fun readStep(
        connection: HttpURLConnection,
        allowEmptyBody: Boolean,
        mapNotFoundAsPinExpired: Boolean,
        allowRedirects: Boolean,
    ): RequestStep {
        val status = connection.responseCode
        if (allowRedirects && status in REDIRECT_STATUSES) {
            val location = connection.getHeaderField(HEADER_LOCATION)?.trim()?.takeIf { it.isNotEmpty() }
            drainQuietly(connection.errorStream)
            return if (location != null) {
                RequestStep.Redirect(status, location)
            } else {
                RequestStep.Completed(PlexResult.Error(mapHttpStatus(status, mapNotFoundAsPinExpired)))
            }
        }
        if (status !in HTTP_OK_MIN..HTTP_OK_MAX) {
            drainQuietly(connection.errorStream)
            return RequestStep.Completed(PlexResult.Error(mapHttpStatus(status, mapNotFoundAsPinExpired)))
        }
        if (allowEmptyBody && status == HttpURLConnection.HTTP_NO_CONTENT) {
            return RequestStep.Completed(PlexResult.Success(""))
        }
        val body = connection.inputStream.use { input -> readBodyCapped(input, MAX_RESPONSE_BYTES) }
        val result =
            if (body == null) {
                PlexResult.Error(PlexFailure.InvalidResponse)
            } else {
                PlexResult.Success(body)
            }
        return RequestStep.Completed(result)
    }

    private fun mapHttpStatus(
        status: Int,
        mapNotFoundAsPinExpired: Boolean,
    ): PlexFailure =
        when (status) {
            HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN -> PlexFailure.Unauthorized
            HttpURLConnection.HTTP_NOT_FOUND, HttpURLConnection.HTTP_GONE ->
                if (mapNotFoundAsPinExpired) PlexFailure.PinExpired else PlexFailure.Http(status)
            else -> PlexFailure.Http(status)
        }

    private fun validateTarget(serverUrl: String): String? {
        val normalized = PlexUrlNormalizer.normalizeOrNull(serverUrl) ?: return null
        val isCleartext = normalized.startsWith(HTTP_PREFIX)
        if (isCleartext && !PlexUrlNormalizer.isCleartextHostAllowed(normalized)) return null
        if (PlexUrlNormalizer.requiresLocalNetworkPermission(normalized) && !localNetworkAllowed()) return null
        return normalized
    }

    private fun failureForTarget(serverUrl: String): PlexResult.Error {
        val normalized = PlexUrlNormalizer.normalizeOrNull(serverUrl) ?: return PlexResult.Error(PlexFailure.InvalidUrl)
        val isCleartext = normalized.startsWith(HTTP_PREFIX)
        if (isCleartext && !PlexUrlNormalizer.isCleartextHostAllowed(normalized)) {
            return PlexResult.Error(PlexFailure.InvalidUrl)
        }
        return if (PlexUrlNormalizer.requiresLocalNetworkPermission(normalized) && !localNetworkAllowed()) {
            PlexResult.Error(PlexFailure.LocalNetworkRequired)
        } else {
            PlexResult.Error(PlexFailure.InvalidUrl)
        }
    }

    private fun readBodyCapped(
        input: InputStream,
        maxBytes: Int,
    ): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun drainQuietly(stream: InputStream?) {
        if (stream == null) return
        try {
            stream.use(::drainStream)
        } catch (_: IOException) {
            // Closing the error stream is best-effort cleanup before disconnecting.
        }
    }

    private fun drainStream(input: InputStream) {
        val buffer = ByteArray(DRAIN_BUFFER_BYTES)
        var drained = 0
        while (drained < MAX_DRAIN_BYTES) {
            val read = input.read(buffer)
            if (read < 0) break
            drained += read
        }
    }

    private fun String?.trimmedOrNull(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

    private inline fun <T, R> PlexResult<T>.flatMap(transform: (T) -> PlexResult<R>): PlexResult<R> =
        when (this) {
            is PlexResult.Success -> transform(value)
            is PlexResult.Error -> this
        }

    private data class RawRequest(
        val url: String,
        val method: String,
        val clientId: String,
        val authToken: String?,
        val allowEmptyBody: Boolean,
        val mapNotFoundAsPinExpired: Boolean,
        val allowRedirects: Boolean,
        val connectTimeout: Int,
        val readTimeout: Int,
    )

    private data class UrlOrigin(
        val scheme: String,
        val host: String,
        val port: Int,
    )

    private sealed interface RequestStep {
        data class Completed(
            val result: PlexResult<String>,
        ) : RequestStep

        data class Redirect(
            val status: Int,
            val location: String,
        ) : RequestStep
    }

    companion object {
        const val PLEX_PRODUCT = "Northern Reel"
        const val PLEX_PLATFORM = "Android TV"
        const val PLEX_DEVICE = "Android TV"
        const val HEADER_PLEX_TOKEN = "X-Plex-Token"
        const val DEFAULT_PLEX_TV_BASE_URL = "https://plex.tv"
        const val DEFAULT_MOVIES_LIMIT = 200
        const val MAX_MOVIES_LIMIT = 500
        internal const val DEFAULT_CONNECT_TIMEOUT_MS = 8_000
        internal const val DEFAULT_READ_TIMEOUT_MS = 15_000
        internal const val DEFAULT_COMPANION_TIMEOUT_MS = 1_500

        internal val DEFAULT_PLEX_JSON: Json =
            Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
                encodeDefaults = true
            }

        /** Builds standard sanitized Plex request headers, attaching `X-Plex-Token` when present. */
        fun buildPlexHeaders(
            clientId: String,
            appVersion: String,
            authToken: String? = null,
        ): Map<String, String> =
            buildMap {
                put(HEADER_ACCEPT, CONTENT_TYPE_JSON)
                put(HEADER_PLEX_PRODUCT, PLEX_PRODUCT)
                put(HEADER_PLEX_VERSION, sanitizeHeaderValue(appVersion))
                put(HEADER_PLEX_CLIENT_ID, sanitizeHeaderValue(clientId))
                put(HEADER_PLEX_PLATFORM, PLEX_PLATFORM)
                put(HEADER_PLEX_DEVICE, PLEX_DEVICE)
                val safeToken = authToken?.let(::sanitizeHeaderValue)?.takeIf { it.isNotEmpty() }
                if (safeToken != null) {
                    put(HEADER_PLEX_TOKEN, safeToken)
                }
            }

        private fun sanitizeHeaderValue(value: String): String = value.filter { it in ' '..'~' }

        private fun urlEncode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

        private const val METHOD_GET = "GET"
        private const val METHOD_POST = "POST"
        private const val HEADER_ACCEPT = "Accept"
        private const val HEADER_LOCATION = "Location"
        private const val HEADER_PLEX_PRODUCT = "X-Plex-Product"
        private const val HEADER_PLEX_VERSION = "X-Plex-Version"
        private const val HEADER_PLEX_CLIENT_ID = "X-Plex-Client-Identifier"
        private const val HEADER_PLEX_PLATFORM = "X-Plex-Platform"
        private const val HEADER_PLEX_DEVICE = "X-Plex-Device"
        private const val CONTENT_TYPE_JSON = "application/json"
        private const val HTTP_SCHEME = "http"
        private const val HTTPS_SCHEME = "https"
        private const val HTTP_PREFIX = "http://"
        private const val HTTPS_PREFIX = "https://"
        private const val DEFAULT_EXPLICIT_HTTP_PORT = 80
        private const val DEFAULT_HTTPS_PORT = 443
        private const val HTTP_OK_MIN = 200
        private const val HTTP_OK_MAX = 299
        private const val HTTP_TEMPORARY_REDIRECT = 307
        private const val HTTP_PERMANENT_REDIRECT = 308
        private val REDIRECT_STATUSES =
            setOf(
                HttpURLConnection.HTTP_MOVED_PERM,
                HttpURLConnection.HTTP_MOVED_TEMP,
                HttpURLConnection.HTTP_SEE_OTHER,
                HTTP_TEMPORARY_REDIRECT,
                HTTP_PERMANENT_REDIRECT,
            )
        private const val MAX_REDIRECTS = 3
        private const val ERROR_TOO_MANY_REDIRECTS = "Too many redirects"
        private const val SECTION_TYPE_MOVIE = "movie"
        private const val DEFAULT_MOVIES_SECTION_TITLE = "Movies"
        private const val DEFAULT_SERVER_NAME = "Plex Media Server"
        private const val DEFAULT_APP_VERSION = "1.0.0"
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val COPY_BUFFER_BYTES = 16 * 1024
        private const val DRAIN_BUFFER_BYTES = 2048
        private const val MAX_DRAIN_BYTES = 16 * 1024
    }
}
