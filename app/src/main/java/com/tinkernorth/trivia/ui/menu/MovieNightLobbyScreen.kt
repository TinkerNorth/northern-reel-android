// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import android.text.format.DateFormat
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourceRail
import com.tinkernorth.trivia.core.sources.SourceRailContent
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.store.OnboardingState
import com.tinkernorth.trivia.ui.common.ContextStringLookup
import com.tinkernorth.trivia.ui.common.isTelevision
import com.tinkernorth.trivia.ui.common.resolve
import com.tinkernorth.trivia.ui.kit.TvCinematicBackdrop
import com.tinkernorth.trivia.ui.kit.TvDestructiveButton
import com.tinkernorth.trivia.ui.kit.TvGhostButton
import com.tinkernorth.trivia.ui.kit.TvInlineNotice
import com.tinkernorth.trivia.ui.kit.TvPackCard
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.TvStatusBadge
import com.tinkernorth.trivia.ui.kit.tvFocusableSurface
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import com.tinkernorth.trivia.ui.update.PillLine
import com.tinkernorth.trivia.ui.update.UpdatePillCopy
import kotlinx.coroutines.delay
import java.util.Date

/** Search mode inputs rendered by [MovieNightLobbyScreen]. */
data class LobbySearchState(
    val isSearchMode: Boolean = false,
    val query: String = "",
    val rails: List<SourceRail> = emptyList(),
    val voiceAvailable: Boolean = false,
    val voiceError: VoiceSearchFeedback? = null,
    val pendingFocusFirstResult: Boolean = false,
)

/** Connected multi-source library state rendered by [MovieNightLobbyScreen]. */
data class LobbyLibraryState(
    val connectedSources: List<SourceSummary> = emptyList(),
    val browseRails: List<SourceRail> = emptyList(),
    val activeFilter: MediaFilter = MediaFilter.ALL,
    val focusedMovieRef: FocusedMovieRef? = null,
    val search: LobbySearchState = LobbySearchState(),
    val localNetworkPermanentlyDenied: Boolean = false,
    val storagePermanentlyDenied: Boolean = false,
)

/** Aggregated immutable UI inputs for [MovieNightLobbyScreen]. */
data class LobbyUiModel(
    val mainMenu: MainMenuUiState,
    val onboarding: OnboardingState,
    val library: LobbyLibraryState,
    val availablePacks: AvailablePacksState,
)

/** Kept-session lifecycle callbacks surfaced from the shared resume banner. */
data class LobbySessionActions(
    val onResume: () -> Unit,
    val onStartOver: () -> Unit,
    val onStopShow: () -> Unit,
)

/** Multi-source keyboard and voice search callbacks. */
data class LobbySearchActions(
    val onOpenSearch: () -> Unit,
    val onExitSearch: () -> Unit,
    val onQueryChanged: (String) -> Unit,
    val onSubmitSearch: () -> Unit,
    val onClearQuery: () -> Unit,
    val onLaunchVoiceSearch: () -> Unit,
    val onConsumePendingSearchResultFocus: () -> Unit = {},
)

/** Connected movie-library browse, pagination, permission recovery, and playback callbacks. */
data class LobbyLibraryActions(
    val onPlayNow: (SourceMovie) -> Unit,
    val onMovieFocused: (SourceMovie, Boolean) -> Unit,
    val onSelectFilter: (MediaFilter) -> Unit,
    val onLoadMoreBrowse: (MediaSourceKind) -> Unit,
    val onLoadMoreSearch: (MediaSourceKind) -> Unit,
    val onRetrySource: (MediaSourceKind, Boolean, SourceLoadFailureReason?) -> Unit,
    val onRequestLocalNetwork: () -> Unit,
    val onOpenAppSettings: () -> Unit,
    val search: LobbySearchActions,
)

/** Quiet single-slot inline notice and update callbacks. */
data class LobbyNoticeActions(
    val onDismissConnectionsNotice: () -> Unit,
    val onDismissSupport: () -> Unit,
    val onOpenUpdate: (UpdatePillCopy) -> Unit,
    val onDismissUpdate: () -> Unit,
)

/** Grouped navigation and command callbacks surfaced from [MovieNightLobbyScreen]. */
data class LobbyActions(
    val onOpenConnections: (MediaSourceKind?) -> Unit,
    val onOpenSetup: (SourceMovie?, String?) -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenSupport: () -> Unit,
    val session: LobbySessionActions,
    val library: LobbyLibraryActions,
    val notices: LobbyNoticeActions,
)

/** Shared chrome helpers reused across Home, Show Setup, and MainActivity dialogs. */
internal object HomeChrome {
    @StringRes
    fun sourceLabelRes(kind: MediaSourceKind): Int =
        when (kind) {
            MediaSourceKind.JELLYFIN -> R.string.sources_name_jellyfin
            MediaSourceKind.PLEX -> R.string.sources_name_plex
            MediaSourceKind.EMBY -> R.string.sources_name_emby
            MediaSourceKind.KODI -> R.string.sources_name_kodi
            MediaSourceKind.STREMIO -> R.string.sources_name_stremio
            MediaSourceKind.LOCAL_MEDIA -> R.string.sources_name_local
            MediaSourceKind.DEMO -> R.string.cinema_demo_badge
        }

    @DrawableRes
    fun sourceIconRes(kind: MediaSourceKind): Int =
        when (kind) {
            MediaSourceKind.JELLYFIN -> R.drawable.ic_source_jellyfin
            MediaSourceKind.PLEX -> R.drawable.ic_source_plex
            MediaSourceKind.EMBY -> R.drawable.ic_source_emby
            MediaSourceKind.KODI -> R.drawable.ic_source_kodi
            MediaSourceKind.STREMIO -> R.drawable.ic_source_stremio
            MediaSourceKind.LOCAL_MEDIA -> R.drawable.ic_source_local
            MediaSourceKind.DEMO -> R.drawable.ic_film
        }

    @Composable
    fun resolvePillLine(line: PillLine): String =
        when (line) {
            is PillLine.Bare -> stringResource(line.res)
            is PillLine.WithVersion -> stringResource(line.res, line.version)
        }

