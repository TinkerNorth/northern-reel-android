// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.SourcePageError
import com.tinkernorth.trivia.core.sources.SourceRail
import com.tinkernorth.trivia.core.sources.SourceRailContent
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.ui.common.isTelevision
import com.tinkernorth.trivia.ui.kit.TvPosterCard
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.tvFocusableSurface
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import kotlinx.coroutines.flow.distinctUntilChanged

/** Callbacks surfaced by [SourceMovieLane] for poster focus, selection, pagination, and recovery. */
internal data class SourceLaneActions(
    val onMovieFocused: (SourceMovie) -> Unit,
    val onMovieSelected: (SourceMovie) -> Unit,
    val onLoadMore: (MediaSourceKind) -> Unit,
    val onRetry: (MediaSourceKind, SourceLoadFailureReason?) -> Unit,
    val onRetryTail: (MediaSourceKind, SourceLoadFailureReason?) -> Unit,
    val onOpenConnections: (MediaSourceKind?) -> Unit,
    val onOpenAppSettings: () -> Unit,
)

/** Optional focus restoration hooks passed into [SourceMovieLane]. */
internal data class SourceLaneFocusConfig(
    val firstPosterFocus: FocusRequester? = null,
    val restoredMovieId: String? = null,
    val focusRequestToken: Int = 0,
    val onFocusRestored: () -> Unit = {},
    val recoveryCtaFocus: FocusRequester? = null,
    val onLaneFocusChanged: (Boolean) -> Unit = {},
)

/**
 * Single horizontal lane owned by one connected real media source across Browse, Favourites, and
 * Search. Handles skeleton/search loading, incremental pagination with non-destructive tail error
 * recovery, calm empty states, and per-source permission/auth/offline recovery bands.
 */
@Composable
internal fun SourceMovieLane(
    rail: SourceRail,
    isSearch: Boolean,
    storagePermanentlyDenied: Boolean,
    artworkLoader: RemoteArtworkLoader,
    artworkRetryKey: Any,
    actions: SourceLaneActions,
    modifier: Modifier = Modifier,
    focusConfig: SourceLaneFocusConfig = SourceLaneFocusConfig(),
) {
    var laneHasFocus by remember { mutableStateOf(false) }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .onFocusChanged { state ->
                    val hasFocus = state.hasFocus
                    if (hasFocus != laneHasFocus) {
                        laneHasFocus = hasFocus
                        focusConfig.onLaneFocusChanged(hasFocus)
                    }
                },
        verticalArrangement = Arrangement.spacedBy(LANE_HEADER_GAP),
    ) {
        SourceLaneHeader(
            rail = rail,
            isSearch = isSearch,
            laneHasFocus = laneHasFocus,
        )

        when (val content = rail.content) {
            SourceRailContent.Idle,
            SourceRailContent.Loading,
            ->
                if (isSearch) {
                    LaneStatusStrip(
                        text = stringResource(R.string.cinema_search_searching),
                        showSpinner = true,
                    )
                } else {
                    LaneLoadingSkeleton()
                }
            is SourceRailContent.Ready ->
                if (content.movies.isEmpty()) {
                    val emptyRes =
                        when {
                            isSearch -> R.string.cinema_search_no_matches
                            rail.filter == MediaFilter.ALL -> R.string.cinema_lane_empty_all
                            rail.filter == MediaFilter.RECENTLY_ADDED -> R.string.cinema_lane_empty_recent
                            rail.filter == MediaFilter.UNWATCHED -> R.string.cinema_lane_empty_unwatched
                            rail.kind == MediaSourceKind.LOCAL_MEDIA -> R.string.cinema_lane_empty_favourites_local
                            else -> R.string.cinema_lane_empty_favourites
                        }
                    LaneStatusStrip(
                        text = stringResource(emptyRes),
                        showSpinner = false,
                        focusRequester = focusConfig.recoveryCtaFocus,
                    )
                } else {
                    LanePosterRow(
                        rail = rail,
                        ready = content,
                        laneHasFocus = laneHasFocus,
                        artworkLoader = artworkLoader,
                        artworkRetryKey = artworkRetryKey,
                        focusConfig = focusConfig,
                        actions = actions,
                    )
                }
            is SourceRailContent.Failed ->
                if (content.reason == SourceLoadFailureReason.LocalNetworkRequired) {
                    LaneStatusStrip(
                        text = stringResource(R.string.cinema_lane_waiting_local_net),
                        showSpinner = false,
                    )
                } else {
                    LaneFailedBand(
                        rail = rail,
                        reason = content.reason,
                        storagePermanentlyDenied = storagePermanentlyDenied,
                        primaryCtaFocus = focusConfig.recoveryCtaFocus,
                        actions = actions,
                    )
                }
        }
    }
}

