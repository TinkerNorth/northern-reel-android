// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.emby

import com.tinkernorth.trivia.core.net.UriParts
import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.resolveReference
import com.tinkernorth.trivia.core.net.splitUriReference
import com.tinkernorth.trivia.core.net.toUriString
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MoviePage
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
 * Pure blocking HTTP client for the Emby REST API built directly on [HttpURLConnection] and
 * [Json] with no extra runtime dependencies.
 *
 * Uses `X-Emby-Authorization` plus `X-Emby-Token` for authenticated calls, enforces private/LAN
 * cleartext and local-network permission checks, caps response sizes, and maps all errors into
 * [EmbyFailure] without throwing. Every method blocks and must be called off the main thread.
 */
class EmbyClient internal constructor(
    private val json: Json = DEFAULT_EMBY_JSON,
    private val appVersion: String = DEFAULT_APP_VERSION,
    private val localNetworkAllowed: () -> Boolean = { true },
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
    /**
     * Fetches unauthenticated server metadata from `GET /emby/System/Info/Public`, falling back
     * to `GET /System/Info/Public` if the server responds with HTTP 404.
     */
    fun getPublicServerInfo(serverUrl: String): EmbyResult<EmbyPublicServerInfo> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        val dtoResult =
            executeJsonWithFallback<EmbyPublicServerInfoDto>(
                base = base,
                pathAndQuery = "/System/Info/Public",
                method = METHOD_GET,
            ).result
        return dtoResult.flatMap { dto ->
            val id = dto.id.trimmedOrNull()
            if (id == null) {
                EmbyResult.Error(EmbyFailure.InvalidResponse)
            } else {
                val fallbackName = EmbyUrlNormalizer.extractNormalizedHost(base) ?: DEFAULT_SERVER_NAME
                EmbyResult.Success(
                    EmbyPublicServerInfo(
                        id = id,
                        serverName = dto.serverName.trimmedOrNull() ?: fallbackName,
                        version = dto.version?.trim().orEmpty(),
                    ),
                )
            }
        }
    }

    /** Signs in with username and password via `POST /emby/Users/AuthenticateByName`, falling back to root on 404. */
    fun authenticateByName(
        serverUrl: String,
        username: String,
        password: String,
        deviceId: String,
    ): EmbyResult<EmbyServerConfig> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        val cleanUser = username.trim()
        if (cleanUser.isEmpty()) return EmbyResult.Error(EmbyFailure.Unauthorized)
        val authHeader = buildAuthorizationHeader(deviceId = deviceId, appVersion = appVersion)
        val payload = json.encodeToString(EmbyPasswordAuthRequestDto(username = cleanUser, password = password))
        return executeJsonWithFallback<EmbyAuthResultDto>(
            base = base,
            pathAndQuery = "/Users/AuthenticateByName",
            method = METHOD_POST,
            authHeader = authHeader,
            requestBody = payload,
        ).result.flatMap { dto -> buildServerConfig(base, deviceId, dto) }
    }

    /**
     * Signs in using an Emby API key via `GET /emby/Users` with `X-Emby-Token` (falling back to
     * root on 404), choosing the first active administrator (or first active user) and pairing
     * with `/emby/System/Info/Public`.
     */
    fun authenticateWithApiKey(
        serverUrl: String,
        apiKey: String,
        deviceId: String,
    ): EmbyResult<EmbyServerConfig> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) return EmbyResult.Error(EmbyFailure.Unauthorized)
        val authHeader = buildAuthorizationHeader(deviceId = deviceId, appVersion = appVersion)
        return executeJsonWithFallback<List<EmbyUserDto>>(
            base = base,
            pathAndQuery = "/Users",
            method = METHOD_GET,
            authHeader = authHeader,
            accessToken = cleanKey,
        ).result.flatMap { users ->
            val activeUsers = users.filter { dto -> !dto.id.isNullOrBlank() && dto.policy?.isDisabled != true }
            val chosen =
                activeUsers.firstOrNull { it.policy?.isAdministrator == true }
                    ?: activeUsers.firstOrNull()
                    ?: return@flatMap EmbyResult.Error(EmbyFailure.InvalidResponse)
            val publicInfo = (getPublicServerInfo(base) as? EmbyResult.Success)?.value
            val fallbackName = EmbyUrlNormalizer.extractNormalizedHost(base) ?: DEFAULT_SERVER_NAME
            EmbyResult.Success(
                EmbyServerConfig(
                    serverUrl = base,
                    serverName = publicInfo?.serverName ?: fallbackName,
                    serverId = publicInfo?.id ?: chosen.serverId?.trim().orEmpty(),
                    userId = chosen.id.orEmpty().trim(),
                    userName = chosen.name.trimmedOrNull() ?: DEFAULT_USER_NAME,
                    accessToken = cleanKey,
                    deviceId = deviceId,
                ),
            )
        }
    }

    /** Fetches one incremental page of movies mapped to unified [SourceMovie] entries starting at [startIndex]. */
    fun fetchMoviesPage(
        config: EmbyServerConfig,
        filter: MediaFilter = MediaFilter.ALL,
        searchQuery: String? = null,
        startIndex: Int = 0,
        limit: Int = DEFAULT_MOVIES_LIMIT,
    ): EmbyResult<MoviePage> {
        val base = validateTarget(config.serverUrl) ?: return failureForTarget(config.serverUrl)
        val safeStart = startIndex.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, MAX_MOVIES_LIMIT)
        val query =
            buildMoviesQuery(
                filter = filter,
                searchQuery = searchQuery,
                startIndex = safeStart,
                limit = safeLimit,
            )
        val authHeader = buildAuthorizationHeader(deviceId = config.deviceId, appVersion = appVersion)
        val outcome =
            executeJsonWithFallback<EmbyItemsResponseDto>(
                base = base,
                pathAndQuery = "/Users/${urlEncode(config.userId)}/Items?$query",
                method = METHOD_GET,
                authHeader = authHeader,
                accessToken = config.accessToken,
            )
        return outcome.result.flatMap { response ->
            val rawCount = response.items.size
            val movies =
                response.items.mapNotNull { item ->
                    item.toSourceMovie(
                        apiBaseUrl = outcome.apiBase,
                        serverId = config.serverId,
                        encodeParam = ::urlEncode,
                    )
                }
            val total = response.totalRecordCount?.takeIf { it >= 0 }
            val nextStartLong = safeStart.toLong() + rawCount.toLong()
            val hasMore =
                rawCount > 0 &&
                    nextStartLong < Int.MAX_VALUE.toLong() &&
                    if (total != null) {
                        nextStartLong < total.toLong()
                    } else {
                        rawCount >= safeLimit
                    }
            EmbyResult.Success(
                MoviePage(
                    items = movies,
                    totalCount = total,
                    nextCursor = if (hasMore) nextStartLong.toInt().toString() else null,
                    hasMore = hasMore,
                ),
            )
        }
    }

    /** Fetches movies for the authenticated user mapped directly to unified [SourceMovie] entries. */
    fun fetchMovies(
        config: EmbyServerConfig,
        filter: MediaFilter = MediaFilter.ALL,
        searchQuery: String? = null,
        limit: Int = DEFAULT_MOVIES_LIMIT,
    ): EmbyResult<List<SourceMovie>> =
        fetchMoviesPage(
            config = config,
            filter = filter,
            searchQuery = searchQuery,
            startIndex = 0,
            limit = limit,
        ).flatMap { page -> EmbyResult.Success(page.items) }

    /** Fetches active client sessions reported within the last 180 seconds via `GET /emby/Sessions`. */
    fun fetchActiveSessions(config: EmbyServerConfig): EmbyResult<List<EmbySession>> {
        val base = validateTarget(config.serverUrl) ?: return failureForTarget(config.serverUrl)
        val authHeader = buildAuthorizationHeader(deviceId = config.deviceId, appVersion = appVersion)
        return executeJsonWithFallback<List<EmbySessionDto>>(
            base = base,
            pathAndQuery = "/Sessions?ActiveWithinSeconds=$ACTIVE_SESSIONS_WINDOW_SECONDS",
            method = METHOD_GET,
            authHeader = authHeader,
            accessToken = config.accessToken,
        ).result.flatMap { sessions ->
            EmbyResult.Success(sessions.mapNotNull { it.toDomainSession() })
        }
    }

    /** Instructs a remote-controllable Emby session to start playing [itemId] immediately. */
    fun sendPlayNow(
        config: EmbyServerConfig,
        sessionId: String,
        itemId: String,
    ): EmbyResult<Unit> {
        val base = validateTarget(config.serverUrl) ?: return failureForTarget(config.serverUrl)
        val authHeader = buildAuthorizationHeader(deviceId = config.deviceId, appVersion = appVersion)
        val pathAndQuery =
            "/Sessions/${urlEncode(sessionId)}/Playing" +
                "?ItemIds=${urlEncode(itemId)}&PlayCommand=PlayNow&StartPositionTicks=0"
        return executeRawWithFallback(
            base = base,
            pathAndQuery = pathAndQuery,
            method = METHOD_POST,
            authHeader = authHeader,
            accessToken = config.accessToken,
            allowEmptyBody = true,
        ).flatMap { EmbyResult.Success(Unit) }
    }

    private fun buildServerConfig(
        base: String,
        deviceId: String,
        dto: EmbyAuthResultDto,
    ): EmbyResult<EmbyServerConfig> {
        val token = dto.accessToken.trimmedOrNull()
        val userId = dto.user?.id.trimmedOrNull()
        if (token == null || userId == null) return EmbyResult.Error(EmbyFailure.InvalidResponse)
        val directServerName = dto.serverName.trimmedOrNull()
        val publicInfo =
            if (directServerName == null || dto.serverId.isNullOrBlank()) {
                (getPublicServerInfo(base) as? EmbyResult.Success)?.value
            } else {
                null
            }
        val fallbackName = EmbyUrlNormalizer.extractNormalizedHost(base) ?: DEFAULT_SERVER_NAME
        val resolvedServerName = directServerName ?: publicInfo?.serverName ?: fallbackName
        val resolvedServerId =
            dto.serverId.trimmedOrNull()
                ?: dto.user?.serverId.trimmedOrNull()
                ?: publicInfo?.id.orEmpty()
        return EmbyResult.Success(
            EmbyServerConfig(
                serverUrl = base,
                serverName = resolvedServerName,
                serverId = resolvedServerId,
                userId = userId,
                userName = dto.user?.name.trimmedOrNull() ?: DEFAULT_USER_NAME,
                accessToken = token,
                deviceId = deviceId,
            ),
        )
    }

    private fun buildMoviesQuery(
        filter: MediaFilter,
        searchQuery: String?,
        startIndex: Int,
        limit: Int,
    ): String {
        val params =
            mutableListOf(
                "IncludeItemTypes=Movie",
                "Recursive=true",
                "Fields=$MOVIE_FIELDS",
                "ImageTypeLimit=1",
                "EnableImageTypes=Primary,Backdrop",
                "StartIndex=$startIndex",
                "Limit=$limit",
                "EnableTotalRecordCount=true",
            )
        when (filter) {
            MediaFilter.ALL -> {
                params += "SortBy=SortName"
                params += "SortOrder=Ascending"
            }
            MediaFilter.RECENTLY_ADDED -> {
                params += "SortBy=DateCreated"
                params += "SortOrder=Descending"
            }
            MediaFilter.UNWATCHED -> {
                params += "IsPlayed=false"
                params += "SortBy=SortName"
                params += "SortOrder=Ascending"
            }
            MediaFilter.FAVORITES -> {
                params += "IsFavorite=true"
                params += "SortBy=SortName"
                params += "SortOrder=Ascending"
            }
        }
        val cleanSearch = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanSearch != null) {
            params += "SearchTerm=${urlEncode(cleanSearch)}"
        }
        return params.joinToString("&")
    }

    private inline fun <reified T> executeJsonWithFallback(
        base: String,
        pathAndQuery: String,
        method: String,
        authHeader: String? = null,
        accessToken: String? = null,
        requestBody: String? = null,
    ): FallbackOutcome<T> {
        val primaryBase = apiBaseOf(base)
        val primary =
            executeJson<T>(
                url = "$primaryBase$pathAndQuery",
                method = method,
                authHeader = authHeader,
                accessToken = accessToken,
                requestBody = requestBody,
            )
        if (primary != EmbyResult.Error(EmbyFailure.Http(HttpURLConnection.HTTP_NOT_FOUND))) {
            return FallbackOutcome(primaryBase, primary)
        }
        val fallbackBase = rootBaseWithoutEmbySuffix(base)
        val fallback =
            executeJson<T>(
                url = "$fallbackBase$pathAndQuery",
                method = method,
                authHeader = authHeader,
                accessToken = accessToken,
                requestBody = requestBody,
            )
        return FallbackOutcome(fallbackBase, fallback)
    }

    private fun executeRawWithFallback(
        base: String,
        pathAndQuery: String,
        method: String,
        authHeader: String? = null,
        accessToken: String? = null,
        requestBody: String? = null,
        allowEmptyBody: Boolean = false,
    ): EmbyResult<String> {
        val primaryBase = apiBaseOf(base)
        val primary =
            executeRaw(
                url = "$primaryBase$pathAndQuery",
                method = method,
                authHeader = authHeader,
                accessToken = accessToken,
                requestBody = requestBody,
                allowEmptyBody = allowEmptyBody,
            )
        if (primary != EmbyResult.Error(EmbyFailure.Http(HttpURLConnection.HTTP_NOT_FOUND))) {
            return primary
        }
        val fallbackBase = rootBaseWithoutEmbySuffix(base)
        return executeRaw(
            url = "$fallbackBase$pathAndQuery",
            method = method,
            authHeader = authHeader,
            accessToken = accessToken,
            requestBody = requestBody,
            allowEmptyBody = allowEmptyBody,
        )
    }

    private inline fun <reified T> executeJson(
        url: String,
        method: String,
        authHeader: String? = null,
        accessToken: String? = null,
        requestBody: String? = null,
    ): EmbyResult<T> =
        executeRaw(
            url = url,
            method = method,
            authHeader = authHeader,
            accessToken = accessToken,
            requestBody = requestBody,
        ).flatMap { body ->
            try {
                EmbyResult.Success(json.decodeFromString<T>(body))
            } catch (_: SerializationException) {
                EmbyResult.Error(EmbyFailure.InvalidResponse)
            } catch (_: IllegalArgumentException) {
                EmbyResult.Error(EmbyFailure.InvalidResponse)
            }
        }

    private fun executeRaw(
        url: String,
        method: String,
        authHeader: String? = null,
        accessToken: String? = null,
        requestBody: String? = null,
        allowEmptyBody: Boolean = false,
    ): EmbyResult<String> {
        var request =
            RawRequest(
                url = url,
                method = method,
                authHeader = authHeader,
                accessToken = accessToken,
                requestBody = requestBody,
                allowEmptyBody = allowEmptyBody,
            )
        repeat(MAX_REDIRECTS + 1) { hop ->
            when (val step = executeSingleRaw(request)) {
                is RequestStep.Completed -> return step.result
                is RequestStep.Redirect -> {
                    val next =
                        if (hop >= MAX_REDIRECTS) {
                            EmbyResult.Error(EmbyFailure.Unreachable(ERROR_TOO_MANY_REDIRECTS))
                        } else {
                            resolveNextRedirect(request, step)
                        }
                    when (next) {
                        is EmbyResult.Success -> request = next.value
                        is EmbyResult.Error -> return next
                    }
                }
            }
        }
        return EmbyResult.Error(EmbyFailure.Unreachable(ERROR_TOO_MANY_REDIRECTS))
    }

    private fun executeSingleRaw(request: RawRequest): RequestStep {
        var connection: HttpURLConnection? = null
        return try {
            val targetUrl = URI(request.url).toURL()
            val conn = (targetUrl.openConnection() as HttpURLConnection)
            connection = conn
            prepareConnection(conn, request.method, request.authHeader, request.accessToken, request.requestBody)
            readStep(conn, request.allowEmptyBody)
        } catch (_: SocketTimeoutException) {
            RequestStep.Completed(EmbyResult.Error(EmbyFailure.Timeout))
        } catch (_: URISyntaxException) {
            RequestStep.Completed(EmbyResult.Error(EmbyFailure.InvalidUrl))
        } catch (e: SecurityException) {
            val failure =
                if (EmbyUrlNormalizer.requiresLocalNetworkPermission(request.url)) {
                    EmbyFailure.LocalNetworkRequired
                } else {
                    EmbyFailure.Unreachable(e.message ?: e::class.java.simpleName)
                }
            RequestStep.Completed(EmbyResult.Error(failure))
        } catch (e: IOException) {
            RequestStep.Completed(EmbyResult.Error(EmbyFailure.Unreachable(e.message ?: e::class.java.simpleName)))
        } catch (e: IllegalArgumentException) {
            RequestStep.Completed(EmbyResult.Error(EmbyFailure.Unreachable(e.message ?: e::class.java.simpleName)))
        } finally {
            connection?.disconnect()
        }
    }

    private fun resolveNextRedirect(
        current: RawRequest,
        step: RequestStep.Redirect,
    ): EmbyResult<RawRequest> {
        val resolved =
            resolveRedirectParts(current.url, step.location)
                ?: return EmbyResult.Error(EmbyFailure.InvalidUrl)
        val nextUrl = resolved.toUriString()
        val preserveAuth = shouldPreserveAuth(current.url, nextUrl)
        if (isSchemeDowngrade(current.url, nextUrl) || (!preserveAuth && current.requestBody != null)) {
            return EmbyResult.Error(EmbyFailure.InvalidUrl)
        }
        val validationUrl = resolved.copy(query = null, fragment = null).toUriString()
        if (validateTarget(validationUrl) == null) {
            return failureForTarget(validationUrl)
        }
        val preserveMethod = step.status == HTTP_TEMPORARY_REDIRECT || step.status == HTTP_PERMANENT_REDIRECT
        val nextMethod = if (preserveMethod) current.method else METHOD_GET
        val nextBody = if (preserveMethod) current.requestBody else null
        return EmbyResult.Success(
            current.copy(
                url = nextUrl,
                method = nextMethod,
                authHeader = if (preserveAuth) current.authHeader else null,
                accessToken = if (preserveAuth) current.accessToken else null,
                requestBody = nextBody,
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
        authHeader: String?,
        accessToken: String?,
        requestBody: String?,
    ) {
        connection.requestMethod = method
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.setRequestProperty(HEADER_ACCEPT, CONTENT_TYPE_JSON)
        connection.setRequestProperty(HEADER_USER_AGENT, "NorthernReel/${sanitizeHeaderValue(appVersion)}")
        if (authHeader != null) {
            connection.setRequestProperty(HEADER_EMBY_AUTHORIZATION, authHeader)
        }
        val safeToken = accessToken?.let(::sanitizeHeaderValue)?.takeIf { it.isNotEmpty() }
        if (safeToken != null) {
            connection.setRequestProperty(HEADER_EMBY_TOKEN, safeToken)
        }
        if (method == METHOD_POST) {
            connection.doOutput = true
            val payloadBytes = requestBody?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
            if (requestBody != null) {
                connection.setRequestProperty(HEADER_CONTENT_TYPE, CONTENT_TYPE_JSON_UTF8)
            }
            connection.setFixedLengthStreamingMode(payloadBytes.size)
            connection.outputStream.use { output ->
                if (payloadBytes.isNotEmpty()) output.write(payloadBytes)
            }
        }
    }

    private fun readStep(
        connection: HttpURLConnection,
        allowEmptyBody: Boolean,
    ): RequestStep {
        val status = connection.responseCode
        if (status in REDIRECT_STATUSES) {
            val location = connection.getHeaderField(HEADER_LOCATION)?.trim()?.takeIf { it.isNotEmpty() }
            drainQuietly(connection.errorStream)
            return if (location != null) {
                RequestStep.Redirect(status, location)
            } else {
                RequestStep.Completed(EmbyResult.Error(mapHttpStatus(status)))
            }
        }
        if (status !in HTTP_OK_MIN..HTTP_OK_MAX) {
            drainQuietly(connection.errorStream)
            return RequestStep.Completed(EmbyResult.Error(mapHttpStatus(status)))
        }
        if (allowEmptyBody && status == HttpURLConnection.HTTP_NO_CONTENT) {
            return RequestStep.Completed(EmbyResult.Success(""))
        }
        val body = connection.inputStream.use { input -> readBodyCapped(input, MAX_RESPONSE_BYTES) }
        val result =
            if (body == null) {
                EmbyResult.Error(EmbyFailure.InvalidResponse)
            } else {
                EmbyResult.Success(body)
            }
        return RequestStep.Completed(result)
    }

    private fun mapHttpStatus(status: Int): EmbyFailure =
        when (status) {
            HttpURLConnection.HTTP_UNAUTHORIZED,
            HttpURLConnection.HTTP_FORBIDDEN,
            -> EmbyFailure.Unauthorized
            else -> EmbyFailure.Http(status)
        }

    private fun validateTarget(serverUrl: String): String? {
        val normalized = EmbyUrlNormalizer.normalizeOrNull(serverUrl) ?: return null
        val isCleartext = normalized.startsWith(HTTP_PREFIX)
        if (isCleartext && !EmbyUrlNormalizer.isCleartextHostAllowed(normalized)) return null
        if (EmbyUrlNormalizer.requiresLocalNetworkPermission(normalized) && !localNetworkAllowed()) return null
        return normalized
    }

    private fun failureForTarget(serverUrl: String): EmbyResult.Error {
        val normalized = EmbyUrlNormalizer.normalizeOrNull(serverUrl) ?: return EmbyResult.Error(EmbyFailure.InvalidUrl)
        val isCleartext = normalized.startsWith(HTTP_PREFIX)
        if (isCleartext && !EmbyUrlNormalizer.isCleartextHostAllowed(normalized)) {
            return EmbyResult.Error(EmbyFailure.InvalidUrl)
        }
        return if (EmbyUrlNormalizer.requiresLocalNetworkPermission(normalized) && !localNetworkAllowed()) {
            EmbyResult.Error(EmbyFailure.LocalNetworkRequired)
        } else {
            EmbyResult.Error(EmbyFailure.InvalidUrl)
        }
    }

    private fun apiBaseOf(base: String): String =
        if (base.endsWith(EMBY_PATH_SUFFIX, ignoreCase = true)) {
            base
        } else {
            "$base$EMBY_PATH_SUFFIX"
        }

    private fun rootBaseWithoutEmbySuffix(base: String): String =
        if (base.endsWith(EMBY_PATH_SUFFIX, ignoreCase = true)) {
            base.dropLast(EMBY_PATH_SUFFIX.length)
        } else {
            base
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

    private inline fun <T, R> EmbyResult<T>.flatMap(transform: (T) -> EmbyResult<R>): EmbyResult<R> =
        when (this) {
            is EmbyResult.Success -> transform(value)
            is EmbyResult.Error -> this
        }

    private data class FallbackOutcome<T>(
        val apiBase: String,
        val result: EmbyResult<T>,
    )

    private data class RawRequest(
        val url: String,
        val method: String,
        val authHeader: String?,
        val accessToken: String?,
        val requestBody: String?,
        val allowEmptyBody: Boolean,
    )

    private data class UrlOrigin(
        val scheme: String,
        val host: String,
        val port: Int,
    )

    private sealed interface RequestStep {
        data class Completed(
            val result: EmbyResult<String>,
        ) : RequestStep

        data class Redirect(
            val status: Int,
            val location: String,
        ) : RequestStep
    }

    companion object {
        const val CLIENT_NAME = "Northern Reel"
        const val DEVICE_NAME = "Android TV"
        const val HEADER_EMBY_AUTHORIZATION = "X-Emby-Authorization"
        const val HEADER_EMBY_TOKEN = "X-Emby-Token"
        const val DEFAULT_MOVIES_LIMIT = 200
        const val MAX_MOVIES_LIMIT = 500
        internal const val DEFAULT_CONNECT_TIMEOUT_MS = 8_000
        internal const val DEFAULT_READ_TIMEOUT_MS = 15_000

        internal val DEFAULT_EMBY_JSON: Json =
            Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
                encodeDefaults = true
            }

        /** Formats the Emby `X-Emby-Authorization` header with sanitized parameter values. */
        fun buildAuthorizationHeader(
            deviceId: String,
            appVersion: String,
        ): String {
            val safeDeviceId = sanitizeHeaderValue(deviceId)
            val safeVersion = sanitizeHeaderValue(appVersion)
            return """MediaBrowser Client="$CLIENT_NAME", Device="$DEVICE_NAME", DeviceId="$safeDeviceId", Version="$safeVersion""""
        }

        private fun sanitizeHeaderValue(value: String): String = value.filter { it in ' '..'~' && it != '"' && it != '\\' }

        private fun urlEncode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

        private const val EMBY_PATH_SUFFIX = "/emby"
        private const val METHOD_GET = "GET"
        private const val METHOD_POST = "POST"
        private const val HEADER_ACCEPT = "Accept"
        private const val HEADER_CONTENT_TYPE = "Content-Type"
        private const val HEADER_USER_AGENT = "User-Agent"
        private const val HEADER_LOCATION = "Location"
        private const val CONTENT_TYPE_JSON = "application/json"
        private const val CONTENT_TYPE_JSON_UTF8 = "application/json; charset=utf-8"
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
        private const val ACTIVE_SESSIONS_WINDOW_SECONDS = 180
        private const val MOVIE_FIELDS =
            "Overview,Genres,OfficialRating,CommunityRating,RunTimeTicks,ProductionYear," +
                "MediaStreams,UserData,ProviderIds"
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val COPY_BUFFER_BYTES = 16 * 1024
        private const val DRAIN_BUFFER_BYTES = 2048
        private const val MAX_DRAIN_BYTES = 16 * 1024
        private const val DEFAULT_APP_VERSION = "1.0.0"
        private const val DEFAULT_SERVER_NAME = "Emby"
        private const val DEFAULT_USER_NAME = "User"
    }
}
