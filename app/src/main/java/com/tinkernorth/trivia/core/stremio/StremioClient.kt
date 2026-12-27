// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.stremio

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
 * Pure blocking Stremio Addon Protocol HTTP client built directly on [HttpURLConnection] and
 * [Json] with no extra runtime dependencies.
 *
 * Supports official Cinemeta and any custom Stremio addon manifest (including `stremio://` URLs
 * and self-hosted LAN addons), follows bounded non-downgrading redirects, caps response sizes,
 * and maps all network and protocol failures into [StremioFailure] without throwing. Every method
 * blocks and must be called off the main thread.
 */
class StremioClient internal constructor(
    private val json: Json = DEFAULT_STREMIO_JSON,
    private val appVersion: String = DEFAULT_APP_VERSION,
    private val localNetworkAllowed: () -> Boolean = { true },
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
    /**
     * Fetches and parses a Stremio addon manifest at [manifestUrl], returning its identity and
     * available `movie` catalog IDs or [StremioFailure.NoMovieCatalogs] if it exposes none.
     */
    fun fetchManifest(manifestUrl: String): StremioResult<StremioAddonInfo> {
        val normalized =
            when (val norm = StremioUrlNormalizer.normalize(manifestUrl, localNetworkAllowed())) {
                is StremioResult.Success -> norm.value
                is StremioResult.Error -> return norm
            }
        return executeGet(normalized.manifestUrl).flatMap { fetched ->
            val effectiveUrl =
                StremioUrlNormalizer.normalizeOrNull(fetched.finalUrl, localNetworkAllowed()) ?: normalized
            decodeManifest(effectiveUrl, fetched.body)
        }
    }

    /**
     * Loads movie metadata from the Stremio addon described by [config] according to [filter],
     * optional [searchQuery], and [limit].
     */
    fun fetchMovies(
        config: StremioConfig,
        filter: MediaFilter = MediaFilter.ALL,
        searchQuery: String? = null,
        limit: Int = DEFAULT_MOVIES_LIMIT,
    ): StremioResult<List<SourceMovie>> {
        val normalized =
            when (val norm = StremioUrlNormalizer.normalize(config.addonManifestUrl, localNetworkAllowed())) {
                is StremioResult.Success -> norm.value
                is StremioResult.Error -> return norm
            }
        val catalogId = resolvePrimaryCatalogId(config) ?: return StremioResult.Error(StremioFailure.InvalidUrl)
        val safeLimit = limit.coerceIn(1, MAX_MOVIES_LIMIT)
        val cleanQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }

        return if (cleanQuery != null) {
            fetchWithSearch(normalized.addonBaseUrl, catalogId, cleanQuery, safeLimit)
        } else {
            fetchWithFilter(normalized.addonBaseUrl, config, catalogId, filter, safeLimit)
        }
    }

    private fun fetchWithSearch(
        addonBaseUrl: String,
        catalogId: String,
        cleanQuery: String,
        limit: Int,
    ): StremioResult<List<SourceMovie>> {
        val searchUrl = catalogSearchUrl(addonBaseUrl, catalogId, cleanQuery)
        val searchResult = fetchCatalogMovies(addonBaseUrl, searchUrl)
        return when {
            searchResult is StremioResult.Success && searchResult.value.isNotEmpty() ->
                StremioResult.Success(searchResult.value.take(limit))
            shouldFallbackFromOptionalEndpoint(searchResult) ->
                fetchCatalogMovies(addonBaseUrl, catalogUrl(addonBaseUrl, catalogId)).flatMap { movies ->
                    val matched = movies.filter { movie -> matchesSearchQuery(movie, cleanQuery) }
                    StremioResult.Success(matched.take(limit))
                }
            else -> searchResult
        }
    }

    private fun fetchWithFilter(
        addonBaseUrl: String,
        config: StremioConfig,
        catalogId: String,
        filter: MediaFilter,
        limit: Int,
    ): StremioResult<List<SourceMovie>> =
        when (filter) {
            MediaFilter.ALL,
            MediaFilter.UNWATCHED,
            ->
                fetchCatalogMovies(addonBaseUrl, catalogUrl(addonBaseUrl, catalogId)).flatMap { movies ->
                    StremioResult.Success(movies.take(limit))
                }
            MediaFilter.RECENTLY_ADDED ->
                fetchFilteredOrSorted(
                    addonBaseUrl = addonBaseUrl,
                    config = config,
                    baseCatalogId = catalogId,
                    preferredCatalogId = StremioConfig.CATALOG_ID_YEAR,
                    fallbackComparator = RECENTLY_ADDED_COMPARATOR,
                    limit = limit,
                )
            MediaFilter.FAVORITES ->
                fetchFilteredOrSorted(
                    addonBaseUrl = addonBaseUrl,
                    config = config,
                    baseCatalogId = catalogId,
                    preferredCatalogId = StremioConfig.CATALOG_ID_IMDB_RATING,
                    fallbackComparator = FAVORITES_COMPARATOR,
                    limit = limit,
                )
        }

    private fun fetchFilteredOrSorted(
        addonBaseUrl: String,
        config: StremioConfig,
        baseCatalogId: String,
        preferredCatalogId: String,
        fallbackComparator: Comparator<SourceMovie>,
        limit: Int,
    ): StremioResult<List<SourceMovie>> {
        val canTryPreferred =
            !baseCatalogId.equals(preferredCatalogId, ignoreCase = true) &&
                shouldTryAlternateCatalog(config, preferredCatalogId)
        if (canTryPreferred) {
            val preferredResult = fetchCatalogMovies(addonBaseUrl, catalogUrl(addonBaseUrl, preferredCatalogId))
            if (preferredResult is StremioResult.Success && preferredResult.value.isNotEmpty()) {
                return StremioResult.Success(preferredResult.value.take(limit))
            }
            if (!shouldFallbackFromOptionalEndpoint(preferredResult)) {
                return preferredResult
            }
        }
        return fetchCatalogMovies(addonBaseUrl, catalogUrl(addonBaseUrl, baseCatalogId)).flatMap { movies ->
            StremioResult.Success(movies.sortedWith(fallbackComparator).take(limit))
        }
    }

    private fun shouldTryAlternateCatalog(
        config: StremioConfig,
        alternateCatalogId: String,
    ): Boolean {
        val advertised = config.availableMovieCatalogIds
        return if (advertised.isNotEmpty()) {
            advertised.any { it.equals(alternateCatalogId, ignoreCase = true) }
        } else {
            config.isCinemeta()
        }
    }

    private fun shouldFallbackFromOptionalEndpoint(result: StremioResult<List<SourceMovie>>): Boolean =
        when (result) {
            is StremioResult.Success -> result.value.isEmpty()
            is StremioResult.Error -> result.failure == StremioFailure.Http(HttpURLConnection.HTTP_NOT_FOUND)
        }

    private fun fetchCatalogMovies(
        addonBaseUrl: String,
        url: String,
    ): StremioResult<List<SourceMovie>> =
        executeGet(url).flatMap { fetched ->
            decodeCatalogMovies(addonBaseUrl, fetched.body)
        }

    private fun decodeManifest(
        normalized: NormalizedStremioAddonUrl,
        body: String,
    ): StremioResult<StremioAddonInfo> {
        val dto =
            decodeJsonOrNull<StremioManifestDto>(body)
                ?: return StremioResult.Error(StremioFailure.InvalidResponse)
        val id = dto.id?.trim()?.takeIf { it.isNotEmpty() } ?: return StremioResult.Error(StremioFailure.InvalidResponse)
        val name = dto.name?.trim()?.takeIf { it.isNotEmpty() } ?: return StremioResult.Error(StremioFailure.InvalidResponse)
        val movieCatalogIds =
            dto.catalogs
                .orEmpty()
                .filter { it.type.equals(STREMIO_MOVIE_TYPE, ignoreCase = true) && !it.hasRequiredExtra() }
                .mapNotNull { it.id?.trim()?.takeIf(::isValidCatalogId) }
                .distinct()
        if (movieCatalogIds.isEmpty()) {
            return StremioResult.Error(StremioFailure.NoMovieCatalogs)
        }
        return StremioResult.Success(
            StremioAddonInfo(
                manifestUrl = normalized.manifestUrl,
                baseUrl = normalized.addonBaseUrl,
                id = id,
                name = name,
                description = dto.description?.trim()?.takeIf { it.isNotEmpty() },
                movieCatalogIds = movieCatalogIds,
            ),
        )
    }

    private fun decodeCatalogMovies(
        addonBaseUrl: String,
        body: String,
    ): StremioResult<List<SourceMovie>> {
        val dto =
            decodeJsonOrNull<StremioCatalogResponseDto>(body)
                ?: return StremioResult.Error(StremioFailure.InvalidResponse)
        val metas = dto.metas ?: return StremioResult.Error(StremioFailure.InvalidResponse)
        val movies =
            metas
                .mapNotNull { meta -> meta.toSourceMovie(addonBaseUrl) }
                .distinctBy { it.id }
        return StremioResult.Success(movies)
    }

    private inline fun <reified T> decodeJsonOrNull(body: String): T? =
        try {
            json.decodeFromString<T>(body)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun executeGet(initialUrl: String): StremioResult<FetchedDocument> {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) { hop ->
            when (val step = executeSingleGet(currentUrl)) {
                is GetStep.Completed ->
                    return step.result.flatMap { body ->
                        StremioResult.Success(FetchedDocument(finalUrl = currentUrl, body = body))
                    }
                is GetStep.Redirect -> {
                    if (hop >= MAX_REDIRECTS) {
                        return StremioResult.Error(StremioFailure.Unreachable(ERROR_TOO_MANY_REDIRECTS))
                    }
                    val nextUrl = resolveRedirectUrl(currentUrl, step.location)
                    if (nextUrl == null || isSchemeDowngrade(currentUrl, nextUrl)) {
                        return StremioResult.Error(StremioFailure.InvalidUrl)
                    }
                    val policyFailure = StremioUrlNormalizer.isSchemeAllowedForUrl(nextUrl, localNetworkAllowed())
                    if (policyFailure != null) return StremioResult.Error(policyFailure)
                    currentUrl = nextUrl
                }
            }
        }
        return StremioResult.Error(StremioFailure.Unreachable(ERROR_TOO_MANY_REDIRECTS))
    }

    private fun executeSingleGet(url: String): GetStep {
        var connection: HttpURLConnection? = null
        return try {
            val targetUrl = URI(url).toURL()
            val conn = (targetUrl.openConnection() as HttpURLConnection)
            connection = conn
            prepareConnection(conn)
            readStep(conn)
        } catch (_: SocketTimeoutException) {
            GetStep.Completed(StremioResult.Error(StremioFailure.Timeout))
        } catch (_: URISyntaxException) {
            GetStep.Completed(StremioResult.Error(StremioFailure.InvalidUrl))
        } catch (e: SecurityException) {
            val failure =
                if (StremioUrlNormalizer.requiresLocalNetworkPermission(url)) {
                    StremioFailure.LocalNetworkRequired
                } else {
                    StremioFailure.Unreachable(e.message ?: e::class.java.simpleName)
                }
            GetStep.Completed(StremioResult.Error(failure))
        } catch (e: IOException) {
            GetStep.Completed(StremioResult.Error(StremioFailure.Unreachable(e.message ?: e::class.java.simpleName)))
        } catch (e: IllegalArgumentException) {
            GetStep.Completed(StremioResult.Error(StremioFailure.Unreachable(e.message ?: e::class.java.simpleName)))
        } finally {
            connection?.disconnect()
        }
    }

    private fun prepareConnection(connection: HttpURLConnection) {
        connection.requestMethod = METHOD_GET
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.setRequestProperty(HEADER_ACCEPT, CONTENT_TYPE_JSON)
        connection.setRequestProperty(HEADER_USER_AGENT, "NorthernReel/${sanitizeHeaderValue(appVersion)}")
    }

    private fun readStep(connection: HttpURLConnection): GetStep {
        val status = connection.responseCode
        if (status in REDIRECT_STATUSES) {
            val location = connection.getHeaderField(HEADER_LOCATION)?.trim()?.takeIf { it.isNotEmpty() }
            drainQuietly(connection.errorStream)
            return if (location != null) {
                GetStep.Redirect(location)
            } else {
                GetStep.Completed(StremioResult.Error(StremioFailure.Http(status)))
            }
        }
        if (status !in HTTP_OK_MIN..HTTP_OK_MAX) {
            drainQuietly(connection.errorStream)
            return GetStep.Completed(StremioResult.Error(StremioFailure.Http(status)))
        }
        val body = connection.inputStream.use { input -> readBodyCapped(input, MAX_RESPONSE_BYTES) }
        val result =
            if (body == null) {
                StremioResult.Error(StremioFailure.InvalidResponse)
            } else {
                StremioResult.Success(body)
            }
        return GetStep.Completed(result)
    }

    private fun resolveRedirectUrl(
        currentUrl: String,
        location: String,
    ): String? {
        if (location.any { it <= ' ' || it == '\u007F' }) return null
        val resolved = resolveReference(splitUriReference(currentUrl), splitUriReference(location))
        val scheme = resolved.scheme?.lowercase()
        if (scheme != HTTP_SCHEME && scheme != HTTPS_SCHEME) return null
        if (resolved.authority.isNullOrBlank()) return null
        return resolved.toUriString()
    }

    private fun isSchemeDowngrade(
        fromUrl: String,
        toUrl: String,
    ): Boolean =
        fromUrl.startsWith(HTTPS_PREFIX, ignoreCase = true) &&
            toUrl.startsWith(HTTP_PREFIX, ignoreCase = true)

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

    private fun resolvePrimaryCatalogId(config: StremioConfig): String? {
        val candidate = config.catalogId.trim().ifEmpty { StremioConfig.DEFAULT_CATALOG_ID }
        return candidate.takeIf(::isValidCatalogId)
    }

    private fun catalogUrl(
        addonBaseUrl: String,
        catalogId: String,
    ): String = "$addonBaseUrl/catalog/$STREMIO_MOVIE_TYPE/${urlEncode(catalogId)}.json"

    private fun catalogSearchUrl(
        addonBaseUrl: String,
        catalogId: String,
        query: String,
    ): String = "$addonBaseUrl/catalog/$STREMIO_MOVIE_TYPE/${urlEncode(catalogId)}/search=${urlEncode(query)}.json"

    private fun matchesSearchQuery(
        movie: SourceMovie,
        query: String,
    ): Boolean =
        movie.name.contains(query, ignoreCase = true) ||
            movie.genres.any { it.contains(query, ignoreCase = true) } ||
            movie.overview?.contains(query, ignoreCase = true) == true ||
            movie.imdbId?.equals(query, ignoreCase = true) == true

    private inline fun <T, R> StremioResult<T>.flatMap(transform: (T) -> StremioResult<R>): StremioResult<R> =
        when (this) {
            is StremioResult.Success -> transform(value)
            is StremioResult.Error -> this
        }

    private data class FetchedDocument(
        val finalUrl: String,
        val body: String,
    )

    private sealed interface GetStep {
        data class Completed(
            val result: StremioResult<String>,
        ) : GetStep

        data class Redirect(
            val location: String,
        ) : GetStep
    }

    companion object {
        const val DEFAULT_MOVIES_LIMIT = 120
        const val MAX_MOVIES_LIMIT = 500
        internal const val DEFAULT_CONNECT_TIMEOUT_MS = 8_000
        internal const val DEFAULT_READ_TIMEOUT_MS = 12_000

        internal val DEFAULT_STREMIO_JSON: Json =
            Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
                encodeDefaults = true
            }

        internal fun urlEncode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

        internal fun isValidCatalogId(value: String): Boolean {
            val clean = value.trim()
            if (clean.isEmpty() || clean.length > MAX_CATALOG_ID_LENGTH) return false
            if (".." in clean) return false
            return clean.none { it <= ' ' || it == '/' || it == '\\' || it == '?' || it == '#' || it == '\u007F' }
        }

        private fun sanitizeHeaderValue(value: String): String = value.filter { it in ' '..'~' && it != '"' && it != '\\' }

        private val RECENTLY_ADDED_COMPARATOR =
            compareByDescending<SourceMovie> { it.year ?: Int.MIN_VALUE }

        private val FAVORITES_COMPARATOR =
            compareByDescending<SourceMovie> { it.communityRating ?: Double.NEGATIVE_INFINITY }

        private const val METHOD_GET = "GET"
        private const val HEADER_ACCEPT = "Accept"
        private const val HEADER_USER_AGENT = "User-Agent"
        private const val HEADER_LOCATION = "Location"
        private const val CONTENT_TYPE_JSON = "application/json"
        private const val HTTP_SCHEME = "http"
        private const val HTTPS_SCHEME = "https"
        private const val HTTP_PREFIX = "http://"
        private const val HTTPS_PREFIX = "https://"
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
        private const val MAX_REDIRECTS = 5
        private const val MAX_CATALOG_ID_LENGTH = 128
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val COPY_BUFFER_BYTES = 16 * 1024
        private const val DRAIN_BUFFER_BYTES = 2048
        private const val MAX_DRAIN_BYTES = 16 * 1024
        private const val DEFAULT_APP_VERSION = "1.0.0"
        private const val ERROR_TOO_MANY_REDIRECTS = "Too many redirects"
    }
}
