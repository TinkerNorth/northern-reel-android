// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.plex

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.net.toUri
import com.tinkernorth.trivia.core.plex.PlexClient
import com.tinkernorth.trivia.core.plex.PlexDeepLinks
import com.tinkernorth.trivia.core.plex.PlexResult
import com.tinkernorth.trivia.core.plex.PlexServerConfig
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.di.IoDispatcher
import com.tinkernorth.trivia.ui.common.openExternalMediaIntent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Launches a selected [SourceMovie] into Plex Android TV (`com.plexapp.android`) via the shared
 * [openExternalMediaIntent] helper (falling back to the package launch intent if the `plex://`
 * deep link cannot be resolved), and optionally triggers strictly local Plex Companion playback on
 * `127.0.0.1:32500` so only this TV begins playing.
 */
@Singleton
class PlexLauncher internal constructor(
    private val client: PlexClient,
    private val appScope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val companionPollDelaysMs: List<Long>,
    private val companionBaseUrl: String,
    private val launchDelegate: LaunchDelegate,
) {
    @Inject
    constructor(
        client: PlexClient,
        appScope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(
        client = client,
        appScope = appScope,
        io = io,
        companionPollDelaysMs = DEFAULT_COMPANION_POLL_DELAYS_MS,
        companionBaseUrl = PlexDeepLinks.LOCAL_COMPANION_BASE_URL,
        launchDelegate = PlatformLaunchDelegate,
    )

    private val autoPlayLock = Any()
    private var autoPlayJob: Job? = null

    /**
     * Launches Plex for [movie]. When [remoteAutoPlay] is true and [config] is present, polls
     * strictly localhost `127.0.0.1:32500` at 1.5s, 2.0s, and 2.5s after launch so Plex on this
     * exact TV starts playback automatically without ever contacting another device on the LAN.
     */
    fun launchMovie(
        context: Context,
        movie: SourceMovie,
        config: PlexServerConfig?,
        remoteAutoPlay: Boolean,
    ): SourceLaunchResult {
        if (movie.isDemo) return SourceLaunchResult.DemoPreview(movie.name)
        val preplayUri = resolvePreplayUri(movie, config)
        val launched =
            if (preplayUri != null && launchDelegate.tryLaunchPreplay(context, preplayUri)) {
                SourceLaunchResult.Launched(MediaSourceKind.PLEX, PLAYER_NAME_PLEX)
            } else {
                when (val fallback = launchDelegate.tryLaunchPackage(context)) {
                    LaunchPackageOutcome.Launched ->
                        SourceLaunchResult.Launched(MediaSourceKind.PLEX, PLAYER_NAME_PLEX)
                    LaunchPackageOutcome.NotInstalled ->
                        SourceLaunchResult.AppNotInstalled(MediaSourceKind.PLEX, PLAYER_NAME_PLEX)
                    is LaunchPackageOutcome.Failed ->
                        SourceLaunchResult.Failed(MediaSourceKind.PLEX, fallback.reason)
                }
            }
        if (launched is SourceLaunchResult.Launched && remoteAutoPlay && config != null) {
            scheduleLocalCompanionAutoPlay(config, movie.id)
        }
        return launched
    }

    private fun resolvePreplayUri(
        movie: SourceMovie,
        config: PlexServerConfig?,
    ): String? {
        val explicit = movie.externalPlaybackUri?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit != null) return explicit
        val ratingKey = movie.id.trim().takeIf { it.isNotEmpty() } ?: return null
        val machineId =
            movie.serverIdentifier?.trim()?.takeIf { it.isNotEmpty() }
                ?: config?.machineIdentifier?.trim()?.takeIf { it.isNotEmpty() }
                ?: return null
        return PlexDeepLinks.preplayUri(ratingKey, machineId)
    }

    private fun scheduleLocalCompanionAutoPlay(
        config: PlexServerConfig,
        ratingKey: String,
    ) {
        synchronized(autoPlayLock) {
            autoPlayJob?.cancel()
            autoPlayJob =
                appScope.launch {
                    runLocalCompanionAutoPlay(config, ratingKey)
                }
        }
    }

    private suspend fun runLocalCompanionAutoPlay(
        config: PlexServerConfig,
        ratingKey: String,
    ) {
        for ((index, waitMs) in companionPollDelaysMs.withIndex()) {
            delay(waitMs)
            val result =
                withContext(io) {
                    client.sendLocalCompanionPlayMedia(
                        config = config,
                        ratingKey = ratingKey,
                        commandId = index + 1,
                        companionBaseUrl = companionBaseUrl,
                    )
                }
            if (result is PlexResult.Success) {
                Log.i(TAG, "Triggered local Plex Companion playMedia for ratingKey=$ratingKey")
                return
            }
        }
        Log.i(TAG, "Local Plex Companion did not accept playMedia; staying on Plex preplay screen")
    }

    internal sealed interface LaunchPackageOutcome {
        data object Launched : LaunchPackageOutcome

        data object NotInstalled : LaunchPackageOutcome

        data class Failed(
            val reason: String,
        ) : LaunchPackageOutcome
    }

    internal interface LaunchDelegate {
        fun tryLaunchPreplay(
            context: Context,
            preplayUri: String,
        ): Boolean

        fun tryLaunchPackage(context: Context): LaunchPackageOutcome
    }

    private object PlatformLaunchDelegate : LaunchDelegate {
        override fun tryLaunchPreplay(
            context: Context,
            preplayUri: String,
        ): Boolean =
            openExternalMediaIntent(
                context = context,
                uri = preplayUri.toUri(),
                mimeType = null,
                targetPackage = PlexDeepLinks.PLEX_ANDROID_PACKAGE,
            )

        // Package visibility for com.plexapp.android is declared in <queries> in the manifest.
        @SuppressLint("QueryPermissionsNeeded")
        override fun tryLaunchPackage(context: Context): LaunchPackageOutcome {
            val intent =
                context.packageManager.getLeanbackLaunchIntentForPackage(PlexDeepLinks.PLEX_ANDROID_PACKAGE)
                    ?: context.packageManager.getLaunchIntentForPackage(PlexDeepLinks.PLEX_ANDROID_PACKAGE)
                    ?: return LaunchPackageOutcome.NotInstalled
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching { context.startActivity(intent) }.fold(
                onSuccess = { LaunchPackageOutcome.Launched },
                onFailure = { error ->
                    Log.w(TAG, "Failed to launch Plex client: ${error.message}")
                    LaunchPackageOutcome.Failed(error.message ?: DEFAULT_LAUNCH_ERROR)
                },
            )
        }
    }

    private companion object {
        const val TAG = "PlexLauncher"
        const val PLAYER_NAME_PLEX = "Plex"
        const val DEFAULT_LAUNCH_ERROR = "Unable to start Plex"

        // Cumulative timings after launch (1.5s, +2.0s = 3.5s, +2.5s = 6.0s) targeting strictly 127.0.0.1:32500.
        val DEFAULT_COMPANION_POLL_DELAYS_MS = listOf(1_500L, 2_000L, 2_500L)
    }
}
