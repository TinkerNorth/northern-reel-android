// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.slideshow.FeaturedMovieInfo
import com.tinkernorth.trivia.source.session.SessionPhase
import com.tinkernorth.trivia.ui.common.ContextStringLookup
import com.tinkernorth.trivia.ui.common.resolve
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.TvStatusBadge
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import kotlinx.coroutines.delay
import java.util.Locale

/** Callbacks invoked by the TV HUD overlays in [PlayerActivity]. */
data class PlayerHudActions(
    val onCancelPreparation: () -> Unit,
    val onRetry: () -> Unit,
    val onStart: () -> Unit,
    val onResume: () -> Unit,
    val onPrevious: () -> Unit,
    val onNext: () -> Unit,
    val onStartTransitionNow: () -> Unit,
    val onPauseForLater: () -> Unit,
    val onStay: () -> Unit,
    val onStopShow: () -> Unit,
)

/** Computed countdown display state for [MovieNightCornerPill]. */
internal data class MovieNightCountdownDisplay(
    val remainingSeconds: Long,
    val isSoon: Boolean,
    val formattedTime: String,
) {
    companion object {
        fun of(
            targetEpochMs: Long,
            nowEpochMs: Long,
        ): MovieNightCountdownDisplay {
            val remaining = remainingSecondsUntil(targetEpochMs, nowEpochMs)
            return MovieNightCountdownDisplay(
                remainingSeconds = remaining,
                isSoon = remaining < SOON_THRESHOLD_SECONDS,
                formattedTime = formatCountdown(remaining),
            )
        }

        fun remainingSecondsUntil(
            targetEpochMs: Long,
            nowEpochMs: Long,
        ): Long {
            val remainingMs = (targetEpochMs - nowEpochMs).coerceAtLeast(0L)
            return (remainingMs + ROUND_UP_OFFSET_MS) / MS_PER_SECOND
        }

        fun formatCountdown(totalSeconds: Long): String {
            val clamped = totalSeconds.coerceAtLeast(0L)
            val hours = clamped / SECONDS_PER_HOUR
            val minutes = (clamped % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
            val seconds = clamped % SECONDS_PER_MINUTE
            return if (hours > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.US, "%d:%02d", minutes, seconds)
            }
        }
    }
}

/**
 * Full-screen TV HUD layered above the 4K trivia artboard:
 * - Quiet bottom-right showtime countdown badge above the slide countdown bar (non-focusable).
 * - Flat opaque Dish TV overlays for Preparing, Failed, Ready, Paused, and Leave states.
 */
@Composable
fun PlayerCinemaHud(
    state: PlayerUiState,
    showCountdownBadge: Boolean,
    actions: PlayerHudActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val strings = remember(context) { ContextStringLookup(context) }

    Box(modifier = modifier.fillMaxSize()) {
        val movieStartsAtMs = state.movieStartsAtMs
        if (state.phase == SessionPhase.Playing && movieStartsAtMs != null && showCountdownBadge) {
            MovieNightCornerPill(
                movieStartsAtMs = movieStartsAtMs,
                featuredMovie = state.featuredMovie,
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(
                            end = CinemaTheme.space.safeHorizontal,
                            bottom = MARQUEE_BOTTOM_PADDING,
                        ),
            )
        }

        val overlayBlockedByLeave = state.leave != null
        when (val overlay = state.overlay) {
            PlayerOverlay.None -> Unit
            is PlayerOverlay.Preparing ->
                PreparingOverlay(
                    overlay = overlay,
                    strings = strings,
                    requestInitialFocus = !overlayBlockedByLeave,
                    onCancel = actions.onCancelPreparation,
                )
            is PlayerOverlay.Failed ->
                FailedOverlay(
                    overlay = overlay,
                    strings = strings,
                    requestInitialFocus = !overlayBlockedByLeave,
                    onRetry = actions.onRetry,
                    onCancel = actions.onCancelPreparation,
                )
            is PlayerOverlay.Ready ->
                ReadyOverlay(
                    overlay = overlay,
                    strings = strings,
                    requestInitialFocus = !overlayBlockedByLeave,
                    onStart = actions.onStart,
                )
            is PlayerOverlay.Paused ->
                PausedOverlay(
                    overlay = overlay,
                    strings = strings,
                    featuredMovie = state.featuredMovie,
                    canStartTransition = state.movieStartsAtMs != null || state.featuredMovie != null,
                    requestInitialFocus = !overlayBlockedByLeave,
                    actions = actions,
                )
        }

        if (state.leave != null) {
            LeaveConfirmationOverlay(
                onPauseForLater = actions.onPauseForLater,
                onStay = actions.onStay,
                onStopShow = actions.onStopShow,
            )
        }
    }
}

