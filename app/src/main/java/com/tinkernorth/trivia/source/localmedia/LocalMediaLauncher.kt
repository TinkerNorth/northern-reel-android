// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.localmedia

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.net.toUri
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.ui.common.openExternalMediaIntent
import com.tinkernorth.trivia.ui.player.LocalMoviePlayerActivity
import javax.inject.Inject
import javax.inject.Singleton

/** Human-readable player name shown in launch handoff and Settings for each [LocalPlayerTarget]. */
val LocalPlayerTarget.displayLabel: String
    get() =
        when (this) {
            LocalPlayerTarget.BUILT_IN -> "Built-in 4K Player"
            LocalPlayerTarget.VLC -> "VLC"
            LocalPlayerTarget.MPV -> "mpv"
            LocalPlayerTarget.NOVA -> "Nova Video Player"
            LocalPlayerTarget.JUST_PLAYER -> "Just Player"
            LocalPlayerTarget.MX_PLAYER -> "MX Player"
            LocalPlayerTarget.SYSTEM_CHOOSER -> "Video Player"
        }

/**
 * Launches local storage, USB, and WebDAV NAS movies using either the built-in 4K Media3 ExoPlayer
 * ([LocalMoviePlayerActivity]) or an external Android TV video player (VLC, mpv, Nova, Just Player,
 * MX Player, or the system chooser) via [openExternalMediaIntent].
 */
@Singleton
class LocalMediaLauncher internal constructor(
    private val preferencesStore: SlideshowPreferencesStore,
    private val launchDelegate: LaunchDelegate,
) {
    @Inject
    constructor(
        preferencesStore: SlideshowPreferencesStore,
    ) : this(
        preferencesStore = preferencesStore,
        launchDelegate = PlatformLaunchDelegate,
    )

    /**
     * Launches [movie] in the host's configured [LocalPlayerTarget] (or [explicitTarget] when
     * supplied). Passes [authHeader] only to the built-in ExoPlayer for authenticated WebDAV streams.
     */
    fun launchMovie(
        context: Context,
        movie: SourceMovie,
        authHeader: String? = null,
        explicitTarget: LocalPlayerTarget? = null,
    ): SourceLaunchResult {
        if (movie.isDemo) return SourceLaunchResult.DemoPreview(movie.name)
        val uriString =
            movie.externalPlaybackUri?.trim()?.takeIf { it.isNotEmpty() }
                ?: return SourceLaunchResult.Failed(MediaSourceKind.LOCAL_MEDIA, ERROR_MISSING_URI)
        val target = explicitTarget ?: preferencesStore.state.value.localPlayerTarget
        return when (target) {
            LocalPlayerTarget.BUILT_IN -> launchBuiltInPlayer(context, uriString, movie.name, authHeader)
            else -> launchExternalPlayer(context, uriString, target)
        }
    }

    /** Returns external [LocalPlayerTarget] apps currently installed on this Android TV device. */
    fun installedExternalPlayers(context: Context): List<LocalPlayerTarget> =
        EXTERNAL_PLAYER_TARGETS.filter { target ->
            candidatePackagesFor(target).any { pkg -> launchDelegate.isPackageInstalled(context, pkg) }
        }

    private fun launchBuiltInPlayer(
        context: Context,
        uriString: String,
        title: String,
        authHeader: String?,
    ): SourceLaunchResult =
        launchDelegate.launchBuiltIn(context, uriString, title, authHeader).fold(
            onSuccess = {
                SourceLaunchResult.Launched(MediaSourceKind.LOCAL_MEDIA, LocalPlayerTarget.BUILT_IN.displayLabel)
            },
            onFailure = { error ->
                Log.w(TAG, "Failed to start built-in local movie player: ${error.message}")
                SourceLaunchResult.Failed(MediaSourceKind.LOCAL_MEDIA, error.message ?: ERROR_BUILT_IN_LAUNCH)
            },
        )

    private fun launchExternalPlayer(
        context: Context,
        uriString: String,
        target: LocalPlayerTarget,
    ): SourceLaunchResult {
        val packages = candidatePackagesFor(target)
        val launched =
            if (packages.isEmpty()) {
                launchDelegate.launchExternalMedia(context, uriString, VIDEO_MIME_TYPE, targetPackage = null)
            } else {
                packages.any { pkg ->
                    launchDelegate.launchExternalMedia(context, uriString, VIDEO_MIME_TYPE, targetPackage = pkg)
                }
            }
        return when {
            launched -> SourceLaunchResult.Launched(MediaSourceKind.LOCAL_MEDIA, target.displayLabel)
            target.packageName != null -> SourceLaunchResult.AppNotInstalled(MediaSourceKind.LOCAL_MEDIA, target.displayLabel)
            else -> SourceLaunchResult.Failed(MediaSourceKind.LOCAL_MEDIA, ERROR_NO_EXTERNAL_PLAYER)
        }
    }

    internal interface LaunchDelegate {
        fun launchBuiltIn(
            context: Context,
            mediaUri: String,
            title: String,
            authHeader: String?,
        ): Result<Unit>

        fun launchExternalMedia(
            context: Context,
            mediaUri: String,
            mimeType: String,
            targetPackage: String?,
        ): Boolean

        fun isPackageInstalled(
            context: Context,
            packageName: String,
        ): Boolean
    }

    private object PlatformLaunchDelegate : LaunchDelegate {
        override fun launchBuiltIn(
            context: Context,
            mediaUri: String,
            title: String,
            authHeader: String?,
        ): Result<Unit> {
            val intent =
                LocalMoviePlayerActivity.createIntent(
                    context = context,
                    mediaUri = mediaUri,
                    title = title,
                    authHeader = authHeader,
                )
            if (context !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching { context.startActivity(intent) }
        }

        override fun launchExternalMedia(
            context: Context,
            mediaUri: String,
            mimeType: String,
            targetPackage: String?,
        ): Boolean =
            openExternalMediaIntent(
                context = context,
                uri = mediaUri.toUri(),
                mimeType = mimeType,
                targetPackage = targetPackage,
            )

        // Package visibility for every supported external video player is declared in <queries>.
        @SuppressLint("QueryPermissionsNeeded")
        override fun isPackageInstalled(
            context: Context,
            packageName: String,
        ): Boolean =
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(packageName, 0)
                }
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
    }

    companion object {
        const val VIDEO_MIME_TYPE = "video/*"
        private const val MX_PLAYER_PRO_PACKAGE = "com.mxtech.videoplayer.pro"
        private const val TAG = "LocalMediaLauncher"
        private const val ERROR_MISSING_URI = "Movie has no playable local or WebDAV URI"
        private const val ERROR_BUILT_IN_LAUNCH = "Unable to start built-in video player"
        private const val ERROR_NO_EXTERNAL_PLAYER = "No video player is available on this device"

        private val EXTERNAL_PLAYER_TARGETS =
            listOf(
                LocalPlayerTarget.VLC,
                LocalPlayerTarget.MPV,
                LocalPlayerTarget.NOVA,
                LocalPlayerTarget.JUST_PLAYER,
                LocalPlayerTarget.MX_PLAYER,
            )

        internal fun candidatePackagesFor(target: LocalPlayerTarget): List<String> =
            when (target) {
                LocalPlayerTarget.MX_PLAYER -> listOfNotNull(target.packageName, MX_PLAYER_PRO_PACKAGE)
                else -> listOfNotNull(target.packageName)
            }
    }
}
