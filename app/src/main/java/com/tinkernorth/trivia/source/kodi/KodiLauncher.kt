// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.kodi

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import com.tinkernorth.trivia.core.kodi.KodiClient
import com.tinkernorth.trivia.core.kodi.KodiFailure
import com.tinkernorth.trivia.core.kodi.KodiResult
import com.tinkernorth.trivia.core.kodi.KodiServerConfig
import com.tinkernorth.trivia.core.kodi.KodiUrlNormalizer
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.NetworkInterface
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Launches a selected [SourceMovie] on Kodi for zero-click playback via JSON-RPC `Player.Open`.
 *
 * - When `serverUrl` targets this Android TV box (loopback or a local interface address), brings
 *   `org.xbmc.kodi` to the foreground via `getLeanbackLaunchIntentForPackage` /
 *   `getLaunchIntentForPackage` (`FLAG_ACTIVITY_NEW_TASK`) and sends `Player.Open` with retries
 *   at `0ms`, `1.2s`, `2.5s`, `4s`, `6s`, and `8s` while Kodi's HTTP server warms up.
 * - When `serverUrl` targets a remote LAN Kodi host (such as an HTPC or LibreELEC box), sends
 *   `Player.Open` directly over LAN JSON-RPC without requiring Kodi to be installed on this TV.
 */
