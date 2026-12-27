// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import com.tinkernorth.trivia.core.sources.SourceMoviesState
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.store.OnboardingState
import com.tinkernorth.trivia.source.system.isLocalNetworkPermissionEnforced
import com.tinkernorth.trivia.ui.common.ContextStringLookup
import com.tinkernorth.trivia.ui.common.animationsDisabled
import com.tinkernorth.trivia.ui.common.resolve
import com.tinkernorth.trivia.ui.kit.TvChoiceChip
import com.tinkernorth.trivia.ui.kit.TvCinematicBackdrop
import com.tinkernorth.trivia.ui.kit.TvDestructiveButton
import com.tinkernorth.trivia.ui.kit.TvGhostButton
import com.tinkernorth.trivia.ui.kit.TvInlineNotice
import com.tinkernorth.trivia.ui.kit.TvListRow
import com.tinkernorth.trivia.ui.kit.TvPackCard
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPosterCard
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

/** Aggregated immutable UI inputs for [MovieNightLobbyScreen]. */
data class LobbyUiModel(
    val mainMenu: MainMenuUiState,
    val onboarding: OnboardingState,
    val connectedSources: List<SourceSummary>,
    val activeSource: SourceSummary?,
    val movies: SourceMoviesState,
    val activeFilter: MediaFilter,
    val availablePacks: AvailablePacksState,
)

/** Kept-session lifecycle callbacks surfaced from the shared resume banner. */
data class LobbySessionActions(
    val onResume: () -> Unit,
    val onStartOver: () -> Unit,
    val onStopShow: () -> Unit,
)

