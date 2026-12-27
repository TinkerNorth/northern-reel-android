// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLaunchResult
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.source.localmedia.DeviceVideoScanner
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import com.tinkernorth.trivia.source.system.LOCAL_NETWORK_PERMISSION
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import com.tinkernorth.trivia.ui.common.BaseScreenActivity
import com.tinkernorth.trivia.ui.common.HandoffMovieRef
import com.tinkernorth.trivia.ui.common.TransitionPreviewArgs
import com.tinkernorth.trivia.ui.common.TriviaNavigator
import com.tinkernorth.trivia.ui.common.TvDisplayManager
import com.tinkernorth.trivia.ui.common.animationsDisabled
import com.tinkernorth.trivia.ui.common.isTelevision
import com.tinkernorth.trivia.ui.common.toHandoffMovieRef
import com.tinkernorth.trivia.ui.kit.TvBringIntoViewSpec
import com.tinkernorth.trivia.ui.kit.TvQrDialog
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import com.tinkernorth.trivia.ui.update.UpdatePillCopy
import com.tinkernorth.trivia.ui.welcome.WelcomeScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

private sealed interface MainDestination {
    data object Welcome : MainDestination

    data object Home : MainDestination

    data class ShowSetup(
        val movie: SourceMovie?,
        val initialPackKey: String? = null,
    ) : MainDestination
}

private data class MovieLaunchError(
    val movieTitle: String,
    val message: String,
)

/**
 * Single-window 4K Android TV host for the Trivia-first Home experience: transitions calmly
 * between first-run Welcome, Trivia-first / Movie Night Home, and 2-column Show Setup while
 * forwarding Connections management to [TriviaNavigator.toConnections].
 */
@AndroidEntryPoint
class MainActivity : BaseScreenActivity() {
    @Inject lateinit var artworkLoader: RemoteArtworkLoader

    @Inject lateinit var slideshowPreferences: SlideshowPreferencesStore

    private val viewModel: MainMenuViewModel by viewModels()
    private val nav by lazy { TriviaNavigator(this) }
    private var destinationState by mutableStateOf<MainDestination>(MainDestination.Home)
    private var artworkRetryKey by mutableIntStateOf(0)
    private var localNetworkPermanentlyDenied by mutableStateOf(false)
    private var storagePermanentlyDenied by mutableStateOf(false)
    private var lastLocalNetworkGranted: Boolean? = null
    private var lastStorageGranted: Boolean? = null
    private var requestedLocalNetForPacks = false
    private var pendingLocalNetRefreshPacks = false
    private var pendingLocalNetRetryMovies = false

