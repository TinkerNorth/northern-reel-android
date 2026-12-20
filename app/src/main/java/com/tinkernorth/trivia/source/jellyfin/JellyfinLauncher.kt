// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.jellyfin

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.tinkernorth.trivia.core.jellyfin.JellyfinClient
import com.tinkernorth.trivia.core.jellyfin.JellyfinIntents
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovie
import com.tinkernorth.trivia.core.jellyfin.JellyfinResult
import com.tinkernorth.trivia.core.jellyfin.JellyfinServerConfig
import com.tinkernorth.trivia.core.jellyfin.JellyfinSession
import com.tinkernorth.trivia.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Outcome of attempting to start playback for a selected movie. */
sealed interface JellyfinLaunchResult {
    data object LaunchedAndroidTv : JellyfinLaunchResult

    data object LaunchedMobile : JellyfinLaunchResult

    data class DemoPreview(
        val movieTitle: String,
    ) : JellyfinLaunchResult

    data object NotInstalled : JellyfinLaunchResult

    data class Failed(
        val reason: String,
    ) : JellyfinLaunchResult
}

/**
 * Launches a selected [JellyfinMovie] into Jellyfin Android TV (or Jellyfin Mobile as a fallback),
 * optionally following up via the Jellyfin Sessions API to trigger `PlayNow` once the client registers.
 */
