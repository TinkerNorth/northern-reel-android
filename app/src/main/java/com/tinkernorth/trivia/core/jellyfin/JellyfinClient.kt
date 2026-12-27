// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.jellyfin

import com.tinkernorth.trivia.core.net.UriParts
import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.resolveReference
import com.tinkernorth.trivia.core.net.splitUriReference
import com.tinkernorth.trivia.core.net.toUriString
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
 * Pure blocking HTTP client for the Jellyfin REST API built directly on [HttpURLConnection] and
 * [Json] with no extra runtime dependencies.
 *
 * Allows `https` to any valid host and `http` to private/local hosts, checks local network access
 * when reaching another device on the LAN (Android 17+), caps response sizes, and maps all errors
 * into [JellyfinFailure] without throwing. Every method blocks and must be called off the main thread.
 */
class JellyfinClient internal constructor(
    private val json: Json = DEFAULT_JELLYFIN_JSON,
    private val appVersion: String = DEFAULT_APP_VERSION,
    private val localNetworkAllowed: () -> Boolean = { true },
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
    /** Fetches unauthenticated server metadata from `GET /System/Info/Public`. */
    fun getPublicServerInfo(serverUrl: String): JellyfinResult<PublicServerInfo> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        return executeJson<PublicServerInfoDto>(
            url = "$base/System/Info/Public",
            method = METHOD_GET,
            authHeader = null,
        ).flatMap { dto ->
            val id = dto.id?.trim()?.takeIf { it.isNotEmpty() }
            if (id == null) {
                JellyfinResult.Error(JellyfinFailure.InvalidResponse)
            } else {
                val fallbackName = JellyfinUrlNormalizer.extractNormalizedHost(base) ?: DEFAULT_SERVER_NAME
                JellyfinResult.Success(
                    PublicServerInfo(
                        id = id,
                        serverName = dto.serverName?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackName,
                        version = dto.version?.trim().orEmpty(),
                        localAddress = dto.localAddress?.trim()?.takeIf { it.isNotEmpty() },
                        startupWizardCompleted = dto.startupWizardCompleted != false,
                    ),
                )
            }
        }
    }

    /** Checks whether Quick Connect is enabled on the server via `GET /QuickConnect/Enabled`. */
    fun isQuickConnectEnabled(serverUrl: String): JellyfinResult<Boolean> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        return executeRaw(
            url = "$base/QuickConnect/Enabled",
            method = METHOD_GET,
            authHeader = null,
        ).flatMap { body ->
            when (body.trim().lowercase()) {
                "true" -> JellyfinResult.Success(true)
                "false" -> JellyfinResult.Success(false)
                else -> JellyfinResult.Error(JellyfinFailure.InvalidResponse)
            }
        }
    }

    /** Starts a Quick Connect pairing session via `POST /QuickConnect/Initiate`. */
    fun initiateQuickConnect(
        serverUrl: String,
        deviceId: String,
    ): JellyfinResult<QuickConnectState> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        val header = buildAuthorizationHeader(deviceId = deviceId, appVersion = appVersion)
        return executeJson<QuickConnectDto>(
            url = "$base/QuickConnect/Initiate",
            method = METHOD_POST,
            authHeader = header,
            mapUnauthorizedAsQuickConnectDisabled = true,
        ).flatMap(::toQuickConnectState)
    }

    /** Polls a Quick Connect session via `GET /QuickConnect/Connect?secret=...`. */
    fun pollQuickConnect(
        serverUrl: String,
        secret: String,
        deviceId: String,
    ): JellyfinResult<QuickConnectState> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        val cleanSecret = secret.trim()
        if (cleanSecret.isEmpty()) return JellyfinResult.Error(JellyfinFailure.InvalidResponse)
        val header = buildAuthorizationHeader(deviceId = deviceId, appVersion = appVersion)
        return executeJson<QuickConnectDto>(
            url = "$base/QuickConnect/Connect?secret=${urlEncode(cleanSecret)}",
            method = METHOD_GET,
            authHeader = header,
        ).flatMap(::toQuickConnectState)
    }

    /** Exchanges an approved Quick Connect [secret] for an access token via `POST /Users/AuthenticateWithQuickConnect`. */
    fun authenticateWithQuickConnect(
        serverUrl: String,
        secret: String,
        deviceId: String,
    ): JellyfinResult<JellyfinServerConfig> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        val cleanSecret = secret.trim()
        if (cleanSecret.isEmpty()) return JellyfinResult.Error(JellyfinFailure.Unauthorized)
        val header = buildAuthorizationHeader(deviceId = deviceId, appVersion = appVersion)
        val payload = json.encodeToString(QuickConnectAuthRequestDto(secret = cleanSecret))
        return executeJson<AuthResultDto>(
            url = "$base/Users/AuthenticateWithQuickConnect",
            method = METHOD_POST,
            authHeader = header,
            requestBody = payload,
        ).flatMap { dto -> buildServerConfig(base, deviceId, dto) }
    }

    /** Signs in with username and password via `POST /Users/AuthenticateByName`. */
    fun authenticateByName(
        serverUrl: String,
        username: String,
        password: String,
        deviceId: String,
    ): JellyfinResult<JellyfinServerConfig> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        val cleanUser = username.trim()
        if (cleanUser.isEmpty()) return JellyfinResult.Error(JellyfinFailure.Unauthorized)
        val header = buildAuthorizationHeader(deviceId = deviceId, appVersion = appVersion)
        val payload = json.encodeToString(PasswordAuthRequestDto(username = cleanUser, password = password))
        return executeJson<AuthResultDto>(
            url = "$base/Users/AuthenticateByName",
            method = METHOD_POST,
            authHeader = header,
            requestBody = payload,
        ).flatMap { dto -> buildServerConfig(base, deviceId, dto) }
    }

    /** Signs in using a Jellyfin API key via `GET /Users` and `/System/Info/Public`. */
    fun authenticateWithApiKey(
        serverUrl: String,
        apiKey: String,
        deviceId: String,
    ): JellyfinResult<JellyfinServerConfig> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) return JellyfinResult.Error(JellyfinFailure.Unauthorized)
        val header = buildAuthorizationHeader(deviceId = deviceId, appVersion = appVersion, accessToken = cleanKey)
        return executeJson<List<JellyfinUserDto>>(
            url = "$base/Users",
            method = METHOD_GET,
            authHeader = header,
        ).flatMap { users ->
            val activeUsers =
                users.filter { dto ->
                    !dto.id.isNullOrBlank() && dto.policy?.isDisabled != true
                }
            val activeUser =
                activeUsers.firstOrNull { it.policy?.isAdministrator == true }
                    ?: activeUsers.firstOrNull()
                    ?: return@flatMap JellyfinResult.Error(JellyfinFailure.InvalidResponse)
            val publicInfo = (getPublicServerInfo(base) as? JellyfinResult.Success)?.value
            val fallbackName = JellyfinUrlNormalizer.extractNormalizedHost(base) ?: DEFAULT_SERVER_NAME
            JellyfinResult.Success(
                JellyfinServerConfig(
                    serverUrl = base,
                    serverName = publicInfo?.serverName ?: fallbackName,
                    serverId = publicInfo?.id ?: activeUser.serverId?.trim().orEmpty(),
                    userId = activeUser.id.orEmpty().trim(),
                    userName = activeUser.name?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_USER_NAME,
                    accessToken = cleanKey,
                    deviceId = deviceId,
                ),
            )
        }
    }

    /** Fetches one incremental page of movies for the authenticated user starting at [startIndex]. */
    fun fetchMoviesPage(
        config: JellyfinServerConfig,
        filter: JellyfinMovieFilter = JellyfinMovieFilter.ALL,
        searchTerm: String? = null,
        startIndex: Int = 0,
        limit: Int = DEFAULT_MOVIES_LIMIT,
    ): JellyfinResult<JellyfinMoviesPage> {
        val base = validateTarget(config.serverUrl) ?: return failureForTarget(config.serverUrl)
        val safeStart = startIndex.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, MAX_MOVIES_LIMIT)
        val query =
            buildMoviesQuery(
                filter = filter,
                searchTerm = searchTerm,
                startIndex = safeStart,
                limit = safeLimit,
            )
        val header =
            buildAuthorizationHeader(
                deviceId = config.deviceId,
                appVersion = appVersion,
                accessToken = config.accessToken,
            )
        return executeJson<ItemsResponseDto>(
            url = "$base/Users/${urlEncode(config.userId)}/Items?$query",
            method = METHOD_GET,
            authHeader = header,
        ).flatMap { response ->
            val rawCount = response.items.size
            val movies = response.items.mapNotNull { it.toDomainMovie(base, ::urlEncode) }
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
            JellyfinResult.Success(
                JellyfinMoviesPage(
                    movies = movies,
                    totalRecordCount = total,
                    nextStartIndex = if (hasMore) nextStartLong.toInt() else null,
                    hasMore = hasMore,
                ),
            )
        }
    }

    /** Fetches movies for the authenticated user with optional [filter], [searchTerm], and [limit]. */
    fun fetchMovies(
        config: JellyfinServerConfig,
        filter: JellyfinMovieFilter = JellyfinMovieFilter.ALL,
        searchTerm: String? = null,
        limit: Int = DEFAULT_MOVIES_LIMIT,
    ): JellyfinResult<List<JellyfinMovie>> =
        fetchMoviesPage(
            config = config,
            filter = filter,
            searchTerm = searchTerm,
            startIndex = 0,
            limit = limit,
        ).flatMap { page -> JellyfinResult.Success(page.movies) }

    /** Fetches active client sessions reported within the last 180 seconds via `GET /Sessions`. */
    fun fetchActiveSessions(config: JellyfinServerConfig): JellyfinResult<List<JellyfinSession>> {
        val base = validateTarget(config.serverUrl) ?: return failureForTarget(config.serverUrl)
        val header =
            buildAuthorizationHeader(
                deviceId = config.deviceId,
                appVersion = appVersion,
                accessToken = config.accessToken,
            )
        return executeJson<List<SessionDto>>(
            url = "$base/Sessions?ActiveWithinSeconds=$ACTIVE_SESSIONS_WINDOW_SECONDS",
            method = METHOD_GET,
            authHeader = header,
        ).flatMap { sessions ->
            JellyfinResult.Success(sessions.mapNotNull { it.toDomainSession() })
        }
    }

    /** Instructs a remote-controllable session to start playing [itemId] immediately. */
    fun sendPlayNow(
        config: JellyfinServerConfig,
        sessionId: String,
        itemId: String,
    ): JellyfinResult<Unit> {
        val base = validateTarget(config.serverUrl) ?: return failureForTarget(config.serverUrl)
        val header =
            buildAuthorizationHeader(
                deviceId = config.deviceId,
                appVersion = appVersion,
                accessToken = config.accessToken,
            )
        val url =
            "$base/Sessions/${urlEncode(sessionId)}/Playing" +
                "?ItemIds=${urlEncode(itemId)}&PlayCommand=PlayNow&StartPositionTicks=0"
        return executeRaw(
            url = url,
            method = METHOD_POST,
            authHeader = header,
            allowEmptyBody = true,
        ).flatMap { JellyfinResult.Success(Unit) }
    }

    /** Formats the authenticated Jellyfin `Authorization` header for [config] using this client's app version. */
    internal fun authorizationHeaderFor(config: JellyfinServerConfig): String =
        buildAuthorizationHeader(
            deviceId = config.deviceId,
            appVersion = appVersion,
            accessToken = config.accessToken,
        )

    private fun buildServerConfig(
        base: String,
        deviceId: String,
        dto: AuthResultDto,
    ): JellyfinResult<JellyfinServerConfig> {
        val token = dto.accessToken.trimmedOrNull()
        val userId = dto.user?.id.trimmedOrNull()
        if (token == null || userId == null) return JellyfinResult.Error(JellyfinFailure.InvalidResponse)
        val directServerName = dto.serverName.trimmedOrNull()
        val publicInfo =
            if (directServerName == null || dto.serverId.isNullOrBlank()) {
                (getPublicServerInfo(base) as? JellyfinResult.Success)?.value
            } else {
                null
            }
        val fallbackName = JellyfinUrlNormalizer.extractNormalizedHost(base) ?: DEFAULT_SERVER_NAME
        val resolvedServerName = directServerName ?: publicInfo?.serverName ?: fallbackName
        val resolvedServerId = dto.serverId.trimmedOrNull() ?: dto.user?.serverId.trimmedOrNull() ?: publicInfo?.id.orEmpty()
        return JellyfinResult.Success(
            JellyfinServerConfig(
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

    private fun toQuickConnectState(dto: QuickConnectDto): JellyfinResult<QuickConnectState> {
        val secret = dto.secret?.trim()?.takeIf { it.isNotEmpty() }
        val code = dto.code?.trim()?.takeIf { it.isNotEmpty() }
        return if (secret == null || code == null) {
            JellyfinResult.Error(JellyfinFailure.InvalidResponse)
        } else {
            JellyfinResult.Success(
                QuickConnectState(
                    secret = secret,
                    code = code,
                    authenticated = dto.authenticated == true,
                ),
            )
        }
    }

    private fun buildMoviesQuery(
        filter: JellyfinMovieFilter,
        searchTerm: String?,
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
            JellyfinMovieFilter.ALL -> {
                params += "SortBy=SortName"
                params += "SortOrder=Ascending"
            }
            JellyfinMovieFilter.RECENTLY_ADDED -> {
                params += "SortBy=DateCreated"
                params += "SortOrder=Descending"
            }
            JellyfinMovieFilter.UNWATCHED -> {
                params += "IsPlayed=false"
                params += "SortBy=SortName"
                params += "SortOrder=Ascending"
            }
            JellyfinMovieFilter.FAVORITES -> {
                params += "IsFavorite=true"
                params += "SortBy=SortName"
                params += "SortOrder=Ascending"
            }
        }
        val cleanSearch = searchTerm?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanSearch != null) {
            params += "SearchTerm=${urlEncode(cleanSearch)}"
        }
        return params.joinToString("&")
    }

    private inline fun <reified T> executeJson(
        url: String,
        method: String,
        authHeader: String?,
        requestBody: String? = null,
        mapUnauthorizedAsQuickConnectDisabled: Boolean = false,
    ): JellyfinResult<T> =
        executeRaw(
            url = url,
            method = method,
            authHeader = authHeader,
            requestBody = requestBody,
            mapUnauthorizedAsQuickConnectDisabled = mapUnauthorizedAsQuickConnectDisabled,
        ).flatMap { body ->
            try {
                JellyfinResult.Success(json.decodeFromString<T>(body))
            } catch (_: SerializationException) {
                JellyfinResult.Error(JellyfinFailure.InvalidResponse)
            } catch (_: IllegalArgumentException) {
                JellyfinResult.Error(JellyfinFailure.InvalidResponse)
            }
        }

    private fun executeRaw(
        url: String,
        method: String,
        authHeader: String?,
        requestBody: String? = null,
        allowEmptyBody: Boolean = false,
        mapUnauthorizedAsQuickConnectDisabled: Boolean = false,
    ): JellyfinResult<String> {
        var request =
            RawRequest(
                url = url,
                method = method,
                authHeader = authHeader,
                requestBody = requestBody,
                allowEmptyBody = allowEmptyBody,
                mapUnauthorizedAsQuickConnectDisabled = mapUnauthorizedAsQuickConnectDisabled,
            )
        repeat(MAX_REDIRECTS + 1) { hop ->
            when (val step = executeSingleRaw(request)) {
                is RequestStep.Completed -> return step.result
                is RequestStep.Redirect -> {
                    val next =
                        if (hop >= MAX_REDIRECTS) {
                            JellyfinResult.Error(JellyfinFailure.Unreachable(ERROR_TOO_MANY_REDIRECTS))
                        } else {
                            resolveNextRedirect(request, step)
                        }
                    when (next) {
                        is JellyfinResult.Success -> request = next.value
                        is JellyfinResult.Error -> return next
                    }
                }
            }
        }
        return JellyfinResult.Error(JellyfinFailure.Unreachable(ERROR_TOO_MANY_REDIRECTS))
    }

    private fun executeSingleRaw(request: RawRequest): RequestStep {
        var connection: HttpURLConnection? = null
        return try {
            val targetUrl = URI(request.url).toURL()
            val conn = (targetUrl.openConnection() as HttpURLConnection)
            connection = conn
            prepareConnection(conn, request.method, request.authHeader, request.requestBody)
            readStep(conn, request.allowEmptyBody, request.mapUnauthorizedAsQuickConnectDisabled)
        } catch (_: SocketTimeoutException) {
            RequestStep.Completed(JellyfinResult.Error(JellyfinFailure.Timeout))
        } catch (_: URISyntaxException) {
            RequestStep.Completed(JellyfinResult.Error(JellyfinFailure.InvalidUrl))
        } catch (e: SecurityException) {
            val failure =
                if (JellyfinUrlNormalizer.requiresLocalNetworkPermission(request.url)) {
                    JellyfinFailure.LocalNetworkRequired
                } else {
                    JellyfinFailure.Unreachable(e.message ?: e::class.java.simpleName)
                }
            RequestStep.Completed(JellyfinResult.Error(failure))
        } catch (e: IOException) {
            RequestStep.Completed(JellyfinResult.Error(JellyfinFailure.Unreachable(e.message ?: e::class.java.simpleName)))
        } catch (e: IllegalArgumentException) {
            RequestStep.Completed(JellyfinResult.Error(JellyfinFailure.Unreachable(e.message ?: e::class.java.simpleName)))
        } finally {
            connection?.disconnect()
        }
    }

    private fun resolveNextRedirect(
        current: RawRequest,
        step: RequestStep.Redirect,
    ): JellyfinResult<RawRequest> {
        val resolved =
            resolveRedirectParts(current.url, step.location)
                ?: return JellyfinResult.Error(JellyfinFailure.InvalidUrl)
        val nextUrl = resolved.toUriString()
        val preserveAuth = shouldPreserveAuth(current.url, nextUrl)
        if (isSchemeDowngrade(current.url, nextUrl) || (!preserveAuth && current.requestBody != null)) {
            return JellyfinResult.Error(JellyfinFailure.InvalidUrl)
        }
        val validationUrl = resolved.copy(query = null, fragment = null).toUriString()
        if (validateTarget(validationUrl) == null) {
            return failureForTarget(validationUrl)
        }
        val preserveMethod = step.status == HTTP_TEMPORARY_REDIRECT || step.status == HTTP_PERMANENT_REDIRECT
        val nextMethod = if (preserveMethod) current.method else METHOD_GET
        val nextBody = if (preserveMethod) current.requestBody else null
        val nextAuth = if (preserveAuth) current.authHeader else null
        return JellyfinResult.Success(
            current.copy(
                url = nextUrl,
                method = nextMethod,
                authHeader = nextAuth,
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
            connection.setRequestProperty(HEADER_AUTHORIZATION, authHeader)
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
        mapUnauthorizedAsQuickConnectDisabled: Boolean,
    ): RequestStep {
        val status = connection.responseCode
        if (status in REDIRECT_STATUSES) {
            val location = connection.getHeaderField(HEADER_LOCATION)?.trim()?.takeIf { it.isNotEmpty() }
            drainQuietly(connection.errorStream)
            return if (location != null) {
                RequestStep.Redirect(status, location)
            } else {
                RequestStep.Completed(JellyfinResult.Error(mapHttpStatus(status, mapUnauthorizedAsQuickConnectDisabled)))
            }
        }
        if (status !in HTTP_OK_MIN..HTTP_OK_MAX) {
            drainQuietly(connection.errorStream)
            return RequestStep.Completed(JellyfinResult.Error(mapHttpStatus(status, mapUnauthorizedAsQuickConnectDisabled)))
        }
        if (allowEmptyBody && status == HttpURLConnection.HTTP_NO_CONTENT) {
            return RequestStep.Completed(JellyfinResult.Success(""))
        }
        val body = connection.inputStream.use { input -> readBodyCapped(input, MAX_RESPONSE_BYTES) }
        val result =
            if (body == null) {
                JellyfinResult.Error(JellyfinFailure.InvalidResponse)
            } else {
                JellyfinResult.Success(body)
            }
        return RequestStep.Completed(result)
    }

    private fun mapHttpStatus(
        status: Int,
        mapUnauthorizedAsQuickConnectDisabled: Boolean,
    ): JellyfinFailure =
        when (status) {
            HttpURLConnection.HTTP_UNAUTHORIZED ->
                if (mapUnauthorizedAsQuickConnectDisabled) {
                    JellyfinFailure.QuickConnectDisabled
                } else {
                    JellyfinFailure.Unauthorized
                }
            HttpURLConnection.HTTP_FORBIDDEN -> JellyfinFailure.Unauthorized
            else -> JellyfinFailure.Http(status)
        }

    private fun validateTarget(serverUrl: String): String? {
        val normalized = JellyfinUrlNormalizer.normalizeOrNull(serverUrl) ?: return null
        val isCleartext = normalized.startsWith(HTTP_PREFIX)
        if (isCleartext && !JellyfinUrlNormalizer.isCleartextHostAllowed(normalized)) return null
        if (JellyfinUrlNormalizer.requiresLocalNetworkPermission(normalized) && !localNetworkAllowed()) return null
        return normalized
    }

    private fun failureForTarget(serverUrl: String): JellyfinResult.Error {
        val normalized = JellyfinUrlNormalizer.normalizeOrNull(serverUrl) ?: return JellyfinResult.Error(JellyfinFailure.InvalidUrl)
        val isCleartext = normalized.startsWith(HTTP_PREFIX)
        if (isCleartext && !JellyfinUrlNormalizer.isCleartextHostAllowed(normalized)) {
            return JellyfinResult.Error(JellyfinFailure.InvalidUrl)
        }
        return if (JellyfinUrlNormalizer.requiresLocalNetworkPermission(normalized) && !localNetworkAllowed()) {
            JellyfinResult.Error(JellyfinFailure.LocalNetworkRequired)
        } else {
            JellyfinResult.Error(JellyfinFailure.InvalidUrl)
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

    private inline fun <T, R> JellyfinResult<T>.flatMap(transform: (T) -> JellyfinResult<R>): JellyfinResult<R> =
        when (this) {
            is JellyfinResult.Success -> transform(value)
            is JellyfinResult.Error -> this
        }

    private data class RawRequest(
        val url: String,
        val method: String,
        val authHeader: String?,
        val requestBody: String?,
        val allowEmptyBody: Boolean,
        val mapUnauthorizedAsQuickConnectDisabled: Boolean,
    )

    private data class UrlOrigin(
        val scheme: String,
        val host: String,
        val port: Int,
    )

    private sealed interface RequestStep {
        data class Completed(
            val result: JellyfinResult<String>,
        ) : RequestStep

        data class Redirect(
            val status: Int,
            val location: String,
        ) : RequestStep
    }

    companion object {
        const val CLIENT_NAME = "Northern Reel"
        const val DEVICE_NAME = "Android TV"
        const val HEADER_AUTHORIZATION = "Authorization"
        const val DEFAULT_MOVIES_LIMIT = 120
        const val MAX_MOVIES_LIMIT = 500
        internal const val DEFAULT_CONNECT_TIMEOUT_MS = 8_000
        internal const val DEFAULT_READ_TIMEOUT_MS = 15_000

        internal val DEFAULT_JELLYFIN_JSON: Json =
            Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
                encodeDefaults = true
            }

        /** Formats the Jellyfin `Authorization` header with sanitized parameter values. */
        fun buildAuthorizationHeader(
            deviceId: String,
            appVersion: String,
            accessToken: String? = null,
        ): String {
            val safeDeviceId = sanitizeHeaderValue(deviceId)
            val safeVersion = sanitizeHeaderValue(appVersion)
            val base =
                """MediaBrowser Client="$CLIENT_NAME", Device="$DEVICE_NAME", DeviceId="$safeDeviceId", Version="$safeVersion""""
            val safeToken = accessToken?.let(::sanitizeHeaderValue)?.takeIf { it.isNotEmpty() }
            return if (safeToken != null) """$base, Token="$safeToken"""" else base
        }

        private fun sanitizeHeaderValue(value: String): String = value.filter { it in ' '..'~' && it != '"' && it != '\\' }

        private fun urlEncode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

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
            "Overview,Genres,MediaStreams,OfficialRating,CommunityRating,RunTimeTicks,ProductionYear"
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val COPY_BUFFER_BYTES = 16 * 1024
        private const val DRAIN_BUFFER_BYTES = 2048
        private const val MAX_DRAIN_BYTES = 16 * 1024
        private const val DEFAULT_APP_VERSION = "1.0.0"
        private const val DEFAULT_SERVER_NAME = "Jellyfin"
        private const val DEFAULT_USER_NAME = "User"
    }
}
