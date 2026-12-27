// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.plex

import android.content.Context
import com.tinkernorth.trivia.core.plex.DiscoveredPlexServer
import com.tinkernorth.trivia.core.plex.PlexClient
import com.tinkernorth.trivia.core.plex.PlexFailure
import com.tinkernorth.trivia.core.plex.PlexPinState
import com.tinkernorth.trivia.core.plex.PlexResourceServer
import com.tinkernorth.trivia.core.plex.PlexResult
import com.tinkernorth.trivia.core.plex.PlexServerConfig
import com.tinkernorth.trivia.core.plex.PlexUrlNormalizer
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates Plex LAN GDM discovery, plex.tv 4-character PIN OAuth, server selection and manual
 * token connection, movie library browsing, and playback hand-off to Plex Android TV.
 *
 * Implements [MediaSourceProvider] directly and is bound into the application Hilt `@IntoSet`
 * multibinding via `PlexModule`.
 */
@Singleton
class PlexRepository internal constructor(
    private val store: PlexStore,
    private val client: PlexClient,
    private val discovery: PlexDiscoveryGateway,
    private val launcher: PlexLauncher,
    appScope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val artworkLoader: RemoteArtworkLoader? = null,
) : MediaSourceProvider {
    @Inject
    constructor(
        store: PlexStore,
        client: PlexClient,
        discovery: PlexDiscoveryGateway,
        launcher: PlexLauncher,
        artworkLoader: RemoteArtworkLoader,
        appScope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(store, client, discovery, launcher, appScope, io, artworkLoader)

    override val kind: MediaSourceKind = MediaSourceKind.PLEX

    val connectionState: StateFlow<PlexConnectionState> = store.state

    private val mutableConnectionSummary = MutableStateFlow(summaryFor(store.state.value))
    override val connectionSummary: StateFlow<SourceSummary> = mutableConnectionSummary.asStateFlow()

    private val mutableDiscoveredServers = MutableStateFlow<List<DiscoveredPlexServer>>(emptyList())
    val discoveredServers: StateFlow<List<DiscoveredPlexServer>> = mutableDiscoveredServers.asStateFlow()

    private val mutableDiscovering = MutableStateFlow(false)
    val discovering: StateFlow<Boolean> = mutableDiscovering.asStateFlow()

    private val artworkHeaderLock = Any()
    private var registeredArtworkPrefix: String? = null

    init {
        val initialConfig = (store.state.value as? PlexConnectionState.Connected)?.config
        syncArtworkHeaders(initialConfig)
        appScope.launch {
            store.state.collect { state ->
                mutableConnectionSummary.value = summaryFor(state)
                syncArtworkHeaders((state as? PlexConnectionState.Connected)?.config)
            }
        }
    }

    /** Broadcasts a Plex GDM UDP LAN scan and updates [discoveredServers] and [discovering]. */
    suspend fun discoverLocalServers(timeoutMs: Long = DEFAULT_PLEX_DISCOVERY_TIMEOUT_MS): List<DiscoveredPlexServer> {
        mutableDiscovering.value = true
        return try {
            val found = discovery.discover(timeoutMs)
            mutableDiscoveredServers.value = found
            found
        } finally {
            mutableDiscovering.value = false
        }
    }

    /** Initiates a plex.tv 4-character PIN OAuth session for `https://plex.tv/link`. */
    suspend fun startPinSignIn(): PlexResult<PlexPinState> =
        withContext(io) {
            client.createPin(store.clientIdentifier())
        }

    /**
     * Polls [pinId] once; returns `PlexResult.Success(null)` while the user has not yet
     * authorized the PIN, or `PlexResult.Success(servers)` with the account's Plex Media
     * Servers once an auth token is granted.
     */
    suspend fun pollPinAndDiscoverServers(pinId: Long): PlexResult<List<PlexResourceServer>?> =
        withContext(io) {
            val clientId = store.clientIdentifier()
            when (val pinResult = client.pollPin(pinId, clientId)) {
                is PlexResult.Error -> pinResult
                is PlexResult.Success -> {
                    val token = pinResult.value.authToken
                    if (token.isNullOrBlank()) {
                        PlexResult.Success(null)
                    } else {
                        client.fetchServers(token, clientId)
                    }
                }
            }
        }

    /**
     * Probes [server]'s candidate URIs in priority order (local before remote), resolves its
     * movie library sections, and persists the resulting [PlexServerConfig].
     */
    suspend fun connectResourceServer(server: PlexResourceServer): PlexResult<PlexServerConfig> =
        withContext(io) {
            val clientId = store.clientIdentifier()
            val candidates = server.allUris.ifEmpty { listOf(server.bestUri) }.distinct()
            var lastError: PlexResult.Error? = null

            for (uri in candidates) {
                val outcome = connectCandidateUri(uri, server, clientId)
                when (outcome) {
                    is PlexResult.Success -> return@withContext outcome
                    is PlexResult.Error -> {
                        val fatal =
                            outcome.failure == PlexFailure.Unauthorized ||
                                outcome.failure == PlexFailure.NoMovieLibraries
                        if (fatal) return@withContext outcome
                        lastError = outcome
                    }
                }
            }
            lastError ?: PlexResult.Error(PlexFailure.Unreachable(ERROR_NO_REACHABLE_URI))
        }.also(::persistOnSuccess)

    /** Connects directly to a Plex Media Server using a manual [serverUrl] and [authToken]. */
    suspend fun connectManualServer(
        serverUrl: String,
        authToken: String,
    ): PlexResult<PlexServerConfig> =
        withContext(io) {
            val normalized =
                when (val norm = PlexUrlNormalizer.normalize(serverUrl)) {
                    is PlexResult.Success -> norm.value
                    is PlexResult.Error -> return@withContext norm
                }
            val cleanToken = authToken.trim()
            if (cleanToken.isEmpty()) return@withContext PlexResult.Error(PlexFailure.Unauthorized)
            val clientId = store.clientIdentifier()
            val identity =
                when (val probe = client.probeServer(normalized, cleanToken, clientId)) {
                    is PlexResult.Success -> probe.value
                    is PlexResult.Error -> return@withContext probe
                }
            val sections =
                when (val res = client.fetchMovieSections(normalized, cleanToken, clientId)) {
                    is PlexResult.Success -> res.value
                    is PlexResult.Error -> return@withContext res
                }
            if (sections.isEmpty()) return@withContext PlexResult.Error(PlexFailure.NoMovieLibraries)
            val config =
                PlexServerConfig(
                    serverUrl = normalized,
                    serverName = identity.friendlyName,
                    machineIdentifier = identity.machineIdentifier,
                    authToken = cleanToken,
                    clientIdentifier = clientId,
                    movieSectionKeys = sections.map { it.key },
                )
            PlexResult.Success(config)
        }.also(::persistOnSuccess)

    override suspend fun loadMovies(
        filter: MediaFilter,
        searchQuery: String?,
    ): Result<List<SourceMovie>> =
        loadMoviesPage(
            filter = filter,
            searchQuery = searchQuery,
            cursor = null,
            pageSize = PlexClient.DEFAULT_MOVIES_LIMIT,
        ).map { it.items }

    override suspend fun loadMoviesPage(
        filter: MediaFilter,
        searchQuery: String?,
        cursor: String?,
        pageSize: Int,
        forceRefresh: Boolean,
    ): Result<MoviePage> {
        val connected =
            store.state.value as? PlexConnectionState.Connected
                ?: return Result.failure(IllegalStateException(ERROR_NOT_CONNECTED))
        val initial =
            withContext(io) {
                client.fetchMoviesPage(
                    config = connected.config,
                    filter = filter,
                    searchQuery = searchQuery,
                    cursor = cursor,
                    limit = pageSize,
                )
            }
        val resolved =
            if (cursor == null && shouldRefreshMovieSections(initial, connected.config)) {
                refreshSectionsAndRetryMoviesPage(connected.config, filter, searchQuery, pageSize)
            } else {
                initial
            }
        return when (resolved) {
            is PlexResult.Success -> Result.success(resolved.value)
            is PlexResult.Error -> Result.failure(exceptionForFailure(resolved.failure))
        }
    }

    override fun launchMovie(
        context: Context,
        movie: SourceMovie,
        remoteAutoPlay: Boolean,
    ): SourceLaunchResult {
        val config = (store.state.value as? PlexConnectionState.Connected)?.config
        return launcher.launchMovie(
            context = context,
            movie = movie,
            config = config,
            remoteAutoPlay = remoteAutoPlay,
        )
    }

    override fun disconnect() {
        syncArtworkHeaders(null)
        store.disconnect()
        mutableConnectionSummary.value = summaryFor(PlexConnectionState.Disconnected)
    }

    private fun shouldRefreshMovieSections(
        result: PlexResult<MoviePage>,
        config: PlexServerConfig,
    ): Boolean {
        if (config.movieSectionKeys.isEmpty()) return false
        val failure = (result as? PlexResult.Error)?.failure ?: return false
        return failure == PlexFailure.Http(HttpURLConnection.HTTP_NOT_FOUND) ||
            failure == PlexFailure.NoMovieLibraries
    }

    private suspend fun refreshSectionsAndRetryMoviesPage(
        config: PlexServerConfig,
        filter: MediaFilter,
        searchQuery: String?,
        pageSize: Int,
    ): PlexResult<MoviePage> {
        val sectionsResult =
            withContext(io) {
                client.fetchMovieSections(config.serverUrl, config.authToken, config.clientIdentifier)
            }
        val refreshedKeys =
            when (sectionsResult) {
                is PlexResult.Success -> sectionsResult.value.map { it.key }.distinct()
                is PlexResult.Error -> return sectionsResult
            }
        if (refreshedKeys.isEmpty()) return PlexResult.Error(PlexFailure.NoMovieLibraries)
        val updatedConfig = config.copy(movieSectionKeys = refreshedKeys)
        val currentConfig = (store.state.value as? PlexConnectionState.Connected)?.config
        if (currentConfig?.serverUrl == config.serverUrl && currentConfig.machineIdentifier == config.machineIdentifier) {
            persistConnection(updatedConfig)
        }
        return withContext(io) {
            client.fetchMoviesPage(
                config = updatedConfig,
                filter = filter,
                searchQuery = searchQuery,
                cursor = null,
                limit = pageSize,
            )
        }
    }

    private fun connectCandidateUri(
        uri: String,
        server: PlexResourceServer,
        clientId: String,
    ): PlexResult<PlexServerConfig> {
        val normalizedUri = PlexUrlNormalizer.normalizeOrNull(uri) ?: return PlexResult.Error(PlexFailure.InvalidUrl)
        val identity =
            when (val probe = client.probeServer(normalizedUri, server.accessToken, clientId)) {
                is PlexResult.Success -> probe.value
                is PlexResult.Error -> return probe
            }
        val sections =
            when (val res = client.fetchMovieSections(normalizedUri, server.accessToken, clientId)) {
                is PlexResult.Success -> res.value
                is PlexResult.Error -> return res
            }
        if (sections.isEmpty()) return PlexResult.Error(PlexFailure.NoMovieLibraries)
        val config =
            PlexServerConfig(
                serverUrl = normalizedUri,
                serverName = server.name.trim().ifEmpty { identity.friendlyName },
                machineIdentifier = identity.machineIdentifier.ifBlank { server.machineIdentifier },
                authToken = server.accessToken,
                clientIdentifier = clientId,
                movieSectionKeys = sections.map { it.key },
            )
        return PlexResult.Success(config)
    }

    private fun persistOnSuccess(result: PlexResult<PlexServerConfig>) {
        if (result is PlexResult.Success) {
            persistConnection(result.value)
        }
    }

    private fun persistConnection(config: PlexServerConfig) {
        store.saveConnection(config)
        mutableConnectionSummary.value = summaryFor(PlexConnectionState.Connected(config))
        syncArtworkHeaders(config)
    }

    private fun syncArtworkHeaders(config: PlexServerConfig?) {
        val loader = artworkLoader ?: return
        synchronized(artworkHeaderLock) {
            val previous = registeredArtworkPrefix
            val nextPrefix = config?.serverUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (previous != null && previous != nextPrefix) {
                loader.clearUrlHeaders(previous)
            }
            if (nextPrefix != null && config.authToken.isNotBlank()) {
                loader.registerUrlHeaders(
                    urlPrefix = nextPrefix,
                    headers = mapOf(PlexClient.HEADER_PLEX_TOKEN to config.authToken),
                )
                registeredArtworkPrefix = nextPrefix
            } else {
                if (previous != null) {
                    loader.clearUrlHeaders(previous)
                }
                registeredArtworkPrefix = null
            }
        }
    }

    private companion object {
        const val ERROR_NOT_CONNECTED = "Plex server is not connected"
        const val ERROR_NO_REACHABLE_URI = "Unable to reach Plex server on any advertised address"
    }
}

private fun summaryFor(state: PlexConnectionState): SourceSummary =
    when (state) {
        is PlexConnectionState.Connected ->
            SourceSummary(
                kind = MediaSourceKind.PLEX,
                connected = true,
                active = false,
                subtitle = state.config.serverUrl,
                serverName = state.config.serverName,
            )
        PlexConnectionState.Disconnected ->
            SourceSummary(
                kind = MediaSourceKind.PLEX,
                connected = false,
                active = false,
                subtitle = null,
                serverName = null,
            )
    }

private fun exceptionForFailure(failure: PlexFailure): Throwable {
    val message = messageForFailure(failure)
    val reason =
        when (failure) {
            PlexFailure.LocalNetworkRequired -> SourceLoadFailureReason.LocalNetworkRequired
            PlexFailure.Unauthorized -> SourceLoadFailureReason.Unauthorized
            else -> SourceLoadFailureReason.Other
        }
    return SourceLoadException(message, reason)
}

internal fun messageForFailure(failure: PlexFailure): String =
    when (failure) {
        PlexFailure.InvalidUrl -> "Invalid Plex server address"
        PlexFailure.LocalNetworkRequired -> "Local network access is required"
        is PlexFailure.Unreachable -> failure.detail.ifBlank { "Unable to reach Plex server" }
        PlexFailure.Unauthorized -> "Plex authentication expired or invalid"
        PlexFailure.PinExpired -> "Plex link code expired"
        PlexFailure.NoMovieLibraries -> "No movie libraries were found on this Plex server"
        is PlexFailure.Http -> "Plex server returned HTTP ${failure.code}"
        PlexFailure.InvalidResponse -> "Unexpected response from Plex server"
        PlexFailure.Timeout -> "Connection to Plex server timed out"
    }