@Composable
private fun SourceLaneHeader(
    rail: SourceRail,
    isSearch: Boolean,
    laneHasFocus: Boolean,
) {
    val colors = CinemaTheme.colors
    val providerName = stringResource(HomeChrome.sourceLabelRes(rail.kind))
    val serverDetail =
        rail.source.serverName
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals(providerName, ignoreCase = true) }
    val countSpec = remember(rail, isSearch) { laneCountSpec(rail, isSearch) }

    Row(
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = LANE_HEADER_MIN_HEIGHT),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(HomeChrome.sourceIconRes(rail.kind)),
                contentDescription = null,
                tint = if (laneHasFocus) colors.primary else colors.muted,
                modifier = Modifier.size(LANE_HEADER_ICON_SIZE),
            )
            Text(
                text = providerName,
                style = CinemaTheme.type.title,
                color = colors.onSurfaceStrong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (serverDetail != null) {
                Text(
                    text = "· $serverDetail",
                    style = CinemaTheme.type.detail,
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (countSpec.loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(HEADER_SPINNER_SIZE),
                    color = colors.primary,
                    strokeWidth = HEADER_SPINNER_STROKE,
                )
            }
            val (labelText, labelColor) =
                when (countSpec) {
                    is LaneCountSpec.ExactPlural ->
                        pluralStringResource(countSpec.pluralRes, countSpec.count, countSpec.count) to colors.muted
                    is LaneCountSpec.StatusText -> {
                        val toneColor =
                            when (countSpec.tone) {
                                LaneCountTone.Muted -> colors.muted
                                LaneCountTone.Warning -> colors.warning
                                LaneCountTone.Error -> colors.error
                            }
                        stringResource(countSpec.textRes) to toneColor
                    }
                }
            Text(
                text = labelText,
                style = CinemaTheme.type.detail.copy(fontFeatureSettings = TABULAR_NUMS),
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LaneLoadingSkeleton() {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.poster)

    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        userScrollEnabled = false,
        contentPadding = PaddingValues(horizontal = LANE_RAIL_PAD_H, vertical = LANE_RAIL_PAD_V),
        horizontalArrangement = Arrangement.spacedBy(LANE_ITEM_GAP),
    ) {
        items(SKELETON_POSTER_COUNT) { index ->
            Box(
                modifier =
                    Modifier
                        .size(width = LANE_POSTER_WIDTH, height = LANE_POSTER_HEIGHT)
                        .then(
                            if (index == 0) {
                                Modifier.tvFocusableSurface(
                                    shape = shape,
                                    onClick = null,
                                    focusedScale = 1f,
                                )
                            } else {
                                Modifier
                            },
                        ).clip(shape)
                        .background(colors.surfaceDim, shape)
                        .border(HAIRLINE_WIDTH, colors.cardStroke, shape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_film),
                    contentDescription = null,
                    tint = colors.muted,
                    modifier = Modifier.size(SKELETON_ICON_SIZE),
                )
            }
        }
    }
}

