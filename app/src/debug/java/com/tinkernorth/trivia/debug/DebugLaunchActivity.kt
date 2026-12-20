// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.debug

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.lifecycle.lifecycleScope
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovie
import com.tinkernorth.trivia.core.net.ServerAddress
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.databinding.ActivityDebugLaunchBinding
import com.tinkernorth.trivia.source.catalog.CatalogSource
import com.tinkernorth.trivia.source.catalog.CatalogState
import com.tinkernorth.trivia.source.catalog.isSettled
import com.tinkernorth.trivia.source.jellyfin.DemoMoviesCatalog
import com.tinkernorth.trivia.source.session.SessionCoordinator
import com.tinkernorth.trivia.source.store.ServerStore
import com.tinkernorth.trivia.ui.common.BaseScreenActivity
import com.tinkernorth.trivia.ui.common.EndHandoffArgs
import com.tinkernorth.trivia.ui.common.HandoffMovieRef
import com.tinkernorth.trivia.ui.common.TransitionPreviewArgs
import com.tinkernorth.trivia.ui.common.TriviaNavigator
import com.tinkernorth.trivia.ui.end.EndActivity
import com.tinkernorth.trivia.ui.menu.MainActivity
import com.tinkernorth.trivia.ui.player.PlayerActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Debug builds only: sets the server and starts a pack or TV screen straight from adb, for trying
 * a server and for deterministic emulator verification; the menus are the way in otherwise.
 *
 *     adb shell am start -n com.tinkernorth.trivia/.debug.DebugLaunchActivity \
 *         --es server http://127.0.0.1:8787 --es pack sample-movie-night
 *
 *     adb shell am start -n com.tinkernorth.trivia/.debug.DebugLaunchActivity \
 *         --es screen transition_feature
 *
 * `screen` opens a specific TV screen directly (`welcome`, `demo_lobby`, `connections`,
 * `sources_hub`, `jellyfin_connect`, `plex_connect`, `emby_connect`, `kodi_connect`,
 * `local_connect`, `stremio_connect`, `show_setup`, `transition_preview`, `transition_phones`,
 * `transition_feature`, `settings`, `end_handoff`).
 * `server`, when given, becomes the app's server, as Settings would set it. `pack` is the id of
 * the catalog entry to prepare; the player then opens on its preparation. Without `pack` the player
 * opens on the trivia in progress, read back if the app was closed, or with `--ez menu true` the
 * main menu opens instead.
 *
 * Marker: lint's splash screen check goes by the class name, and "Launch" reads to it as a launch
 * screen. This is an adb entry point in debug builds that never shows a splash, under the name the
 * documented adb command uses.
 */
@SuppressLint("CustomSplashScreen")
@AndroidEntryPoint
class DebugLaunchActivity : BaseScreenActivity() {
    @Inject lateinit var servers: ServerStore

    @Inject lateinit var catalog: CatalogSource

    @Inject lateinit var coordinator: SessionCoordinator

    private lateinit var binding: ActivityDebugLaunchBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = setScaffoldContent(ActivityDebugLaunchBinding::inflate)
        // Made again (the screen turned): the launch it was asked for is already under way.
        if (savedInstanceState != null) return

        val screen = intent.getStringExtra(EXTRA_SCREEN)?.trim()?.lowercase()
        if (!screen.isNullOrEmpty() && launchDebugScreen(screen)) return

