// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.localmedia

import android.content.Context
import android.util.Log
import com.tinkernorth.trivia.core.localmedia.LocalMediaConfig
import com.tinkernorth.trivia.core.localmedia.WebDavBasicAuth
import com.tinkernorth.trivia.core.localmedia.WebDavClient
import com.tinkernorth.trivia.core.localmedia.WebDavFailure
import com.tinkernorth.trivia.core.localmedia.WebDavProbeInfo
import com.tinkernorth.trivia.core.localmedia.WebDavResult
import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.splitUriReference
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.MoviePage
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.di.IoDispatcher
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tier 1 Movie Night source provider for on-device storage, mounted USB drives, and WebDAV NAS
 * folders.
 *
 * Registers WebDAV HTTP Basic Auth headers on [RemoteArtworkLoader] so authenticated sibling
 * posters, fanart, and remote video thumbnails load seamlessly, and clears them on disconnect or
 * folder switch.
 */
@Singleton
class LocalMediaRepository internal constructor(
    private val store: LocalMediaStore,
    private val deviceVideoScanner: DeviceVideoScannerGateway,
    private val webDavClient: WebDavClient,
    private val launcher: LocalMediaLauncher,
    private val artworkLoader: RemoteArtworkLoader,
    appScope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val subfolderScanTimeoutMs: Long = MAX_SUBFOLDER_SCAN_MS,
) : MediaSourceProvider {
    @Inject
    constructor(
        store: LocalMediaStore,
        deviceVideoScanner: DeviceVideoScannerGateway,
        webDavClient: WebDavClient,
        launcher: LocalMediaLauncher,
        artworkLoader: RemoteArtworkLoader,
        appScope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(
        store = store,
        deviceVideoScanner = deviceVideoScanner,
        webDavClient = webDavClient,
        launcher = launcher,
        artworkLoader = artworkLoader,
        appScope = appScope,
        io = io,
        clockMs = System::currentTimeMillis,
        subfolderScanTimeoutMs = MAX_SUBFOLDER_SCAN_MS,
    )

    override val kind: MediaSourceKind = MediaSourceKind.LOCAL_MEDIA

    val connectionState: StateFlow<LocalMediaConnectionState> = store.state

    private val mutableConnectionSummary = MutableStateFlow(summaryFor(store.state.value))
    override val connectionSummary: StateFlow<SourceSummary> = mutableConnectionSummary.asStateFlow()

    private val artworkHeaderLock = Any()
    private var registeredWebDavPrefix: String? = null

    private val cacheLock = Any()
    private var cachedCatalog: CachedLocalCatalog? = null
    private var cacheGeneration = 0L
    private var lastObservedConfig: LocalMediaConfig = store.state.value.config
    private val scanMutex = Mutex()

    init {
        val current = store.state.value
        if (current.enabled) {
            syncArtworkHeaders(previousUrl = null, config = current.config)
        }
        store.state
            .onEach { state ->
                synchronized(cacheLock) {
                    val configChanged = lastObservedConfig != state.config
                    lastObservedConfig = state.config
                    if (!state.isConnected || configChanged) {
                        cacheGeneration++
                        cachedCatalog = null
                    }
                }
                mutableConnectionSummary.value = summaryFor(state)
            }.launchIn(appScope)
    }

    /** One-click enable for internal storage and mounted USB movie scanning. */
    fun enableDeviceLibrary() {
        store.enableDeviceLibrary()
        invalidateCache()
        mutableConnectionSummary.value = summaryFor(store.state.value)
        syncArtworkHeaders(previousUrl = null, config = store.state.value.config)
    }

    /** Validates connectivity and credentials for a WebDAV folder without persisting state. */
    suspend fun probeWebDav(
        url: String,
        username: String = "",
        password: String = "",
    ): WebDavResult<WebDavProbeInfo> =
        withContext(io) {
            webDavClient.probeFolder(url = url, username = username, password = password)
        }

    /**
     * Probes the WebDAV folder at [url], persists the connection on success, and registers
     * HTTP Basic Auth headers on [RemoteArtworkLoader] when credentials are configured.
     */
    suspend fun connectWebDav(
        url: String,
        username: String = "",
        password: String = "",
        label: String? = null,
    ): WebDavResult<LocalMediaConfig> {
        val probeResult =
            withContext(io) {
                webDavClient.probeFolder(url = url, username = username, password = password)
            }
        return when (probeResult) {
            is WebDavResult.Error -> probeResult
            is WebDavResult.Success -> {
                val previousUrl = store.state.value.config.webDavUrl
                val updated =
                    store.saveWebDav(
                        normalizedUrl = probeResult.value.normalizedUrl,
                        username = username,
                        password = password,
                        label = label?.trim()?.takeIf { it.isNotEmpty() } ?: probeResult.value.label,
                    )
                invalidateCache()
                syncArtworkHeaders(previousUrl = previousUrl, config = updated)
                mutableConnectionSummary.value = summaryFor(store.state.value)
                WebDavResult.Success(updated)
            }
        }
    }

    /** Returns external video player apps currently installed on this TV. */
    fun installedExternalPlayers(context: Context): List<LocalPlayerTarget> = launcher.installedExternalPlayers(context)

    override fun invalidateCache() {
        synchronized(cacheLock) {
            cacheGeneration++
            cachedCatalog = null
        }
    }

    override suspend fun loadMovies(
        filter: MediaFilter,
        searchQuery: String?,
    ): Result<List<SourceMovie>> =
        loadMoviesPage(
            filter = filter,
            searchQuery = searchQuery,
            cursor = null,
            pageSize = Int.MAX_VALUE,
        ).map(MoviePage::items)

    override suspend fun loadMoviesPage(
        filter: MediaFilter,
        searchQuery: String?,
        cursor: String?,
        pageSize: Int,
        forceRefresh: Boolean,
    ): Result<MoviePage> {
        val current = store.state.value
        if (!current.isConnected) {
            return Result.failure(IllegalStateException(ERROR_NOT_ENABLED))
        }
        val offset = parseCursorOffset(cursor) ?: return Result.success(EMPTY_TERMINAL_PAGE)
        if (filter == MediaFilter.FAVORITES) {
            return Result.success(EMPTY_FAVORITES_PAGE)
        }
        val safePageSize = pageSize.coerceAtLeast(1)
        val entriesResult =
            withContext(io) {
                loadOrScanCatalog(
                    config = current.config,
                    checkTtl = cursor == null,
                    bypassCache = forceRefresh && cursor == null,
                )
            }
        return entriesResult.map { entries ->
            val fullList = mergeAndFilter(entries, filter, searchQuery)
            slicePage(fullList = fullList, offset = offset, pageSize = safePageSize)
        }
    }

    override fun launchMovie(
        context: Context,
        movie: SourceMovie,
        remoteAutoPlay: Boolean,
    ): SourceLaunchResult =
        launcher.launchMovie(
            context = context,
            movie = movie,
            authHeader = authHeaderForPlaybackUri(movie.externalPlaybackUri),
        )

    /** Launches [movie] with an explicit [LocalPlayerTarget], overriding the saved preference. */
    fun launchMovieWithTarget(
        context: Context,
        movie: SourceMovie,
        target: LocalPlayerTarget,
    ): SourceLaunchResult =
        launcher.launchMovie(
            context = context,
            movie = movie,
            authHeader = authHeaderForPlaybackUri(movie.externalPlaybackUri),
            explicitTarget = target,
        )

    override fun disconnect() {
        val currentWebDavUrl = store.state.value.config.webDavUrl
        synchronized(artworkHeaderLock) {
            registeredWebDavPrefix?.let(artworkLoader::clearUrlHeaders)
            if (currentWebDavUrl != null && currentWebDavUrl != registeredWebDavPrefix) {
                artworkLoader.clearUrlHeaders(currentWebDavUrl)
            }
            registeredWebDavPrefix = null
        }
        invalidateCache()
        store.disconnect()
        mutableConnectionSummary.value = summaryFor(store.state.value)
    }

    private suspend fun loadOrScanCatalog(
        config: LocalMediaConfig,
        checkTtl: Boolean,
        bypassCache: Boolean,
    ): Result<List<TimestampedMovie>> {
        validCachedEntries(config, checkTtl = checkTtl, bypassCache = bypassCache)?.let {
            return Result.success(it)
        }
        return scanMutex.withLock {
            validCachedEntries(config, checkTtl = checkTtl, bypassCache = bypassCache)?.let {
                return@withLock Result.success(it)
            }
            scanAndCacheCatalog(config)
        }
    }

    private fun validCachedEntries(
        config: LocalMediaConfig,
        checkTtl: Boolean,
        bypassCache: Boolean,
    ): List<TimestampedMovie>? {
        if (bypassCache) return null
        val snapshot = synchronized(cacheLock) { cachedCatalog } ?: return null
        val ageMs = clockMs() - snapshot.scannedAtMs
        val permissionChanged = snapshot.hadStoragePermission != deviceVideoScanner.hasStoragePermission()
        val expired = checkTtl && (ageMs < 0L || ageMs >= CACHE_TTL_MS)
        return if (snapshot.configSnapshot == config && !permissionChanged && !expired) {
            snapshot.entries
        } else {
            null
        }
    }

    private suspend fun scanAndCacheCatalog(config: LocalMediaConfig): Result<List<TimestampedMovie>> {
        val expectedGeneration = synchronized(cacheLock) { cacheGeneration }
        val hasPermission = deviceVideoScanner.hasStoragePermission()
        if (config.deviceScanEnabled && !config.hasWebDav() && !hasPermission) {
            return Result.failure(
                SourceLoadException(
                    ERROR_STORAGE_PERMISSION_REQUIRED,
                    SourceLoadFailureReason.StoragePermissionRequired,
                ),
            )
        }
        val deviceEntries =
            if (config.deviceScanEnabled && hasPermission) {
                deviceVideoScanner.scanVideos().map { TimestampedMovie(it.movie, it.dateAddedEpochMs) }
            } else {
                emptyList()
            }
        val webDavOutcome =
            if (config.hasWebDav()) {
                loadWebDavEntries(config)
            } else {
                WebDavScanOutcome(entries = emptyList(), failure = null)
            }
        val webDavError = webDavOutcome.failure
        if (webDavError != null && deviceEntries.isEmpty()) {
            return Result.failure(exceptionForFailure(webDavError))
        }
        val combined = deviceEntries + webDavOutcome.entries
        if (webDavError == null && !webDavOutcome.partial) {
            cacheIfCurrent(
                snapshot =
                    CachedLocalCatalog(
                        configSnapshot = config,
                        entries = combined,
                        hadStoragePermission = hasPermission,
                        scannedAtMs = clockMs(),
                    ),
                expectedGeneration = expectedGeneration,
            )
        } else if (webDavError != null) {
            Log.w(TAG, "WebDAV folder load failed ($webDavError); returning local device videos")
        }
        return Result.success(combined)
    }

    private fun cacheIfCurrent(
        snapshot: CachedLocalCatalog,
        expectedGeneration: Long,
    ) {
        synchronized(cacheLock) {
            val current = store.state.value
            if (cacheGeneration == expectedGeneration && current.isConnected && current.config == snapshot.configSnapshot) {
                cachedCatalog = snapshot
            }
        }
    }

    private suspend fun loadWebDavEntries(config: LocalMediaConfig): WebDavScanOutcome {
        val listingResult = webDavClient.fetchFolderListing(config)
        val listing =
            when (listingResult) {
                is WebDavResult.Error -> return WebDavScanOutcome(entries = emptyList(), failure = listingResult.failure)
                is WebDavResult.Success -> listingResult.value
            }
        if (listing.movies.isNotEmpty() || listing.childCollectionUrls.isEmpty()) {
            return WebDavScanOutcome(
                entries = listing.movies.map { TimestampedMovie(it.movie, it.lastModifiedEpochMs) },
                failure = null,
            )
        }
        return probeWebDavSubfolders(config, listing.childCollectionUrls)
    }

    private suspend fun probeWebDavSubfolders(
        config: LocalMediaConfig,
        childCollectionUrls: List<String>,
    ): WebDavScanOutcome {
        val targets = childCollectionUrls.take(MAX_SUBFOLDER_PROBES)
        val serverIdentifier = config.webDavUrl?.trim().orEmpty()
        val semaphore = Semaphore(SUBFOLDER_PROBE_CONCURRENCY)
        val probeState = SubfolderProbeState()
        val deadlineNanos = System.nanoTime() + subfolderScanTimeoutMs.coerceAtLeast(1L) * NANOS_PER_MS
        val completed =
            withTimeoutOrNull(subfolderScanTimeoutMs) {
                coroutineScope {
                    targets
                        .map { childUrl ->
                            async {
                                if (probeState.hasFatalFailure()) return@async
                                semaphore.withPermit {
                                    probeSingleWebDavSubfolder(
                                        config = config,
                                        serverIdentifier = serverIdentifier,
                                        childUrl = childUrl,
                                        deadlineNanos = deadlineNanos,
                                        probeState = probeState,
                                    )
                                }
                            }
                        }.awaitAll()
                }
            }
        return probeState.toOutcome(timedOut = completed == null)
    }

    private fun probeSingleWebDavSubfolder(
        config: LocalMediaConfig,
        serverIdentifier: String,
        childUrl: String,
        deadlineNanos: Long,
        probeState: SubfolderProbeState,
    ) {
        if (probeState.hasFatalFailure()) return
        val remainingMs = (deadlineNanos - System.nanoTime()) / NANOS_PER_MS
        if (remainingMs <= 0L) {
            probeState.recordDeadlineSkipped()
            return
        }
        val socketBudgetMs = minOf(remainingMs, MAX_SUBFOLDER_SOCKET_TIMEOUT_MS).toInt()
        val allowAuth =
            serverIdentifier.isNotEmpty() &&
                webDavClient.isAuthCompatible(originalUrl = serverIdentifier, targetUrl = childUrl)
        when (
            val childResult =
                webDavClient.fetchMoviesInFolder(
                    folderUrl = childUrl,
                    username = if (allowAuth) config.webDavUsername else "",
                    password = if (allowAuth) config.webDavPassword else "",
                    serverIdentifier = serverIdentifier,
                    connectTimeoutOverrideMs = socketBudgetMs,
                    readTimeoutOverrideMs = socketBudgetMs,
                )
        ) {
            is WebDavResult.Success ->
                probeState.recordSuccess(
                    childResult.value.map { TimestampedMovie(it.movie, it.lastModifiedEpochMs) },
                )
            is WebDavResult.Error -> probeState.recordFailure(childResult.failure)
        }
    }

    private fun parseCursorOffset(cursor: String?): Int? {
        if (cursor == null) return 0
        if (cursor.isEmpty() || !cursor.all { it in '0'..'9' }) return null
        return cursor.toIntOrNull()
    }

    private fun slicePage(
        fullList: List<SourceMovie>,
        offset: Int,
        pageSize: Int,
    ): MoviePage {
        if (offset >= fullList.size) {
            return MoviePage(
                items = emptyList(),
                totalCount = fullList.size,
                nextCursor = null,
                hasMore = false,
            )
        }
        val endExclusive = minOf(offset.toLong() + pageSize.toLong(), fullList.size.toLong()).toInt()
        val slice = fullList.subList(offset, endExclusive).toList()
        val nextOffset = offset + slice.size
        val hasMore = nextOffset < fullList.size
        return MoviePage(
            items = slice,
            totalCount = fullList.size,
            nextCursor = if (hasMore) nextOffset.toString() else null,
            hasMore = hasMore,
        )
    }

    private fun mergeAndFilter(
        entries: List<TimestampedMovie>,
        filter: MediaFilter,
        searchQuery: String?,
    ): List<SourceMovie> {
        val cleanQuery = searchQuery?.trim()?.takeIf { it.isNotEmpty() }
        val unique = entries.distinctBy { it.movie.id }
        val queried =
            if (cleanQuery == null) {
                unique
            } else {
                unique.filter { item ->
                    item.movie.name.contains(cleanQuery, ignoreCase = true) ||
                        item.movie.year
                            ?.toString()
                            ?.contains(cleanQuery) == true
                }
            }
        val filtered =
            when (filter) {
                MediaFilter.UNWATCHED -> queried.filter { !it.movie.played }
                MediaFilter.ALL,
                MediaFilter.RECENTLY_ADDED,
                MediaFilter.FAVORITES,
                -> queried
            }
        val sorted =
            when (filter) {
                MediaFilter.RECENTLY_ADDED ->
                    filtered.sortedWith(
                        compareByDescending<TimestampedMovie> { it.timestampEpochMs }
                            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.movie.name }
                            .thenBy { it.movie.id },
                    )
                MediaFilter.ALL,
                MediaFilter.UNWATCHED,
                MediaFilter.FAVORITES,
                ->
                    filtered.sortedWith(
                        compareBy(String.CASE_INSENSITIVE_ORDER) { item: TimestampedMovie -> item.movie.name }
                            .thenBy { it.movie.id },
                    )
            }
        return sorted.map(TimestampedMovie::movie)
    }

    private fun authHeaderForPlaybackUri(uri: String?): String? {
        val cleanUri = uri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val config = store.state.value.config
        val prefix = config.webDavUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!uriMatchesPrefix(cleanUri, prefix)) return null
        return WebDavBasicAuth.encodeHeaderOrNull(config.webDavUsername, config.webDavPassword)
    }

    private fun syncArtworkHeaders(
        previousUrl: String?,
        config: LocalMediaConfig,
    ) {
        synchronized(artworkHeaderLock) {
            val oldPrefix = registeredWebDavPrefix ?: previousUrl
            val newPrefix = config.webDavUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (oldPrefix != null && oldPrefix != newPrefix) {
                artworkLoader.clearUrlHeaders(oldPrefix)
            }
            if (newPrefix == null) {
                registeredWebDavPrefix = null
                return
            }
            val headers = WebDavBasicAuth.headersFor(config.webDavUsername, config.webDavPassword)
            if (headers.isNotEmpty()) {
                artworkLoader.registerUrlHeaders(newPrefix, headers)
                registeredWebDavPrefix = newPrefix
            } else {
                artworkLoader.clearUrlHeaders(newPrefix)
                registeredWebDavPrefix = null
            }
        }
    }

    private data class TimestampedMovie(
        val movie: SourceMovie,
        val timestampEpochMs: Long,
    )

    private data class CachedLocalCatalog(
        val configSnapshot: LocalMediaConfig,
        val entries: List<TimestampedMovie>,
        val hadStoragePermission: Boolean,
        val scannedAtMs: Long,
    )

    private data class WebDavScanOutcome(
        val entries: List<TimestampedMovie>,
        val failure: WebDavFailure?,
        val partial: Boolean = false,
    )

    private class SubfolderProbeState {
        private val lock = Any()
        private val discovered = mutableListOf<TimestampedMovie>()
        private var succeededCount = 0
        private var failedCount = 0
        private var skippedDueToDeadline = false
        private var fatalFailure: WebDavFailure? = null
        private var firstFailure: WebDavFailure? = null

        fun hasFatalFailure(): Boolean = synchronized(lock) { fatalFailure != null }

        fun recordSuccess(items: List<TimestampedMovie>) {
            synchronized(lock) {
                succeededCount++
                discovered.addAll(items)
            }
        }

        fun recordFailure(failure: WebDavFailure) {
            synchronized(lock) {
                failedCount++
                if (firstFailure == null) firstFailure = failure
                if (fatalFailure == null && isFatalSubfolderFailure(failure)) {
                    fatalFailure = failure
                }
            }
        }

        fun recordDeadlineSkipped() {
            synchronized(lock) {
                skippedDueToDeadline = true
            }
        }

        fun toOutcome(timedOut: Boolean): WebDavScanOutcome =
            synchronized(lock) {
                val fatal = fatalFailure
                when {
                    fatal != null -> WebDavScanOutcome(entries = emptyList(), failure = fatal)
                    succeededCount == 0 && firstFailure != null ->
                        WebDavScanOutcome(entries = emptyList(), failure = firstFailure)
                    succeededCount == 0 && (timedOut || skippedDueToDeadline) ->
                        WebDavScanOutcome(entries = emptyList(), failure = WebDavFailure.Timeout)
                    else ->
                        WebDavScanOutcome(
                            entries = discovered.toList(),
                            failure = null,
                            partial = timedOut || skippedDueToDeadline || failedCount > 0,
                        )
                }
            }

        private fun isFatalSubfolderFailure(failure: WebDavFailure): Boolean =
            failure == WebDavFailure.Unauthorized || failure == WebDavFailure.LocalNetworkRequired
    }

    private companion object {
        const val TAG = "LocalMediaRepository"
        const val ERROR_NOT_ENABLED = "Local storage and WebDAV source is not enabled"
        const val ERROR_STORAGE_PERMISSION_REQUIRED = "Storage access is required to scan local and USB videos"
        const val CACHE_TTL_MS = 5 * 60 * 1_000L
        const val MAX_SUBFOLDER_PROBES = 50
        const val SUBFOLDER_PROBE_CONCURRENCY = 4
        const val MAX_SUBFOLDER_SCAN_MS = 8_000L
        const val MAX_SUBFOLDER_SOCKET_TIMEOUT_MS = 3_500L
        const val NANOS_PER_MS = 1_000_000L
        val EMPTY_TERMINAL_PAGE =
            MoviePage(items = emptyList(), totalCount = null, nextCursor = null, hasMore = false)
        val EMPTY_FAVORITES_PAGE =
            MoviePage(items = emptyList(), totalCount = 0, nextCursor = null, hasMore = false)
    }
}

