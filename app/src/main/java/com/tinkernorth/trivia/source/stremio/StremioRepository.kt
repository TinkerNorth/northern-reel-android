// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.stremio

import android.content.Context
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.sources.MoviePage
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.core.stremio.StremioAddonInfo
import com.tinkernorth.trivia.core.stremio.StremioClient
import com.tinkernorth.trivia.core.stremio.StremioConfig
import com.tinkernorth.trivia.core.stremio.StremioFailure
import com.tinkernorth.trivia.core.stremio.StremioResult
import com.tinkernorth.trivia.core.stremio.StremioUrlNormalizer
import com.tinkernorth.trivia.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tier 1 Movie Night source provider for Stremio Addon Protocol catalogs (built-in Cinemeta or any
 * custom Stremio addon manifest) with deep-link handoff to `com.stremio.one`.
 *
 * Implements [MediaSourceProvider] directly and is bound into the application Hilt `@IntoSet`
 * multibinding via `StremioModule`.
 */
@Singleton
class StremioRepository internal constructor(
    private val store: StremioStore,
    private val client: StremioClient,
    private val launcher: StremioLauncher,
    appScope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val defaultCinemetaConfig: StremioConfig = StremioConfig(),
) : MediaSourceProvider {
    @Inject
    constructor(
        store: StremioStore,
        client: StremioClient,
        launcher: StremioLauncher,
        appScope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(
        store = store,
        client = client,
        launcher = launcher,
        appScope = appScope,
        io = io,
        defaultCinemetaConfig = StremioConfig(),
    )

    override val kind: MediaSourceKind = MediaSourceKind.STREMIO

    val connectionState: StateFlow<StremioConnectionState> = store.state

    private val mutableConnectionSummary = MutableStateFlow(summaryFor(store.state.value))
    override val connectionSummary: StateFlow<SourceSummary> = mutableConnectionSummary.asStateFlow()

    init {
        appScope.launch {
            store.state.collect { state ->
                mutableConnectionSummary.value = summaryFor(state)
            }
        }
    }

    /**
     * One-click zero-friction connection to Stremio's built-in Cinemeta movie catalog without
     * requiring manual URL entry.
     */
    fun connectCinemeta(): StremioConfig {
        val config = defaultCinemetaConfig
        persistConnection(config)
        return config
    }

    /** Probes and validates a custom Stremio addon manifest at [manifestUrl] without persisting state. */
    suspend fun probeAddon(manifestUrl: String): StremioResult<StremioAddonInfo> =
        withContext(io) {
            client.fetchManifest(manifestUrl)
        }

    /**
     * Probes and validates a custom Stremio addon manifest at [manifestUrl] (accepting full
     * `.../manifest.json`, base URLs, or `stremio://` links) and persists the resulting
     * [StremioConfig] when at least one `movie` catalog is advertised.
     */
    suspend fun connectAddon(manifestUrl: String): StremioResult<StremioConfig> {
        val probe = withContext(io) { client.fetchManifest(manifestUrl) }
        return when (probe) {
            is StremioResult.Error -> probe
            is StremioResult.Success -> {
                val info = probe.value
                val primaryCatalogId = selectPrimaryCatalogId(info.movieCatalogIds)
                if (primaryCatalogId == null) {
                    StremioResult.Error(StremioFailure.NoMovieCatalogs)
                } else {
                    val config =
                        StremioConfig(
                            addonManifestUrl = info.manifestUrl,
                            addonName = info.name,
                            catalogId = primaryCatalogId,
                            availableMovieCatalogIds = info.movieCatalogIds,
                            catalogCapabilities = info.catalogCapabilities,
                        )
                    persistConnection(config)
                    StremioResult.Success(config)
                }
            }
        }
    }

    /** Returns `true` when Stremio (`com.stremio.one`) is installed and launchable on this device. */
    fun isStremioInstalled(context: Context): Boolean = launcher.isStremioInstalled(context)

    override suspend fun loadMovies(
        filter: MediaFilter,
        searchQuery: String?,
    ): Result<List<SourceMovie>> =
        loadMoviesPage(
            filter = filter,
            searchQuery = searchQuery,
            cursor = null,
            pageSize = StremioClient.DEFAULT_MOVIES_LIMIT,
        ).map(MoviePage::items)

    override suspend fun loadMoviesPage(
        filter: MediaFilter,
        searchQuery: String?,
        cursor: String?,
        pageSize: Int,
        forceRefresh: Boolean,
    ): Result<MoviePage> {
        val connected =
            store.state.value as? StremioConnectionState.Connected
                ?: return Result.failure(IllegalStateException(ERROR_NOT_CONNECTED))
        val result =
            withContext(io) {
                client.fetchMoviesPage(
                    config = connected.config,
                    filter = filter,
                    searchQuery = searchQuery,
                    cursor = cursor,
                    limit = pageSize,
                )
            }
        return when (result) {
            is StremioResult.Success -> Result.success(result.value)
            is StremioResult.Error -> Result.failure(exceptionForFailure(result.failure))
        }
    }

    override fun launchMovie(
        context: Context,
        movie: SourceMovie,
        remoteAutoPlay: Boolean,
    ): SourceLaunchResult = launcher.launchMovie(context = context, movie = movie)

    override fun disconnect() {
        store.disconnect()
        mutableConnectionSummary.value = summaryFor(StremioConnectionState.Disconnected)
    }

    private fun selectPrimaryCatalogId(movieCatalogIds: List<String>): String? {
        if (movieCatalogIds.isEmpty()) return null
        return movieCatalogIds.firstOrNull { it.equals(StremioConfig.DEFAULT_CATALOG_ID, ignoreCase = true) }
            ?: movieCatalogIds.first()
    }

    private fun persistConnection(config: StremioConfig) {
        store.saveConnection(config)
        mutableConnectionSummary.value = summaryFor(StremioConnectionState.Connected(config))
    }

    private companion object {
        const val ERROR_NOT_CONNECTED = "Stremio addon is not connected"
    }
}

private fun summaryFor(state: StremioConnectionState): SourceSummary =
    when (state) {
        is StremioConnectionState.Connected ->
            SourceSummary(
                kind = MediaSourceKind.STREMIO,
                connected = true,
                active = false,
                subtitle = subtitleFor(state.config),
                serverName = state.config.addonName,
            )
        StremioConnectionState.Disconnected ->
            SourceSummary(
                kind = MediaSourceKind.STREMIO,
                connected = false,
                active = false,
                subtitle = null,
                serverName = null,
            )
    }

private fun subtitleFor(config: StremioConfig): String {
    val base = StremioUrlNormalizer.addonBaseUrl(config.addonManifestUrl) ?: config.addonManifestUrl
    return base
        .removePrefix("https://")
        .removePrefix("http://")
}

private fun exceptionForFailure(failure: StremioFailure): SourceLoadException =
    SourceLoadException(
        message = messageForFailure(failure),
        reason = failureReasonFor(failure),
    )

private fun failureReasonFor(failure: StremioFailure): SourceLoadFailureReason =
    when (failure) {
        StremioFailure.LocalNetworkRequired -> SourceLoadFailureReason.LocalNetworkRequired
        StremioFailure.InvalidUrl,
        is StremioFailure.Unreachable,
        is StremioFailure.Http,
        StremioFailure.NoMovieCatalogs,
        StremioFailure.InvalidResponse,
        StremioFailure.Timeout,
        -> SourceLoadFailureReason.Other
    }

internal fun messageForFailure(failure: StremioFailure): String =
    when (failure) {
        StremioFailure.InvalidUrl -> "Invalid Stremio addon URL"
        StremioFailure.LocalNetworkRequired -> "Local network access is required"
        is StremioFailure.Unreachable -> failure.detail.ifBlank { "Unable to reach Stremio addon" }
        is StremioFailure.Http -> "Stremio addon returned HTTP ${failure.code}"
        StremioFailure.NoMovieCatalogs -> "This Stremio addon has no movie catalogs"
        StremioFailure.InvalidResponse -> "Unexpected response from Stremio addon"
        StremioFailure.Timeout -> "Connection to Stremio addon timed out"
    }
