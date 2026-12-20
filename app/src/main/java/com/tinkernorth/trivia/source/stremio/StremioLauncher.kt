// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.stremio

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.net.toUri
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.stremio.StremioDeepLinks
import com.tinkernorth.trivia.ui.common.openExternalMediaIntent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Checks whether Stremio (`com.stremio.one`) is installed and launchable on this device and opens
 * a selected [SourceMovie] via `stremio:///detail/movie/<id>` strictly through the shared
 * [openExternalMediaIntent] helper.
 */
@Singleton
class StremioLauncher internal constructor(
    private val launchDelegate: LaunchDelegate,
) {
    @Inject
    constructor() : this(launchDelegate = PlatformLaunchDelegate)

    /** Returns `true` when `com.stremio.one` is installed and exposes a launchable activity. */
    fun isStremioInstalled(context: Context): Boolean = launchDelegate.isStremioInstalled(context)

    /**
     * Launches [movie] into Stremio (`com.stremio.one`).
     *
     * Demo items return [SourceLaunchResult.DemoPreview]; missing installations return
     * [SourceLaunchResult.AppNotInstalled]; valid movies open `stremio:///detail/movie/<id>`
     * through [openExternalMediaIntent] (falling back to the package launch intent when the app is
     * installed but does not resolve the deep link).
     */
    fun launchMovie(
        context: Context,
        movie: SourceMovie,
    ): SourceLaunchResult {
        if (movie.isDemo) return SourceLaunchResult.DemoPreview(movie.name)
        val deepLink =
            resolveDeepLink(movie)
                ?: return SourceLaunchResult.Failed(MediaSourceKind.STREMIO, ERROR_INVALID_MOVIE_ID)
        if (!launchDelegate.isStremioInstalled(context)) {
            return SourceLaunchResult.AppNotInstalled(MediaSourceKind.STREMIO, PLAYER_NAME_STREMIO)
        }
        if (launchDelegate.tryLaunchDetail(context, deepLink)) {
            return SourceLaunchResult.Launched(MediaSourceKind.STREMIO, PLAYER_NAME_STREMIO)
        }
        return when (val fallback = launchDelegate.tryLaunchPackage(context)) {
            LaunchPackageOutcome.Launched ->
                SourceLaunchResult.Launched(MediaSourceKind.STREMIO, PLAYER_NAME_STREMIO)
            LaunchPackageOutcome.NotInstalled ->
                SourceLaunchResult.AppNotInstalled(MediaSourceKind.STREMIO, PLAYER_NAME_STREMIO)
            is LaunchPackageOutcome.Failed ->
                SourceLaunchResult.Failed(MediaSourceKind.STREMIO, fallback.reason)
        }
    }

    internal fun resolveDeepLink(movie: SourceMovie): String? {
        val explicit =
            movie.externalPlaybackUri
                ?.trim()
                ?.takeIf(StremioDeepLinks::isValidDetailUri)
        if (explicit != null) return explicit
        val preferredId =
            movie.imdbId?.trim()?.takeIf { it.isNotEmpty() }
                ?: movie.id.trim()
        return StremioDeepLinks.movieDetailUriOrNull(preferredId)
    }

    internal sealed interface LaunchPackageOutcome {
        data object Launched : LaunchPackageOutcome

        data object NotInstalled : LaunchPackageOutcome

        data class Failed(
            val reason: String,
        ) : LaunchPackageOutcome
    }

    internal interface LaunchDelegate {
        fun isStremioInstalled(context: Context): Boolean

        fun tryLaunchDetail(
            context: Context,
            deepLink: String,
        ): Boolean

        fun tryLaunchPackage(context: Context): LaunchPackageOutcome
    }

    private object PlatformLaunchDelegate : LaunchDelegate {
        // Package visibility for com.stremio.one is declared in <queries> in the manifest.
        @SuppressLint("QueryPermissionsNeeded")
        override fun isStremioInstalled(context: Context): Boolean = resolveStremioLaunchIntent(context.packageManager) != null

        override fun tryLaunchDetail(
            context: Context,
            deepLink: String,
        ): Boolean =
            openExternalMediaIntent(
                context = context,
                uri = deepLink.toUri(),
                mimeType = null,
                targetPackage = StremioDeepLinks.STREMIO_PACKAGE,
            )

        // Package visibility for com.stremio.one is declared in <queries> in the manifest.
        @SuppressLint("QueryPermissionsNeeded")
        override fun tryLaunchPackage(context: Context): LaunchPackageOutcome {
            val intent =
                resolveStremioLaunchIntent(context.packageManager)
                    ?: return LaunchPackageOutcome.NotInstalled
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching { context.startActivity(intent) }.fold(
                onSuccess = { LaunchPackageOutcome.Launched },
                onFailure = { error ->
                    Log.w(TAG, "Failed to launch Stremio app: ${error.message}")
                    LaunchPackageOutcome.Failed(error.message ?: DEFAULT_LAUNCH_ERROR)
                },
            )
        }

        @SuppressLint("QueryPermissionsNeeded")
        private fun resolveStremioLaunchIntent(packageManager: PackageManager): Intent? =
            packageManager.getLeanbackLaunchIntentForPackage(StremioDeepLinks.STREMIO_PACKAGE)
                ?: packageManager.getLaunchIntentForPackage(StremioDeepLinks.STREMIO_PACKAGE)
    }

    companion object {
        const val PLAYER_NAME_STREMIO = "Stremio"

        private const val TAG = "StremioLauncher"
        private const val ERROR_INVALID_MOVIE_ID = "Invalid Stremio movie identifier"
        private const val DEFAULT_LAUNCH_ERROR = "Unable to start Stremio"
    }
}