@Composable
private fun LanePosterRow(
    rail: SourceRail,
    ready: SourceRailContent.Ready,
    laneHasFocus: Boolean,
    artworkLoader: RemoteArtworkLoader,
    artworkRetryKey: Any,
    focusConfig: SourceLaneFocusConfig,
    actions: SourceLaneActions,
) {
    val listState = key(rail.kind, rail.filter, rail.query) { rememberLazyListState() }
    val rowFocusState =
        remember(rail.kind, rail.filter, rail.query) {
            LaneRowFocusState(initialMovieCount = ready.movies.size)
        }

    val restoredIndex =
        remember(ready.movies, focusConfig.restoredMovieId) {
            focusConfig.restoredMovieId
                ?.let { targetId -> ready.movies.indexOfFirst { it.id == targetId } }
                ?.takeIf { it >= 0 }
        }
    val targetFocusIndex = restoredIndex ?: 0
    val hasTail = ready.isLoadingMore || ready.loadMoreError != null

    LaneRowEffects.Bind(
        ready = ready,
        listState = listState,
        laneHasFocus = laneHasFocus,
        targetFocusIndex = targetFocusIndex,
        focusConfig = focusConfig,
        focusState = rowFocusState,
        onLoadMore = { actions.onLoadMore(rail.kind) },
    )

    LazyRow(
        state = listState,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = LANE_RAIL_PAD_H, vertical = LANE_RAIL_PAD_V),
        horizontalArrangement = Arrangement.spacedBy(LANE_ITEM_GAP),
    ) {
        itemsIndexed(
            items = ready.movies,
            key = { _, movie -> "${rail.kind.storageKey}:${movie.id}" },
        ) { index, movie ->
            val shouldPrefetch =
                index >= ready.movies.size - PREFETCH_FOCUS_THRESHOLD &&
                    ready.canLoadMore &&
                    ready.loadMoreError == null
            val initialRequester =
                if (index == targetFocusIndex) {
                    focusConfig.firstPosterFocus ?: rowFocusState.restoredPosterFocus
                } else {
                    null
                }
            LanePosterItem(
                movie = movie,
                artworkLoader = artworkLoader,
                artworkRetryKey = artworkRetryKey,
                initialFocusRequester = initialRequester,
                appendedFocusRequester = if (index == rowFocusState.pendingFocusIndex) rowFocusState.appendedPosterFocus else null,
                onFocused = {
                    rowFocusState.tailWasFocused = false
                    actions.onMovieFocused(movie)
                    if (shouldPrefetch) {
                        actions.onLoadMore(rail.kind)
                    }
                },
                onClick = { actions.onMovieSelected(movie) },
            )
        }

        if (hasTail) {
            item(key = "${rail.kind.storageKey}:tail") {
                LaneTailCard(
                    isLoadingMore = ready.isLoadingMore,
                    loadMoreError = ready.loadMoreError,
                    tailFocusRequester = rowFocusState.tailFocus,
                    onFocusChanged = { focused ->
                        if (focused) {
                            rowFocusState.tailWasFocused = true
                        }
                    },
                    onRetry = {
                        val pageError = ready.loadMoreError
                        if (pageError != null) {
                            actions.onRetryTail(rail.kind, pageError.reason)
                        }
                    },
                )
            }
        }
    }
}

private class LaneRowFocusState(
    initialMovieCount: Int,
) {
    val restoredPosterFocus = FocusRequester()
    val appendedPosterFocus = FocusRequester()
    val tailFocus = FocusRequester()
    var tailWasFocused by mutableStateOf(false)
    var previousMovieCount by mutableIntStateOf(initialMovieCount)
    var pendingFocusIndex by mutableStateOf<Int?>(null)
}

