// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.end

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.session.SessionPhase
import com.tinkernorth.trivia.ui.common.ContextStringLookup
import com.tinkernorth.trivia.ui.common.resolve
import com.tinkernorth.trivia.ui.kit.TvCinematicBackdrop
import com.tinkernorth.trivia.ui.kit.TvInlineNotice
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.TvStatusBadge
import com.tinkernorth.trivia.ui.kit.tvFocusableSurface
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import kotlinx.coroutines.launch

/** Movie and source playback handoff metadata carried into [EndActivity]. */
data class EndHandoffInfo(
    val launchOutcome: String? = null,
    val movieTitle: String? = null,
    val movieId: String? = null,
    val backdropUrl: String? = null,
    val isDemo: Boolean = false,
    val sourceKind: MediaSourceKind = MediaSourceKind.JELLYFIN,
    val externalPlaybackUri: String? = null,
    val serverIdentifier: String? = null,
    val imdbId: String? = null,
    val playerLabel: String? = null,
    val failureReason: String? = null,
) {
    val hasMovie: Boolean get() = !movieTitle.isNullOrBlank()
    val hasRealMovie: Boolean get() = !movieId.isNullOrBlank() && !isDemo
    val canPlayInBuiltInPlayer: Boolean get() = sourceKind == MediaSourceKind.LOCAL_MEDIA && !externalPlaybackUri.isNullOrBlank()
    val hasExtras: Boolean get() = launchOutcome != null || hasMovie || !failureReason.isNullOrBlank()
}

/** Actions wired from [EndScreen] back to [EndActivity]. */
data class EndScreenActions(
    val onLaunchInSource: () -> Unit,
    val onPlayInBuiltInPlayer: () -> Unit = {},
    val onOpenConnections: () -> Unit = {},
    val onPlayAgain: () -> Unit,
    val onBackToLobby: () -> Unit,
    val onSupport: () -> Unit,
    val onDismissSupport: () -> Unit,
)

private enum class EndPresentationMode {
    TriviaComplete,
    Launched,
    NotInstalled,
    Failed,
    Canceled,
    DemoPreview,
}

private data class EndBadgeSpec(
    val label: String,
    val color: Color,
    val fillColor: Color,
)

private data class EndPresentation(
    val mode: EndPresentationMode,
    val eyebrow: String,
    val eyebrowColor: Color,
    val badge: EndBadgeSpec?,
    val title: String,
    val body: String?,
    val targetName: String,
)

/**
 * Post-show and playback handoff screen:
 * - Full-bleed dimmed 4K movie backdrop when [handoff] supplies artwork (flat `navy_900` otherwise).
 * - Outcome-accurate eyebrow, status badge, title, body, and recovery CTAs.
 * - Optional D-pad scrollable credits panel on the right (never reserving dead empty space when no
 *   credits exist), plus a full-width support notice bar along the bottom on untimed trivia endings.
 */