    @Composable
    fun rememberWallClockText(): String {
        val context = LocalContext.current
        var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

        LaunchedEffect(Unit) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(WALL_CLOCK_REFRESH_MS)
            }
        }

        return remember(context, nowMs) {
            DateFormat.getTimeFormat(context).format(Date(nowMs))
        }
    }

    @Composable
    fun TopBarCompactAction(
        label: String,
        @DrawableRes iconRes: Int,
        onClick: () -> Unit,
        tonal: Boolean = false,
        compact: Boolean = false,
    ) {
        val colors = CinemaTheme.colors
        val shape = RoundedCornerShape(CinemaTheme.radii.control)
        var isFocused by remember { mutableStateOf(false) }

        val container =
            when {
                tonal -> colors.primaryFill
                isFocused -> colors.surfaceDim
                else -> Color.Transparent
            }
        val ink =
            when {
                tonal -> colors.primary
                isFocused -> colors.onSurfaceStrong
                else -> colors.muted
            }
        val height = if (compact) TOP_BAR_COMPACT_BTN_HEIGHT else TOP_BAR_BTN_HEIGHT
        val padH = if (compact) TOP_BAR_COMPACT_BTN_PAD_H else TOP_BAR_BTN_PAD_H
        val padV = if (compact) TOP_BAR_COMPACT_BTN_PAD_V else TOP_BAR_BTN_PAD_V

        Row(
            modifier =
                Modifier
                    .semantics { role = Role.Button }
                    .tvFocusableSurface(
                        shape = shape,
                        onClick = onClick,
                        focusedScale = CinemaTheme.focus.buttonScale,
                        onFocusChanged = { isFocused = it },
                    ).clip(shape)
                    .background(container, shape)
                    .defaultMinSize(minHeight = height)
                    .padding(horizontal = padH, vertical = padV),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(TOP_BAR_ICON_SIZE),
            )
            Text(
                text = label,
                style = CinemaTheme.type.detail,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    fun MovieMetadataRow(movie: SourceMovie) {
        val colors = CinemaTheme.colors
        val metaLine =
            listOfNotNull(
                movie.year?.toString(),
                movie.officialRating?.takeIf { it.isNotBlank() },
                movie.formattedRuntime(),
            ).joinToString(separator = " · ")

        Row(
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (metaLine.isNotEmpty()) {
                Text(
                    text = metaLine,
                    style = CinemaTheme.type.detail,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            movie.videoBadge?.takeIf { it.isNotBlank() }?.let { video ->
                TvStatusBadge(
                    label = video,
                    color = colors.onSurface,
                    fillColor = colors.surfaceDim,
                )
            }
            movie.audioBadge?.takeIf { it.isNotBlank() }?.let { audio ->
                TvStatusBadge(
                    label = audio,
                    color = colors.onSurface,
                    fillColor = colors.surfaceDim,
                )
            }
        }
    }
}

/**
 * 10-foot 4K Android TV Home screen. Opens directly into Trivia-first Home (hero CTA, live Trivia
 * Packs rail, and a single-slot quiet dismissible notice) when no real movie library is connected,
 * or into multi-source Movie Night Home (movie backdrop, fixed-height hero, search/voice/filter
 * controls, and concurrent horizontal lanes per source) when one or more libraries are connected.
 */
@Composable
fun MovieNightLobbyScreen(
    model: LobbyUiModel,
    artworkLoader: RemoteArtworkLoader,
    actions: LobbyActions,
    modifier: Modifier = Modifier,
    artworkRetryKey: Any = Unit,
) {
    val library = model.library
    val hasConnectedSource = library.connectedSources.isNotEmpty()
    val activeRails = if (library.search.isSearchMode) library.search.rails else library.browseRails
    val focusedMovie =
        remember(activeRails, library.focusedMovieRef, library.search.isSearchMode) {
            resolveFocusedMovie(
                rails = activeRails,
                focusedRef = library.focusedMovieRef,
                inSearch = library.search.isSearchMode,
            )
        }

    val backdropBitmap =
        rememberRemoteArtwork(
            loader = artworkLoader,
            url = if (hasConnectedSource) focusedMovie?.backdropImageUrl else null,
            maxWidth = BACKDROP_WIDTH_PX,
            maxHeight = BACKDROP_HEIGHT_PX,
            keepPreviousWhileLoading = true,
            retryKey = artworkRetryKey,
        )

    var showStopConfirm by remember { mutableStateOf(false) }
    var showStartOverConfirm by remember { mutableStateOf(false) }
    var endShowFocusRecoveryToken by remember { mutableIntStateOf(0) }

    val resumeFocus = remember { FocusRequester() }
    val triviaPrimaryFocus = remember { FocusRequester() }

    LaunchedEffect(hasConnectedSource, model.mainMenu.resume != null) {
        if (!hasConnectedSource) {
            runCatching {
                if (model.mainMenu.resume != null) {
                    resumeFocus.requestFocus()
                } else {
                    triviaPrimaryFocus.requestFocus()
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        TvCinematicBackdrop(
            bitmap = if (hasConnectedSource) backdropBitmap else null,
            dimStrength = LOBBY_BACKDROP_DIM,
        )

        if (hasConnectedSource) {
            ConnectedLibraryHome(
                model = model,
                focusedMovie = focusedMovie,
                resumeFocus = resumeFocus,
                endShowFocusRecoveryToken = endShowFocusRecoveryToken,
                artworkLoader = artworkLoader,
                artworkRetryKey = artworkRetryKey,
                onRequestStartOver = { showStartOverConfirm = true },
                onRequestEndShow = { showStopConfirm = true },
                actions = actions,
            )
        } else {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(
                            horizontal = CinemaTheme.space.safeHorizontal,
                            vertical = CinemaTheme.space.safeVertical,
                        ),
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            ) {
                LobbyTopBar(
                    librarySummary = TopBarLibrarySummary.Empty,
                    update = null,
                    actions = actions,
                )

                model.mainMenu.resume?.let { resume ->
                    InProgressShowBanner(
                        resume = resume,
                        resumeFocus = resumeFocus,
                        onResume = actions.session.onResume,
                        onStartOver = { showStartOverConfirm = true },
                        onEndShow = { showStopConfirm = true },
                    )
                }

                TriviaFirstHome(
                    model = model,
                    primaryFocus = triviaPrimaryFocus,
                    artworkLoader = artworkLoader,
                    artworkRetryKey = artworkRetryKey,
                    actions = actions,
                )
            }
        }

        if (showStopConfirm) {
            CinemaConfirmDialog(
                title = stringResource(R.string.menu_stop_title),
                message = stringResource(R.string.menu_stop_message),
                confirmLabel = stringResource(R.string.action_stop),
                cancelLabel = stringResource(R.string.action_cancel),
                destructive = true,
                onConfirm = {
                    showStopConfirm = false
                    if (!hasConnectedSource) {
                        runCatching { triviaPrimaryFocus.requestFocus() }
                    } else {
                        endShowFocusRecoveryToken += 1
                    }
                    actions.session.onStopShow()
                },
                onDismiss = { showStopConfirm = false },
            )
        }

        val resumePackTitle = model.mainMenu.resume?.packTitle
        if (showStartOverConfirm && resumePackTitle != null) {
            CinemaConfirmDialog(
                title = stringResource(R.string.menu_start_over_title),
                message = stringResource(R.string.menu_start_over_message, resumePackTitle),
                confirmLabel = stringResource(R.string.action_start_over),
                cancelLabel = stringResource(R.string.action_cancel),
                onConfirm = {
                    showStartOverConfirm = false
                    actions.session.onStartOver()
                },
                onDismiss = { showStartOverConfirm = false },
            )
        }
    }
}

@Composable
private fun LobbyTopBar(
    librarySummary: TopBarLibrarySummary,
    update: UpdatePillCopy?,
    actions: LobbyActions,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val isTv = remember(context) { context.isTelevision() }
    val windowSize = LocalWindowInfo.current.containerSize
    val windowWidth = with(LocalDensity.current) { windowSize.width.toDp() }
    val hasLibrarySummary = librarySummary !is TopBarLibrarySummary.Empty
    val stackSummaryBelow = hasLibrarySummary && !isTv && windowWidth < NARROW_PILL_STACK_WIDTH
    val showClock = isTv || !hasLibrarySummary || windowWidth >= NARROW_CLOCK_HIDE_WIDTH
    val clockText = if (showClock) HomeChrome.rememberWallClockText() else ""
    val barSpacing = if (hasLibrarySummary) CinemaTheme.space.sm else CinemaTheme.space.md
    val brandText =
        if (hasLibrarySummary) {
            stringResource(R.string.app_name)
        } else {
            stringResource(R.string.cinema_brand_lockup)
        }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(barSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(barSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvSectionEyebrow(
                    text = brandText,
                    color = colors.primary,
                )
                if (showClock) {
                    Text(
                        text = clockText,
                        style = CinemaTheme.type.mono,
                        color = colors.onSurface,
                        maxLines = 1,
                    )
                }
                if (hasLibrarySummary && !stackSummaryBelow) {
                    LibrarySummaryPill(
                        summary = librarySummary,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (update != null) {
                    HomeChrome.TopBarCompactAction(
                        label = stringResource(R.string.update_pill_download),
                        iconRes = R.drawable.ic_info,
                        tonal = true,
                        compact = hasLibrarySummary,
                        onClick = { actions.notices.onOpenUpdate(update) },
                    )
                }
                HomeChrome.TopBarCompactAction(
                    label = stringResource(R.string.home_nav_connections),
                    iconRes = R.drawable.ic_connections,
                    compact = hasLibrarySummary,
                    onClick = { actions.onOpenConnections(null) },
                )
                HomeChrome.TopBarCompactAction(
                    label = stringResource(R.string.menu_settings),
                    iconRes = R.drawable.ic_settings,
                    compact = hasLibrarySummary,
                    onClick = actions.onOpenSettings,
                )
                HomeChrome.TopBarCompactAction(
                    label = stringResource(R.string.menu_support),
                    iconRes = R.drawable.ic_heart,
                    compact = hasLibrarySummary,
                    onClick = actions.onOpenSupport,
                )
            }
        }

        if (stackSummaryBelow) {
            LibrarySummaryPill(summary = librarySummary)
        }
    }
}

@Composable
private fun InProgressShowBanner(
    resume: ResumeCard,
    resumeFocus: FocusRequester,
    onResume: () -> Unit,
    onStartOver: () -> Unit,
    onEndShow: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val lookup = remember(context) { ContextStringLookup(context) }
    val statusLine =
        remember(resume, lookup) {
            val status = resume.status.resolve(lookup)
            val position = resume.position?.resolve(lookup)
            if (position != null) "$status · $position" else status
        }

    TvPanel(
        elevated = true,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
            ) {
                TvSectionEyebrow(
                    text = stringResource(R.string.cinema_resume_eyebrow),
                    color = colors.primary,
                )
                Text(
                    text = resume.packTitle,
                    style = CinemaTheme.type.title,
                    color = colors.onSurfaceStrong,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusLine,
                    style = CinemaTheme.type.detail,
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvPrimaryButton(
                    text = stringResource(R.string.cinema_resume_action),
                    onClick = onResume,
                    modifier = Modifier.focusRequester(resumeFocus),
                )
                if (resume.canStartOver) {
                    TvSecondaryButton(
                        text = stringResource(R.string.menu_start_over),
                        onClick = onStartOver,
                    )
                }
                TvGhostButton(
                    text = stringResource(R.string.cinema_end_show_action),
                    onClick = onEndShow,
                )
            }
        }
    }
}

@Composable
private fun TriviaFirstHome(
    model: LobbyUiModel,
    primaryFocus: FocusRequester,
    artworkLoader: RemoteArtworkLoader,
    artworkRetryKey: Any,
    actions: LobbyActions,
) {
    val colors = CinemaTheme.colors
    val space = CinemaTheme.space
    val packsState = model.availablePacks

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(space.md),
    ) {
        Column(
            modifier = Modifier.widthIn(max = TRIVIA_HERO_MAX_WIDTH),
            verticalArrangement = Arrangement.spacedBy(space.xs),
        ) {
            Text(
                text = stringResource(R.string.home_trivia_title),
                style = CinemaTheme.type.hero,
                color = colors.onSurfaceStrong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.home_trivia_subtitle),
                style = CinemaTheme.type.body,
                color = colors.muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(space.xs))
            TvPrimaryButton(
                text = stringResource(R.string.home_start_trivia),
                iconRes = R.drawable.ic_play,
                onClick = { actions.onOpenSetup(null, null) },
                modifier = Modifier.focusRequester(primaryFocus),
            )
            Spacer(modifier = Modifier.height(space.xs))
        }

        Column(verticalArrangement = Arrangement.spacedBy(space.xs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvSectionEyebrow(
                    text = stringResource(R.string.home_eyebrow_packs),
                    iconRes = R.drawable.ic_trivia,
                )
                if (packsState.loading && !packsState.serverHost.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.pack_source_loading, packsState.serverHost),
                        style = CinemaTheme.type.detail,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val packRailState = rememberLazyListState()
            val firstPackKey = packsState.packs.firstOrNull()?.key
            LaunchedEffect(firstPackKey) {
                packRailState.scrollToItem(0)
            }

            LazyRow(
                state = packRailState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = RAIL_PAD_H, vertical = RAIL_PAD_V),
                horizontalArrangement = Arrangement.spacedBy(space.md),
            ) {
                items(packsState.packs, key = { it.key }) { pack ->
                    val onCardClick: (() -> Unit)? =
                        if (pack.playable) {
                            { actions.onOpenSetup(null, pack.key) }
                        } else {
                            null
                        }
                    val coverBitmap =
                        rememberRemoteArtwork(
                            loader = artworkLoader,
                            url = pack.entry.cover,
                            maxWidth = PACK_COVER_DECODE_WIDTH_PX,
                            maxHeight = PACK_COVER_DECODE_HEIGHT_PX,
                            retryKey = artworkRetryKey,
                        )
                    val questionSubtitle =
                        pack.entry.questionCount?.let { count ->
                            pluralStringResource(R.plurals.packs_questions, count, count)
                        }
                    val statusColor =
                        when {
                            !pack.playable -> colors.disabled
                            pack.isBundled || pack.availabilityRes == R.string.pack_offline -> colors.primary
                            else -> colors.muted
                        }
                    TvPackCard(
                        title = pack.entry.title,
                        subtitle = questionSubtitle,
                        statusText = stringResource(pack.availabilityRes),
                        statusColor = statusColor,
                        coverBitmap = coverBitmap,
                        onClick = onCardClick,
                        playable = pack.playable,
                        modifier = Modifier.width(HOME_PACK_CARD_WIDTH),
                    )
                }
            }
        }

        SingleSlotHomeNotice(
            model = model,
            primaryFocus = primaryFocus,
            actions = actions,
        )
    }
}

@Composable
private fun SingleSlotHomeNotice(
    model: LobbyUiModel,
    primaryFocus: FocusRequester,
    actions: LobbyActions,
) {
    val update = model.mainMenu.update
    when {
        update != null -> {
            TvInlineNotice(
                title = HomeChrome.resolvePillLine(update.headline),
                body = HomeChrome.resolvePillLine(update.ask),
                iconRes = R.drawable.ic_info,
                primaryActionLabel = stringResource(R.string.update_pill_download),
                onPrimaryAction = { actions.notices.onOpenUpdate(update) },
                dismissActionLabel =
                    if (update.dismissible) stringResource(R.string.update_pill_dismiss) else null,
                onDismissAction =
                    if (update.dismissible) {
                        {
                            runCatching { primaryFocus.requestFocus() }
                            actions.notices.onDismissUpdate()
                        }
                    } else {
                        null
                    },
            )
        }
        !model.onboarding.connectionsNoticeDismissed -> {
            TvInlineNotice(
                title = stringResource(R.string.home_notice_connections_title),
                body = stringResource(R.string.home_notice_connections_body),
                iconRes = R.drawable.ic_connections,
                primaryActionLabel = stringResource(R.string.home_notice_connections_cta),
                onPrimaryAction = { actions.onOpenConnections(null) },
                dismissActionLabel = stringResource(R.string.donate_bar_dismiss),
                onDismissAction = {
                    runCatching { primaryFocus.requestFocus() }
                    actions.notices.onDismissConnectionsNotice()
                },
            )
        }
        model.mainMenu.supportReminder -> {
            TvInlineNotice(
                title = stringResource(R.string.donate_bar_headline),
                body = stringResource(R.string.donate_bar_ask),
                iconRes = R.drawable.ic_heart,
                primaryActionLabel = stringResource(R.string.donate_bar_support),
                onPrimaryAction = actions.onOpenSupport,
                dismissActionLabel = stringResource(R.string.donate_bar_dismiss),
                onDismissAction = {
                    runCatching { primaryFocus.requestFocus() }
                    actions.notices.onDismissSupport()
                },
                isSupport = true,
            )
        }
    }
}

@Composable
private fun ConnectedLibraryHome(
    model: LobbyUiModel,
    focusedMovie: SourceMovie?,
    resumeFocus: FocusRequester,
    endShowFocusRecoveryToken: Int,
    artworkLoader: RemoteArtworkLoader,
    artworkRetryKey: Any,
    onRequestStartOver: () -> Unit,
    onRequestEndShow: () -> Unit,
    actions: LobbyActions,
) {
    val context = LocalContext.current
    val isTv = remember(context) { context.isTelevision() }
    val windowSize = LocalWindowInfo.current.containerSize
    val windowHeight = with(LocalDensity.current) { windowSize.height.toDp() }
    val library = model.library
    val search = library.search
    val activeRails = if (search.isSearchMode) search.rails else library.browseRails
    val showLocalNetBanner = remember(activeRails) { hasAnyLocalNetworkError(activeRails) }
    val showBrowseShowAll =
        remember(library.browseRails, library.activeFilter) {
            allRailsEmptyAndSettled(library.browseRails) && library.activeFilter != MediaFilter.ALL
        }
    val showSearchNoneFound =
        remember(search.rails) {
            search.rails.isNotEmpty() && allRailsEmptyAndSettled(search.rails)
        }
    val librarySummary =
        remember(library.connectedSources, library.browseRails, search.rails) {
            summarizeTopBarLibraries(
                connectedSources = library.connectedSources,
                browseRails = library.browseRails,
                searchRails = search.rails,
            )
        }

    val columnState = rememberLazyListState()
    val focusState = remember { ConnectedFocusState() }
    val restoredBrowseRef = library.focusedMovieRef?.takeIf { !it.inSearch }
    val restoredSearchRef = library.focusedMovieRef?.takeIf { it.inSearch }
    val targetBrowseRail =
        remember(library.browseRails, restoredBrowseRef) {
            ConnectedHomeHelpers.resolveTargetRail(library.browseRails, restoredBrowseRef)
        }
    val targetSearchRail =
        remember(search.rails, restoredSearchRef) {
            ConnectedHomeHelpers.resolveTargetRail(search.rails, restoredSearchRef)
        }
    val columnLayout =
        remember(
            model.mainMenu.resume != null,
            search.isSearchMode,
            showLocalNetBanner,
            showBrowseShowAll,
            showSearchNoneFound,
            library.browseRails,
            search.rails,
        ) {
            LobbyColumnLayout(
                hasResume = model.mainMenu.resume != null,
                isSearchMode = search.isSearchMode,
                showLocalNetBanner = showLocalNetBanner,
                showBrowseShowAll = showBrowseShowAll,
                showSearchNoneFound = showSearchNoneFound,
                browseRails = library.browseRails,
                searchRails = search.rails,
            )
        }

    ConnectedFocusEffects.Bind(
        model = model,
        columnState = columnState,
        layout = columnLayout,
        focusState = focusState,
        resumeFocus = resumeFocus,
        endShowFocusRecoveryToken = endShowFocusRecoveryToken,
        targetBrowseKind = targetBrowseRail?.kind,
        targetSearchKind = targetSearchRail?.kind,
        actions = actions,
    )

    BackHandler(enabled = search.isSearchMode) {
        focusState.isSearchEditing = false
        focusState.pendingRestoreSearchBoxFocus = false
        focusState.pendingFocusBrowseSearchButton = true
        actions.library.search.onExitSearch()
    }

    val browseLaneActions =
        remember(actions, focusState) {
            ConnectedHomeHelpers.laneActions(actions = actions, isSearch = false, focusState = focusState)
        }
    val searchLaneActions =
        remember(actions, focusState) {
            ConnectedHomeHelpers.laneActions(actions = actions, isSearch = true, focusState = focusState)
        }

    LazyColumn(
        state = columnState,
        modifier =
            Modifier
                .lobbyContainerModifier(isTv)
                .onPreviewKeyEvent { keyEvent ->
                    ConnectedHomeHelpers.handleRootKeyEvent(
                        native = keyEvent.nativeKeyEvent,
                        focusState = focusState,
                        onOpenSearch = actions.library.search.onOpenSearch,
                    )
                },
        contentPadding = ConnectedHomeHelpers.containerPadding(isTv),
        verticalArrangement = Arrangement.spacedBy(CONNECTED_SECTION_GAP),
    ) {
        item(key = "top_bar") {
            LobbyTopBar(
                librarySummary = librarySummary,
                update = model.mainMenu.update,
                actions = actions,
            )
        }

        model.mainMenu.resume?.let { resume ->
            item(key = "resume_banner") {
                InProgressShowBanner(
                    resume = resume,
                    resumeFocus = resumeFocus,
                    onResume = actions.session.onResume,
                    onStartOver = onRequestStartOver,
                    onEndShow = onRequestEndShow,
                )
            }
        }

        if (!search.isSearchMode) {
            ConnectedHomeHelpers.addBrowseItems(
                scope = this,
                args =
                    ConnectedBrowseArgs(
                        model = model,
                        focusedMovie = focusedMovie,
                        isTv = isTv,
                        compactHero = model.mainMenu.resume != null || windowHeight < COMPACT_HERO_MAX_HEIGHT,
                        layout = columnLayout,
                        targetRailKind = targetBrowseRail?.kind,
                        focusState = focusState,
                        render = ConnectedLaneRender(artworkLoader, artworkRetryKey, browseLaneActions),
                        actions = actions,
                    ),
            )
        } else {
            ConnectedHomeHelpers.addSearchItems(
                scope = this,
                args =
                    ConnectedSearchArgs(
                        library = library,
                        layout = columnLayout,
                        targetRailKind = targetSearchRail?.kind,
                        restoredRef = restoredSearchRef,
                        focusState = focusState,
                        render = ConnectedLaneRender(artworkLoader, artworkRetryKey, searchLaneActions),
                        actions = actions,
                    ),
            )
        }
    }
}

private class ConnectedFocusState {
    val browseSearchButtonFocus = FocusRequester()
    val searchBoxFocus = FocusRequester()
    val firstBrowsePosterFocus = FocusRequester()
    val firstSearchPosterFocus = FocusRequester()
    val localNetBannerFocus = FocusRequester()
    val fallbackHeroFocus = FocusRequester()
    val recoveryLaneCtaFocus = FocusRequester()

    var userHasInteracted by mutableStateOf(false)
    var initialFocusApplied by mutableStateOf(false)
    var isSearchEditing by mutableStateOf(false)
    var editInputFocusToken by mutableIntStateOf(0)
    var pendingScrollToSearchBar by mutableStateOf(false)
    var pendingRestoreSearchBoxFocus by mutableStateOf(false)
    var pendingFocusBrowseSearchButton by mutableStateOf(false)
    var interactedSinceSearchSubmit by mutableStateOf(false)

    var pendingBrowseLaneFocusKind by mutableStateOf<MediaSourceKind?>(null)
    var browseLaneFocusToken by mutableIntStateOf(0)
    var pendingSearchLaneFocusKind by mutableStateOf<MediaSourceKind?>(null)
    var searchLaneFocusToken by mutableIntStateOf(0)

    var pendingRecoveryFocusKind by mutableStateOf<MediaSourceKind?>(null)
    var recoverySawLoading by mutableStateOf(false)
    var recoveryLaneFocusToken by mutableIntStateOf(0)
    var pendingBannerRecoveryFocus by mutableStateOf(false)
}

private data class LobbyColumnLayout(
    val hasResume: Boolean,
    val isSearchMode: Boolean,
    val showLocalNetBanner: Boolean,
    val showBrowseShowAll: Boolean,
    val showSearchNoneFound: Boolean,
    val browseRails: List<SourceRail>,
    val searchRails: List<SourceRail>,
) {
    val resumeIndex: Int get() = if (hasResume) 1 else -1
    private val contentStart: Int get() = if (hasResume) 2 else 1
    val heroIndex: Int get() = contentStart
    val controlRowIndex: Int get() = contentStart + 1
    val searchBarIndex: Int get() = contentStart
    val localNetBannerIndex: Int get() = if (isSearchMode) contentStart + 1 else contentStart + 2

    fun browseLaneIndex(kind: MediaSourceKind): Int {
        val offset = browseRails.indexOfFirst { it.kind == kind }
        if (offset < 0) return -1
        var start = contentStart + 2
        if (showLocalNetBanner) start += 1
        if (showBrowseShowAll) start += 1
        return start + offset
    }

    fun searchLaneIndex(kind: MediaSourceKind): Int {
        val offset = searchRails.indexOfFirst { it.kind == kind }
        if (offset < 0) return -1
        var start = contentStart + 1
        if (showLocalNetBanner) start += 1
        if (showSearchNoneFound) start += 1
        return start + offset
    }
}

private class ConnectedLaneRender(
    val artworkLoader: RemoteArtworkLoader,
    val artworkRetryKey: Any,
    val laneActions: SourceLaneActions,
)

private class ConnectedBrowseArgs(
    val model: LobbyUiModel,
    val focusedMovie: SourceMovie?,
    val isTv: Boolean,
    val compactHero: Boolean,
    val layout: LobbyColumnLayout,
    val targetRailKind: MediaSourceKind?,
    val focusState: ConnectedFocusState,
    val render: ConnectedLaneRender,
    val actions: LobbyActions,
)

private class ConnectedSearchArgs(
    val library: LobbyLibraryState,
    val layout: LobbyColumnLayout,
    val targetRailKind: MediaSourceKind?,
    val restoredRef: FocusedMovieRef?,
    val focusState: ConnectedFocusState,
    val render: ConnectedLaneRender,
    val actions: LobbyActions,
)

private fun Modifier.lobbyContainerModifier(isTv: Boolean): Modifier =
    if (isTv) {
        fillMaxSize()
    } else {
        fillMaxSize()
            .displayCutoutPadding()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    }

private object ConnectedFocusEffects {
    @Composable
    fun Bind(
        model: LobbyUiModel,
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
        resumeFocus: FocusRequester,
        endShowFocusRecoveryToken: Int,
        targetBrowseKind: MediaSourceKind?,
        targetSearchKind: MediaSourceKind?,
        actions: LobbyActions,
    ) {
        val library = model.library
        val browseRailsSettled =
            remember(library.browseRails) {
                library.browseRails.isNotEmpty() &&
                    library.browseRails.none { it.content is SourceRailContent.Idle || it.content is SourceRailContent.Loading }
            }

        BindBrowse(
            columnState = columnState,
            layout = layout,
            focusState = focusState,
            resumeFocus = resumeFocus,
            endShowFocusRecoveryToken = endShowFocusRecoveryToken,
            targetBrowseKind = targetBrowseKind,
            browseRailsSettled = browseRailsSettled,
        )

        BindSearch(
            search = library.search,
            columnState = columnState,
            layout = layout,
            focusState = focusState,
            targetSearchKind = targetSearchKind,
            onConsumePendingSearchResultFocus = actions.library.search.onConsumePendingSearchResultFocus,
        )

        BindRecovery(
            library = library,
            columnState = columnState,
            layout = layout,
            focusState = focusState,
            targetBrowseKind = targetBrowseKind,
            targetSearchKind = targetSearchKind,
            browseRailsSettled = browseRailsSettled,
        )
    }

    @Composable
    private fun BindBrowse(
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
        resumeFocus: FocusRequester,
        endShowFocusRecoveryToken: Int,
        targetBrowseKind: MediaSourceKind?,
        browseRailsSettled: Boolean,
    ) {
        LaunchedEffect(
            layout.isSearchMode,
            layout.hasResume,
            targetBrowseKind,
            layout.showLocalNetBanner,
            browseRailsSettled,
        ) {
            applyInitialBrowseFocus(
                columnState = columnState,
                layout = layout,
                focusState = focusState,
                resumeFocus = resumeFocus,
                targetBrowseKind = targetBrowseKind,
                browseRailsSettled = browseRailsSettled,
            )
        }

        LaunchedEffect(layout.isSearchMode, focusState.pendingFocusBrowseSearchButton) {
            if (!layout.isSearchMode && focusState.pendingFocusBrowseSearchButton) {
                val focused =
                    scrollAndRequestFocus(
                        columnState = columnState,
                        targetIndex = layout.controlRowIndex,
                        requester = focusState.browseSearchButtonFocus,
                        preferTopOfList = true,
                    )
                if (focused) {
                    focusState.pendingFocusBrowseSearchButton = false
                }
            }
        }

        LaunchedEffect(endShowFocusRecoveryToken) {
            if (endShowFocusRecoveryToken <= 0) return@LaunchedEffect
            recoverFocusAfterEndShow(
                columnState = columnState,
                layout = layout,
                focusState = focusState,
                targetBrowseKind = targetBrowseKind,
            )
        }
    }

    @Composable
    private fun BindSearch(
        search: LobbySearchState,
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
        targetSearchKind: MediaSourceKind?,
        onConsumePendingSearchResultFocus: () -> Unit,
    ) {
        LaunchedEffect(search.query, search.pendingFocusFirstResult) {
            if (search.pendingFocusFirstResult) {
                focusState.interactedSinceSearchSubmit = false
                focusState.isSearchEditing = false
            }
        }

        LaunchedEffect(search.isSearchMode, focusState.pendingScrollToSearchBar) {
            if (search.isSearchMode && focusState.pendingScrollToSearchBar) {
                ensureItemVisible(columnState, layout.searchBarIndex, preferTopOfList = true)
                focusState.pendingScrollToSearchBar = false
            }
        }

        LaunchedEffect(search.isSearchMode, focusState.isSearchEditing, focusState.pendingRestoreSearchBoxFocus) {
            if (search.isSearchMode && !focusState.isSearchEditing && focusState.pendingRestoreSearchBoxFocus) {
                val focused =
                    scrollAndRequestFocus(
                        columnState = columnState,
                        targetIndex = layout.searchBarIndex,
                        requester = focusState.searchBoxFocus,
                        preferTopOfList = true,
                    )
                if (focused) {
                    focusState.pendingRestoreSearchBoxFocus = false
                }
            }
        }

        LaunchedEffect(search.isSearchMode, search.query, targetSearchKind == null, focusState.isSearchEditing) {
            handleSearchEntryFocus(
                search = search,
                columnState = columnState,
                layout = layout,
                focusState = focusState,
                targetSearchKind = targetSearchKind,
            )
        }

        LaunchedEffect(
            search.isSearchMode,
            search.pendingFocusFirstResult,
            focusState.isSearchEditing,
            focusState.interactedSinceSearchSubmit,
            targetSearchKind,
            layout.showSearchNoneFound,
        ) {
            handleSearchResultFocus(
                search = search,
                columnState = columnState,
                layout = layout,
                focusState = focusState,
                targetSearchKind = targetSearchKind,
                onConsumePendingSearchResultFocus = onConsumePendingSearchResultFocus,
            )
        }
    }

    @Composable
    private fun BindRecovery(
        library: LobbyLibraryState,
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
        targetBrowseKind: MediaSourceKind?,
        targetSearchKind: MediaSourceKind?,
        browseRailsSettled: Boolean,
    ) {
        val activeRails = if (library.search.isSearchMode) library.search.rails else library.browseRails
        val recoveryKind = focusState.pendingRecoveryFocusKind
        val recoveryRail = activeRails.firstOrNull { it.kind == recoveryKind }

        LaunchedEffect(recoveryKind, recoveryRail?.content) {
            val kind = recoveryKind ?: return@LaunchedEffect
            val content = recoveryRail?.content ?: return@LaunchedEffect
            handleLaneRecovery(
                kind = kind,
                content = content,
                columnState = columnState,
                layout = layout,
                focusState = focusState,
            )
        }

        LaunchedEffect(
            focusState.pendingBannerRecoveryFocus,
            layout.showLocalNetBanner,
            targetBrowseKind,
            targetSearchKind,
            browseRailsSettled,
        ) {
            if (!focusState.pendingBannerRecoveryFocus || layout.showLocalNetBanner) return@LaunchedEffect
            handleBannerRecovery(
                columnState = columnState,
                layout = layout,
                focusState = focusState,
                targetBrowseKind = targetBrowseKind,
                targetSearchKind = targetSearchKind,
                browseRailsSettled = browseRailsSettled,
            )
        }
    }

    private suspend fun scrollAndRequestFocus(
        columnState: LazyListState,
        targetIndex: Int,
        requester: FocusRequester,
        preferTopOfList: Boolean = false,
    ): Boolean {
        ensureItemVisible(columnState, targetIndex, preferTopOfList)
        var focused = runCatching { requester.requestFocus() }.isSuccess
        if (!focused) {
            withFrameNanos {}
            focused = runCatching { requester.requestFocus() }.isSuccess
        }
        if (!focused && targetIndex >= 0) {
            columnState.scrollToItem(targetIndex)
            withFrameNanos {}
            focused = runCatching { requester.requestFocus() }.isSuccess
        }
        return focused
    }

    private suspend fun applyInitialBrowseFocus(
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
        resumeFocus: FocusRequester,
        targetBrowseKind: MediaSourceKind?,
        browseRailsSettled: Boolean,
    ) {
        if (focusState.initialFocusApplied || focusState.userHasInteracted || layout.isSearchMode) return
        when {
            layout.hasResume -> {
                if (scrollAndRequestFocus(columnState, layout.resumeIndex, resumeFocus, preferTopOfList = true)) {
                    focusState.initialFocusApplied = true
                }
            }
            targetBrowseKind != null ->
                requestBrowseLaneFocus(columnState, layout, focusState, targetBrowseKind)
            layout.showLocalNetBanner -> {
                val focused =
                    scrollAndRequestFocus(
                        columnState = columnState,
                        targetIndex = layout.localNetBannerIndex,
                        requester = focusState.localNetBannerFocus,
                        preferTopOfList = true,
                    )
                if (focused) {
                    focusState.initialFocusApplied = true
                }
            }
            browseRailsSettled -> {
                val focused =
                    scrollAndRequestFocus(
                        columnState = columnState,
                        targetIndex = layout.heroIndex,
                        requester = focusState.fallbackHeroFocus,
                        preferTopOfList = true,
                    )
                if (focused) {
                    focusState.initialFocusApplied = true
                }
            }
        }
    }

    private suspend fun recoverFocusAfterEndShow(
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
        targetBrowseKind: MediaSourceKind?,
    ) {
        when {
            layout.isSearchMode ->
                scrollAndRequestFocus(
                    columnState,
                    layout.searchBarIndex,
                    focusState.searchBoxFocus,
                    preferTopOfList = true,
                )
            targetBrowseKind != null ->
                requestBrowseLaneFocus(columnState, layout, focusState, targetBrowseKind)
            layout.showLocalNetBanner ->
                scrollAndRequestFocus(
                    columnState,
                    layout.localNetBannerIndex,
                    focusState.localNetBannerFocus,
                    preferTopOfList = true,
                )
            else ->
                scrollAndRequestFocus(
                    columnState,
                    layout.heroIndex,
                    focusState.fallbackHeroFocus,
                    preferTopOfList = true,
                )
        }
    }

    private suspend fun handleSearchEntryFocus(
        search: LobbySearchState,
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
        targetSearchKind: MediaSourceKind?,
    ) {
        if (!search.isSearchMode || focusState.isSearchEditing) return
        if (targetSearchKind == null) {
            scrollAndRequestFocus(
                columnState = columnState,
                targetIndex = layout.searchBarIndex,
                requester = focusState.searchBoxFocus,
                preferTopOfList = true,
            )
        } else if (!focusState.initialFocusApplied && !focusState.userHasInteracted && !search.pendingFocusFirstResult) {
            requestSearchLaneFocus(columnState, layout, focusState, targetSearchKind)
        }
    }

    private suspend fun handleSearchResultFocus(
        search: LobbySearchState,
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
        targetSearchKind: MediaSourceKind?,
        onConsumePendingSearchResultFocus: () -> Unit,
    ) {
        if (!search.isSearchMode || focusState.isSearchEditing || !search.pendingFocusFirstResult) return
        if (focusState.interactedSinceSearchSubmit || layout.showSearchNoneFound) {
            onConsumePendingSearchResultFocus()
            return
        }
        if (targetSearchKind != null) {
            requestSearchLaneFocus(columnState, layout, focusState, targetSearchKind)
        }
    }

    private suspend fun handleLaneRecovery(
        kind: MediaSourceKind,
        content: SourceRailContent,
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
    ) {
        when (content) {
            SourceRailContent.Idle,
            SourceRailContent.Loading,
            -> focusState.recoverySawLoading = true
            is SourceRailContent.Ready -> {
                val laneIdx = if (layout.isSearchMode) layout.searchLaneIndex(kind) else layout.browseLaneIndex(kind)
                if (content.movies.isNotEmpty()) {
                    ensureItemVisible(columnState, laneIdx)
                    focusState.recoveryLaneFocusToken += 1
                } else if (scrollAndRequestFocus(columnState, laneIdx, focusState.recoveryLaneCtaFocus)) {
                    clearLaneRecovery(focusState)
                }
            }
            is SourceRailContent.Failed -> {
                if (focusState.recoverySawLoading && content.reason != SourceLoadFailureReason.LocalNetworkRequired) {
                    val laneIdx = if (layout.isSearchMode) layout.searchLaneIndex(kind) else layout.browseLaneIndex(kind)
                    if (scrollAndRequestFocus(columnState, laneIdx, focusState.recoveryLaneCtaFocus)) {
                        clearLaneRecovery(focusState)
                    }
                }
            }
        }
    }

    private suspend fun handleBannerRecovery(
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
        targetBrowseKind: MediaSourceKind?,
        targetSearchKind: MediaSourceKind?,
        browseRailsSettled: Boolean,
    ) {
        val handled =
            when {
                layout.isSearchMode && targetSearchKind != null -> {
                    requestSearchLaneFocus(columnState, layout, focusState, targetSearchKind)
                    true
                }
                layout.isSearchMode ->
                    scrollAndRequestFocus(
                        columnState = columnState,
                        targetIndex = layout.searchBarIndex,
                        requester = focusState.searchBoxFocus,
                        preferTopOfList = true,
                    )
                targetBrowseKind != null -> {
                    requestBrowseLaneFocus(columnState, layout, focusState, targetBrowseKind)
                    true
                }
                browseRailsSettled ->
                    scrollAndRequestFocus(
                        columnState = columnState,
                        targetIndex = layout.heroIndex,
                        requester = focusState.fallbackHeroFocus,
                        preferTopOfList = true,
                    )
                else -> false
            }
        if (handled) {
            focusState.pendingBannerRecoveryFocus = false
        }
    }

    private suspend fun requestBrowseLaneFocus(
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
        kind: MediaSourceKind,
    ) {
        ensureItemVisible(columnState, layout.browseLaneIndex(kind))
        focusState.pendingBrowseLaneFocusKind = kind
        focusState.browseLaneFocusToken += 1
    }

    private suspend fun requestSearchLaneFocus(
        columnState: LazyListState,
        layout: LobbyColumnLayout,
        focusState: ConnectedFocusState,
        kind: MediaSourceKind,
    ) {
        ensureItemVisible(columnState, layout.searchLaneIndex(kind))
        focusState.pendingSearchLaneFocusKind = kind
        focusState.searchLaneFocusToken += 1
    }

    private suspend fun ensureItemVisible(
        columnState: LazyListState,
        targetIndex: Int,
        preferTopOfList: Boolean = false,
    ) {
        if (targetIndex < 0) return
        if (columnState.layoutInfo.visibleItemsInfo.isEmpty()) {
            withFrameNanos {}
        }
        val alreadyVisible = columnState.layoutInfo.visibleItemsInfo.any { it.index == targetIndex }
        if (alreadyVisible && (!preferTopOfList || columnState.firstVisibleItemIndex == 0)) return
        if (preferTopOfList) {
            columnState.scrollToItem(0)
            withFrameNanos {}
            if (columnState.layoutInfo.visibleItemsInfo.any { it.index == targetIndex }) return
        }
        columnState.scrollToItem(targetIndex)
        withFrameNanos {}
    }

    private fun clearLaneRecovery(focusState: ConnectedFocusState) {
        focusState.pendingRecoveryFocusKind = null
        focusState.recoverySawLoading = false
    }
}

private object ConnectedHomeHelpers {
    fun resolveTargetRail(
        rails: List<SourceRail>,
        restoredRef: FocusedMovieRef?,
    ): SourceRail? =
        restoredRef?.let { ref ->
            rails.firstOrNull { rail ->
                rail.kind == ref.sourceKind &&
                    (rail.content as? SourceRailContent.Ready)?.movies?.any { it.id == ref.movieId } == true
            }
        } ?: rails.firstOrNull { (it.content as? SourceRailContent.Ready)?.movies?.isNotEmpty() == true }

    fun laneActions(
        actions: LobbyActions,
        isSearch: Boolean,
        focusState: ConnectedFocusState,
    ): SourceLaneActions =
        SourceLaneActions(
            onMovieFocused = { movie -> actions.library.onMovieFocused(movie, isSearch) },
            onMovieSelected = { movie -> actions.onOpenSetup(movie, null) },
            onLoadMore = if (isSearch) actions.library.onLoadMoreSearch else actions.library.onLoadMoreBrowse,
            onRetry = { kind, reason ->
                if (reason != SourceLoadFailureReason.Unauthorized) {
                    focusState.pendingRecoveryFocusKind = kind
                    focusState.recoverySawLoading = false
                }
                actions.library.onRetrySource(kind, isSearch, reason)
            },
            onRetryTail = { kind, reason ->
                actions.library.onRetrySource(kind, isSearch, reason)
            },
            onOpenConnections = actions.onOpenConnections,
            onOpenAppSettings = actions.library.onOpenAppSettings,
        )

    @Composable
    fun containerPadding(isTv: Boolean): PaddingValues =
        if (isTv) {
            PaddingValues(
                horizontal = CinemaTheme.space.safeHorizontal,
                vertical = CinemaTheme.space.safeVertical,
            )
        } else {
            PaddingValues(horizontal = NON_TV_PAD_H, vertical = NON_TV_PAD_V)
        }

    fun handleRootKeyEvent(
        native: KeyEvent,
        focusState: ConnectedFocusState,
        onOpenSearch: () -> Unit,
    ): Boolean {
        if (native.action != KeyEvent.ACTION_DOWN) return false
        if (native.keyCode == KeyEvent.KEYCODE_SEARCH) {
            focusState.isSearchEditing = true
            focusState.pendingScrollToSearchBar = true
            focusState.editInputFocusToken += 1
            onOpenSearch()
            return true
        }
        focusState.userHasInteracted = true
        focusState.interactedSinceSearchSubmit = true
        focusState.pendingRecoveryFocusKind = null
        focusState.pendingBannerRecoveryFocus = false
        return false
    }

    fun addBrowseItems(
        scope: LazyListScope,
        args: ConnectedBrowseArgs,
    ) {
        val library = args.model.library
        val focusState = args.focusState
        scope.item(key = "cinema_hero") {
            CinemaHero(
                focusedMovie = args.focusedMovie,
                sourceCount = library.connectedSources.size,
                compact = args.compactHero,
                fallbackFocus = focusState.fallbackHeroFocus,
                actions =
                    CinemaHeroActions(
                        onPlanMovieNight = { movie -> args.actions.onOpenSetup(movie, null) },
                        onPlayNow = args.actions.library.onPlayNow,
                        onTriviaOnly = { args.actions.onOpenSetup(null, null) },
                    ),
            )
        }

        val searchActions = args.actions.library.search
        scope.item(key = "control_row") {
            LibraryControlRow(
                activeFilter = library.activeFilter,
                voiceSearchAvailable = library.search.voiceAvailable,
                voiceSearchError = library.search.voiceError,
                searchButtonFocus = focusState.browseSearchButtonFocus,
                actions =
                    LibraryControlActions(
                        onOpenSearch = {
                            if (!args.isTv) {
                                focusState.isSearchEditing = true
                                focusState.editInputFocusToken += 1
                            } else {
                                focusState.isSearchEditing = false
                            }
                            searchActions.onOpenSearch()
                        },
                        onLaunchVoiceSearch = {
                            focusState.isSearchEditing = false
                            searchActions.onLaunchVoiceSearch()
                        },
                        onSelectFilter = args.actions.library.onSelectFilter,
                    ),
            )
        }

        if (args.layout.showLocalNetBanner) {
            addLocalNetBannerItem(scope, library, focusState, args.actions)
        }

        if (args.layout.showBrowseShowAll) {
            scope.item(key = "browse_show_all") {
                Box(modifier = Modifier.padding(top = CinemaTheme.space.xs)) {
                    TvSecondaryButton(
                        text = stringResource(R.string.cinema_lane_show_all),
                        onClick = {
                            focusState.pendingFocusBrowseSearchButton = true
                            runCatching { focusState.browseSearchButtonFocus.requestFocus() }
                            args.actions.library.onSelectFilter(MediaFilter.ALL)
                        },
                    )
                }
            }
        }

        addBrowseLanes(scope, args)
    }

    private fun addBrowseLanes(
        scope: LazyListScope,
        args: ConnectedBrowseArgs,
    ) {
        val library = args.model.library
        val focusState = args.focusState
        val restoredBrowseRef = library.focusedMovieRef?.takeIf { !it.inSearch }
        scope.items(library.browseRails, key = { "browse_${it.kind.storageKey}" }) { rail ->
            val isTargetLane = rail.kind == args.targetRailKind
            val isPendingInitial = rail.kind == focusState.pendingBrowseLaneFocusKind
            val isPendingRecovery = rail.kind == focusState.pendingRecoveryFocusKind
            val restoredId = restoredBrowseRef?.takeIf { it.sourceKind == rail.kind }?.movieId
            val laneToken =
                when {
                    isPendingRecovery -> focusState.recoveryLaneFocusToken
                    isPendingInitial -> focusState.browseLaneFocusToken
                    else -> 0
                }
            SourceMovieLane(
                rail = rail,
                isSearch = false,
                storagePermanentlyDenied = library.storagePermanentlyDenied,
                artworkLoader = args.render.artworkLoader,
                artworkRetryKey = args.render.artworkRetryKey,
                actions = args.render.laneActions,
                focusConfig =
                    SourceLaneFocusConfig(
                        firstPosterFocus = if (isTargetLane) focusState.firstBrowsePosterFocus else null,
                        restoredMovieId = if (isPendingRecovery) null else restoredId,
                        focusRequestToken = laneToken,
                        onFocusRestored = {
                            if (isPendingRecovery) {
                                focusState.pendingRecoveryFocusKind = null
                                focusState.recoverySawLoading = false
                            }
                            if (isPendingInitial) {
                                focusState.pendingBrowseLaneFocusKind = null
                                focusState.initialFocusApplied = true
                            }
                        },
                        recoveryCtaFocus = if (isPendingRecovery) focusState.recoveryLaneCtaFocus else null,
                    ),
            )
        }
    }

    fun addSearchItems(
        scope: LazyListScope,
        args: ConnectedSearchArgs,
    ) {
        val library = args.library
        val search = library.search
        val focusState = args.focusState

        addSearchBarItem(scope, library, focusState, args.actions.library.search)

        if (args.layout.showLocalNetBanner) {
            addLocalNetBannerItem(scope, library, focusState, args.actions)
        }

        if (search.query.trim().isEmpty()) {
            scope.item(key = "search_prompt") {
                SearchIdlePrompt(
                    connectedSources = library.connectedSources,
                    voiceSearchAvailable = search.voiceAvailable,
                )
            }
        } else if (search.rails.isNotEmpty()) {
            if (args.layout.showSearchNoneFound) {
                scope.item(key = "search_none_found") {
                    Text(
                        text = stringResource(R.string.cinema_search_none_found_all, search.query.trim()),
                        style = CinemaTheme.type.body,
                        color = CinemaTheme.colors.muted,
                        modifier = Modifier.padding(top = CinemaTheme.space.xs),
                    )
                }
            }
            addSearchLanes(scope, args)
        }
    }

    private fun addSearchBarItem(
        scope: LazyListScope,
        library: LobbyLibraryState,
        focusState: ConnectedFocusState,
        searchActions: LobbySearchActions,
    ) {
        val search = library.search
        scope.item(key = "search_bar") {
            LibrarySearchBarRow(
                state =
                    LibrarySearchBarState(
                        query = search.query,
                        connectedSources = library.connectedSources,
                        voiceSearchAvailable = search.voiceAvailable,
                        voiceSearchError = search.voiceError,
                        hasSearchRails = search.rails.isNotEmpty(),
                        isEditing = focusState.isSearchEditing,
                        editFocusToken = focusState.editInputFocusToken,
                    ),
                searchBoxFocus = focusState.searchBoxFocus,
                actions =
                    LibrarySearchBarActions(
                        onQueryChanged = searchActions.onQueryChanged,
                        onSubmit = {
                            focusState.isSearchEditing = false
                            focusState.pendingRestoreSearchBoxFocus = false
                            focusState.interactedSinceSearchSubmit = false
                            searchActions.onSubmitSearch()
                        },
                        onClearQuery = { keepEditing ->
                            if (keepEditing) {
                                focusState.isSearchEditing = true
                                focusState.editInputFocusToken += 1
                            } else {
                                focusState.isSearchEditing = false
                                focusState.pendingRestoreSearchBoxFocus = true
                            }
                            searchActions.onClearQuery()
                        },
                        onLaunchVoiceSearch = {
                            focusState.isSearchEditing = false
                            searchActions.onLaunchVoiceSearch()
                        },
                        onExitSearch = {
                            focusState.isSearchEditing = false
                            focusState.pendingRestoreSearchBoxFocus = false
                            focusState.pendingFocusBrowseSearchButton = true
                            searchActions.onExitSearch()
                        },
                        onEnterEditing = {
                            focusState.isSearchEditing = true
                            focusState.editInputFocusToken += 1
                        },
                        onExitEditing = { restoreBoxFocus ->
                            focusState.isSearchEditing = false
                            if (restoreBoxFocus) {
                                focusState.pendingRestoreSearchBoxFocus = true
                            }
                        },
                    ),
            )
        }
    }

    private fun addSearchLanes(
        scope: LazyListScope,
        args: ConnectedSearchArgs,
    ) {
        val library = args.library
        val search = library.search
        val focusState = args.focusState
        val searchActions = args.actions.library.search
        scope.items(search.rails, key = { "search_${it.kind.storageKey}" }) { rail ->
            val isTargetLane = rail.kind == args.targetRailKind
            val isPendingSearchFocus = rail.kind == focusState.pendingSearchLaneFocusKind
            val isPendingRecovery = rail.kind == focusState.pendingRecoveryFocusKind
            val restoredId = args.restoredRef?.takeIf { it.sourceKind == rail.kind }?.movieId
            val laneToken =
                when {
                    isPendingRecovery -> focusState.recoveryLaneFocusToken
                    isPendingSearchFocus -> focusState.searchLaneFocusToken
                    else -> 0
                }
            SourceMovieLane(
                rail = rail,
                isSearch = true,
                storagePermanentlyDenied = library.storagePermanentlyDenied,
                artworkLoader = args.render.artworkLoader,
                artworkRetryKey = args.render.artworkRetryKey,
                actions = args.render.laneActions,
                focusConfig =
                    SourceLaneFocusConfig(
                        firstPosterFocus = if (isTargetLane) focusState.firstSearchPosterFocus else null,
                        restoredMovieId = if (isPendingRecovery || search.pendingFocusFirstResult) null else restoredId,
                        focusRequestToken = laneToken,
                        onFocusRestored = {
                            if (isPendingRecovery) {
                                focusState.pendingRecoveryFocusKind = null
                                focusState.recoverySawLoading = false
                            }
                            if (isPendingSearchFocus) {
                                focusState.pendingSearchLaneFocusKind = null
                                focusState.initialFocusApplied = true
                                if (search.pendingFocusFirstResult) {
                                    searchActions.onConsumePendingSearchResultFocus()
                                }
                            }
                        },
                        recoveryCtaFocus = if (isPendingRecovery) focusState.recoveryLaneCtaFocus else null,
                    ),
            )
        }
    }

    private fun addLocalNetBannerItem(
        scope: LazyListScope,
        library: LobbyLibraryState,
        focusState: ConnectedFocusState,
        actions: LobbyActions,
    ) {
        scope.item(key = "local_net_banner") {
            LocalNetworkAccessBanner(
                permanentlyDenied = library.localNetworkPermanentlyDenied,
                onAllow = {
                    focusState.pendingBannerRecoveryFocus = true
                    actions.library.onRequestLocalNetwork()
                },
                onOpenSettings = actions.library.onOpenAppSettings,
                ctaFocus = focusState.localNetBannerFocus,
            )
        }
    }
}

@Composable
private fun SearchIdlePrompt(
    connectedSources: List<SourceSummary>,
    voiceSearchAvailable: Boolean,
) {
    val promptText =
        when {
            !voiceSearchAvailable -> stringResource(R.string.cinema_search_prompt_no_voice)
            connectedSources.size == 1 -> {
                val only = connectedSources.single()
                val name =
                    only.serverName?.takeIf { it.isNotBlank() }
                        ?: stringResource(HomeChrome.sourceLabelRes(only.kind))
                stringResource(R.string.cinema_search_prompt_one, name)
            }
            else ->
                pluralStringResource(
                    R.plurals.cinema_search_prompt_all,
                    connectedSources.size,
                    connectedSources.size,
                )
        }

    Text(
        text = promptText,
        style = CinemaTheme.type.body,
        color = CinemaTheme.colors.muted,
        modifier = Modifier.padding(vertical = CinemaTheme.space.sm),
    )
}

/** Shared Dish-styled confirmation dialog with Cancel focused by default for TV remote safety. */
@Composable
internal fun CinemaConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    cancelLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
) {
    val colors = CinemaTheme.colors
    val cancelFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { cancelFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        TvPanel(
            elevated = true,
            modifier = Modifier.widthIn(min = DIALOG_MIN_WIDTH, max = DIALOG_MAX_WIDTH),
        ) {
            Text(
                text = title,
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
            )
            Text(
                text = message,
                style = CinemaTheme.type.body,
                color = colors.onSurface,
            )
            Spacer(modifier = Modifier.height(CinemaTheme.space.sm))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md, Alignment.End),
            ) {
                TvSecondaryButton(
                    text = cancelLabel,
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(cancelFocus),
                )
                if (destructive) {
                    TvDestructiveButton(
                        text = confirmLabel,
                        onClick = onConfirm,
                    )
                } else {
                    TvPrimaryButton(
                        text = confirmLabel,
                        onClick = onConfirm,
                    )
                }
            }
        }
    }
}