private object LaneRowEffects {
    @Composable
    fun Bind(
        ready: SourceRailContent.Ready,
        listState: LazyListState,
        laneHasFocus: Boolean,
        targetFocusIndex: Int,
        focusConfig: SourceLaneFocusConfig,
        focusState: LaneRowFocusState,
        onLoadMore: () -> Unit,
    ) {
        val hasTail = ready.isLoadingMore || ready.loadMoreError != null

        LaunchedEffect(laneHasFocus) {
            if (!laneHasFocus && hasTail) {
                focusState.tailWasFocused = false
            }
        }

        LaunchedEffect(focusConfig.focusRequestToken, targetFocusIndex, ready.movies.size) {
            if (focusConfig.focusRequestToken <= 0 || targetFocusIndex !in ready.movies.indices) {
                return@LaunchedEffect
            }
            val requester = focusConfig.firstPosterFocus ?: focusState.restoredPosterFocus
            if (scrollAndFocusPoster(listState, targetFocusIndex, requester)) {
                focusConfig.onFocusRestored()
            }
        }

        BindTailHandoff(ready = ready, listState = listState, focusState = focusState)
        BindPrefetch(ready = ready, listState = listState, onLoadMore = onLoadMore)
    }

    @Composable
    private fun BindTailHandoff(
        ready: SourceRailContent.Ready,
        listState: LazyListState,
        focusState: LaneRowFocusState,
    ) {
        val hasTail = ready.isLoadingMore || ready.loadMoreError != null

        LaunchedEffect(hasTail, ready.isLoadingMore, ready.loadMoreError != null) {
            if (hasTail && focusState.tailWasFocused) {
                withFrameNanos {}
                runCatching { focusState.tailFocus.requestFocus() }
            }
        }

        LaunchedEffect(hasTail, ready.movies.size) {
            if (!hasTail && focusState.tailWasFocused && ready.movies.isNotEmpty()) {
                focusState.pendingFocusIndex = minOf(focusState.previousMovieCount, ready.movies.lastIndex)
                focusState.tailWasFocused = false
            }
            focusState.previousMovieCount = ready.movies.size
        }

        LaunchedEffect(focusState.pendingFocusIndex, ready.movies.size) {
            val target = focusState.pendingFocusIndex ?: return@LaunchedEffect
            if (target in ready.movies.indices) {
                scrollAndFocusPoster(listState, target, focusState.appendedPosterFocus)
            }
            focusState.pendingFocusIndex = null
        }
    }

    @Composable
    private fun BindPrefetch(
        ready: SourceRailContent.Ready,
        listState: LazyListState,
        onLoadMore: () -> Unit,
    ) {
        LaunchedEffect(listState, ready.movies.size, ready.canLoadMore, ready.loadMoreError) {
            if (!ready.canLoadMore || ready.loadMoreError != null) return@LaunchedEffect
            snapshotFlow {
                val visible = listState.layoutInfo.visibleItemsInfo
                visible.lastOrNull()?.index ?: -1
            }.distinctUntilChanged()
                .collect { lastVisible ->
                    if (lastVisible >= ready.movies.size - PREFETCH_VIEWPORT_THRESHOLD) {
                        onLoadMore()
                    }
                }
        }
    }

    private suspend fun scrollAndFocusPoster(
        listState: LazyListState,
        targetIndex: Int,
        requester: FocusRequester,
    ): Boolean {
        listState.scrollToItem(targetIndex)
        withFrameNanos {}
        var focused = runCatching { requester.requestFocus() }.isSuccess
        if (!focused) {
            withFrameNanos {}
            focused = runCatching { requester.requestFocus() }.isSuccess
        }
        return focused
    }
}

@Composable
private fun LanePosterItem(
    movie: SourceMovie,
    artworkLoader: RemoteArtworkLoader,
    artworkRetryKey: Any,
    initialFocusRequester: FocusRequester?,
    appendedFocusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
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

    val cardModifier =
        Modifier
            .size(width = LANE_POSTER_WIDTH, height = LANE_POSTER_HEIGHT)
            .then(
                if (initialFocusRequester != null) {
                    Modifier.focusRequester(initialFocusRequester)
                } else {
                    Modifier
                },
            ).then(
                if (appendedFocusRequester != null) {
                    Modifier.focusRequester(appendedFocusRequester)
                } else {
                    Modifier
                },
            )

    TvPosterCard(
        title = movie.name,
        subtitle = subtitle,
        badges = badges,
        bitmap = posterBitmap,
        selected = false,
        onFocused = onFocused,
        onClick = onClick,
        modifier = cardModifier,
    )
}