/**
 * Quiet flat showtime badge showing the upcoming movie title and live second-by-second countdown.
 * Positioned above the slide countdown bar so it never collides with top-right theme decorations,
 * and never accepts D-pad focus.
 */
@Composable
fun MovieNightCornerPill(
    movieStartsAtMs: Long,
    featuredMovie: FeaturedMovieInfo?,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    var nowWallMs by remember(movieStartsAtMs) { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(movieStartsAtMs) {
        while (true) {
            nowWallMs = System.currentTimeMillis()
            val millisToNextSecond = MS_PER_SECOND - (nowWallMs % MS_PER_SECOND)
            delay(millisToNextSecond.coerceAtLeast(MIN_TICK_DELAY_MS))
        }
    }

    val countdown = MovieNightCountdownDisplay.of(movieStartsAtMs, nowWallMs)
    val isSoon = countdown.isSoon
    val formattedTime = countdown.formattedTime
    val pillShape = RoundedCornerShape(CinemaTheme.radii.control)

    Column(
        modifier =
            modifier
                .focusProperties { canFocus = false }
                .widthIn(max = MARQUEE_MAX_WIDTH)
                .clip(pillShape)
                .background(colors.surface, pillShape)
                .border(MARQUEE_BORDER_WIDTH, colors.cardStroke, pillShape)
                .padding(horizontal = MARQUEE_PAD_H, vertical = MARQUEE_PAD_V),
        verticalArrangement = Arrangement.spacedBy(MARQUEE_LINE_GAP),
    ) {
        if (featuredMovie != null) {
            Text(
                text = stringResource(R.string.cinema_hud_up_next, featuredMovie.title),
                style = CinemaTheme.type.eyebrow,
                color = colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val countdownLine =
            if (isSoon) {
                stringResource(R.string.cinema_hud_feature_soon, formattedTime)
            } else {
                stringResource(R.string.cinema_hud_starts_in, formattedTime)
            }

        Text(
            text = countdownLine,
            style = CinemaTheme.type.mono,
            color = if (isSoon) colors.primary else colors.onSurfaceStrong,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PreparingOverlay(
    overlay: PlayerOverlay.Preparing,
    strings: ContextStringLookup,
    requestInitialFocus: Boolean,
    onCancel: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val cancelFocus = remember { FocusRequester() }

    LaunchedEffect(requestInitialFocus) {
        if (requestInitialFocus) {
            runCatching { cancelFocus.requestFocus() }
        }
    }

    OverlayScrim {
        TvPanel(
            modifier =
                Modifier
                    .fillMaxWidth(OVERLAY_COMPACT_FRACTION)
                    .widthIn(max = OVERLAY_COMPACT_MAX_WIDTH),
        ) {
            TvSectionEyebrow(
                text = stringResource(R.string.cinema_brand_lockup),
                color = colors.muted,
            )
            Text(
                text = stringResource(R.string.player_preparing_title),
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
            )
            Text(
                text = overlay.step.resolve(strings),
                style = CinemaTheme.type.body,
                color = colors.onSurface,
            )

            val progressModifier =
                Modifier
                    .fillMaxWidth()
                    .height(PROGRESS_BAR_HEIGHT)
                    .clip(RoundedCornerShape(CinemaTheme.radii.pill))

            if (overlay.total > 0) {
                val fraction = (overlay.done.toFloat() / overlay.total.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = progressModifier,
                    color = colors.primary,
                    trackColor = colors.surfaceRaised,
                )
            } else {
                LinearProgressIndicator(
                    modifier = progressModifier,
                    color = colors.primary,
                    trackColor = colors.surfaceRaised,
                )
            }

            val countText = overlay.count?.resolve(strings)
            if (!countText.isNullOrBlank()) {
                Text(
                    text = countText,
                    style = CinemaTheme.type.mono,
                    color = colors.muted,
                )
            }

            TvSecondaryButton(
                text = stringResource(R.string.action_cancel),
                onClick = onCancel,
                modifier =
                    Modifier
                        .padding(top = CinemaTheme.space.sm)
                        .focusRequester(cancelFocus),
            )
        }
    }
}

@Composable
private fun FailedOverlay(
    overlay: PlayerOverlay.Failed,
    strings: ContextStringLookup,
    requestInitialFocus: Boolean,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val primaryFocus = remember { FocusRequester() }

    LaunchedEffect(requestInitialFocus, overlay.canRetry) {
        if (requestInitialFocus) {
            runCatching { primaryFocus.requestFocus() }
        }
    }

    OverlayScrim {
        TvPanel(
            modifier =
                Modifier
                    .fillMaxWidth(OVERLAY_COMPACT_FRACTION)
                    .widthIn(max = OVERLAY_COMPACT_MAX_WIDTH),
        ) {
            TvSectionEyebrow(
                text = stringResource(R.string.cinema_brand_lockup),
                color = colors.error,
            )
            Text(
                text = overlay.title.resolve(strings),
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
            )
            Text(
                text = overlay.message.resolve(strings),
                style = CinemaTheme.type.body,
                color = colors.onSurface,
            )
            Row(
                modifier = Modifier.padding(top = CinemaTheme.space.sm),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (overlay.canRetry) {
                    TvPrimaryButton(
                        text = stringResource(R.string.action_retry),
                        onClick = onRetry,
                        modifier = Modifier.focusRequester(primaryFocus),
                    )
                }
                TvSecondaryButton(
                    text = stringResource(R.string.action_back),
                    onClick = onCancel,
                    modifier = if (overlay.canRetry) Modifier else Modifier.focusRequester(primaryFocus),
                )
            }
        }
    }
}

@Composable
private fun ReadyOverlay(
    overlay: PlayerOverlay.Ready,
    strings: ContextStringLookup,
    requestInitialFocus: Boolean,
    onStart: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val startFocus = remember { FocusRequester() }

    LaunchedEffect(requestInitialFocus) {
        if (requestInitialFocus) {
            runCatching { startFocus.requestFocus() }
        }
    }

    OverlayScrim {
        TvPanel(
            modifier =
                Modifier
                    .fillMaxWidth(OVERLAY_COMPACT_FRACTION)
                    .widthIn(max = OVERLAY_COMPACT_MAX_WIDTH),
        ) {
            TvSectionEyebrow(
                text = stringResource(R.string.cinema_brand_lockup),
                color = colors.primary,
            )
            Text(
                text = overlay.summary.resolve(strings),
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
            )
            Text(
                text = overlay.line.resolve(strings),
                style = CinemaTheme.type.body,
                color = colors.onSurface,
            )
            TvPrimaryButton(
                text = stringResource(R.string.action_start),
                onClick = onStart,
                modifier =
                    Modifier
                        .padding(top = CinemaTheme.space.sm)
                        .focusRequester(startFocus),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PausedOverlay(
    overlay: PlayerOverlay.Paused,
    strings: ContextStringLookup,
    featuredMovie: FeaturedMovieInfo?,
    canStartTransition: Boolean,
    requestInitialFocus: Boolean,
    actions: PlayerHudActions,
) {
    val colors = CinemaTheme.colors
    val resumeFocus = remember { FocusRequester() }

    LaunchedEffect(requestInitialFocus) {
        if (requestInitialFocus) {
            runCatching { resumeFocus.requestFocus() }
        }
    }

    OverlayScrim(onScrimClick = actions.onResume) {
        TvPanel(
            modifier =
                Modifier
                    .fillMaxWidth(OVERLAY_WIDE_FRACTION)
                    .widthIn(max = OVERLAY_WIDE_MAX_WIDTH),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvSectionEyebrow(
                    text = stringResource(R.string.cinema_pause_eyebrow),
                    color = colors.muted,
                )
                if (featuredMovie != null) {
                    TvStatusBadge(
                        label = stringResource(R.string.cinema_hud_up_next, featuredMovie.title),
                        color = colors.primary,
                        fillColor = colors.primaryFill,
                    )
                }
            }

            Text(
                text = overlay.packTitle,
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = overlay.status.resolve(strings),
                style = CinemaTheme.type.body,
                color = colors.onSurface,
            )

            FlowRow(
                modifier = Modifier.padding(top = CinemaTheme.space.sm),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            ) {
                TvPrimaryButton(
                    text = stringResource(R.string.cinema_pause_resume),
                    onClick = actions.onResume,
                    modifier = Modifier.focusRequester(resumeFocus),
                )
                TvSecondaryButton(
                    text = stringResource(R.string.cinema_pause_previous),
                    onClick = actions.onPrevious,
                )
                TvSecondaryButton(
                    text = stringResource(R.string.cinema_pause_next),
                    onClick = actions.onNext,
                )
                if (canStartTransition) {
                    TvSecondaryButton(
                        text = stringResource(R.string.cinema_pause_skip_to_movie),
                        onClick = actions.onStartTransitionNow,
                    )
                }
                TvSecondaryButton(
                    text = stringResource(R.string.cinema_pause_keep),
                    onClick = actions.onPauseForLater,
                )
                TvSecondaryButton(
                    text = stringResource(R.string.cinema_pause_stop),
                    onClick = actions.onStopShow,
                )
            }

            val credits = overlay.credits
            val music = overlay.music?.resolve(strings)
            if (!credits.isNullOrBlank() || !music.isNullOrBlank()) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = CinemaTheme.space.xs),
                    color = colors.cardStroke,
                )
                TvSectionEyebrow(
                    text = stringResource(R.string.player_about_pack),
                    color = colors.muted,
                )
                if (!credits.isNullOrBlank()) {
                    Text(
                        text = credits,
                        style = CinemaTheme.type.detail,
                        color = colors.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!music.isNullOrBlank()) {
                    Text(
                        text = music,
                        style = CinemaTheme.type.detail,
                        color = colors.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LeaveConfirmationOverlay(
    onPauseForLater: () -> Unit,
    onStay: () -> Unit,
    onStopShow: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val pauseFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { pauseFocus.requestFocus() }
    }

    OverlayScrim(onScrimClick = onStay) {
        TvPanel(
            elevated = true,
            modifier =
                Modifier
                    .fillMaxWidth(OVERLAY_COMPACT_FRACTION)
                    .widthIn(max = OVERLAY_COMPACT_MAX_WIDTH),
        ) {
            Text(
                text = stringResource(R.string.player_leave_title),
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
            )
            Text(
                text = stringResource(R.string.player_leave_message),
                style = CinemaTheme.type.body,
                color = colors.onSurface,
            )
            FlowRow(
                modifier = Modifier.padding(top = CinemaTheme.space.sm),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            ) {
                TvPrimaryButton(
                    text = stringResource(R.string.action_pause_for_later),
                    onClick = onPauseForLater,
                    modifier = Modifier.focusRequester(pauseFocus),
                )
                TvSecondaryButton(
                    text = stringResource(R.string.action_stay),
                    onClick = onStay,
                )
                TvSecondaryButton(
                    text = stringResource(R.string.cinema_pause_stop),
                    onClick = onStopShow,
                )
            }
        }
    }
}

@Composable
private fun OverlayScrim(
    onScrimClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colors = CinemaTheme.colors

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(colors.scrim)
                    .then(
                        if (onScrimClick != null) {
                            Modifier.pointerInput(onScrimClick) {
                                detectTapGestures { onScrimClick() }
                            }
                        } else {
                            Modifier
                        },
                    ),
        )
        Box(
            modifier =
                Modifier.padding(
                    horizontal = CinemaTheme.space.safeHorizontal,
                    vertical = CinemaTheme.space.safeVertical,
                ),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

private val MARQUEE_BOTTOM_PADDING = 44.dp
private val MARQUEE_MAX_WIDTH = 360.dp
private val MARQUEE_BORDER_WIDTH = 1.dp
private val MARQUEE_PAD_H = 16.dp
private val MARQUEE_PAD_V = 10.dp
private val MARQUEE_LINE_GAP = 4.dp
private val PROGRESS_BAR_HEIGHT = 6.dp
private val OVERLAY_COMPACT_MAX_WIDTH = 640.dp
private val OVERLAY_WIDE_MAX_WIDTH = 860.dp
private const val OVERLAY_COMPACT_FRACTION = 0.72f
private const val OVERLAY_WIDE_FRACTION = 0.88f
private const val SOON_THRESHOLD_SECONDS = 120L
private const val MS_PER_SECOND = 1_000L
private const val ROUND_UP_OFFSET_MS = 999L
private const val MIN_TICK_DELAY_MS = 100L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