private fun summaryFor(state: LocalMediaConnectionState): SourceSummary {
    if (!state.isConnected) {
        return SourceSummary(
            kind = MediaSourceKind.LOCAL_MEDIA,
            connected = false,
            active = false,
            subtitle = null,
            serverName = null,
        )
    }
    val webDavLabel = state.config.resolvedWebDavLabel()
    val serverName =
        when {
            state.config.deviceScanEnabled && webDavLabel != null -> "Local & NAS"
            webDavLabel != null -> webDavLabel
            else -> "Device & USB"
        }
    val subtitle =
        when {
            webDavLabel != null -> webDavLabel
            else -> "USB & Device"
        }
    return SourceSummary(
        kind = MediaSourceKind.LOCAL_MEDIA,
        connected = true,
        active = false,
        subtitle = subtitle,
        serverName = serverName,
    )
}

private fun uriMatchesPrefix(
    uri: String,
    prefix: String,
): Boolean {
    val normalizedUri = normalizeOriginForPrefixMatch(uri) ?: return false
    val normalizedPrefix = normalizeOriginForPrefixMatch(prefix) ?: return false
    if (!normalizedUri.startsWith(normalizedPrefix)) return false
    return normalizedPrefix.endsWith('/') ||
        normalizedUri.length == normalizedPrefix.length ||
        normalizedUri[normalizedPrefix.length] in PREFIX_BOUNDARIES
}