@Composable
private fun LaneTailCard(
    isLoadingMore: Boolean,
    loadMoreError: SourcePageError?,
    tailFocusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onRetry: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.poster)
    val isError = !isLoadingMore && loadMoreError != null
    var isFocused by remember { mutableStateOf(false) }

    val cardWidth = if (isError) TAIL_ERROR_CARD_WIDTH else LANE_POSTER_WIDTH
    val borderColor = if (isError) colors.error else colors.cardStroke

    Column(
        modifier =
            Modifier
                .size(width = cardWidth, height = LANE_POSTER_HEIGHT)
                .then(if (isError) Modifier.semantics { role = Role.Button } else Modifier)
                .focusRequester(tailFocusRequester)
                .tvFocusableSurface(
                    shape = shape,
                    onClick = { if (isError) onRetry() },
                    focusedScale = CinemaTheme.focus.posterScale,
                    onFocusChanged = { focused ->
                        isFocused = focused
                        onFocusChanged(focused)
                    },
                ).clip(shape)
                .background(if (isError) colors.surface else colors.surfaceDim, shape)
                .then(if (isError) Modifier.background(colors.errorFill, shape) else Modifier)
                .then(
                    if (isFocused) {
                        Modifier
                    } else {
                        Modifier.border(HAIRLINE_WIDTH, borderColor, shape)
                    },
                ).padding(CinemaTheme.space.md),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (isError) {
            Text(
                text = stringResource(R.string.cinema_lane_load_more_error),
                style = CinemaTheme.type.detail,
                color = colors.onSurfaceStrong,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.cinema_movies_retry),
                style = CinemaTheme.type.chip,
                color = colors.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier.size(TAIL_SPINNER_SIZE),
                color = colors.primary,
                strokeWidth = TAIL_SPINNER_STROKE,
            )
            Text(
                text = stringResource(R.string.cinema_lane_loading),
                style = CinemaTheme.type.detail,
                color = colors.muted,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LaneStatusStrip(
    text: String,
    showSpinner: Boolean,
    focusRequester: FocusRequester? = null,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.card)
    var isFocused by remember { mutableStateOf(false) }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = STATUS_STRIP_RING_PAD_V)
                .height(STATUS_STRIP_HEIGHT)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .tvFocusableSurface(
                    shape = shape,
                    onClick = null,
                    focusedScale = 1f,
                    onFocusChanged = { isFocused = it },
                ).clip(shape)
                .background(if (isFocused) colors.surfaceDim else colors.surface, shape)
                .then(
                    if (isFocused) {
                        Modifier
                    } else {
                        Modifier.border(HAIRLINE_WIDTH, colors.cardStroke, shape)
                    },
                ).padding(horizontal = CinemaTheme.space.lg),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showSpinner) {
            CircularProgressIndicator(
                modifier = Modifier.size(HEADER_SPINNER_SIZE),
                color = colors.primary,
                strokeWidth = HEADER_SPINNER_STROKE,
            )
        }
        Text(
            text = text,
            style = CinemaTheme.type.detail,
            color = if (isFocused) colors.onSurface else colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LaneFailedBand(
    rail: SourceRail,
    reason: SourceLoadFailureReason,
    storagePermanentlyDenied: Boolean,
    primaryCtaFocus: FocusRequester?,
    actions: SourceLaneActions,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val isTv = remember(context) { context.isTelevision() }
    val shape = RoundedCornerShape(CinemaTheme.radii.card)
    val isWarning = reason == SourceLoadFailureReason.StoragePermissionRequired
    val tintFill = if (isWarning) colors.warningFill else colors.errorFill
    val borderColor = if (isWarning) colors.warning else colors.error
    val targetName =
        rail.source.serverName?.takeIf { it.isNotBlank() }
            ?: stringResource(HomeChrome.sourceLabelRes(rail.kind))
    val ctaModifier = if (primaryCtaFocus != null) Modifier.focusRequester(primaryCtaFocus) else Modifier

    val message =
        when (reason) {
            SourceLoadFailureReason.StoragePermissionRequired ->
                stringResource(
                    when {
                        storagePermanentlyDenied -> R.string.cinema_lane_storage_denied
                        isTv -> R.string.cinema_lane_storage_needed_tv
                        else -> R.string.cinema_lane_storage_needed_device
                    },
                )
            SourceLoadFailureReason.Unauthorized -> stringResource(R.string.cinema_lane_error_auth)
            SourceLoadFailureReason.Other,
            SourceLoadFailureReason.LocalNetworkRequired,
            -> stringResource(R.string.cinema_lane_error_unreachable, targetName)
        }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surface, shape)
                .background(tintFill, shape)
                .border(HAIRLINE_WIDTH, borderColor, shape)
                .padding(horizontal = CinemaTheme.space.xl, vertical = CinemaTheme.space.md),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            style = CinemaTheme.type.body,
            color = colors.onSurfaceStrong,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (reason) {
                SourceLoadFailureReason.StoragePermissionRequired ->
                    TvPrimaryButton(
                        text =
                            stringResource(
                                if (storagePermanentlyDenied) {
                                    R.string.cinema_action_open_settings
                                } else {
                                    R.string.cinema_action_allow_storage
                                },
                            ),
                        onClick =
                            if (storagePermanentlyDenied) {
                                actions.onOpenAppSettings
                            } else {
                                { actions.onRetry(rail.kind, SourceLoadFailureReason.StoragePermissionRequired) }
                            },
                        modifier = ctaModifier,
                    )
                SourceLoadFailureReason.Unauthorized ->
                    TvPrimaryButton(
                        text = stringResource(R.string.sources_reconnect),
                        onClick = { actions.onRetry(rail.kind, SourceLoadFailureReason.Unauthorized) },
                        modifier = ctaModifier,
                    )
                SourceLoadFailureReason.Other,
                SourceLoadFailureReason.LocalNetworkRequired,
                -> {
                    TvPrimaryButton(
                        text = stringResource(R.string.cinema_movies_retry),
                        onClick = { actions.onRetry(rail.kind, reason) },
                        modifier = ctaModifier,
                    )
                    TvSecondaryButton(
                        text = stringResource(R.string.home_nav_connections),
                        iconRes = R.drawable.ic_connections,
                        onClick = { actions.onOpenConnections(rail.kind) },
                    )
                }
            }
        }
    }
}