@Singleton
class KodiLauncher internal constructor(
    private val client: KodiClient,
    private val appScope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val localRetryScheduleMs: List<Long>,
    private val remoteRetryScheduleMs: List<Long>,
    private val launchDelegate: LaunchDelegate,
    private val isLocalTarget: (String) -> Boolean,
) {
    @Inject
    constructor(
        client: KodiClient,
        appScope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(
        client = client,
        appScope = appScope,
        io = io,
        localRetryScheduleMs = DEFAULT_LOCAL_RETRY_SCHEDULE_MS,
        remoteRetryScheduleMs = DEFAULT_REMOTE_RETRY_SCHEDULE_MS,
        launchDelegate = PlatformLaunchDelegate,
        isLocalTarget = { url -> isLocalKodiUrl(url, ::resolveLocalHostAddresses) },
    )

    private val openLock = Any()
    private var openJob: Job? = null

    /**
     * Launches playback of [movie] on the connected Kodi [config].
     *
     * Demo items return [SourceLaunchResult.DemoPreview]. Local targets without `org.xbmc.kodi`
     * installed return [SourceLaunchResult.AppNotInstalled]. Remote LAN targets invoke
     * `Player.Open` directly and return [SourceLaunchResult.Launched].
     */
    fun launchMovie(
        context: Context,
        movie: SourceMovie,
        config: KodiServerConfig?,
    ): SourceLaunchResult {
        if (movie.isDemo) return SourceLaunchResult.DemoPreview(movie.name)
        if (config == null) return SourceLaunchResult.Failed(MediaSourceKind.KODI, ERROR_NOT_CONNECTED)
        val movieId =
            movie.id
                .trim()
                .toIntOrNull()
                ?.takeIf { it > 0 }
                ?: return SourceLaunchResult.Failed(MediaSourceKind.KODI, ERROR_INVALID_MOVIE_ID)
        val targetsLocalDevice = isLocalTarget(config.serverUrl)
        return if (targetsLocalDevice) {
            launchLocalKodi(context, config, movieId)
        } else {
            scheduleOpenMovie(config, movieId, remoteRetryScheduleMs)
            SourceLaunchResult.Launched(MediaSourceKind.KODI, PLAYER_NAME)
        }
    }

    private fun launchLocalKodi(
        context: Context,
        config: KodiServerConfig,
        movieId: Int,
    ): SourceLaunchResult {
        if (!launchDelegate.isKodiInstalled(context)) {
            return SourceLaunchResult.AppNotInstalled(MediaSourceKind.KODI, PLAYER_NAME)
        }
        return launchDelegate.launchKodiApp(context).fold(
            onSuccess = {
                scheduleOpenMovie(config, movieId, localRetryScheduleMs)
                SourceLaunchResult.Launched(MediaSourceKind.KODI, PLAYER_NAME)
            },
            onFailure = { error ->
                Log.w(TAG, "Failed to bring Kodi to foreground: ${error.message}")
                SourceLaunchResult.Failed(MediaSourceKind.KODI, error.message ?: DEFAULT_LAUNCH_ERROR)
            },
        )
    }

    private fun scheduleOpenMovie(
        config: KodiServerConfig,
        movieId: Int,
        retryScheduleMs: List<Long>,
    ) {
        synchronized(openLock) {
            openJob?.cancel()
            openJob =
                appScope.launch {
                    runOpenMovieWithRetry(config, movieId, retryScheduleMs)
                }
        }
    }

    private suspend fun runOpenMovieWithRetry(
        config: KodiServerConfig,
        movieId: Int,
        retryScheduleMs: List<Long>,
    ) {
        var elapsedMs = 0L
        var lastFailure: KodiFailure? = null
        for (targetTimeMs in retryScheduleMs) {
            val waitMs = (targetTimeMs - elapsedMs).coerceAtLeast(0L)
            if (waitMs > 0L) delay(waitMs)
            elapsedMs = maxOf(elapsedMs, targetTimeMs)
            when (val result = withContext(io) { client.openMovie(config, movieId) }) {
                is KodiResult.Success -> {
                    Log.i(TAG, "Started Kodi playback for movieid=$movieId at ${elapsedMs}ms")
                    return
                }
                is KodiResult.Error -> {
                    lastFailure = result.failure
                    if (!isRetryable(result.failure)) {
                        Log.w(TAG, "Kodi Player.Open aborted with non-retryable failure: ${result.failure}")
                        return
                    }
                }
            }
        }
        Log.w(TAG, "Kodi Player.Open exhausted retries for movieid=$movieId (lastFailure=$lastFailure)")
    }

    private fun isRetryable(failure: KodiFailure): Boolean =
        when (failure) {
            is KodiFailure.Unreachable,
            KodiFailure.Timeout,
            is KodiFailure.Http,
            KodiFailure.InvalidResponse,
            -> true
            KodiFailure.InvalidUrl,
            KodiFailure.LocalNetworkRequired,
            KodiFailure.Unauthorized,
            is KodiFailure.RpcError,
            -> false
        }

    internal interface LaunchDelegate {
        fun isKodiInstalled(context: Context): Boolean

        fun launchKodiApp(context: Context): Result<Unit>
    }

    private object PlatformLaunchDelegate : LaunchDelegate {
        // Package visibility for org.xbmc.kodi is declared in <queries> in the manifest.
        @SuppressLint("QueryPermissionsNeeded")
        override fun isKodiInstalled(context: Context): Boolean = resolveKodiIntent(context.packageManager) != null

        // Package visibility for org.xbmc.kodi is declared in <queries> in the manifest.
        @SuppressLint("QueryPermissionsNeeded")
        override fun launchKodiApp(context: Context): Result<Unit> {
            val intent =
                resolveKodiIntent(context.packageManager)
                    ?: return Result.failure(IllegalStateException(ERROR_NOT_INSTALLED))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching { context.startActivity(intent) }
        }

        @SuppressLint("QueryPermissionsNeeded")
        private fun resolveKodiIntent(packageManager: PackageManager): Intent? =
            packageManager.getLeanbackLaunchIntentForPackage(KODI_PACKAGE_NAME)
                ?: packageManager.getLaunchIntentForPackage(KODI_PACKAGE_NAME)
    }

    companion object {
        const val KODI_PACKAGE_NAME = "org.xbmc.kodi"
        const val PLAYER_NAME = "Kodi"

        // Cumulative retry timestamps (0ms..8s) while local Kodi cold-starts and initializes its HTTP server.
        internal val DEFAULT_LOCAL_RETRY_SCHEDULE_MS = listOf(0L, 1_200L, 2_500L, 4_000L, 6_000L, 8_000L)
        internal val DEFAULT_REMOTE_RETRY_SCHEDULE_MS = listOf(0L, 1_200L)

        private const val TAG = "KodiLauncher"
        private const val ERROR_NOT_CONNECTED = "Kodi server is not connected"
        private const val ERROR_INVALID_MOVIE_ID = "Invalid Kodi movie identifier"
        private const val ERROR_NOT_INSTALLED = "Kodi is not installed on this device"
        private const val DEFAULT_LAUNCH_ERROR = "Unable to start Kodi"
    }
}

internal fun isLocalKodiUrl(
    serverUrl: String,
    localAddressesProvider: () -> Set<String>,
): Boolean {
    if (KodiUrlNormalizer.isLoopbackUrl(serverUrl)) return true
    val host = KodiUrlNormalizer.extractNormalizedHost(serverUrl) ?: return false
    return host in localAddressesProvider()
}

internal fun resolveLocalHostAddresses(): Set<String> =
    try {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptySet()
        buildSet {
            for (networkInterface in interfaces) {
                if (!networkInterface.isUp) continue
                for (address in networkInterface.inetAddresses) {
                    val raw =
                        address.hostAddress
                            ?.substringBefore('%')
                            ?.lowercase()
                            ?.trim()
                    if (!raw.isNullOrEmpty()) add(raw)
                }
            }
        }
    } catch (_: IOException) {
        emptySet()
    } catch (_: SecurityException) {
        emptySet()
    }