private fun normalizeOriginForPrefixMatch(rawUrl: String): String? {
    val parts = splitUriReference(rawUrl)
    val scheme = parts.scheme?.lowercase(Locale.US)
    val isHttpScheme = scheme == HTTP_SCHEME || scheme == HTTPS_SCHEME
    val authority = parts.authority
    val host = authority?.let(::hostOf)?.lowercase(Locale.US)?.removeSuffix(".")
    if (!isHttpScheme || authority == null || '@' in authority || host.isNullOrEmpty()) return null
    val explicitPort = extractPortForMatch(authority) ?: return null
    val defaultPort = if (scheme == HTTPS_SCHEME) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
    val effectivePort = if (explicitPort == NO_PORT || explicitPort == defaultPort) NO_PORT else explicitPort
    val formattedHost = if (':' in host) "[$host]" else host
    val normalizedAuthority = if (effectivePort == NO_PORT) formattedHost else "$formattedHost:$effectivePort"
    val path = parts.path.ifEmpty { "/" }
    val querySuffix = parts.query?.let { "?$it" }.orEmpty()
    return "$scheme://$normalizedAuthority$path$querySuffix"
}

private fun extractPortForMatch(authority: String): Int? {
    val afterHost = if (authority.startsWith('[')) authority.substringAfter(']') else authority
    if (':' !in afterHost) return NO_PORT
    val rawPort = afterHost.substringAfter(':')
    if (rawPort.isEmpty()) return NO_PORT
    return rawPort.toIntOrNull()?.takeIf { it in MIN_PORT..MAX_PORT }
}