private const val TABULAR_NUMS = "tnum"
private const val SKELETON_POSTER_COUNT = 6
private const val PREFETCH_VIEWPORT_THRESHOLD = 8
private const val PREFETCH_FOCUS_THRESHOLD = 6
private const val POSTER_DECODE_WIDTH_PX = 400
private const val POSTER_DECODE_HEIGHT_PX = 600
private val LANE_HEADER_GAP = 2.dp
private val LANE_HEADER_MIN_HEIGHT = 26.dp
private val LANE_HEADER_ICON_SIZE = 18.dp
private val HEADER_SPINNER_SIZE = 14.dp
private val HEADER_SPINNER_STROKE = 2.dp
private val LANE_POSTER_WIDTH = 104.dp
private val LANE_POSTER_HEIGHT = 156.dp
private val LANE_RAIL_PAD_H = 8.dp
private val LANE_RAIL_PAD_V = 7.dp
private val LANE_ITEM_GAP = 16.dp
private val SKELETON_ICON_SIZE = 28.dp
private val TAIL_SPINNER_SIZE = 24.dp
private val TAIL_SPINNER_STROKE = 2.5.dp
private val TAIL_ERROR_CARD_WIDTH = 148.dp
private val STATUS_STRIP_HEIGHT = 46.dp
private val STATUS_STRIP_RING_PAD_V = 4.dp
private val HAIRLINE_WIDTH = 1.dp