@Composable
fun EndScreen(
    state: EndUiState,
    handoff: EndHandoffInfo,
    artworkLoader: RemoteArtworkLoader,
    actions: EndScreenActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val strings = remember(context) { ContextStringLookup(context) }
    val primaryFocus = remember { FocusRequester() }

    var backdropBitmap by remember(handoff.backdropUrl) {
        mutableStateOf<ImageBitmap?>(
            artworkLoader.peek(handoff.backdropUrl, BACKDROP_MAX_W, BACKDROP_MAX_H)?.asImageBitmap(),
        )
    }

    LaunchedEffect(handoff.backdropUrl) {
        val url = handoff.backdropUrl
        if (backdropBitmap == null && !url.isNullOrBlank()) {
            backdropBitmap = artworkLoader.load(url, BACKDROP_MAX_W, BACKDROP_MAX_H)?.asImageBitmap()
        }
    }

    val presentation = rememberEndPresentation(state, handoff, strings)
    val musicCredit = state.music?.resolve(strings)
    val hasCredits = state.credits.isNotEmpty() || !musicCredit.isNullOrBlank()

    LaunchedEffect(presentation.title.isNotEmpty(), presentation.mode) {
        if (presentation.title.isNotEmpty()) {
            runCatching { primaryFocus.requestFocus() }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        TvCinematicBackdrop(
            bitmap = backdropBitmap,
            dimStrength = HANDOFF_BACKDROP_DIM,
        )

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(
                        horizontal = CinemaTheme.space.safeHorizontal,
                        vertical = CinemaTheme.space.safeVertical,
                    ),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xl),
        ) {
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (hasCredits) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.section),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EndHeroContent(
                            presentation = presentation,
                            state = state,
                            handoff = handoff,
                            primaryFocus = primaryFocus,
                            actions = actions,
                            modifier = Modifier.weight(LEFT_COLUMN_WEIGHT),
                        )

                        EndCreditsColumn(
                            credits = state.credits,
                            musicCredit = musicCredit,
                            modifier =
                                Modifier
                                    .weight(RIGHT_COLUMN_WEIGHT)
                                    .heightIn(max = CREDITS_MAX_HEIGHT),
                        )
                    }
                } else {
                    EndHeroContent(
                        presentation = presentation,
                        state = state,
                        handoff = handoff,
                        primaryFocus = primaryFocus,
                        actions = actions,
                        modifier = Modifier.widthIn(max = SOLO_HERO_MAX_WIDTH),
                    )
                }
            }

            if (state.supportReminder) {
                TvInlineNotice(
                    title = stringResource(R.string.donate_bar_headline),
                    body = stringResource(R.string.donate_bar_ask),
                    iconRes = R.drawable.ic_heart,
                    primaryActionLabel = stringResource(R.string.donate_bar_support),
                    onPrimaryAction = actions.onSupport,
                    dismissActionLabel = stringResource(R.string.donate_bar_dismiss),
                    onDismissAction = {
                        runCatching { primaryFocus.requestFocus() }
                        actions.onDismissSupport()
                    },
                    isSupport = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EndHeroContent(
    presentation: EndPresentation,
    state: EndUiState,
    handoff: EndHandoffInfo,
    primaryFocus: FocusRequester,
    actions: EndScreenActions,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val showPlayAgain = !state.movieTime && !handoff.hasMovie && state.phase == SessionPhase.Finished

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvSectionEyebrow(
                text = presentation.eyebrow,
                color = presentation.eyebrowColor,
            )
            val badge = presentation.badge
            if (badge != null) {
                TvStatusBadge(
                    label = badge.label,
                    color = badge.color,
                    fillColor = badge.fillColor,
                )
            }
        }

        if (presentation.title.isNotBlank()) {
            Text(
                text = presentation.title,
                style = CinemaTheme.type.hero,
                color = colors.onSurfaceStrong,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val body = presentation.body
        if (!body.isNullOrBlank()) {
            Text(
                text = body,
                style = CinemaTheme.type.body,
                color = colors.onSurface,
                modifier = Modifier.widthIn(max = STATUS_BODY_MAX_WIDTH),
            )
        }

        FlowRow(
            modifier = Modifier.padding(top = CinemaTheme.space.sm),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        ) {
            EndActionButtons(
                presentation = presentation,
                handoff = handoff,
                showPlayAgain = showPlayAgain,
                primaryFocus = primaryFocus,
                actions = actions,
            )
        }
    }
}

@Composable
private fun EndActionButtons(
    presentation: EndPresentation,
    handoff: EndHandoffInfo,
    showPlayAgain: Boolean,
    primaryFocus: FocusRequester,
    actions: EndScreenActions,
) {
    val backLabel = stringResource(R.string.end_cta_back_home)
    when (presentation.mode) {
        EndPresentationMode.Launched -> {
            if (handoff.hasRealMovie) {
                TvPrimaryButton(
                    text = stringResource(R.string.end_cta_open_again, presentation.targetName),
                    onClick = actions.onLaunchInSource,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
                TvSecondaryButton(
                    text = backLabel,
                    onClick = actions.onBackToLobby,
                )
            } else {
                TvPrimaryButton(
                    text = backLabel,
                    onClick = actions.onBackToLobby,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
            }
        }
        EndPresentationMode.NotInstalled -> {
            if (handoff.canPlayInBuiltInPlayer) {
                TvPrimaryButton(
                    text = stringResource(R.string.end_cta_builtin_player),
                    onClick = actions.onPlayInBuiltInPlayer,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
            } else {
                TvPrimaryButton(
                    text = stringResource(R.string.home_nav_connections),
                    onClick = actions.onOpenConnections,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
            }
            if (handoff.hasRealMovie) {
                TvSecondaryButton(
                    text = stringResource(R.string.cinema_movies_retry),
                    onClick = actions.onLaunchInSource,
                )
            }
            TvSecondaryButton(
                text = backLabel,
                onClick = actions.onBackToLobby,
            )
        }
        EndPresentationMode.Failed -> {
            if (handoff.hasRealMovie) {
                TvPrimaryButton(
                    text = stringResource(R.string.cinema_movies_retry),
                    onClick = actions.onLaunchInSource,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
                if (handoff.canPlayInBuiltInPlayer) {
                    TvSecondaryButton(
                        text = stringResource(R.string.end_cta_builtin_player),
                        onClick = actions.onPlayInBuiltInPlayer,
                    )
                }
                TvSecondaryButton(
                    text = backLabel,
                    onClick = actions.onBackToLobby,
                )
            } else {
                TvPrimaryButton(
                    text = backLabel,
                    onClick = actions.onBackToLobby,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
            }
        }
        EndPresentationMode.Canceled -> {
            if (handoff.hasRealMovie) {
                TvPrimaryButton(
                    text = stringResource(R.string.cinema_handoff_launch_again, presentation.targetName),
                    onClick = actions.onLaunchInSource,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
                TvSecondaryButton(
                    text = backLabel,
                    onClick = actions.onBackToLobby,
                )
            } else {
                TvPrimaryButton(
                    text = backLabel,
                    onClick = actions.onBackToLobby,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
            }
        }
        EndPresentationMode.DemoPreview -> {
            TvPrimaryButton(
                text = stringResource(R.string.home_nav_connections),
                onClick = actions.onOpenConnections,
                modifier = Modifier.focusRequester(primaryFocus),
            )
            TvSecondaryButton(
                text = backLabel,
                onClick = actions.onBackToLobby,
            )
        }
        EndPresentationMode.TriviaComplete -> {
            if (showPlayAgain) {
                TvPrimaryButton(
                    text = stringResource(R.string.cinema_handoff_play_trivia_again),
                    onClick = actions.onPlayAgain,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
                TvSecondaryButton(
                    text = backLabel,
                    onClick = actions.onBackToLobby,
                )
            } else {
                TvPrimaryButton(
                    text = backLabel,
                    onClick = actions.onBackToLobby,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
            }
        }
    }
}

@Composable
private fun EndCreditsColumn(
    credits: List<String>,
    musicCredit: String?,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.panel)
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    val scrollStepPx = with(LocalDensity.current) { DPAD_SCROLL_STEP.roundToPx() }
    val canScroll = scrollState.maxValue > 0

    Box(
        modifier =
            modifier
                .tvFocusableSurface(
                    shape = shape,
                    onClick = null,
                    enabled = canScroll,
                    focusedScale = CREDITS_FOCUS_SCALE,
                ).onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type == KeyEventType.KeyDown && canScroll) {
                        when (keyEvent.key) {
                            Key.DirectionDown ->
                                if (scrollState.value < scrollState.maxValue) {
                                    scope.launch {
                                        val next = (scrollState.value + scrollStepPx).coerceAtMost(scrollState.maxValue)
                                        scrollState.animateScrollTo(next)
                                    }
                                    true
                                } else {
                                    false
                                }
                            Key.DirectionUp ->
                                if (scrollState.value > 0) {
                                    scope.launch {
                                        val prev = (scrollState.value - scrollStepPx).coerceAtLeast(0)
                                        scrollState.animateScrollTo(prev)
                                    }
                                    true
                                } else {
                                    false
                                }
                            else -> false
                        }
                    } else {
                        false
                    }
                }.clip(shape)
                .background(colors.surface, shape)
                .border(CREDITS_BORDER_WIDTH, colors.cardStroke, shape)
                .padding(CinemaTheme.space.xxl),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        ) {
            TvSectionEyebrow(
                text = stringResource(R.string.player_about_pack),
                color = colors.muted,
            )
            if (credits.isNotEmpty()) {
                Text(
                    text = credits.joinToString(separator = "\n"),
                    style = CinemaTheme.type.body,
                    color = colors.onSurface,
                )
            }
            if (!musicCredit.isNullOrBlank()) {
                if (credits.isNotEmpty()) {
                    HorizontalDivider(color = colors.cardStroke)
                }
                Text(
                    text = musicCredit,
                    style = CinemaTheme.type.detail,
                    color = colors.muted,
                )
            }
        }
    }
}

@Composable
private fun rememberEndPresentation(
    state: EndUiState,
    handoff: EndHandoffInfo,
    strings: ContextStringLookup,
): EndPresentation {
    val colors = CinemaTheme.colors
    val targetName = resolveHandoffTargetName(handoff)
    val movieTitle = handoff.movieTitle?.takeIf { it.isNotBlank() }

    if (movieTitle == null) {
        return EndPresentation(
            mode = EndPresentationMode.TriviaComplete,
            eyebrow = stringResource(R.string.end_eyebrow_complete),
            eyebrowColor = colors.primary,
            badge = null,
            title = state.title?.resolve(strings).orEmpty(),
            body = null,
            targetName = targetName,
        )
    }

    return when {
        handoff.launchOutcome == EndActivity.OUTCOME_NOT_INSTALLED ->
            EndPresentation(
                mode = EndPresentationMode.NotInstalled,
                eyebrow = stringResource(R.string.end_eyebrow_missing),
                eyebrowColor = colors.warning,
                badge =
                    EndBadgeSpec(
                        label = stringResource(R.string.end_badge_missing),
                        color = colors.warning,
                        fillColor = colors.warningFill,
                    ),
                title = stringResource(R.string.end_title_failed, targetName),
                body = stringResource(R.string.cinema_handoff_missing_body, targetName),
                targetName = targetName,
            )
        handoff.launchOutcome == EndActivity.OUTCOME_FAILED ->
            EndPresentation(
                mode = EndPresentationMode.Failed,
                eyebrow = stringResource(R.string.end_eyebrow_failed),
                eyebrowColor = colors.error,
                badge =
                    EndBadgeSpec(
                        label = stringResource(R.string.end_badge_failed),
                        color = colors.error,
                        fillColor = colors.errorFill,
                    ),
                title = stringResource(R.string.end_title_failed, targetName),
                body =
                    handoff.failureReason?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.cinema_handoff_failed_body, targetName),
                targetName = targetName,
            )
        handoff.launchOutcome == EndActivity.OUTCOME_CANCELED ->
            EndPresentation(
                mode = EndPresentationMode.Canceled,
                eyebrow = stringResource(R.string.end_eyebrow_ready),
                eyebrowColor = colors.primary,
                badge = null,
                title = stringResource(R.string.cinema_handoff_launched_title, movieTitle),
                body = stringResource(R.string.end_body_canceled),
                targetName = targetName,
            )
        handoff.launchOutcome == EndActivity.OUTCOME_DEMO || handoff.isDemo ->
            EndPresentation(
                mode = EndPresentationMode.DemoPreview,
                eyebrow = stringResource(R.string.end_eyebrow_ready),
                eyebrowColor = colors.primary,
                badge =
                    EndBadgeSpec(
                        label = stringResource(R.string.preshow_preview_badge),
                        color = colors.primary,
                        fillColor = colors.primaryFill,
                    ),
                title = stringResource(R.string.cinema_handoff_launched_title, movieTitle),
                body = stringResource(R.string.cinema_handoff_demo_body),
                targetName = targetName,
            )
        else ->
            EndPresentation(
                mode = EndPresentationMode.Launched,
                eyebrow = stringResource(R.string.end_eyebrow_playing),
                eyebrowColor = colors.primary,
                badge =
                    EndBadgeSpec(
                        label = stringResource(R.string.end_badge_opened),
                        color = colors.success,
                        fillColor = colors.successFill,
                    ),
                title = stringResource(R.string.cinema_handoff_launched_title, movieTitle),
                body = stringResource(R.string.cinema_handoff_launched_body, targetName),
                targetName = targetName,
            )
    }
}

@Composable
private fun resolveHandoffTargetName(handoff: EndHandoffInfo): String {
    handoff.playerLabel?.takeIf { it.isNotBlank() }?.let { return it }
    return when (handoff.sourceKind) {
        MediaSourceKind.JELLYFIN -> stringResource(R.string.sources_name_jellyfin)
        MediaSourceKind.PLEX -> stringResource(R.string.sources_name_plex)
        MediaSourceKind.EMBY -> stringResource(R.string.sources_name_emby)
        MediaSourceKind.KODI -> stringResource(R.string.sources_name_kodi)
        MediaSourceKind.STREMIO -> stringResource(R.string.sources_name_stremio)
        MediaSourceKind.LOCAL_MEDIA -> stringResource(R.string.sources_local_player_built_in)
        MediaSourceKind.DEMO -> stringResource(R.string.sources_try_demo)
    }
}

private const val LEFT_COLUMN_WEIGHT = 1.15f
private const val RIGHT_COLUMN_WEIGHT = 1f
private const val HANDOFF_BACKDROP_DIM = 0.72f
private const val CREDITS_FOCUS_SCALE = 1.015f
private const val BACKDROP_MAX_W = 3840
private const val BACKDROP_MAX_H = 2160
private val DPAD_SCROLL_STEP = 120.dp
private val SOLO_HERO_MAX_WIDTH = 760.dp
private val STATUS_BODY_MAX_WIDTH = 620.dp
private val CREDITS_MAX_HEIGHT = 400.dp
private val CREDITS_BORDER_WIDTH = 1.dp