private fun exceptionForFailure(failure: WebDavFailure): SourceLoadException =
    SourceLoadException(
        message = messageForFailure(failure),
        reason = failureReasonFor(failure),
    )

private fun failureReasonFor(failure: WebDavFailure): SourceLoadFailureReason =
    when (failure) {
        WebDavFailure.LocalNetworkRequired -> SourceLoadFailureReason.LocalNetworkRequired
        WebDavFailure.Unauthorized -> SourceLoadFailureReason.Unauthorized
        WebDavFailure.InvalidUrl,
        WebDavFailure.NotFound,
        is WebDavFailure.Http,
        is WebDavFailure.Unreachable,
        WebDavFailure.InvalidResponse,
        WebDavFailure.Timeout,
        -> SourceLoadFailureReason.Other
    }

private fun messageForFailure(failure: WebDavFailure): String =
    when (failure) {
        WebDavFailure.InvalidUrl -> "Invalid WebDAV folder address"
        WebDavFailure.LocalNetworkRequired -> "Local network access is required"
        WebDavFailure.Unauthorized -> "WebDAV username or password was rejected"
        WebDavFailure.NotFound -> "WebDAV folder was not found"
        is WebDavFailure.Http -> "WebDAV server returned HTTP ${failure.code}"
        is WebDavFailure.Unreachable -> failure.detail.ifBlank { "Unable to reach WebDAV server" }
        WebDavFailure.InvalidResponse -> "Unexpected response from WebDAV server"
        WebDavFailure.Timeout -> "Connection to WebDAV server timed out"
    }

private val PREFIX_BOUNDARIES = setOf('/', '?', '#')
private const val HTTP_SCHEME = "http"
private const val HTTPS_SCHEME = "https"
private const val DEFAULT_HTTP_PORT = 80
private const val DEFAULT_HTTPS_PORT = 443
private const val NO_PORT = -1
private const val MIN_PORT = 1
private const val MAX_PORT = 65_535