    private val localNetworkPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onLocalNetworkPermissionResult)

    private val storagePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onStoragePermissionResult)

    private val voiceSearchLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            when (val outcome = extractVoiceTranscript(result.resultCode, result.data)) {
                is VoiceRecognitionOutcome.Transcript ->
                    viewModel.onVoiceSearchResult(outcome.text)
                VoiceRecognitionOutcome.NoMatch ->
                    viewModel.onVoiceSearchFeedback(VoiceSearchFeedback.NoMatch)
                VoiceRecognitionOutcome.Offline ->
                    viewModel.onVoiceSearchFeedback(VoiceSearchFeedback.Offline)
                VoiceRecognitionOutcome.Error ->
                    viewModel.onVoiceSearchFeedback(VoiceSearchFeedback.Error)
                VoiceRecognitionOutcome.Cancelled -> Unit
            }
        }

    private val clockChanges =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) = viewModel.onClockChanged()
        }

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // Must run before super.onCreate so core-splashscreen swaps Theme.App.Starting cleanly.
        installSplashScreen()
        super.onCreate(savedInstanceState)
        applyDisplayPreferences()
        if (savedInstanceState == null) {
            destinationState = initialDestination(intent)
        }

        setTvComposeContent {
            CinemaTheme {
                CompositionLocalProvider(LocalBringIntoViewSpec provides TvBringIntoViewSpec) {
                    MainHomeRoot(
                        destination = destinationState,
                        onNavigate = { destinationState = it },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        destinationState = initialDestination(intent)
    }

    override fun onStart() {
        super.onStart()
        applyDisplayPreferences()
        ContextCompat.registerReceiver(
            this,
            clockChanges,
            IntentFilter(Intent.ACTION_TIME_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        viewModel.onClockChanged()

        val localNetGranted = hasLocalNetworkPermission(this)
        val storageGranted = DeviceVideoScanner.hasStoragePermission(this)
        val localNetBecameGranted = lastLocalNetworkGranted == false && localNetGranted
        val storageBecameGranted = lastStorageGranted == false && storageGranted
        lastLocalNetworkGranted = localNetGranted
        lastStorageGranted = storageGranted

        if (localNetGranted) localNetworkPermanentlyDenied = false
        if (storageGranted) storagePermanentlyDenied = false

        val shouldRetryLocalNet =
            localNetGranted &&
                (
                    localNetBecameGranted ||
                        viewModel.sourcesNeedingPermission(SourceLoadFailureReason.LocalNetworkRequired).isNotEmpty()
                )
        val shouldRetryStorage =
            storageGranted &&
                (
                    storageBecameGranted ||
                        viewModel.sourcesNeedingPermission(SourceLoadFailureReason.StoragePermissionRequired).isNotEmpty()
                )

        if (shouldRetryLocalNet || shouldRetryStorage) {
            artworkRetryKey += 1
        }
        if (shouldRetryLocalNet) {
            viewModel.refreshPacks()
            viewModel.retryFailedSources(SourceLoadFailureReason.LocalNetworkRequired)
        }
        if (shouldRetryStorage) {
            viewModel.retryFailedSources(SourceLoadFailureReason.StoragePermissionRequired)
        }

        if (viewModel.triviaServerNeedsLocalNetworkPermission && !localNetGranted) {
            if (!requestedLocalNetForPacks) {
                requestedLocalNetForPacks = true
                pendingLocalNetRefreshPacks = true
                localNetworkPermission.launch(LOCAL_NETWORK_PERMISSION)
            }
        } else {
            viewModel.ensurePacksLoaded()
        }
        viewModel.ensureMoviesLoaded()
    }

    override fun onStop() {
        unregisterReceiver(clockChanges)
        super.onStop()
    }

    private fun onLocalNetworkPermissionResult(granted: Boolean) {
        val retryPacks = pendingLocalNetRefreshPacks
        val retryMovies = pendingLocalNetRetryMovies
        pendingLocalNetRefreshPacks = false
        pendingLocalNetRetryMovies = false
        val nowGranted = granted || hasLocalNetworkPermission(this)
        lastLocalNetworkGranted = nowGranted
        if (nowGranted) {
            localNetworkPermanentlyDenied = false
            artworkRetryKey += 1
            viewModel.refreshPacks()
            if (retryMovies || viewModel.activeSourceNeedsLocalNetworkPermission) {
                viewModel.retryFailedSources(SourceLoadFailureReason.LocalNetworkRequired)
            }
            viewModel.ensureMoviesLoaded()
        } else {
            localNetworkPermanentlyDenied =
                !ActivityCompat.shouldShowRequestPermissionRationale(this, LOCAL_NETWORK_PERMISSION)
            if (retryPacks) viewModel.refreshPacks()
        }
    }

    private fun onStoragePermissionResult(granted: Boolean) {
        val nowGranted = granted || DeviceVideoScanner.hasStoragePermission(this)
        lastStorageGranted = nowGranted
        if (nowGranted) {
            storagePermanentlyDenied = false
            artworkRetryKey += 1
            viewModel.retryFailedSources(SourceLoadFailureReason.StoragePermissionRequired)
        } else {
            storagePermanentlyDenied =
                !ActivityCompat.shouldShowRequestPermissionRationale(this, requiredVideoStoragePermission())
        }
    }

    private fun refreshPacksWithPermissionCheck() {
        if (viewModel.triviaServerNeedsLocalNetworkPermission && !hasLocalNetworkPermission(this)) {
            requestedLocalNetForPacks = true
            pendingLocalNetRefreshPacks = true
            localNetworkPermission.launch(LOCAL_NETWORK_PERMISSION)
        } else {
            viewModel.refreshPacks()
        }
    }

    private fun requestLocalNetworkForMovies() {
        if (!hasLocalNetworkPermission(this)) {
            pendingLocalNetRetryMovies = true
            localNetworkPermission.launch(LOCAL_NETWORK_PERMISSION)
        } else {
            viewModel.retryFailedSources(SourceLoadFailureReason.LocalNetworkRequired)
        }
    }

    private fun requestStorageForMovies() {
        if (!DeviceVideoScanner.hasStoragePermission(this)) {
            storagePermission.launch(requiredVideoStoragePermission())
        } else {
            viewModel.retryFailedSources(SourceLoadFailureReason.StoragePermissionRequired)
        }
    }

    private fun retrySource(
        kind: MediaSourceKind,
        isSearch: Boolean,
        reason: SourceLoadFailureReason?,
    ) {
        when (reason) {
            SourceLoadFailureReason.LocalNetworkRequired ->
                if (localNetworkPermanentlyDenied) openAppSettings() else requestLocalNetworkForMovies()
            SourceLoadFailureReason.StoragePermissionRequired ->
                if (storagePermanentlyDenied) openAppSettings() else requestStorageForMovies()
            SourceLoadFailureReason.Unauthorized ->
                nav.toConnections(initialSource = kind, finishOnConnect = true, startReconnect = true)
            SourceLoadFailureReason.Other,
            null,
            ->
                if (isSearch) {
                    viewModel.retrySearchSource(kind)
                } else {
                    viewModel.retryBrowseSource(kind)
                }
        }
    }

    private fun openAppSettings() {
        val intent =
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            )
        runCatching { startActivity(intent) }
    }

    private fun launchVoiceSearch() {
        viewModel.clearVoiceSearchError()
        val intent =
            buildVoiceSearchIntent(
                prompt = getString(R.string.cinema_search_voice_prompt),
                languageTag = Locale.getDefault().toLanguageTag(),
            )
        runCatching { voiceSearchLauncher.launch(intent) }
            .onFailure { viewModel.onVoiceSearchFeedback(VoiceSearchFeedback.Unavailable) }
    }

    private fun applyDisplayPreferences() {
        val prefs = slideshowPreferences.state.value
        TvDisplayManager.configureWindow(
            activity = this,
            preferHighestResolution = prefs.preferHighestResolution,
            wideColorGamut = prefs.wideColorGamutEnabled,
        )
    }

    private fun initialDestination(launchIntent: Intent?): MainDestination {
        val raw =
            launchIntent?.getStringExtra(EXTRA_INITIAL_SCREEN)
                ?: launchIntent?.getStringExtra(ALT_EXTRA_INITIAL_SCREEN)
        return when (raw?.lowercase()) {
            SCREEN_WELCOME -> MainDestination.Welcome
            SCREEN_HOME, SCREEN_LOBBY, SCREEN_DEMO_LOBBY -> MainDestination.Home
            SCREEN_SETUP, SCREEN_SETUP_TRIVIA -> MainDestination.ShowSetup(movie = null)
            SCREEN_SOURCES_HUB -> forwardToConnections(initialSource = null)
            SCREEN_JELLYFIN -> forwardToConnections(initialSource = MediaSourceKind.JELLYFIN)
            SCREEN_PLEX_CONNECT -> forwardToConnections(initialSource = MediaSourceKind.PLEX)
            SCREEN_EMBY_CONNECT -> forwardToConnections(initialSource = MediaSourceKind.EMBY)
            SCREEN_KODI_CONNECT -> forwardToConnections(initialSource = MediaSourceKind.KODI)
            SCREEN_LOCAL_CONNECT -> forwardToConnections(initialSource = MediaSourceKind.LOCAL_MEDIA)
            SCREEN_STREMIO_CONNECT -> forwardToConnections(initialSource = MediaSourceKind.STREMIO)
            else -> defaultColdStartDestination()
        }
    }

    private fun forwardToConnections(initialSource: MediaSourceKind?): MainDestination {
        nav.toConnections(initialSource = initialSource, finishOnConnect = false)
        return MainDestination.Home
    }

    private fun defaultColdStartDestination(): MainDestination {
        val onboarding = viewModel.onboardingState.value
        val hasConnectedSource = viewModel.connectedSources.value.isNotEmpty()
        val hasResume = viewModel.uiState.value.resume != null
        return if (!onboarding.welcomeCompleted && !hasConnectedSource && !hasResume) {
            MainDestination.Welcome
        } else {
            if (!onboarding.welcomeCompleted) {
                viewModel.completeWelcome()
            }
            MainDestination.Home
        }
    }

    @Composable
    private fun MainHomeRoot(
        destination: MainDestination,
        onNavigate: (MainDestination) -> Unit,
    ) {
        val mainMenuState by viewModel.uiState.collectAsStateWithLifecycle()
        val onboardingState by viewModel.onboardingState.collectAsStateWithLifecycle()
        val connectedSources by viewModel.connectedSources.collectAsStateWithLifecycle()
        val browseRails by viewModel.browseRails.collectAsStateWithLifecycle()
        val searchRails by viewModel.searchRails.collectAsStateWithLifecycle()
        val activeFilter by viewModel.activeFilter.collectAsStateWithLifecycle()
        val isSearchMode by viewModel.isSearchMode.collectAsStateWithLifecycle()
        val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
        val voiceSearchError by viewModel.voiceSearchError.collectAsStateWithLifecycle()
        val focusedMovieRef by viewModel.focusedMovieRef.collectAsStateWithLifecycle()
        val pendingFocusFirstSearchResult by viewModel.pendingFocusFirstSearchResult.collectAsStateWithLifecycle()
        val availablePacks by viewModel.availablePacks.collectAsStateWithLifecycle()
        val slideshowPrefs by viewModel.slideshowPrefs.collectAsStateWithLifecycle()

        var updateDialogCopy by remember { mutableStateOf<UpdatePillCopy?>(null) }
        var launchError by remember { mutableStateOf<MovieLaunchError?>(null) }
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val reduceMotion = remember(context) { context.animationsDisabled() }
        val voiceSearchAvailable = remember(context) { isVoiceSearchAvailable(context) }

        fun playMovieNow(movie: SourceMovie) {
            scope.launch {
                when (val result = viewModel.launchMovieNow(this@MainActivity, movie)) {
                    is SourceLaunchResult.Launched,
                    is SourceLaunchResult.DemoPreview,
                    -> Unit
                    is SourceLaunchResult.AppNotInstalled -> {
                        launchError =
                            MovieLaunchError(
                                movieTitle = movie.name,
                                message = getString(R.string.cinema_handoff_missing_body, result.expectedAppName),
                            )
                    }
                    is SourceLaunchResult.Failed -> {
                        val reason =
                            result.reason.takeIf { it.isNotBlank() }
                                ?: getString(R.string.cinema_handoff_failed_body, movie.name)
                        launchError =
                            MovieLaunchError(
                                movieTitle = movie.name,
                                message = reason,
                            )
                    }
                }
            }
        }

        BackHandler(enabled = destination !is MainDestination.Home) {
            if (destination is MainDestination.Welcome) {
                viewModel.completeWelcome()
            }
            onNavigate(MainDestination.Home)
        }

        AnimatedContent(
            targetState = destination,
            transitionSpec = {
                val ms = if (reduceMotion) 0 else NAV_FADE_MS
                fadeIn(tween(ms)) togetherWith fadeOut(tween(ms))
            },
            label = "mainHomeDestination",
            modifier = Modifier.fillMaxSize(),
        ) { target ->
            when (target) {
                MainDestination.Welcome ->
                    WelcomeScreen(
                        isGuideMode = false,
                        onGetStarted = {
                            viewModel.completeWelcome()
                            onNavigate(MainDestination.Home)
                        },
                        onConnectSource = {
                            viewModel.completeWelcome()
                            onNavigate(MainDestination.Home)
                            nav.toConnections(finishOnConnect = true)
                        },
                    )
                MainDestination.Home ->
                    MovieNightLobbyScreen(
                        model =
                            LobbyUiModel(
                                mainMenu = mainMenuState,
                                onboarding = onboardingState,
                                library =
                                    LobbyLibraryState(
                                        connectedSources = connectedSources,
                                        browseRails = browseRails,
                                        activeFilter = activeFilter,
                                        focusedMovieRef = focusedMovieRef,
                                        search =
                                            LobbySearchState(
                                                isSearchMode = isSearchMode,
                                                query = searchQuery,
                                                rails = searchRails,
                                                voiceAvailable = voiceSearchAvailable,
                                                voiceError = voiceSearchError,
                                                pendingFocusFirstResult = pendingFocusFirstSearchResult,
                                            ),
                                        localNetworkPermanentlyDenied = localNetworkPermanentlyDenied,
                                        storagePermanentlyDenied = storagePermanentlyDenied,
                                    ),
                                availablePacks = availablePacks,
                            ),
                        artworkLoader = artworkLoader,
                        actions =
                            LobbyActions(
                                onOpenConnections = { sourceKind ->
                                    nav.toConnections(initialSource = sourceKind, finishOnConnect = true)
                                },
                                onOpenSetup = { movie, packKey ->
                                    onNavigate(MainDestination.ShowSetup(movie = movie, initialPackKey = packKey))
                                },
                                onOpenSettings = { nav.toSettings() },
                                onOpenSupport = { nav.toDonate() },
                                session =
                                    LobbySessionActions(
                                        onResume = {
                                            viewModel.resume()
                                            nav.toPlayer()
                                        },
                                        onStartOver = {
                                            viewModel.startOver()
                                            nav.toPlayer()
                                        },
                                        onStopShow = { viewModel.stop() },
                                    ),
                                library =
                                    LobbyLibraryActions(
                                        onPlayNow = ::playMovieNow,
                                        onMovieFocused = viewModel::onMovieFocused,
                                        onSelectFilter = viewModel::selectBrowseFilter,
                                        onLoadMoreBrowse = viewModel::loadMoreBrowse,
                                        onLoadMoreSearch = viewModel::loadMoreSearch,
                                        onRetrySource = ::retrySource,
                                        onRequestLocalNetwork = ::requestLocalNetworkForMovies,
                                        onOpenAppSettings = ::openAppSettings,
                                        search =
                                            LobbySearchActions(
                                                onOpenSearch = viewModel::openSearch,
                                                onExitSearch = viewModel::exitSearch,
                                                onQueryChanged = viewModel::onSearchQueryChanged,
                                                onSubmitSearch = viewModel::submitSearch,
                                                onClearQuery = viewModel::clearSearchQuery,
                                                onLaunchVoiceSearch = ::launchVoiceSearch,
                                                onConsumePendingSearchResultFocus = viewModel::consumePendingSearchResultFocus,
                                            ),
                                    ),
                                notices =
                                    LobbyNoticeActions(
                                        onDismissConnectionsNotice = { viewModel.dismissConnectionsNotice() },
                                        onDismissSupport = { viewModel.putOffSupportReminder() },
                                        onOpenUpdate = { copy -> updateDialogCopy = copy },
                                        onDismissUpdate = { viewModel.skipUpdate() },
                                    ),
                            ),
                        artworkRetryKey = artworkRetryKey,
                    )
                is MainDestination.ShowSetup ->
                    ShowSetupScreen(
                        movie = target.movie,
                        initialPackKey = target.initialPackKey,
                        packsState = availablePacks,
                        slideshowPrefs = slideshowPrefs,
                        activeShowTitle = mainMenuState.resume?.packTitle,
                        artworkLoader = artworkLoader,
                        actions =
                            ShowSetupActions(
                                onRefreshPacks = ::refreshPacksWithPermissionCheck,
                                onSelectTheme = { viewModel.setSlideTheme(it) },
                                onSetTransitionEnabled = { viewModel.setTransitionEnabled(it) },
                                onChangeMovie = { onNavigate(MainDestination.Home) },
                                onStartMovieNight = { entries, showtimeMs, themeChoice ->
                                    viewModel.startMovieNight(target.movie, entries, showtimeMs, themeChoice)
                                    nav.toPlayer()
                                },
                                onPlayNow = ::playMovieNow,
                                onPreviewTransition = { previewMovie -> launchTransitionPreview(previewMovie) },
                            ),
                        artworkRetryKey = artworkRetryKey,
                    )
            }
        }

        updateDialogCopy?.let { copy ->
            val qrUrl =
                if (context.isTelevision()) {
                    stringResource(R.string.url_latest_release)
                } else {
                    copy.downloadUrl.ifBlank { stringResource(R.string.url_latest_release) }
                }
            TvQrDialog(
                title = HomeChrome.resolvePillLine(copy.headline),
                url = qrUrl,
                onDismiss = { updateDialogCopy = null },
                eyebrow = stringResource(R.string.settings_section_updates),
                body = HomeChrome.resolvePillLine(copy.ask),
                secondaryActionLabel =
                    if (copy.dismissible) stringResource(R.string.update_pill_dismiss) else null,
                onSecondaryAction =
                    if (copy.dismissible) {
                        {
                            updateDialogCopy = null
                            viewModel.skipUpdate()
                        }
                    } else {
                        null
                    },
            )
        }

        launchError?.let { error ->
            MovieLaunchErrorDialog(
                movieTitle = error.movieTitle,
                message = error.message,
                onOpenConnections = {
                    launchError = null
                    nav.toConnections(finishOnConnect = true)
                },
                onDismiss = { launchError = null },
            )
        }
    }

    private fun launchTransitionPreview(movie: SourceMovie?) {
        val subtitle =
            movie
                ?.let {
                    listOfNotNull(
                        it.year?.toString(),
                        it.officialRating?.takeIf(String::isNotBlank),
                        it.formattedRuntime(),
                    ).joinToString(separator = " · ")
                }?.takeIf { it.isNotEmpty() }
        nav.toTransitionPreview(
            TransitionPreviewArgs(
                movie = movie?.toHandoffMovieRef() ?: HandoffMovieRef(),
                movieSubtitle = subtitle,
                posterUrl = movie?.primaryImageUrl,
            ),
        )
    }

    companion object {
        const val EXTRA_INITIAL_SCREEN = "extra_initial_screen"
        private const val ALT_EXTRA_INITIAL_SCREEN = "initial_screen"

        const val SCREEN_WELCOME = "welcome"
        const val SCREEN_HOME = "home"
        const val SCREEN_LOBBY = "lobby"
        const val SCREEN_DEMO_LOBBY = "demo_lobby"
        const val SCREEN_JELLYFIN = "jellyfin"
        const val SCREEN_SOURCES_HUB = "sources_hub"
        const val SCREEN_PLEX_CONNECT = "plex_connect"
        const val SCREEN_EMBY_CONNECT = "emby_connect"
        const val SCREEN_KODI_CONNECT = "kodi_connect"
        const val SCREEN_LOCAL_CONNECT = "local_connect"
        const val SCREEN_STREMIO_CONNECT = "stremio_connect"
        const val SCREEN_SETUP = "setup"
        const val SCREEN_SETUP_TRIVIA = "setup_trivia"

        private const val NAV_FADE_MS = 220
    }
}

private fun requiredVideoStoragePermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_VIDEO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
