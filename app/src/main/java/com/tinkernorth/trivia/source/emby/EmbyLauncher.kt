// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.emby

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.tinkernorth.trivia.core.emby.EmbyClient
import com.tinkernorth.trivia.core.emby.EmbyIntents
import com.tinkernorth.trivia.core.emby.EmbyResult
import com.tinkernorth.trivia.core.emby.EmbyServerConfig
import com.tinkernorth.trivia.core.emby.EmbySession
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
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Launches a selected [SourceMovie] into Emby for Android TV (`tv.emby.embyatv`) or Emby mobile
 * (`com.mb.android` fallback), optionally polling `/emby/Sessions` in the background to trigger
 * `PlayNow` strictly on **this** physical TV device.
 */
@Singleton
class EmbyLauncher internal constructor(
    private val client: EmbyClient,
    private val appScope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val remotePollDelaysMs: List<Long>,
    private val launchDelegate: LaunchDelegate,
    private val localDeviceNameProvider: (Context) -> String = ::resolveEmbyLocalDeviceName,
) {
    @Inject
    constructor(
        client: EmbyClient,
        appScope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(
        client = client,
        appScope = appScope,
        io = io,
        remotePollDelaysMs = DEFAULT_REMOTE_POLL_DELAYS_MS,
        launchDelegate = PlatformLaunchDelegate,
        localDeviceNameProvider = ::resolveEmbyLocalDeviceName,
    )

    private val autoPlayLock = Any()
    private var autoPlayJob: Job? = null

    /**
     * Starts playback of [movie]. Demo items return [SourceLaunchResult.DemoPreview].
     * When [remoteAutoPlay] is true and [config] is present, a background coroutine polls
     * `/emby/Sessions` at 1.5s, 1.5s, 2.0s, 2.0s, and 2.5s after launch and sends `PlayNow`
     * strictly to this TV's local session.
     */
    fun launchMovie(
        context: Context,
        movie: SourceMovie,
        config: EmbyServerConfig?,
        remoteAutoPlay: Boolean,
    ): SourceLaunchResult {
        if (movie.isDemo) return SourceLaunchResult.DemoPreview(movie.name)
        val launched =
            launchDelegate.tryLaunchAndroidTv(context, movie.id, config?.userId)
                ?: launchDelegate.tryLaunchMobile(context, movie.id, config?.userId)
                ?: return SourceLaunchResult.AppNotInstalled(MediaSourceKind.EMBY, PLAYER_EMBY_TV)
        if (launched is SourceLaunchResult.Launched && remoteAutoPlay && config != null) {
            val localDeviceName = localDeviceNameProvider(context)
            scheduleRemoteAutoPlay(config, movie.id, localDeviceName)
        }
        return launched
    }

    private fun scheduleRemoteAutoPlay(
        config: EmbyServerConfig,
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
        config: EmbyServerConfig,
        movieId: String,
        localDeviceName: String,
    ) {
        var lastSessions: List<EmbySession> = emptyList()
        for (waitMs in remotePollDelaysMs) {
            delay(waitMs)
            val sessionsResult = withContext(io) { client.fetchActiveSessions(config) }
            val sessions = (sessionsResult as? EmbyResult.Success)?.value ?: continue
            lastSessions = sessions
            if (EmbyIntents.isAlreadyPlayingTarget(sessions, movieId, config.deviceId, localDeviceName)) return
            val target =
                EmbyIntents.selectLocalEmbyTvSession(
                    sessions = sessions,
                    targetMovieId = movieId,
                    ownDeviceId = config.deviceId,
                    localDeviceName = localDeviceName,
                    userId = config.userId,
                ) ?: continue
            val playResult = withContext(io) { client.sendPlayNow(config, target.sessionId, movieId) }
            if (playResult is EmbyResult.Success) {
                Log.i(
                    TAG,
                    "Triggered Emby remote PlayNow on local session ${target.sessionId} " +
                        "(device=${target.deviceName}, ip=${target.remoteEndPoint})",
                )
                return
            }
        }
        val summary =
            lastSessions.joinToString(separator = "; ") { s ->
                "${s.client}/${s.deviceName}@${s.remoteEndPoint}(rc=${s.supportsRemoteControl})"
            }
        Log.i(TAG, "No local Emby TV session matched '$localDeviceName' in [$summary]; staying in Emby")
    }

    internal interface LaunchDelegate {
        fun tryLaunchAndroidTv(
            context: Context,
            movieId: String,
            userId: String?,
        ): SourceLaunchResult?

        fun tryLaunchMobile(
            context: Context,
            movieId: String,
            userId: String?,
        ): SourceLaunchResult?
    }

    private object PlatformLaunchDelegate : LaunchDelegate {
        override fun tryLaunchAndroidTv(
            context: Context,
            movieId: String,
            userId: String?,
        ): SourceLaunchResult? =
            launchPackage(
                context = context,
                packageName = EmbyIntents.EMBY_TV_PACKAGE,
                movieId = movieId,
                userId = userId,
                playerName = PLAYER_EMBY_TV,
            )

        override fun tryLaunchMobile(
            context: Context,
            movieId: String,
            userId: String?,
        ): SourceLaunchResult? =
            launchPackage(
                context = context,
                packageName = EmbyIntents.EMBY_MOBILE_PACKAGE,
                movieId = movieId,
                userId = userId,
                playerName = PLAYER_EMBY_MOBILE,
            )

        // Package visibility for tv.emby.embyatv and com.mb.android is declared in <queries>.
        @SuppressLint("QueryPermissionsNeeded")
        private fun launchPackage(
            context: Context,
            packageName: String,
            movieId: String,
            userId: String?,
            playerName: String,
        ): SourceLaunchResult? {
            val intent = resolveLaunchIntent(context.packageManager, packageName) ?: return null
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            intent.putExtra(EmbyIntents.EXTRA_ITEM_ID, movieId)
            val cleanUserId = userId?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanUserId != null) {
                intent.putExtra(EmbyIntents.EXTRA_USER_ID, cleanUserId)
            }
            return startSafely(context, intent, SourceLaunchResult.Launched(MediaSourceKind.EMBY, playerName))
        }

        @SuppressLint("QueryPermissionsNeeded")
        private fun resolveLaunchIntent(
            packageManager: PackageManager,
            packageName: String,
        ): Intent? =
            packageManager.getLeanbackLaunchIntentForPackage(packageName)
                ?: packageManager.getLaunchIntentForPackage(packageName)

        private fun startSafely(
            context: Context,
            intent: Intent,
            onSuccess: SourceLaunchResult,
        ): SourceLaunchResult =
            runCatching { context.startActivity(intent) }.fold(
                onSuccess = { onSuccess },
                onFailure = { error ->
                    Log.w(TAG, "Failed to launch Emby client: ${error.message}")
                    SourceLaunchResult.Failed(MediaSourceKind.EMBY, error.message ?: DEFAULT_LAUNCH_ERROR)
                },
            )
    }

    companion object {
        const val PLAYER_EMBY_TV = "Emby for Android TV"
        const val PLAYER_EMBY_MOBILE = "Emby"

        private const val TAG = "EmbyLauncher"
        private const val DEFAULT_LAUNCH_ERROR = "Unable to start Emby"

        // Cumulative timings after launch (~9.5s window while Emby TV connects its session).
        internal val DEFAULT_REMOTE_POLL_DELAYS_MS = listOf(1_500L, 1_500L, 2_000L, 2_000L, 2_500L)
    }
}

/**
 * Computes this device's display name using Android's `Settings.Global.DEVICE_NAME` (API 25+)
 * falling back to `Build.MANUFACTURER` / `Build.MODEL`, matching local Emby Android TV sessions
 * strictly to this physical TV rather than another TV on the network.
 */
internal fun resolveEmbyLocalDeviceName(context: Context): String {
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