@Singleton
class JellyfinLauncher internal constructor(
    private val client: JellyfinClient,
    private val appScope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val remotePollDelaysMs: List<Long>,
    private val launchDelegate: LaunchDelegate,
    private val localDeviceNameProvider: (Context) -> String = ::resolveLocalDeviceName,
) {
    @Inject
    constructor(
        client: JellyfinClient,
        appScope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(
        client = client,
        appScope = appScope,
        io = io,
        remotePollDelaysMs = DEFAULT_REMOTE_POLL_DELAYS_MS,
        launchDelegate = PlatformLaunchDelegate,
        localDeviceNameProvider = ::resolveLocalDeviceName,
    )

    private val autoPlayLock = Any()
    private var autoPlayJob: Job? = null

    /**
     * Starts playback of [movie]. Demo items return [JellyfinLaunchResult.DemoPreview].
     * When [remoteAutoPlay] is true and [config] is present, a background coroutine polls active
     * sessions at 1.5s, 3.5s, and 6.0s after launching Jellyfin Android TV and sends `PlayNow` once.
     */
    fun launchMovie(
        context: Context,
        movie: JellyfinMovie,
        config: JellyfinServerConfig?,
        remoteAutoPlay: Boolean,
    ): JellyfinLaunchResult {
        if (movie.isDemo) return JellyfinLaunchResult.DemoPreview(movie.name)
        val tvResult = launchDelegate.tryLaunchAndroidTv(context, movie.id, config?.userId)
        if (tvResult != null) {
            if (tvResult is JellyfinLaunchResult.LaunchedAndroidTv && remoteAutoPlay && config != null) {
                val localDeviceName = localDeviceNameProvider(context)
                scheduleRemoteAutoPlay(config, movie.id, localDeviceName)
            }
            return tvResult
        }
        return launchDelegate.tryLaunchMobile(context, movie.id) ?: JellyfinLaunchResult.NotInstalled
    }

    private fun scheduleRemoteAutoPlay(
        config: JellyfinServerConfig,
        movieId: String,
        localDeviceName: String,
    ) {
        synchronized(autoPlayLock) {
            autoPlayJob?.cancel()
            autoPlayJob =
                appScope.launch {
                    runRemoteAutoPlay(config, movieId, localDeviceName)
                }
        }
    }

    private suspend fun runRemoteAutoPlay(
        config: JellyfinServerConfig,
        movieId: String,
        localDeviceName: String,
    ) {
        var lastSessions: List<JellyfinSession> = emptyList()
        for (waitMs in remotePollDelaysMs) {
            delay(waitMs)
            val sessionsResult = withContext(io) { client.fetchActiveSessions(config) }
            val sessions = (sessionsResult as? JellyfinResult.Success)?.value ?: continue
            lastSessions = sessions
            if (JellyfinIntents.isAlreadyPlayingTarget(sessions, movieId, config.deviceId, localDeviceName)) return
            val target =
                JellyfinIntents.selectLocalAndroidTvSession(
                    sessions = sessions,
                    targetMovieId = movieId,
                    ownDeviceId = config.deviceId,
                    localDeviceName = localDeviceName,
                    userId = config.userId,
                ) ?: continue
            val playResult = withContext(io) { client.sendPlayNow(config, target.sessionId, movieId) }
            if (playResult is JellyfinResult.Success) {
                Log.i(
                    TAG,
                    "Triggered remote PlayNow on local session ${target.sessionId} " +
                        "(device=${target.deviceName}, ip=${target.remoteEndPoint})",
                )
                return
            }
        }
        val summary =
            lastSessions.joinToString(separator = "; ") { s ->
                "${s.client}/${s.deviceName}@${s.remoteEndPoint}(rc=${s.supportsRemoteControl})"
            }
        Log.i(TAG, "No local Jellyfin Android TV session matched '$localDeviceName' in [$summary]; staying on item details")
    }

    internal interface LaunchDelegate {
        fun tryLaunchAndroidTv(
            context: Context,
            movieId: String,
            userId: String?,
        ): JellyfinLaunchResult?

        fun tryLaunchMobile(
            context: Context,
            movieId: String,
        ): JellyfinLaunchResult?
    }

    private object PlatformLaunchDelegate : LaunchDelegate {
        override fun tryLaunchAndroidTv(
            context: Context,
            movieId: String,
            userId: String?,
        ): JellyfinLaunchResult? {
            val intent = buildAndroidTvIntent(movieId, userId)
            if (!canResolveActivity(context.packageManager, intent)) return null
            return startSafely(context, intent, JellyfinLaunchResult.LaunchedAndroidTv)
        }

        // Package visibility for org.jellyfin.mobile is declared in <queries> in the manifest.
        @SuppressLint("QueryPermissionsNeeded")
        override fun tryLaunchMobile(
            context: Context,
            movieId: String,
        ): JellyfinLaunchResult? {
            val intent =
                context.packageManager.getLaunchIntentForPackage(JellyfinIntents.JELLYFIN_MOBILE_PACKAGE)
                    ?: return null
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            intent.putExtra(JellyfinIntents.EXTRA_ITEM_ID, movieId)
            return startSafely(context, intent, JellyfinLaunchResult.LaunchedMobile)
        }

        private fun buildAndroidTvIntent(
            movieId: String,
            userId: String?,
        ): Intent {
            val spec = JellyfinIntents.androidTvSpec(movieId, userId)
            return Intent(Intent.ACTION_MAIN).apply {
                component = ComponentName(spec.packageName, spec.activityClassName.orEmpty())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(JellyfinIntents.EXTRA_ITEM_ID, spec.itemId)
                putExtra(JellyfinIntents.EXTRA_PLAY_NOW, spec.playNow)
                if (spec.userId != null) {
                    putExtra(JellyfinIntents.EXTRA_USER_ID, spec.userId)
                }
            }
        }

        // Package visibility for org.jellyfin.androidtv is declared in <queries> in the manifest.
        @SuppressLint("QueryPermissionsNeeded")
        private fun canResolveActivity(
            packageManager: PackageManager,
            intent: Intent,
        ): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(0L)) != null
            } else {
                @Suppress("DEPRECATION")
                packageManager.resolveActivity(intent, 0) != null
            }

        private fun startSafely(
            context: Context,
            intent: Intent,
            onSuccess: JellyfinLaunchResult,
        ): JellyfinLaunchResult =
            runCatching { context.startActivity(intent) }.fold(
                onSuccess = { onSuccess },
                onFailure = { error ->
                    Log.w(TAG, "Failed to launch Jellyfin client: ${error.message}")
                    JellyfinLaunchResult.Failed(error.message ?: DEFAULT_LAUNCH_ERROR)
                },
            )
    }

    private companion object {
        const val TAG = "JellyfinLauncher"
        const val DEFAULT_LAUNCH_ERROR = "Unable to start Jellyfin"

        // Cumulative timings after launch (~9.5s window while Jellyfin TV connects its session).
        val DEFAULT_REMOTE_POLL_DELAYS_MS = listOf(1_500L, 1_500L, 2_000L, 2_000L, 2_500L)
    }
}

/**
 * Computes this device's display name using the exact same formula as `jellyfin-sdk-kotlin`'s
 * `androidDevice(context)`, so Movie Night matches the local Jellyfin Android TV session strictly
 * to this physical TV rather than another TV on the network.
 */
internal fun resolveLocalDeviceName(context: Context): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
        val setting =
            runCatching {
                Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            }.getOrNull()
        if (!setting.isNullOrBlank()) return setting.trim()
    }
    val manufacturer = Build.MANUFACTURER.orEmpty().trim()
    val model = Build.MODEL.orEmpty().trim()
    return when {
        model.startsWith(manufacturer, ignoreCase = true) || manufacturer.isEmpty() -> model
        else -> "$manufacturer $model"
    }
}