/** TV-safe error dialog when direct movie playback fails or the target player is not installed. */
@Composable
internal fun MovieLaunchErrorDialog(
    movieTitle: String,
    message: String,
    onOpenConnections: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val closeFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { closeFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        TvPanel(
            elevated = true,
            modifier = Modifier.widthIn(min = DIALOG_MIN_WIDTH, max = DIALOG_MAX_WIDTH),
        ) {
            TvSectionEyebrow(
                text = movieTitle,
                color = colors.error,
            )
            Text(
                text = stringResource(R.string.home_launch_error_title),
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
            )
            Text(
                text = message,
                style = CinemaTheme.type.body,
                color = colors.onSurface,
            )
            Spacer(modifier = Modifier.height(CinemaTheme.space.sm))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md, Alignment.End),
            ) {
                TvSecondaryButton(
                    text = stringResource(R.string.home_nav_connections),
                    iconRes = R.drawable.ic_connections,
                    onClick = onOpenConnections,
                )
                TvPrimaryButton(
                    text = stringResource(R.string.action_close),
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(closeFocus),
                )
            }
        }
    }
}

private const val LOBBY_BACKDROP_DIM = 0.68f
private const val WALL_CLOCK_REFRESH_MS = 30_000L
private const val BACKDROP_WIDTH_PX = 1920
private const val BACKDROP_HEIGHT_PX = 1080
private const val PACK_COVER_DECODE_WIDTH_PX = 640
private const val PACK_COVER_DECODE_HEIGHT_PX = 360
private val COMPACT_HERO_MAX_HEIGHT = 480.dp
private val NARROW_CLOCK_HIDE_WIDTH = 760.dp
private val NARROW_PILL_STACK_WIDTH = 720.dp
private val TRIVIA_HERO_MAX_WIDTH = 720.dp
private val CONNECTED_SECTION_GAP = 6.dp
private val NON_TV_PAD_H = 16.dp
private val NON_TV_PAD_V = 12.dp
private val TOP_BAR_BTN_HEIGHT = 40.dp
private val TOP_BAR_BTN_PAD_H = 14.dp
private val TOP_BAR_BTN_PAD_V = 8.dp
private val TOP_BAR_COMPACT_BTN_HEIGHT = 36.dp
private val TOP_BAR_COMPACT_BTN_PAD_H = 10.dp
private val TOP_BAR_COMPACT_BTN_PAD_V = 6.dp
private val TOP_BAR_ICON_SIZE = 18.dp
private val HOME_PACK_CARD_WIDTH = 228.dp
private val RAIL_PAD_H = 8.dp
private val RAIL_PAD_V = 8.dp
private val DIALOG_MIN_WIDTH = 440.dp
private val DIALOG_MAX_WIDTH = 560.dp
