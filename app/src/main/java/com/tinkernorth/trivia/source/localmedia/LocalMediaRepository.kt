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
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.di.IoDispatcher
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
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
class LocalMediaRepository
    @Inject
    constructor(
        private val store: LocalMediaStore,
        private val deviceVideoScanner: DeviceVideoScannerGateway,
        private val webDavClient: WebDavClient,
        private val launcher: LocalMediaLauncher,
        private val artworkLoader: RemoteArtworkLoader,
        appScope: CoroutineScope,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) : MediaSourceProvider {
        override val kind: MediaSourceKind = MediaSourceKind.LOCAL_MEDIA

        val connectionState: StateFlow<LocalMediaConnectionState> = store.state

        private val mutableConnectionSummary = MutableStateFlow(summaryFor(store.state.value))
        override val connectionSummary: StateFlow<SourceSummary> = mutableConnectionSummary.asStateFlow()

        private val artworkHeaderLock = Any()
        private var registeredWebDavPrefix: String? = null

        init {
            val current = store.state.value
            if (current.enabled) {
                syncArtworkHeaders(previousUrl = null, config = current.config)
            }
            store.state
                .onEach { state -> mutableConnectionSummary.value = summaryFor(state) }
                .launchIn(appScope)
        }

        /** One-click enable for internal storage and mounted USB movie scanning. */
        fun enableDeviceLibrary() {
            store.enableDeviceLibrary()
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
                    syncArtworkHeaders(previousUrl = previousUrl, config = updated)
                    mutableConnectionSummary.value = summaryFor(store.state.value)
                    WebDavResult.Success(updated)
                }
            }
        }

        /** Returns external video player apps currently installed on this TV. */
        fun installedExternalPlayers(context: Context): List<LocalPlayerTarget> = launcher.installedExternalPlayers(context)

        override suspend fun loadMovies(
            filter: MediaFilter,
            searchQuery: String?,
        ): Result<List<SourceMovie>> {
            val current = store.state.value
            if (!current.isConnected) {
                return Result.failure(IllegalStateException(ERROR_NOT_ENABLED))
            }
            return withContext(io) {
                loadMergedMovies(
                    config = current.config,
                    filter = filter,
                    searchQuery = searchQuery,
                )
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
            store.disconnect()
            mutableConnectionSummary.value = summaryFor(store.state.value)
        }

        private fun loadMergedMovies(
            config: LocalMediaConfig,
            filter: MediaFilter,
            searchQuery: String?,
        ): Result<List<SourceMovie>> {
            if (config.deviceScanEnabled && !config.hasWebDav() && !deviceVideoScanner.hasStoragePermission()) {
                return Result.failure(
                    SourceLoadException(
                        ERROR_STORAGE_PERMISSION_REQUIRED,
                        SourceLoadFailureReason.StoragePermissionRequired,
                    ),
                )
            }
            val deviceEntries =
                if (config.deviceScanEnabled) {
                    deviceVideoScanner.scanVideos().map { TimestampedMovie(it.movie, it.dateAddedEpochMs) }
                } else {
                    emptyList()
                }
            val webDavResult =
                if (config.hasWebDav()) {
                    webDavClient.fetchMoviesWithTimestamps(config)
                } else {
                    null
                }
            val webDavEntries =
                when (webDavResult) {
                    null -> emptyList()
                    is WebDavResult.Success ->
                        webDavResult.value.map { TimestampedMovie(it.movie, it.lastModifiedEpochMs) }
                    is WebDavResult.Error -> {
                        if (deviceEntries.isEmpty()) {
                            return Result.failure(exceptionForFailure(webDavResult.failure))
                        }
                        Log.w(TAG, "WebDAV folder load failed (${webDavResult.failure}); returning local device videos")
                        emptyList()
                    }
                }

            val merged = mergeAndFilter(deviceEntries + webDavEntries, filter, searchQuery)
            return Result.success(merged)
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
                                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.movie.name },
                        )
                    MediaFilter.ALL,
                    MediaFilter.UNWATCHED,
                    MediaFilter.FAVORITES,
                    -> filtered.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.movie.name })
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

        private companion object {
            const val TAG = "LocalMediaRepository"
            const val ERROR_NOT_ENABLED = "Local storage and WebDAV source is not enabled"
            const val ERROR_STORAGE_PERMISSION_REQUIRED = "Storage access is required to scan local and USB videos"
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
            else -> "Local & USB Storage"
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
