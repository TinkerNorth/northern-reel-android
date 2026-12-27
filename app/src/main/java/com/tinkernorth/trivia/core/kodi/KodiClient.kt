// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.kodi

import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MoviePage
import com.tinkernorth.trivia.core.sources.SourceMovie
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure blocking JSON-RPC 2.0 HTTP client for Kodi built directly on [HttpURLConnection] and [Json]
 * with no extra runtime dependencies.
 *
 * Posts JSON-RPC 2.0 envelopes to `$serverUrl/jsonrpc` with `Content-Type: application/json` and
 * optional HTTP Basic Authentication, enforces local-network permission gates on Android 17+ for
 * non-loopback LAN hosts, caps response sizes, and maps all errors into [KodiFailure] without
 * throwing. Every method blocks and must be called off the main thread.
 */
class KodiClient internal constructor(
    private val json: Json = DEFAULT_KODI_JSON,
    private val appVersion: String = DEFAULT_APP_VERSION,
    private val localNetworkAllowed: () -> Boolean = { true },
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
    private val requestId = AtomicInteger(0)

    /**
     * Verifies Kodi JSON-RPC connectivity via `JSONRPC.Ping` and fetches server name and version
     * via `Application.GetProperties` (`["name", "version"]`).
     */
    fun pingAndGetInfo(
        serverUrl: String,
        username: String = "",
        password: String = "",
    ): KodiResult<KodiServerInfo> {
        val base = validateTarget(serverUrl) ?: return failureForTarget(serverUrl)
        val authHeader = KodiBasicAuth.encodeHeaderOrNull(username, password)
        val pingPayload =
            json.encodeToString(
                KodiRpcNoParamsRequest(
                    id = nextRequestId(),
                    method = METHOD_JSONRPC_PING,
                ),
            )
        val pingResult = executeRpc<String>(base, authHeader, pingPayload)
        when (pingResult) {
            is KodiResult.Error -> return pingResult
            is KodiResult.Success -> {
                if (!pingResult.value.trim().equals(EXPECTED_PONG, ignoreCase = true)) {
                    return KodiResult.Error(KodiFailure.InvalidResponse)
                }
            }
        }
        val infoPayload =
            json.encodeToString(
                KodiRpcRequest(
                    id = nextRequestId(),
                    method = METHOD_APPLICATION_GET_PROPERTIES,
                    params = ApplicationPropertiesParamsDto(properties = APPLICATION_PROPERTIES),
                ),
            )
        return executeRpc<ApplicationPropertiesResultDto>(base, authHeader, infoPayload).flatMap { dto ->
            val resolvedName = dto.name?.trim()?.takeIf { it.isNotEmpty() } ?: KodiServerConfig.DEFAULT_SERVER_NAME
            val major = dto.version?.major?.takeIf { it >= 0 } ?: 0
            val minor = dto.version?.minor?.takeIf { it >= 0 } ?: 0
            KodiResult.Success(
                KodiServerInfo(
                    name = resolvedName,
                    versionMajor = major,
                    versionMinor = minor,
                ),
            )
        }
    }

    /**
     * Queries Kodi's movie library via `VideoLibrary.GetMovies`, applying [filter], optional
     * [searchQuery], and [limit], and mapping each movie to a unified [SourceMovie].
     */
    fun fetchMovies(
        config: KodiServerConfig,
        filter: MediaFilter = MediaFilter.ALL,
        searchQuery: String? = null,
        limit: Int = DEFAULT_MOVIES_LIMIT,
    ): KodiResult<List<SourceMovie>> =
        fetchMoviesPage(
            config = config,
            filter = filter,
            searchQuery = searchQuery,
            start = 0,
            limit = limit,
        ).flatMap { page -> KodiResult.Success(page.items) }

    /**
     * Queries one page of Kodi's movie library via `VideoLibrary.GetMovies` starting at [start]
     * with exclusive end `start + limit`, returning mapped items, total count, and next offset cursor.
     */
    fun fetchMoviesPage(
        config: KodiServerConfig,
        filter: MediaFilter = MediaFilter.ALL,
        searchQuery: String? = null,
        start: Int = 0,
        limit: Int = DEFAULT_MOVIES_LIMIT,
    ): KodiResult<MoviePage> {
        val base = validateTarget(config.serverUrl) ?: return failureForTarget(config.serverUrl)
        val safeStart = start.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, MAX_MOVIES_LIMIT)
        val safeEnd = (safeStart.toLong() + safeLimit.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val authHeader = KodiBasicAuth.encodeHeaderOrNull(config.username, config.password)
        val cleanQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
        val params =
            buildGetMoviesParams(
                filter = filter,
                cleanQuery = cleanQuery,
                start = safeStart,
                end = safeEnd,
            )
        val payload =
            json.encodeToString(
                KodiRpcRequest(
                    id = nextRequestId(),
                    method = METHOD_GET_MOVIES,
                    params = params,
                ),
            )
        return executeRpc<GetMoviesResultDto>(base, authHeader, payload).flatMap { response ->
            KodiResult.Success(
                buildMoviePage(
                    response = response,
                    baseUrl = base,
                    filter = filter,
                    safeStart = safeStart,
                    safeLimit = safeLimit,
                ),
            )
        }
    }

    /**
     * Triggers immediate zero-click playback of [movieId] on the connected Kodi instance via
     * `Player.Open` with `{"item": {"movieid": movieId}}`.
     */
    fun openMovie(
        config: KodiServerConfig,
        movieId: Int,
    ): KodiResult<Unit> {
        if (movieId <= 0) {
            return KodiResult.Error(KodiFailure.RpcError(RPC_INVALID_PARAMS, "Invalid movie ID"))
        }
        val base = validateTarget(config.serverUrl) ?: return failureForTarget(config.serverUrl)
        val authHeader = KodiBasicAuth.encodeHeaderOrNull(config.username, config.password)
        val payload =
            json.encodeToString(
                KodiRpcRequest(
                    id = nextRequestId(),
                    method = METHOD_PLAYER_OPEN,
                    params = PlayerOpenParamsDto(item = PlayerOpenMovieItemDto(movieId = movieId)),
                ),
            )
        return executeRpc<String>(base, authHeader, payload).flatMap { ack ->
            if (ack.trim().equals(EXPECTED_OK, ignoreCase = true)) {
                KodiResult.Success(Unit)
            } else {
                KodiResult.Error(KodiFailure.InvalidResponse)
            }
        }
    }

    private fun buildMoviePage(
        response: GetMoviesResultDto,
        baseUrl: String,
        filter: MediaFilter,
        safeStart: Int,
        safeLimit: Int,
    ): MoviePage {
        val mapped =
            response.movies
                .mapNotNull { dto -> dto.toSourceMovie(baseUrl, ::urlEncode) }
                .let { list -> if (filter == MediaFilter.UNWATCHED) list.filter { !it.played } else list }
        val rawCount = response.movies.size
        val total = response.limits?.total?.takeIf { it >= 0 }
        val returnedEnd = response.limits?.end?.takeIf { it > safeStart }
        val nextStartLong =
            if (rawCount == 0) {
                safeStart.toLong()
            } else {
                returnedEnd?.toLong() ?: (safeStart.toLong() + rawCount.toLong())
            }
        val hasMore =
            rawCount > 0 &&
                nextStartLong < Int.MAX_VALUE.toLong() &&
                if (total != null) nextStartLong < total.toLong() else rawCount >= safeLimit
        return MoviePage(
            items = mapped,
            totalCount = total,
            nextCursor = if (hasMore) nextStartLong.toInt().toString() else null,
            hasMore = hasMore,
        )
    }

    private fun buildGetMoviesParams(
        filter: MediaFilter,
        cleanQuery: String?,
        start: Int,
        end: Int,
    ): JsonElement {
        val sort = buildSort(filter)
        val filterElement = buildMovieFilter(filter, cleanQuery)
        return buildJsonObject {
            put("properties", buildJsonArray { MOVIE_PROPERTIES.forEach(::add) })
            put(
                "limits",
                buildJsonObject {
                    put("start", start)
                    put("end", end)
                },
            )
            put(
                "sort",
                buildJsonObject {
                    put("method", sort.method)
                    put("order", sort.order)
                    put("ignorearticle", sort.ignoreArticle)
                },
            )
            if (filterElement != null) {
                put("filter", filterElement)
            }
        }
    }

    private fun buildSort(filter: MediaFilter): KodiSortSpec =
        when (filter) {
            MediaFilter.ALL,
            MediaFilter.UNWATCHED,
            -> KodiSortSpec(method = SORT_TITLE, order = ORDER_ASCENDING, ignoreArticle = true)
            MediaFilter.RECENTLY_ADDED -> KodiSortSpec(method = SORT_DATE_ADDED, order = ORDER_DESCENDING, ignoreArticle = false)
            MediaFilter.FAVORITES -> KodiSortSpec(method = SORT_RATING, order = ORDER_DESCENDING, ignoreArticle = false)
        }

    private fun buildMovieFilter(
        filter: MediaFilter,
        cleanQuery: String?,
    ): JsonElement? {
        val rules = mutableListOf<JsonElement>()
        if (filter == MediaFilter.UNWATCHED) {
            rules +=
                buildJsonObject {
                    put("field", FILTER_FIELD_PLAYCOUNT)
                    put("operator", FILTER_OP_IS)
                    put("value", "0")
                }
        }
        if (cleanQuery != null) {
            rules +=
                buildJsonObject {
                    put("field", FILTER_FIELD_TITLE)
                    put("operator", FILTER_OP_CONTAINS)
                    put("value", cleanQuery)
                }
        }
        return when (rules.size) {
            0 -> null
            1 -> rules.first()
            else ->
                buildJsonObject {
                    put(
                        "and",
                        buildJsonArray {
                            rules.forEach(::add)
                        },
                    )
                }
        }
    }

    private inline fun <reified T> executeRpc(
        baseUrl: String,
        authHeader: String?,
        requestBody: String,
    ): KodiResult<T> =
        executePost(
            url = KodiUrlNormalizer.jsonRpcEndpoint(baseUrl),
            authHeader = authHeader,
            requestBody = requestBody,
        ).flatMap { body -> decodeRpcResponse<T>(body) }

    private inline fun <reified T> decodeRpcResponse(body: String): KodiResult<T> {
        val envelope =
            try {
                json.decodeFromString<KodiRpcResponse<T>>(body)
            } catch (_: SerializationException) {
                return KodiResult.Error(KodiFailure.InvalidResponse)
            } catch (_: IllegalArgumentException) {
                return KodiResult.Error(KodiFailure.InvalidResponse)
            }
        val rpcError = envelope.error
        if (rpcError != null) {
            return KodiResult.Error(
                KodiFailure.RpcError(
                    code = rpcError.code,
                    message = rpcError.message?.trim().orEmpty(),
                ),
            )
        }
        val value = envelope.result ?: return KodiResult.Error(KodiFailure.InvalidResponse)
        return KodiResult.Success(value)
    }

    private fun executePost(
        url: String,
        authHeader: String?,
        requestBody: String,
    ): KodiResult<String> {
        var connection: HttpURLConnection? = null
        return try {
            val targetUrl = URI(url).toURL()
            val conn = (targetUrl.openConnection() as HttpURLConnection)
            connection = conn
            prepareConnection(conn, authHeader, requestBody)
            readResponse(conn)
        } catch (_: SocketTimeoutException) {
            KodiResult.Error(KodiFailure.Timeout)
        } catch (e: SecurityException) {
            val failure =
                if (KodiUrlNormalizer.requiresLocalNetworkPermission(url)) {
                    KodiFailure.LocalNetworkRequired
                } else {
                    KodiFailure.Unreachable(e.message ?: e::class.java.simpleName)
                }
            KodiResult.Error(failure)
        } catch (e: IOException) {
            KodiResult.Error(KodiFailure.Unreachable(e.message ?: e::class.java.simpleName))
        } catch (e: IllegalArgumentException) {
            KodiResult.Error(KodiFailure.Unreachable(e.message ?: e::class.java.simpleName))
        } finally {
            connection?.disconnect()
        }
    }

    private fun prepareConnection(
        connection: HttpURLConnection,
        authHeader: String?,
        requestBody: String,
    ) {
        val payloadBytes = requestBody.toByteArray(Charsets.UTF_8)
        connection.requestMethod = METHOD_POST
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.doOutput = true
        connection.setRequestProperty(HEADER_ACCEPT, CONTENT_TYPE_JSON)
        connection.setRequestProperty(HEADER_CONTENT_TYPE, CONTENT_TYPE_JSON)
        connection.setRequestProperty(HEADER_USER_AGENT, "NorthernReel/${sanitizeHeaderValue(appVersion)}")
        if (authHeader != null) {
            connection.setRequestProperty(KodiBasicAuth.HEADER_AUTHORIZATION, authHeader)
        }
        connection.setFixedLengthStreamingMode(payloadBytes.size)
        connection.outputStream.use { output ->
            if (payloadBytes.isNotEmpty()) output.write(payloadBytes)
        }
    }

    private fun readResponse(connection: HttpURLConnection): KodiResult<String> {
        val status = connection.responseCode
        if (status !in HTTP_OK_MIN..HTTP_OK_MAX) {
            drainQuietly(connection.errorStream)
            return KodiResult.Error(mapHttpStatus(status))
        }
        val body = connection.inputStream.use { input -> readBodyCapped(input, MAX_RESPONSE_BYTES) }
        return if (body == null) {
            KodiResult.Error(KodiFailure.InvalidResponse)
        } else {
            KodiResult.Success(body)
        }
    }

    private fun mapHttpStatus(status: Int): KodiFailure =
        when (status) {
            HttpURLConnection.HTTP_UNAUTHORIZED,
            HttpURLConnection.HTTP_FORBIDDEN,
            -> KodiFailure.Unauthorized
            else -> KodiFailure.Http(status)
        }

    private fun validateTarget(serverUrl: String): String? {
        val normalized = KodiUrlNormalizer.normalizeOrNull(serverUrl) ?: return null
        val isCleartext = normalized.startsWith(HTTP_PREFIX)
        if (isCleartext && !KodiUrlNormalizer.isCleartextHostAllowed(normalized)) return null
        if (KodiUrlNormalizer.requiresLocalNetworkPermission(normalized) && !localNetworkAllowed()) return null
        return normalized
    }

    private fun failureForTarget(serverUrl: String): KodiResult.Error {
        val normalized = KodiUrlNormalizer.normalizeOrNull(serverUrl) ?: return KodiResult.Error(KodiFailure.InvalidUrl)
        val isCleartext = normalized.startsWith(HTTP_PREFIX)
        if (isCleartext && !KodiUrlNormalizer.isCleartextHostAllowed(normalized)) {
            return KodiResult.Error(KodiFailure.InvalidUrl)
        }
        return if (KodiUrlNormalizer.requiresLocalNetworkPermission(normalized) && !localNetworkAllowed()) {
            KodiResult.Error(KodiFailure.LocalNetworkRequired)
        } else {
            KodiResult.Error(KodiFailure.InvalidUrl)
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

    private fun nextRequestId(): Int = requestId.incrementAndGet().let { if (it > 0) it else 1 }

    private inline fun <T, R> KodiResult<T>.flatMap(transform: (T) -> KodiResult<R>): KodiResult<R> =
        when (this) {
            is KodiResult.Success -> transform(value)
            is KodiResult.Error -> this
        }

    companion object {
        const val DEFAULT_MOVIES_LIMIT = 200
        const val MAX_MOVIES_LIMIT = 500
        internal const val DEFAULT_CONNECT_TIMEOUT_MS = 6_000
        internal const val DEFAULT_READ_TIMEOUT_MS = 12_000

        internal val DEFAULT_KODI_JSON: Json =
            Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
                encodeDefaults = true
            }

        private fun sanitizeHeaderValue(value: String): String = value.filter { it in ' '..'~' && it != '"' && it != '\\' }

        internal fun urlEncode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

        private val APPLICATION_PROPERTIES = listOf("name", "version")
        private val MOVIE_PROPERTIES =
            listOf(
                "title",
                "year",
                "runtime",
                "mpaa",
                "rating",
                "plot",
                "genre",
                "art",
                "playcount",
                "streamdetails",
                "dateadded",
                "uniqueid",
                "imdbnumber",
            )

        private const val METHOD_JSONRPC_PING = "JSONRPC.Ping"
        private const val METHOD_APPLICATION_GET_PROPERTIES = "Application.GetProperties"
        private const val METHOD_GET_MOVIES = "VideoLibrary.GetMovies"
        private const val METHOD_PLAYER_OPEN = "Player.Open"

        private const val EXPECTED_PONG = "pong"
        private const val EXPECTED_OK = "OK"

        private const val SORT_TITLE = "title"
        private const val SORT_DATE_ADDED = "dateadded"
        private const val SORT_RATING = "rating"
        private const val ORDER_ASCENDING = "ascending"
        private const val ORDER_DESCENDING = "descending"

        private const val FILTER_FIELD_PLAYCOUNT = "playcount"
        private const val FILTER_FIELD_TITLE = "title"
        private const val FILTER_OP_IS = "is"
        private const val FILTER_OP_CONTAINS = "contains"

        private const val METHOD_POST = "POST"
        private const val HEADER_ACCEPT = "Accept"
        private const val HEADER_CONTENT_TYPE = "Content-Type"
        private const val HEADER_USER_AGENT = "User-Agent"
        private const val CONTENT_TYPE_JSON = "application/json"
        private const val HTTP_PREFIX = "http://"
        private const val HTTP_OK_MIN = 200
        private const val HTTP_OK_MAX = 299
        private const val RPC_INVALID_PARAMS = -32602
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val COPY_BUFFER_BYTES = 16 * 1024
        private const val DRAIN_BUFFER_BYTES = 2048
        private const val MAX_DRAIN_BYTES = 16 * 1024
        private const val DEFAULT_APP_VERSION = "1.0.0"
    }
}
