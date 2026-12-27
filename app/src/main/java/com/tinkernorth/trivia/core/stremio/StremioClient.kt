// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.stremio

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
import java.net.URLDecoder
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
        val safeLimit = limit.coerceIn(1, MAX_MOVIES_LIMIT)
        return fetchMoviesPage(
            config = config,
            filter = filter,
            searchQuery = searchQuery,
            cursor = null,
            limit = safeLimit,
        ).flatMap { page -> StremioResult.Success(page.items.take(safeLimit)) }
    }

    /**
     * Loads one catalog or search page from the Stremio addon described by [config], using manifest
     * capabilities to select `skip=` pagination and `search=` endpoints cleanly.
     */
    fun fetchMoviesPage(
        config: StremioConfig,
        filter: MediaFilter = MediaFilter.ALL,
        searchQuery: String? = null,
        cursor: String? = null,
        limit: Int = DEFAULT_MOVIES_LIMIT,
    ): StremioResult<MoviePage> {
        val normalized =
            when (val norm = StremioUrlNormalizer.normalize(config.addonManifestUrl, localNetworkAllowed())) {
                is StremioResult.Success -> norm.value
                is StremioResult.Error -> return norm
            }
        val primaryCatalogId = resolvePrimaryCatalogId(config) ?: return StremioResult.Error(StremioFailure.InvalidUrl)
        val safeLimit = limit.coerceIn(1, MAX_MOVIES_LIMIT)
        val cleanQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
        val expectedMode = if (cleanQuery != null) CursorMode.SEARCH else CursorMode.BROWSE
        val capabilities = resolveEffectiveCapabilities(config)

        if (cursor != null) {
            val parsed = decodeCursor(cursor)
            return if (parsed == null || parsed.mode != expectedMode) {
                StremioResult.Success(EMPTY_TERMINAL_PAGE)
            } else {
                fetchContinuedPage(
                    addonBaseUrl = normalized.addonBaseUrl,
                    config = config,
                    capabilities = capabilities,
                    cursor = parsed,
                    cleanQuery = cleanQuery,
                )
            }
        }

        return if (cleanQuery != null) {
            fetchFirstSearchPage(
                addonBaseUrl = normalized.addonBaseUrl,
                config = config,
                capabilities = capabilities,
                primaryCatalogId = primaryCatalogId,
                cleanQuery = cleanQuery,
                limit = safeLimit,
            )
        } else {
            fetchFirstBrowsePage(
                addonBaseUrl = normalized.addonBaseUrl,
                config = config,
                capabilities = capabilities,
                primaryCatalogId = primaryCatalogId,
                filter = filter,
                limit = safeLimit,
            )
        }
    }

    private fun fetchContinuedPage(
        addonBaseUrl: String,
        config: StremioConfig,
        capabilities: List<StremioCatalogCapability>?,
        cursor: ParsedCursor,
        cleanQuery: String?,
    ): StremioResult<MoviePage> {
        val canSkip =
            when (cursor.mode) {
                CursorMode.BROWSE -> supportsSkipFor(capabilities, cursor.catalogId)
                CursorMode.SEARCH -> supportsSearchSkipFor(capabilities, cursor.catalogId, config)
            }
        if (!canSkip) return StremioResult.Success(EMPTY_TERMINAL_PAGE)
        val url =
            when (cursor.mode) {
                CursorMode.BROWSE -> catalogUrl(addonBaseUrl, cursor.catalogId, skip = cursor.skip)
                CursorMode.SEARCH -> catalogSearchUrl(addonBaseUrl, cursor.catalogId, cleanQuery.orEmpty(), skip = cursor.skip)
            }
        return when (val result = fetchCatalogChunk(addonBaseUrl, url)) {
            is StremioResult.Error ->
                if (result.failure == StremioFailure.Http(HttpURLConnection.HTTP_NOT_FOUND)) {
                    StremioResult.Success(EMPTY_TERMINAL_PAGE)
                } else {
                    result
                }
            is StremioResult.Success ->
                StremioResult.Success(
                    buildPagedChunk(
                        chunk = result.value,
                        catalogId = cursor.catalogId,
                        mode = cursor.mode,
                        currentSkip = cursor.skip,
                        supportsSkip = true,
                        limit = MAX_MOVIES_LIMIT,
                    ),
                )
        }
    }

    private fun fetchFirstSearchPage(
        addonBaseUrl: String,
        config: StremioConfig,
        capabilities: List<StremioCatalogCapability>?,
        primaryCatalogId: String,
        cleanQuery: String,
        limit: Int,
    ): StremioResult<MoviePage> {
        if (capabilities != null) {
            val searchCap = selectSearchCapability(capabilities, primaryCatalogId)
            return if (searchCap == null) {
                fetchClientSideSearchPage(addonBaseUrl, primaryCatalogId, cleanQuery, limit)
            } else {
                val searchResult = fetchCatalogChunk(addonBaseUrl, catalogSearchUrl(addonBaseUrl, searchCap.id, cleanQuery, skip = 0))
                resolveFirstSearchResult(
                    searchResult = searchResult,
                    addonBaseUrl = addonBaseUrl,
                    primaryCatalogId = primaryCatalogId,
                    searchCatalogId = searchCap.id,
                    canSkip = searchCap.supportsSkip && !config.isCinemeta(),
                    cleanQuery = cleanQuery,
                    limit = limit,
                )
            }
        }
        val legacySearchResult = fetchCatalogChunk(addonBaseUrl, catalogSearchUrl(addonBaseUrl, primaryCatalogId, cleanQuery, skip = 0))
        return resolveFirstSearchResult(
            searchResult = legacySearchResult,
            addonBaseUrl = addonBaseUrl,
            primaryCatalogId = primaryCatalogId,
            searchCatalogId = primaryCatalogId,
            canSkip = false,
            cleanQuery = cleanQuery,
            limit = limit,
        )
    }

    private fun resolveFirstSearchResult(
        searchResult: StremioResult<DecodedCatalogChunk>,
        addonBaseUrl: String,
        primaryCatalogId: String,
        searchCatalogId: String,
        canSkip: Boolean,
        cleanQuery: String,
        limit: Int,
    ): StremioResult<MoviePage> =
        when {
            searchResult is StremioResult.Success && searchResult.value.movies.isNotEmpty() ->
                StremioResult.Success(
                    buildPagedChunk(
                        chunk = searchResult.value,
                        catalogId = searchCatalogId,
                        mode = CursorMode.SEARCH,
                        currentSkip = 0,
                        supportsSkip = canSkip,
                        limit = limit,
                    ),
                )
            shouldFallbackFromOptionalEndpoint(searchResult) ->
                fetchClientSideSearchPage(addonBaseUrl, primaryCatalogId, cleanQuery, limit)
            searchResult is StremioResult.Error -> searchResult
            else -> StremioResult.Success(EMPTY_TERMINAL_PAGE)
        }

    private fun fetchClientSideSearchPage(
        addonBaseUrl: String,
        browseCatalogId: String,
        cleanQuery: String,
        limit: Int,
    ): StremioResult<MoviePage> =
        fetchCatalogChunk(addonBaseUrl, catalogUrl(addonBaseUrl, browseCatalogId, skip = 0)).flatMap { chunk ->
            val matched =
                chunk.movies
                    .filter { movie -> matchesSearchQuery(movie, cleanQuery) }
                    .take(limit)
            StremioResult.Success(
                MoviePage(
                    items = matched,
                    totalCount = matched.size,
                    nextCursor = null,
                    hasMore = false,
                ),
            )
        }

    private fun fetchFirstBrowsePage(
        addonBaseUrl: String,
        config: StremioConfig,
        capabilities: List<StremioCatalogCapability>?,
        primaryCatalogId: String,
        filter: MediaFilter,
        limit: Int,
    ): StremioResult<MoviePage> =
        when (filter) {
            MediaFilter.ALL,
            MediaFilter.UNWATCHED,
            -> fetchDirectBrowsePage(addonBaseUrl, capabilities, primaryCatalogId, limit)
            MediaFilter.RECENTLY_ADDED ->
                fetchFilteredOrSortedPage(
                    addonBaseUrl = addonBaseUrl,
                    config = config,
                    capabilities = capabilities,
                    baseCatalogId = primaryCatalogId,
                    preferredCatalogId = StremioConfig.CATALOG_ID_YEAR,
                    fallbackComparator = RECENTLY_ADDED_COMPARATOR,
                    limit = limit,
                )
            MediaFilter.FAVORITES ->
                fetchFilteredOrSortedPage(
                    addonBaseUrl = addonBaseUrl,
                    config = config,
                    capabilities = capabilities,
                    baseCatalogId = primaryCatalogId,
                    preferredCatalogId = StremioConfig.CATALOG_ID_IMDB_RATING,
                    fallbackComparator = FAVORITES_COMPARATOR,
                    limit = limit,
                )
        }

    private fun fetchDirectBrowsePage(
        addonBaseUrl: String,
        capabilities: List<StremioCatalogCapability>?,
        catalogId: String,
        limit: Int,
    ): StremioResult<MoviePage> =
        fetchCatalogChunk(addonBaseUrl, catalogUrl(addonBaseUrl, catalogId, skip = 0)).flatMap { chunk ->
            StremioResult.Success(
                buildPagedChunk(
                    chunk = chunk,
                    catalogId = catalogId,
                    mode = CursorMode.BROWSE,
                    currentSkip = 0,
                    supportsSkip = supportsSkipFor(capabilities, catalogId),
                    limit = limit,
                ),
            )
        }

    private fun fetchFilteredOrSortedPage(
        addonBaseUrl: String,
        config: StremioConfig,
        capabilities: List<StremioCatalogCapability>?,
        baseCatalogId: String,
        preferredCatalogId: String,
        fallbackComparator: Comparator<SourceMovie>,
        limit: Int,
    ): StremioResult<MoviePage> {
        if (baseCatalogId.equals(preferredCatalogId, ignoreCase = true)) {
            return fetchDirectBrowsePage(addonBaseUrl, capabilities, baseCatalogId, limit)
        }
        if (shouldTryAlternateCatalog(config, preferredCatalogId)) {
            val preferredResult = fetchCatalogChunk(addonBaseUrl, catalogUrl(addonBaseUrl, preferredCatalogId, skip = 0))
            if (preferredResult is StremioResult.Success && preferredResult.value.movies.isNotEmpty()) {
                return StremioResult.Success(
                    buildPagedChunk(
                        chunk = preferredResult.value,
                        catalogId = preferredCatalogId,
                        mode = CursorMode.BROWSE,
                        currentSkip = 0,
                        supportsSkip = supportsSkipFor(capabilities, preferredCatalogId),
                        limit = limit,
                    ),
                )
            }
            if (!shouldFallbackFromOptionalEndpoint(preferredResult)) {
                return when (preferredResult) {
                    is StremioResult.Error -> preferredResult
                    is StremioResult.Success -> StremioResult.Success(EMPTY_TERMINAL_PAGE)
                }
            }
        }
        return fetchCatalogChunk(addonBaseUrl, catalogUrl(addonBaseUrl, baseCatalogId, skip = 0)).flatMap { chunk ->
            val sorted = chunk.movies.sortedWith(fallbackComparator).take(limit)
            StremioResult.Success(
                MoviePage(
                    items = sorted,
                    totalCount = sorted.size,
                    nextCursor = null,
                    hasMore = false,
                ),
            )
        }
    }

    private fun buildPagedChunk(
        chunk: DecodedCatalogChunk,
        catalogId: String,
        mode: CursorMode,
        currentSkip: Int,
        supportsSkip: Boolean,
        limit: Int,
    ): MoviePage {
        val items = chunk.movies.take(if (supportsSkip) MAX_MOVIES_LIMIT else limit)
        val advance = minOf(chunk.rawMetasCount, MAX_MOVIES_LIMIT)
        val nextSkipLong = currentSkip.toLong() + advance.toLong()
        val hasMore = supportsSkip && advance > 0 && nextSkipLong <= Int.MAX_VALUE.toLong()
        val nextCursor =
            if (hasMore) {
                encodeCursor(catalogId = catalogId, mode = mode, skip = nextSkipLong.toInt())
            } else {
                null
            }
        return MoviePage(
            items = items,
            totalCount = null,
            nextCursor = nextCursor,
            hasMore = hasMore,
        )
    }

    private fun resolveEffectiveCapabilities(config: StremioConfig): List<StremioCatalogCapability>? =
        when {
            config.catalogCapabilities.isNotEmpty() -> config.catalogCapabilities
            config.isCinemeta() -> StremioConfig.DEFAULT_CINEMETA_CAPABILITIES
            else -> null
        }

    private fun selectSearchCapability(
        capabilities: List<StremioCatalogCapability>,
        primaryCatalogId: String,
    ): StremioCatalogCapability? =
        capabilities.firstOrNull { it.id.equals(primaryCatalogId, ignoreCase = true) && it.supportsSearch }
            ?: capabilities.firstOrNull { it.supportsSearch }

    private fun supportsSkipFor(
        capabilities: List<StremioCatalogCapability>?,
        catalogId: String,
    ): Boolean =
        capabilities
            ?.firstOrNull { it.id.equals(catalogId, ignoreCase = true) }
            ?.supportsSkip == true

    private fun supportsSearchSkipFor(
        capabilities: List<StremioCatalogCapability>?,
        catalogId: String,
        config: StremioConfig,
    ): Boolean = !config.isCinemeta() && supportsSkipFor(capabilities, catalogId)

    private fun shouldTryAlternateCatalog(
        config: StremioConfig,
        alternateCatalogId: String,
    ): Boolean {
        val advertised = config.availableMovieCatalogIds
        return when {
            advertised.isNotEmpty() -> advertised.any { it.equals(alternateCatalogId, ignoreCase = true) }
            config.catalogCapabilities.isNotEmpty() ->
                config.catalogCapabilities.any { !it.searchOnly && it.id.equals(alternateCatalogId, ignoreCase = true) }
            else -> config.isCinemeta()
        }
    }

    private fun shouldFallbackFromOptionalEndpoint(result: StremioResult<DecodedCatalogChunk>): Boolean =
        when (result) {
            is StremioResult.Success -> result.value.movies.isEmpty()
            is StremioResult.Error -> result.failure == StremioFailure.Http(HttpURLConnection.HTTP_NOT_FOUND)
        }

    private fun fetchCatalogChunk(
        addonBaseUrl: String,
        url: String,
    ): StremioResult<DecodedCatalogChunk> =
        executeGet(url).flatMap { fetched ->
            decodeCatalogChunk(addonBaseUrl, fetched.body)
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
        val movieCatalogs =
            dto.catalogs
                .orEmpty()
                .filter { it.type.equals(STREMIO_MOVIE_TYPE, ignoreCase = true) }
        val movieCatalogIds =
            movieCatalogs
                .filterNot(StremioCatalogDescriptorDto::hasRequiredExtra)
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
                catalogCapabilities = extractCatalogCapabilities(movieCatalogs),
            ),
        )
    }

    private fun extractCatalogCapabilities(movieCatalogs: List<StremioCatalogDescriptorDto>): List<StremioCatalogCapability> {
        val merged = LinkedHashMap<String, StremioCatalogCapability>()
        for (catalog in movieCatalogs) {
            val catalogId = catalog.id?.trim()?.takeIf(::isValidCatalogId) ?: continue
            val searchOnly = catalog.hasRequiredExtra()
            if (searchOnly && !catalog.supportsSearch()) continue
            val capability =
                StremioCatalogCapability(
                    id = catalogId,
                    supportsSkip = catalog.supportsSkip(),
                    supportsSearch = catalog.supportsSearch(),
                    searchOnly = searchOnly,
                )
            val existing = merged[catalogId]
            merged[catalogId] =
                if (existing == null) {
                    capability
                } else {
                    existing.copy(
                        supportsSkip = existing.supportsSkip || capability.supportsSkip,
                        supportsSearch = existing.supportsSearch || capability.supportsSearch,
                        searchOnly = existing.searchOnly && capability.searchOnly,
                    )
                }
        }
        return merged.values.toList()
    }

    private fun decodeCatalogChunk(
        addonBaseUrl: String,
        body: String,
    ): StremioResult<DecodedCatalogChunk> {
        val dto =
            decodeJsonOrNull<StremioCatalogResponseDto>(body)
                ?: return StremioResult.Error(StremioFailure.InvalidResponse)
        val metas = dto.metas ?: return StremioResult.Error(StremioFailure.InvalidResponse)
        val movies =
            metas
                .mapNotNull { meta -> meta.toSourceMovie(addonBaseUrl) }
                .distinctBy { it.id }
        return StremioResult.Success(DecodedCatalogChunk(movies = movies, rawMetasCount = metas.size))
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
        skip: Int = 0,
    ): String =
        if (skip > 0) {
            "$addonBaseUrl/catalog/$STREMIO_MOVIE_TYPE/${urlEncode(catalogId)}/skip=$skip.json"
        } else {
            "$addonBaseUrl/catalog/$STREMIO_MOVIE_TYPE/${urlEncode(catalogId)}.json"
        }

    private fun catalogSearchUrl(
        addonBaseUrl: String,
        catalogId: String,
        query: String,
        skip: Int = 0,
    ): String =
        if (skip > 0) {
            "$addonBaseUrl/catalog/$STREMIO_MOVIE_TYPE/${urlEncode(catalogId)}/search=${urlEncode(query)}&skip=$skip.json"
        } else {
            "$addonBaseUrl/catalog/$STREMIO_MOVIE_TYPE/${urlEncode(catalogId)}/search=${urlEncode(query)}.json"
        }

    private fun encodeCursor(
        catalogId: String,
        mode: CursorMode,
        skip: Int,
    ): String = "$CURSOR_VERSION$CURSOR_DELIMITER${urlEncode(catalogId)}$CURSOR_DELIMITER${mode.wireValue}$CURSOR_DELIMITER$skip"

    private fun decodeCursor(raw: String): ParsedCursor? {
        val parts = raw.split(CURSOR_DELIMITER)
        if (parts.size != CURSOR_PARTS_COUNT || parts[0] != CURSOR_VERSION) return null
        val catalogId = decodeCatalogIdSegment(parts[1])
        val mode = CursorMode.fromWireValue(parts[2])
        val skip = parts[3].toIntOrNull()?.takeIf { it > 0 }
        return if (catalogId != null && mode != null && skip != null) {
            ParsedCursor(catalogId = catalogId, mode = mode, skip = skip)
        } else {
            null
        }
    }

    private fun decodeCatalogIdSegment(encoded: String): String? {
        val decoded =
            try {
                URLDecoder.decode(encoded.replace("+", "%2B"), Charsets.UTF_8.name())
            } catch (_: IllegalArgumentException) {
                return null
            }
        return decoded.takeIf(::isValidCatalogId)
    }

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

    private data class DecodedCatalogChunk(
        val movies: List<SourceMovie>,
        val rawMetasCount: Int,
    )

    private data class ParsedCursor(
        val catalogId: String,
        val mode: CursorMode,
        val skip: Int,
    )

    private enum class CursorMode(
        val wireValue: String,
    ) {
        BROWSE(CURSOR_MODE_BROWSE),
        SEARCH(CURSOR_MODE_SEARCH),
        ;

        companion object {
            fun fromWireValue(value: String): CursorMode? = entries.firstOrNull { it.wireValue == value }
        }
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
        private const val CURSOR_VERSION = "v1"
        private const val CURSOR_DELIMITER = "|"
        private const val CURSOR_MODE_BROWSE = "browse"
        private const val CURSOR_MODE_SEARCH = "search"
        private const val CURSOR_PARTS_COUNT = 4
        private val EMPTY_TERMINAL_PAGE =
            MoviePage(items = emptyList(), totalCount = null, nextCursor = null, hasMore = false)
    }
}
