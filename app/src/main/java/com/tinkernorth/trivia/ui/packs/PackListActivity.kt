// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.packs

import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.source.system.LOCAL_NETWORK_PERMISSION
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import com.tinkernorth.trivia.ui.common.BaseScreenActivity
import com.tinkernorth.trivia.ui.common.TransitionPreviewArgs
import com.tinkernorth.trivia.ui.common.TriviaNavigator
import com.tinkernorth.trivia.ui.common.TvDisplayManager
import com.tinkernorth.trivia.ui.kit.TvBringIntoViewSpec
import com.tinkernorth.trivia.ui.menu.MainMenuViewModel
import com.tinkernorth.trivia.ui.menu.ShowSetupActions
import com.tinkernorth.trivia.ui.menu.ShowSetupScreen
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Direct-entry trivia staging screen (reached via [TriviaNavigator.toPackList]).
 * Renders [ShowSetupScreen] in trivia-session mode with the untimed `No timer` default so every
 * path into multi-pack selection, optional timer staging, and slide themes shares one TV UX.
 */
@AndroidEntryPoint
class PackListActivity : BaseScreenActivity() {
    @Inject lateinit var artworkLoader: RemoteArtworkLoader

    @Inject lateinit var slideshowPreferences: SlideshowPreferencesStore

    private val viewModel: MainMenuViewModel by viewModels()
    private val nav by lazy { TriviaNavigator(this) }

    private val localNetworkPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            viewModel.refreshPacks()
        }

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyDisplayPreferences()
        requestPacksRefresh()

        setTvComposeContent {
            CinemaTheme {
                CompositionLocalProvider(LocalBringIntoViewSpec provides TvBringIntoViewSpec) {
                    val mainMenuState by viewModel.uiState.collectAsStateWithLifecycle()
                    val availablePacks by viewModel.availablePacks.collectAsStateWithLifecycle()
                    val slideshowPrefs by viewModel.slideshowPrefs.collectAsStateWithLifecycle()

                    ShowSetupScreen(
                        movie = null,
                        initialPackKey = null,
                        packsState = availablePacks,
                        slideshowPrefs = slideshowPrefs,
                        activeShowTitle = mainMenuState.resume?.packTitle,
                        artworkLoader = artworkLoader,
                        actions =
                            ShowSetupActions(
                                onRefreshPacks = ::requestPacksRefresh,
                                onSelectTheme = { viewModel.setSlideTheme(it) },
                                onSetTransitionEnabled = { viewModel.setTransitionEnabled(it) },
                                onChangeMovie = { nav.toMainMenu() },
                                onStartMovieNight = { entries, showtimeMs, themeChoice ->
                                    viewModel.startMovieNight(
                                        movie = null,
                                        selectedEntries = entries,
                                        showtimeMs = showtimeMs,
                                        themeChoice = themeChoice,
                                    )
                                    nav.toPlayer()
                                },
                                onPlayNow = {},
                                onPreviewTransition = {
                                    nav.toTransitionPreview(TransitionPreviewArgs())
                                },
                            ),
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        applyDisplayPreferences()
    }

    private fun applyDisplayPreferences() {
        val prefs = slideshowPreferences.state.value
        TvDisplayManager.configureWindow(
            activity = this,
            preferHighestResolution = prefs.preferHighestResolution,
            wideColorGamut = prefs.wideColorGamutEnabled,
        )
    }

    private fun requestPacksRefresh() {
        if (viewModel.triviaServerNeedsLocalNetworkPermission && !hasLocalNetworkPermission(this)) {
            localNetworkPermission.launch(LOCAL_NETWORK_PERMISSION)
        } else {
            viewModel.refreshPacks()
        }
    }
}