/** Connected movie-library browse, direct playback, and source-switching callbacks. */
data class LobbyLibraryActions(
    val onSelectSource: (MediaSourceKind) -> Unit,
    val onPlayNow: (SourceMovie) -> Unit,
    val onSelectFilter: (MediaFilter) -> Unit,
    val onRetryMovies: () -> Unit,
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
    val onOpenConnections: () -> Unit,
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
    fun ConnectedSourcePill(
        source: SourceSummary,
        interactive: Boolean,
        onClick: () -> Unit,
        modifier: Modifier = Modifier,
    ) {
        val colors = CinemaTheme.colors
        val shape = RoundedCornerShape(CinemaTheme.radii.control)
        var isFocused by remember { mutableStateOf(false) }

        val label = stringResource(sourceLabelRes(source.kind))
        val detail =
            source.serverName
                ?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals(label, ignoreCase = true) }
                ?: source.subtitle
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals(label, ignoreCase = true) }
        val text = if (detail != null) "$label · $detail" else label

        val pillModifier =
            if (interactive) {
                modifier
                    .semantics { role = Role.Button }
                    .tvFocusableSurface(
                        shape = shape,
                        onClick = onClick,
                        focusedScale = CinemaTheme.focus.buttonScale,
                        onFocusChanged = { isFocused = it },
                    )
            } else {
                modifier
            }

        Row(
            modifier =
                pillModifier
                    .clip(shape)
                    .background(colors.surfaceDim, shape)
                    .then(
                        if (isFocused) {
                            Modifier
                        } else {
                            Modifier.border(HAIRLINE_WIDTH, colors.cardStroke, shape)
                        },
                    ).defaultMinSize(minHeight = TOP_BAR_PILL_HEIGHT)
                    .padding(horizontal = CinemaTheme.space.md, vertical = TOP_BAR_PILL_PAD_V),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(STATUS_DOT_SIZE)
                        .clip(CircleShape)
                        .background(colors.success, CircleShape),
            )
            Text(
                text = text,
                style = CinemaTheme.type.detail,
                color = if (isFocused) colors.onSurfaceStrong else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (interactive) {
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_right),
                    contentDescription = null,
                    tint = if (isFocused) colors.onSurfaceStrong else colors.muted,
                    modifier = Modifier.size(TOP_BAR_ICON_SIZE),
                )
            }
        }
    }

    @Composable
    fun TopBarCompactAction(
        label: String,
        @DrawableRes iconRes: Int,
        onClick: () -> Unit,
        tonal: Boolean = false,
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
                    .defaultMinSize(minHeight = TOP_BAR_BTN_HEIGHT)
                    .padding(horizontal = TOP_BAR_BTN_PAD_H, vertical = TOP_BAR_BTN_PAD_V),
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
 * or into Movie Night Home (movie backdrop, focused film hero, library filters, and 2:3 poster
 * rail) when one or more real movie libraries are connected.
 */
@Composable
fun MovieNightLobbyScreen(
    model: LobbyUiModel,
    artworkLoader: RemoteArtworkLoader,
    actions: LobbyActions,
    modifier: Modifier = Modifier,
    artworkRetryKey: Any = Unit,
) {
    val hasConnectedSource = model.connectedSources.isNotEmpty()
    val readyMovies = (model.movies as? SourceMoviesState.Ready)?.movies.orEmpty()
    var focusedMovieId by remember(model.activeSource?.kind, model.activeFilter) { mutableStateOf<String?>(null) }

    val focusedMovie =
        remember(readyMovies, focusedMovieId) {
            readyMovies.firstOrNull { it.id == focusedMovieId } ?: readyMovies.firstOrNull()
        }

    LaunchedEffect(readyMovies) {
        if (readyMovies.isNotEmpty() && readyMovies.none { it.id == focusedMovieId }) {
            focusedMovieId = readyMovies.first().id
        }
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
    var showSourceSwitcher by remember { mutableStateOf(false) }

    val resumeFocus = remember { FocusRequester() }
    val primaryFocus = remember { FocusRequester() }

    LaunchedEffect(hasConnectedSource, model.mainMenu.resume != null, focusedMovie != null) {
        runCatching {
            if (model.mainMenu.resume != null) {
                resumeFocus.requestFocus()
            } else {
                primaryFocus.requestFocus()
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        TvCinematicBackdrop(
            bitmap = if (hasConnectedSource) backdropBitmap else null,
            dimStrength = LOBBY_BACKDROP_DIM,
        )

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
                connectedSources = model.connectedSources,
                activeSource = model.activeSource,
                update = if (hasConnectedSource) model.mainMenu.update else null,
                onOpenSourceSwitcher = { showSourceSwitcher = true },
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

            if (hasConnectedSource) {
                ConnectedLibraryHome(
                    moviesState = model.movies,
                    activeFilter = model.activeFilter,
                    focusedMovie = focusedMovie,
                    compact = model.mainMenu.resume != null,
                    primaryFocus = primaryFocus,
                    artworkLoader = artworkLoader,
                    artworkRetryKey = artworkRetryKey,
                    onMovieFocused = { focusedMovieId = it.id },
                    actions = actions,
                )
            } else {
                TriviaFirstHome(
                    model = model,
                    primaryFocus = primaryFocus,
                    artworkLoader = artworkLoader,
                    artworkRetryKey = artworkRetryKey,
                    actions = actions,
                )
            }
        }

        if (showSourceSwitcher && model.connectedSources.size >= 2) {
            SourceSwitcherDialog(
                connectedSources = model.connectedSources,
                onSelectSource = { kind ->
                    showSourceSwitcher = false
                    val alreadyReadyActive =
                        kind == model.activeSource?.kind &&
                            model.movies is SourceMoviesState.Ready &&
                            model.activeFilter == MediaFilter.ALL
                    if (!alreadyReadyActive) {
                        actions.library.onSelectSource(kind)
                    }
                },
                onManageConnections = {
                    showSourceSwitcher = false
                    actions.onOpenConnections()
                },
                onDismiss = { showSourceSwitcher = false },
            )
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
                    runCatching { primaryFocus.requestFocus() }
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
    connectedSources: List<SourceSummary>,
    activeSource: SourceSummary?,
    update: UpdatePillCopy?,
    onOpenSourceSwitcher: () -> Unit,
    actions: LobbyActions,
) {
    val colors = CinemaTheme.colors
    val clockText = HomeChrome.rememberWallClockText()
    val shownSource = activeSource?.takeIf { it.connected } ?: connectedSources.firstOrNull()

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvSectionEyebrow(
                text = stringResource(R.string.cinema_brand_lockup),
                color = colors.primary,
            )
            Text(
                text = clockText,
                style = CinemaTheme.type.mono,
                color = colors.onSurface,
                maxLines = 1,
            )
            if (shownSource != null && connectedSources.isNotEmpty()) {
                HomeChrome.ConnectedSourcePill(
                    source = shownSource,
                    interactive = connectedSources.size >= 2,
                    onClick = onOpenSourceSwitcher,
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
                    onClick = { actions.notices.onOpenUpdate(update) },
                )
            }
            HomeChrome.TopBarCompactAction(
                label = stringResource(R.string.home_nav_connections),
                iconRes = R.drawable.ic_connections,
                onClick = actions.onOpenConnections,
            )
            HomeChrome.TopBarCompactAction(
                label = stringResource(R.string.menu_settings),
                iconRes = R.drawable.ic_settings,
                onClick = actions.onOpenSettings,
            )
            HomeChrome.TopBarCompactAction(
                label = stringResource(R.string.menu_support),
                iconRes = R.drawable.ic_heart,
                onClick = actions.onOpenSupport,
            )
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
                onPrimaryAction = actions.onOpenConnections,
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
    moviesState: SourceMoviesState,
    activeFilter: MediaFilter,
    focusedMovie: SourceMovie?,
    compact: Boolean,
    primaryFocus: FocusRequester,
    artworkLoader: RemoteArtworkLoader,
    artworkRetryKey: Any,
    onMovieFocused: (SourceMovie) -> Unit,
    actions: LobbyActions,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val reduceMotion = remember(context) { context.animationsDisabled() }
    val readyCount = (moviesState as? SourceMoviesState.Ready)?.movies?.size

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
    ) {
        Column(
            modifier = Modifier.widthIn(max = HERO_MAX_WIDTH),
            verticalArrangement = Arrangement.spacedBy(if (compact) CinemaTheme.space.xs else HERO_VERTICAL_GAP),
        ) {
            AnimatedContent(
                targetState = focusedMovie,
                transitionSpec = {
                    val ms = if (reduceMotion) 0 else HERO_CROSSFADE_MS
                    fadeIn(tween(ms)) togetherWith fadeOut(tween(ms))
                },
                label = "lobbyHeroMovie",
            ) { current ->
                Column(verticalArrangement = Arrangement.spacedBy(HERO_INNER_GAP)) {
                    Text(
                        text = current?.name ?: stringResource(R.string.cinema_lobby_title),
                        style = if (compact) CinemaTheme.type.headline else CinemaTheme.type.hero,
                        color = colors.onSurfaceStrong,
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    if (current != null) {
                        HomeChrome.MovieMetadataRow(movie = current)
                    }

                    val synopsis =
                        current?.overview?.trim()?.takeIf { it.isNotEmpty() }
                            ?: stringResource(R.string.cinema_lobby_subtitle)
                    Text(
                        text = synopsis,
                        style = CinemaTheme.type.body,
                        color = colors.muted,
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(modifier = Modifier.height(CinemaTheme.space.xs))

            Row(
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvPrimaryButton(
                    text = stringResource(R.string.home_plan_movie_night),
                    onClick = { actions.onOpenSetup(focusedMovie, null) },
                    enabled = focusedMovie != null,
                    modifier = if (focusedMovie != null) Modifier.focusRequester(primaryFocus) else Modifier,
                )
                TvSecondaryButton(
                    text = stringResource(R.string.home_play_now),
                    iconRes = R.drawable.ic_play,
                    onClick = { focusedMovie?.let(actions.library.onPlayNow) },
                    enabled = focusedMovie != null,
                )
                TvGhostButton(
                    text = stringResource(R.string.cinema_trivia_only),
                    onClick = { actions.onOpenSetup(null, null) },
                    modifier = if (focusedMovie == null) Modifier.focusRequester(primaryFocus) else Modifier,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = FILTER_PAD_H, vertical = FILTER_PAD_V),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            ) {
                items(FILTER_ITEMS, key = { it.first.name }) { (filter, labelRes) ->
                    TvChoiceChip(
                        label = stringResource(labelRes),
                        selected = activeFilter == filter,
                        onClick = { actions.library.onSelectFilter(filter) },
                    )
                }
            }
            if (readyCount != null) {
                Text(
                    text = pluralStringResource(R.plurals.cinema_movies_count, readyCount, readyCount),
                    style = CinemaTheme.type.detail,
                    color = colors.muted,
                    maxLines = 1,
                )
            }
        }

        MoviePosterRailSection(
            moviesState = moviesState,
            artworkLoader = artworkLoader,
            artworkRetryKey = artworkRetryKey,
            onMovieFocused = onMovieFocused,
            onMovieSelected = { actions.onOpenSetup(it, null) },
            onRetry = actions.library.onRetryMovies,
            onOpenConnections = actions.onOpenConnections,
        )
    }
}

@Composable
private fun MoviePosterRailSection(
    moviesState: SourceMoviesState,
    artworkLoader: RemoteArtworkLoader,
    artworkRetryKey: Any,
    onMovieFocused: (SourceMovie) -> Unit,
    onMovieSelected: (SourceMovie) -> Unit,
    onRetry: () -> Unit,
    onOpenConnections: () -> Unit,
) {
    val colors = CinemaTheme.colors
    when (moviesState) {
        SourceMoviesState.Idle, SourceMoviesState.Loading -> {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(POSTER_CARD_HEIGHT),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(LOADING_SPINNER_SIZE),
                    color = colors.primary,
                    strokeWidth = LOADING_SPINNER_STROKE,
                )
                Text(
                    text = stringResource(R.string.cinema_movies_loading),
                    style = CinemaTheme.type.body,
                    color = colors.onSurface,
                )
            }
        }
        is SourceMoviesState.Failed -> {
            val primaryActionLabelRes =
                if (moviesState.reason == SourceLoadFailureReason.LocalNetworkRequired && isLocalNetworkPermissionEnforced()) {
                    R.string.sources_allow_local_net
                } else {
                    R.string.cinema_movies_retry
                }
            TvPanel(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.cinema_movies_error),
                    style = CinemaTheme.type.title,
                    color = colors.error,
                )
                if (moviesState.message.isNotBlank()) {
                    Text(
                        text = moviesState.message,
                        style = CinemaTheme.type.detail,
                        color = colors.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md)) {
                    TvPrimaryButton(
                        text = stringResource(primaryActionLabelRes),
                        onClick = onRetry,
                    )
                    TvSecondaryButton(
                        text = stringResource(R.string.home_nav_connections),
                        iconRes = R.drawable.ic_connections,
                        onClick = onOpenConnections,
                    )
                }
            }
        }
        is SourceMoviesState.Ready -> {
            if (moviesState.movies.isEmpty()) {
                TvPanel(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.cinema_movies_empty),
                        style = CinemaTheme.type.body,
                        color = colors.muted,
                    )
                }
            } else {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = RAIL_PAD_H, vertical = RAIL_PAD_V),
                    horizontalArrangement = Arrangement.spacedBy(RAIL_ITEM_GAP),
                ) {
                    items(moviesState.movies, key = { it.id }) { movie ->
                        val posterBitmap =
                            rememberRemoteArtwork(
                                loader = artworkLoader,
                                url = movie.primaryImageUrl,
                                maxWidth = POSTER_DECODE_WIDTH_PX,
                                maxHeight = POSTER_DECODE_HEIGHT_PX,
                                retryKey = artworkRetryKey,
                            )
                        val subtitle =
                            listOfNotNull(
                                movie.year?.toString(),
                                movie.formattedRuntime(),
                            ).joinToString(separator = " · ").takeIf { it.isNotEmpty() }
                        val badges = listOfNotNull(movie.videoBadge?.takeIf { it.isNotBlank() })

                        TvPosterCard(
                            title = movie.name,
                            subtitle = subtitle,
                            badges = badges,
                            bitmap = posterBitmap,
                            selected = false,
                            onFocused = { onMovieFocused(movie) },
                            onClick = { onMovieSelected(movie) },
                            modifier = Modifier.size(width = POSTER_CARD_WIDTH, height = POSTER_CARD_HEIGHT),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceSwitcherDialog(
    connectedSources: List<SourceSummary>,
    onSelectSource: (MediaSourceKind) -> Unit,
    onManageConnections: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val initialFocus = remember { FocusRequester() }
    val activeIndex = remember(connectedSources) { connectedSources.indexOfFirst { it.active }.coerceAtLeast(0) }

    LaunchedEffect(Unit) {
        runCatching { initialFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        TvPanel(
            elevated = true,
            modifier = Modifier.widthIn(min = SWITCHER_MIN_WIDTH, max = SWITCHER_MAX_WIDTH),
        ) {
            TvSectionEyebrow(
                text = stringResource(R.string.connections_section_connected),
                color = colors.primary,
            )
            Text(
                text = stringResource(R.string.home_switch_source_title),
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
            )

            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = CinemaTheme.space.xs),
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            ) {
                connectedSources.forEachIndexed { index, source ->
                    val label = stringResource(HomeChrome.sourceLabelRes(source.kind))
                    val hostOrName =
                        source.serverName?.takeIf { it.isNotBlank() }
                            ?: source.subtitle?.takeIf { it.isNotBlank() }
                    val rowSubtitle =
                        when {
                            hostOrName != null && source.movieCount != null ->
                                pluralStringResource(
                                    R.plurals.connections_source_movies_count,
                                    source.movieCount,
                                    hostOrName,
                                    source.movieCount,
                                )
                            hostOrName != null -> hostOrName
                            source.movieCount != null ->
                                pluralStringResource(R.plurals.cinema_movies_count, source.movieCount, source.movieCount)
                            else -> null
                        }

                    TvListRow(
                        title = label,
                        subtitle = rowSubtitle,
                        iconRes = HomeChrome.sourceIconRes(source.kind),
                        statusDotColor = if (source.active) colors.success else null,
                        statusText = if (source.active) stringResource(R.string.sources_status_active) else null,
                        showChevron = !source.active,
                        onClick = { onSelectSource(source.kind) },
                        modifier = if (index == activeIndex) Modifier.focusRequester(initialFocus) else Modifier,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvSecondaryButton(
                    text = stringResource(R.string.home_manage_connections),
                    iconRes = R.drawable.ic_connections,
                    onClick = onManageConnections,
                )
                TvGhostButton(
                    text = stringResource(R.string.action_close),
                    onClick = onDismiss,
                )
            }
        }
    }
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

private val FILTER_ITEMS: List<Pair<MediaFilter, Int>> =
    listOf(
        MediaFilter.ALL to R.string.cinema_filter_all,
        MediaFilter.RECENTLY_ADDED to R.string.cinema_filter_recent,
        MediaFilter.UNWATCHED to R.string.cinema_filter_unwatched,
        MediaFilter.FAVORITES to R.string.cinema_filter_favorites,
    )

private const val LOBBY_BACKDROP_DIM = 0.68f
private const val HERO_CROSSFADE_MS = 220
private const val WALL_CLOCK_REFRESH_MS = 30_000L
private const val BACKDROP_WIDTH_PX = 1920
private const val BACKDROP_HEIGHT_PX = 1080
private const val POSTER_DECODE_WIDTH_PX = 400
private const val POSTER_DECODE_HEIGHT_PX = 600
private const val PACK_COVER_DECODE_WIDTH_PX = 640
private const val PACK_COVER_DECODE_HEIGHT_PX = 360
private val TRIVIA_HERO_MAX_WIDTH = 720.dp
private val HERO_MAX_WIDTH = 640.dp
private val HERO_VERTICAL_GAP = 6.dp
private val HERO_INNER_GAP = 4.dp
private val TOP_BAR_PILL_HEIGHT = 38.dp
private val TOP_BAR_PILL_PAD_V = 6.dp
private val TOP_BAR_BTN_HEIGHT = 40.dp
private val TOP_BAR_BTN_PAD_H = 14.dp
private val TOP_BAR_BTN_PAD_V = 8.dp
private val TOP_BAR_ICON_SIZE = 18.dp
private val STATUS_DOT_SIZE = 8.dp
private val HAIRLINE_WIDTH = 1.dp
private val HOME_PACK_CARD_WIDTH = 228.dp
private val FILTER_PAD_H = 6.dp
private val FILTER_PAD_V = 6.dp
private val POSTER_CARD_WIDTH = 116.dp
private val POSTER_CARD_HEIGHT = 174.dp
private val RAIL_PAD_H = 8.dp
private val RAIL_PAD_V = 8.dp
private val RAIL_ITEM_GAP = 16.dp
private val LOADING_SPINNER_SIZE = 28.dp
private val LOADING_SPINNER_STROKE = 3.dp
private val SWITCHER_MIN_WIDTH = 480.dp
private val SWITCHER_MAX_WIDTH = 620.dp
private val DIALOG_MIN_WIDTH = 440.dp
private val DIALOG_MAX_WIDTH = 560.dp
