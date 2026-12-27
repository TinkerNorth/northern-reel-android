// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.settings

import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.source.localmedia.LocalMediaRepository
import com.tinkernorth.trivia.source.store.CrashReportingStore
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.source.system.LOCAL_NETWORK_PERMISSION
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import com.tinkernorth.trivia.source.update.UpdateNotices
import com.tinkernorth.trivia.ui.common.BaseScreenActivity
import com.tinkernorth.trivia.ui.common.DisplayCapabilitiesInfo
import com.tinkernorth.trivia.ui.common.TransitionPreviewArgs
import com.tinkernorth.trivia.ui.common.TriviaNavigator
import com.tinkernorth.trivia.ui.common.TvDisplayManager
import com.tinkernorth.trivia.ui.common.isTelevision
import com.tinkernorth.trivia.ui.kit.TvBringIntoViewSpec
import com.tinkernorth.trivia.ui.kit.TvQrDialog
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import com.tinkernorth.trivia.ui.update.openUpdate
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 2-column 10-foot Dish Android TV Settings screen covering Connections, Playback, Pre-show,
 * Display and 4K, Updates (GitHub flavor), Setup and help, and About.
 */
@AndroidEntryPoint
class SettingsActivity : BaseScreenActivity() {
    @Inject lateinit var slideshow: SlideshowPreferencesStore

    @Inject lateinit var crashReporting: CrashReportingStore

    @Inject lateinit var updateNotices: UpdateNotices

    @Inject lateinit var localMedia: LocalMediaRepository

    private val viewModel: SettingsViewModel by viewModels()
    private val nav by lazy { TriviaNavigator(this) }

    private var capabilitiesState by mutableStateOf<DisplayCapabilitiesInfo?>(null)
    private var updateQrUrl by mutableStateOf<String?>(null)
    private var pendingTriviaCheckAddress: String? = null

    private val localNetworkPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            val pending = pendingTriviaCheckAddress
            pendingTriviaCheckAddress = null
            viewModel.checkConnection(pending)
        }

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyDisplayPreferences()

        setTvComposeContent {
            CinemaTheme {
                CompositionLocalProvider(LocalBringIntoViewSpec provides TvBringIntoViewSpec) {
                    val serverUiState by viewModel.uiState.collectAsStateWithLifecycle()
                    val activeSourceKind by viewModel.activeSourceKind.collectAsStateWithLifecycle()
                    val connectedSources by viewModel.connectedSources.collectAsStateWithLifecycle()
                    val slideshowPrefs by slideshow.state.collectAsStateWithLifecycle()
                    val crashEnabled by crashReporting.state.collectAsStateWithLifecycle()
                    val updateStatus by updateNotices.status.collectAsStateWithLifecycle()
                    val caps = capabilitiesState ?: TvDisplayManager.inspectCapabilities(this)
                    val installedExternalPlayers =
                        remember(this) {
                            localMedia.installedExternalPlayers(this).toSet()
                        }

                    SettingsScreen(
                        model =
                            SettingsScreenModel(
                                serverState = serverUiState,
                                activeSourceKind = activeSourceKind,
                                connectedSources = connectedSources,
                                installedExternalPlayers = installedExternalPlayers,
                                slideshowPrefs = slideshowPrefs,
                                displayCapabilities = caps,
                                crashReportingEnabled = crashEnabled,
                                updatesSupported = updateNotices.supported,
                                updateStatus = updateStatus,
                            ),
                        actions =
                            SettingsScreenActions(
                                onOpenConnections = ::openConnections,
                                onSetRemoteAutoPlay = { slideshow.setJellyfinRemoteAutoPlay(it) },
                                onSetLocalPlayerTarget = { slideshow.setLocalPlayerTarget(it) },
                                onChangeTriviaServer = viewModel::changeServer,
                                onUseDefaultServer = viewModel::useDefaultServer,
                                onCheckConnection = ::checkTriviaServerConnection,
                                onCheckServerAddress = ::checkTriviaServerAddress,
                                onClearConnectionCheck = viewModel::clearConnectionCheck,
                                onSetMusicLevel = { slideshow.setMusicLevel(it) },
                                onSetSecondsPerSlide = { slideshow.setSecondsPerSlide(it) },
                                onSetSlideTheme = { slideshow.setSlideTheme(it) },
                                onSetShowCountdownBadge = { slideshow.setShowCountdownBadge(it) },
                                onSetTransitionEnabled = { slideshow.setTransitionEnabled(it) },
                                onSetChimesEnabled = { slideshow.setChimesEnabled(it) },
                                onSetVoiceEnabled = { slideshow.setVoiceAnnouncementEnabled(it) },
                                onPreviewTransition = ::previewTransition,
                                onSetPreferHighestResolution = { enabled ->
                                    slideshow.setPreferHighestResolution(enabled)
                                    applyDisplayPreferences()
                                },
                                onSetWideColorGamut = { enabled ->
                                    slideshow.setWideColorGamutEnabled(enabled)
                                    applyDisplayPreferences()
                                },
                                onSetUpdateChecksEnabled = { updateNotices.setChecksEnabled(it) },
                                onCheckUpdatesNow = { updateNotices.checkNow() },
                                onOpenUpdate = ::handleOpenUpdate,
                                onOpenWelcomeGuide = ::openWelcomeGuide,
                                onOpenSupport = { nav.toDonate() },
                                onOpenLicenses = { nav.toLicenses() },
                                onSetCrashReporting = { crashReporting.setEnabled(it) },
                            ),
                    )

                    updateQrUrl?.let { qrUrl ->
                        TvQrDialog(
                            title = getString(R.string.settings_update_download_title),
                            url = qrUrl,
                            onDismiss = { updateQrUrl = null },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        applyDisplayPreferences()
    }

    private fun applyDisplayPreferences() {
        val prefs = slideshow.state.value
        TvDisplayManager.configureWindow(
            activity = this,
            preferHighestResolution = prefs.preferHighestResolution,
            wideColorGamut = prefs.wideColorGamutEnabled,
        )
        capabilitiesState = TvDisplayManager.inspectCapabilities(this)
    }

    private fun openConnections() {
        nav.toConnections(finishOnConnect = false)
    }

    private fun openWelcomeGuide() {
        nav.toWelcomeGuide()
    }

    private fun checkTriviaServerConnection() {
        if (viewModel.serverNeedsLocalNetworkPermission && !hasLocalNetworkPermission(this)) {
            pendingTriviaCheckAddress = null
            localNetworkPermission.launch(LOCAL_NETWORK_PERMISSION)
        } else {
            viewModel.checkConnection()
        }
    }

    private fun checkTriviaServerAddress(rawAddress: String) {
        if (viewModel.addressNeedsLocalNetworkPermission(rawAddress) && !hasLocalNetworkPermission(this)) {
            pendingTriviaCheckAddress = rawAddress
            localNetworkPermission.launch(LOCAL_NETWORK_PERMISSION)
        } else {
            viewModel.checkConnection(rawAddress)
        }
    }

    private fun previewTransition() {
        nav.toTransitionPreview(TransitionPreviewArgs())
    }

    private fun handleOpenUpdate(downloadUrl: String) {
        if (isTelevision()) {
            updateQrUrl = getString(R.string.url_latest_release)
        } else {
            openUpdate(downloadUrl)
        }
    }
}
