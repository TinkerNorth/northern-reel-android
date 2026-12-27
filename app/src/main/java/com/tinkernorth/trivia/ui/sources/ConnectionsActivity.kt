// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.isRealSource
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.source.system.LOCAL_NETWORK_PERMISSION
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import com.tinkernorth.trivia.ui.common.BaseScreenActivity
import com.tinkernorth.trivia.ui.common.TriviaNavigator
import com.tinkernorth.trivia.ui.common.TvDisplayManager
import com.tinkernorth.trivia.ui.kit.TvBringIntoViewSpec
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Dedicated 10-foot Connections activity hosting movie library connections (Jellyfin, Plex, Emby,
 * Kodi, Local/USB/NAS, Stremio) and the Trivia server configuration.
 */
@AndroidEntryPoint
class ConnectionsActivity : BaseScreenActivity() {
    @Inject lateinit var slideshowPreferences: SlideshowPreferencesStore

    private val viewModel: SourcesConnectViewModel by viewModels()
    private var pendingTriviaCheckAddress: String? = null

    private val localNetworkPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            val pending = pendingTriviaCheckAddress
            pendingTriviaCheckAddress = null
            viewModel.checkTriviaServer(pending)
        }

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyDisplayPreferences()

        val initialSource =
            MediaSourceKind
                .fromStorageKey(intent.getStringExtra(TriviaNavigator.EXTRA_INITIAL_SOURCE))
                ?.takeIf { it.isRealSource }
        val finishOnConnect = intent.getBooleanExtra(TriviaNavigator.EXTRA_FINISH_ON_CONNECT, false)
        val startReconnect = intent.getBooleanExtra(TriviaNavigator.EXTRA_START_RECONNECT, false)

        setTvComposeContent {
            CinemaTheme {
                CompositionLocalProvider(LocalBringIntoViewSpec provides TvBringIntoViewSpec) {
                    SourcesConnectScreen(
                        viewModel = viewModel,
                        initialSource = initialSource,
                        finishOnConnect = finishOnConnect,
                        startReconnect = startReconnect,
                        onCheckTriviaServer = ::checkTriviaServerConnection,
                        onSourceReady = ::finish,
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

    private fun checkTriviaServerConnection(rawAddress: String) {
        if (viewModel.triviaAddressNeedsLocalNetworkPermission(rawAddress) && !hasLocalNetworkPermission(this)) {
            pendingTriviaCheckAddress = rawAddress
            localNetworkPermission.launch(LOCAL_NETWORK_PERMISSION)
        } else {
            viewModel.checkTriviaServer(rawAddress)
        }
    }
}