        val server = intent.getStringExtra(EXTRA_SERVER)
        if (server != null && servers.setAddress(server) !is ServerAddress.Valid) {
            report(getString(R.string.debug_launch_bad_server, server))
            return
        }
        val packId = intent.getStringExtra(EXTRA_PACK)
        if (packId == null) {
            if (intent.getBooleanExtra(EXTRA_MENU, false)) TriviaNavigator(this).toMainMenu() else openPlayer()
            return
        }
        binding.tvStatus.setText(R.string.debug_launch_loading)
        catalog.refresh()
        lifecycleScope.launch { startPack(packId) }
    }

    private fun launchDebugScreen(screen: String): Boolean {
        SOURCE_SCREEN_TARGETS[screen]?.let { sourceKind ->
            openConnections(sourceKind)
            return true
        }
        return when (screen) {
            SCREEN_WELCOME -> {
                openMainScreen(MainActivity.SCREEN_WELCOME)
                true
            }
            SCREEN_DEMO_LOBBY, SCREEN_LOBBY -> {
                openMainScreen(MainActivity.SCREEN_LOBBY)
                true
            }
            SCREEN_CONNECTIONS, SCREEN_SOURCES_HUB -> {
                openConnections(initialSource = null)
                true
            }
            SCREEN_SHOW_SETUP, MainActivity.SCREEN_SETUP -> {
                openMainScreen(MainActivity.SCREEN_SETUP)
                true
            }
            SCREEN_TRANSITION_PREVIEW -> {
                openTransitionPreview()
                true
            }
            SCREEN_TRANSITION_PHONES -> {
                openTransitionDebug(PlayerActivity.DEBUG_ACT_PHONES)
                true
            }
            SCREEN_TRANSITION_FEATURE -> {
                openTransitionDebug(PlayerActivity.DEBUG_ACT_FEATURE)
                true
            }
            SCREEN_SETTINGS -> {
                TriviaNavigator(this).toSettings()
                finish()
                true
            }
            SCREEN_END_HANDOFF -> {
                openEndHandoffDebug()
                true
            }
            else -> false
        }
    }

    private fun openConnections(initialSource: MediaSourceKind?) {
        TriviaNavigator(this).toConnections(initialSource = initialSource)
        finish()
    }

    private fun openMainScreen(initialScreen: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_INITIAL_SCREEN, initialScreen),
        )
        finish()
    }

    private fun openTransitionPreview() {
        val movie = debugFixtureMovie()
        TriviaNavigator(this).toTransitionPreview(
            TransitionPreviewArgs(
                movie = debugMovieRef(movie),
                movieSubtitle = movieSubtitleOf(movie),
                posterUrl = movie.primaryImageUrl,
            ),
        )
        finish()
    }

    private fun openTransitionDebug(debugAct: String) {
        val movie = debugFixtureMovie()
        val subtitle = movieSubtitleOf(movie)
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(TriviaNavigator.EXTRA_PREVIEW_TRANSITION, true)
                .putExtra(TriviaNavigator.EXTRA_PREVIEW_MOVIE_TITLE, movie.name)
                .putExtra(TriviaNavigator.EXTRA_PREVIEW_MOVIE_SUBTITLE, subtitle)
                .putExtra(TriviaNavigator.EXTRA_PREVIEW_BACKDROP_URL, movie.backdropImageUrl)
                .putExtra(TriviaNavigator.EXTRA_PREVIEW_POSTER_URL, movie.primaryImageUrl)
                .putExtra(TriviaNavigator.EXTRA_PREVIEW_MOVIE_ID, movie.id)
                .putExtra(TriviaNavigator.EXTRA_PREVIEW_SOURCE_KIND, MediaSourceKind.JELLYFIN.storageKey)
                .putExtra(PlayerActivity.EXTRA_DEBUG_TRANSITION_ACT, debugAct),
        )
        finish()
    }

    private fun openEndHandoffDebug() {
        val movie = debugFixtureMovie()
        val outcome = intent.getStringExtra(EXTRA_OUTCOME)?.trim()?.takeIf { it.isNotEmpty() } ?: EndActivity.OUTCOME_LAUNCHED
        val failureReason = intent.getStringExtra(EXTRA_FAILURE_REASON)?.trim()?.takeIf { it.isNotEmpty() }
        TriviaNavigator(this).toEnd(
            EndHandoffArgs(
                launchOutcome = outcome,
                movie = debugMovieRef(movie),
                playerLabel = getString(R.string.sources_name_jellyfin),
                failureReason = failureReason,
            ),
        )
        finish()
    }

    private fun debugMovieRef(movie: JellyfinMovie): HandoffMovieRef =
        HandoffMovieRef(
            id = movie.id,
            title = movie.name,
            backdropUrl = movie.backdropImageUrl,
            sourceKind = MediaSourceKind.JELLYFIN,
        )

    private fun debugFixtureMovie(): JellyfinMovie = DemoMoviesCatalog.byId(DEMO_SHOWCASE_MOVIE_ID) ?: DemoMoviesCatalog.all().first()

    private fun movieSubtitleOf(movie: JellyfinMovie): String? =
        listOfNotNull(
            movie.year?.toString(),
            movie.officialRating?.takeIf(String::isNotBlank),
            movie.formattedRuntime(),
        ).joinToString(separator = " · ").ifEmpty { null }

    private suspend fun startPack(packId: String) {
        when (val loaded = catalog.state.first { it.isSettled }) {
            is CatalogState.Ready -> {
                val entry = loaded.catalog.packs.firstOrNull { it.id == packId && !it.disabled }
                if (entry == null) {
                    report(getString(R.string.debug_launch_no_pack, packId))
                } else {
                    coordinator.start(entry, loaded.catalog)
                    openPlayer()
                }
            }
            is CatalogState.Failed -> report(getString(R.string.debug_launch_catalog_failed, loaded.problem.name))
            CatalogState.Idle, CatalogState.Loading -> Unit
        }
    }

    private fun openPlayer() {
        TriviaNavigator(this).toPlayer()
        finish()
    }

    private fun report(status: String) {
        Log.w(TAG, status)
        binding.tvStatus.text = status
    }

    companion object {
        const val EXTRA_SERVER = "server"
        const val EXTRA_PACK = "pack"
        const val EXTRA_MENU = "menu"
        const val EXTRA_SCREEN = "screen"
        const val EXTRA_OUTCOME = "outcome"
        const val EXTRA_FAILURE_REASON = "failure_reason"

        const val SCREEN_WELCOME = "welcome"
        const val SCREEN_LOBBY = "lobby"
        const val SCREEN_DEMO_LOBBY = "demo_lobby"
        const val SCREEN_CONNECTIONS = "connections"
        const val SCREEN_SOURCES_HUB = "sources_hub"
        const val SCREEN_JELLYFIN = "jellyfin"
        const val SCREEN_JELLYFIN_CONNECT = "jellyfin_connect"
        const val SCREEN_PLEX_CONNECT = "plex_connect"
        const val SCREEN_EMBY_CONNECT = "emby_connect"
        const val SCREEN_KODI_CONNECT = "kodi_connect"
        const val SCREEN_LOCAL_CONNECT = "local_connect"
        const val SCREEN_STREMIO_CONNECT = "stremio_connect"
        const val SCREEN_SHOW_SETUP = "show_setup"
        const val SCREEN_TRANSITION_PREVIEW = "transition_preview"
        const val SCREEN_TRANSITION_PHONES = "transition_phones"
        const val SCREEN_TRANSITION_FEATURE = "transition_feature"
        const val SCREEN_SETTINGS = "settings"
        const val SCREEN_END_HANDOFF = "end_handoff"

        private val SOURCE_SCREEN_TARGETS =
            mapOf(
                SCREEN_JELLYFIN to MediaSourceKind.JELLYFIN,
                SCREEN_JELLYFIN_CONNECT to MediaSourceKind.JELLYFIN,
                SCREEN_PLEX_CONNECT to MediaSourceKind.PLEX,
                SCREEN_EMBY_CONNECT to MediaSourceKind.EMBY,
                SCREEN_KODI_CONNECT to MediaSourceKind.KODI,
                SCREEN_LOCAL_CONNECT to MediaSourceKind.LOCAL_MEDIA,
                SCREEN_STREMIO_CONNECT to MediaSourceKind.STREMIO,
            )

        private const val DEMO_SHOWCASE_MOVIE_ID = "demo:chrono-drift"
        private const val TAG = "DebugLaunchActivity"
    }
}
