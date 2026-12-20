// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.ui.common.animationsDisabled
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import com.tinkernorth.trivia.ui.theme.TriviaEmphasizedEasing
import kotlin.math.roundToInt

/**
 * Canonical Dish leading icon tile: `40dp x 40dp`, `8dp` corner radius, calm 6% cyan container
 * (`iconContainerFill`), centred `22dp` single-tone vector glyph.
 */
@Composable
fun TvLeadingIconTile(
    @DrawableRes iconRes: Int,
    modifier: Modifier = Modifier,
    tint: Color = CinemaTheme.colors.primary,
    containerColor: Color = CinemaTheme.colors.iconContainerFill,
) {
    val shape = RoundedCornerShape(CinemaTheme.radii.tile)

    Box(
        modifier =
            modifier
                .size(ICON_TILE_SIZE)
                .clip(shape)
                .background(containerColor, shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(ICON_GLYPH_SIZE),
        )
    }
}

/**
 * Canonical Dish grouped list row (`navy_800` on `navy_900`, `1dp` `cardStroke` hairline, `10dp`
 * corners): optional leading [TvLeadingIconTile], title + optional muted subtitle, optional `8dp`
 * semantic status dot and mono status label, and optional trailing chevron or custom actions.
 *
 * Passing `onClick = null` keeps the row D-pad focusable without click semantics so unavailable
 * items can still be reached and read by a TV remote.
 */
@Composable
fun TvListRow(
    title: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    @DrawableRes iconRes: Int? = null,
    statusDotColor: Color? = null,
    statusText: String? = null,
    showChevron: Boolean = onClick != null,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.card)
    var isFocused by remember { mutableStateOf(false) }

    val backgroundColor = if (isFocused) colors.surfaceDim else colors.surface
    val borderColor = if (isFocused) Color.Transparent else colors.cardStroke

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    focusedScale = CinemaTheme.focus.cardScale,
                    onFocusChanged = { isFocused = it },
                ).clip(shape)
                .background(backgroundColor, shape)
                .then(
                    if (borderColor != Color.Transparent) {
                        Modifier.border(ROW_BORDER_WIDTH, borderColor, shape)
                    } else {
                        Modifier
                    },
                ).padding(horizontal = CinemaTheme.space.xl, vertical = CinemaTheme.space.lg),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (iconRes != null) {
            TvLeadingIconTile(iconRes = iconRes)
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
        ) {
            Text(
                text = title,
                style = CinemaTheme.type.title,
                color = colors.onSurfaceStrong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = CinemaTheme.type.detail,
                    color = colors.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (statusDotColor != null || !statusText.isNullOrBlank()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (statusDotColor != null) {
                    Box(
                        modifier =
                            Modifier
                                .size(STATUS_DOT_SIZE)
                                .clip(CircleShape)
                                .background(statusDotColor, CircleShape),
                    )
                }
                if (!statusText.isNullOrBlank()) {
                    Text(
                        text = statusText,
                        style = CinemaTheme.type.mono,
                        color = statusDotColor ?: colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (trailingContent != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
                verticalAlignment = Alignment.CenterVertically,
                content = trailingContent,
            )
        } else if (showChevron) {
            Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = if (isFocused) colors.onSurfaceStrong else colors.muted,
                modifier = Modifier.size(CHEVRON_SIZE),
            )
        }
    }
}

/**
 * Canonical Dish TV switch card: the entire row takes D-pad focus and toggles as one control with
 * proper TalkBack `Role.Switch` + `toggleableState` semantics and a crisp sofa-legible toggle
 * track and thumb.
 */
@Composable
fun TvToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    @DrawableRes iconRes: Int? = null,
    enabled: Boolean = true,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.card)
    var isFocused by remember { mutableStateOf(false) }

    val backgroundColor = if (isFocused && enabled) colors.surfaceDim else colors.surface
    val borderColor = if (isFocused && enabled) Color.Transparent else colors.cardStroke

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    role = Role.Switch
                    toggleableState = ToggleableState(checked)
                }.tvFocusableSurface(
                    shape = shape,
                    onClick = { onCheckedChange(!checked) },
                    enabled = enabled,
                    focusedScale = CinemaTheme.focus.cardScale,
                    onFocusChanged = { isFocused = it },
                ).clip(shape)
                .background(backgroundColor, shape)
                .then(
                    if (borderColor != Color.Transparent) {
                        Modifier.border(ROW_BORDER_WIDTH, borderColor, shape)
                    } else {
                        Modifier
                    },
                ).padding(horizontal = CinemaTheme.space.xl, vertical = CinemaTheme.space.lg),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (iconRes != null) {
            TvLeadingIconTile(
                iconRes = iconRes,
                tint = if (enabled) colors.primary else colors.disabled,
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
        ) {
            Text(
                text = title,
                style = CinemaTheme.type.title,
                color = if (enabled) colors.onSurfaceStrong else colors.disabled,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = CinemaTheme.type.detail,
                    color = if (enabled) colors.muted else colors.disabled,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        TvSwitchIndicator(checked = checked, enabled = enabled)
    }
}

@Composable
private fun TvSwitchIndicator(
    checked: Boolean,
    enabled: Boolean,
) {
    val colors = CinemaTheme.colors
    val focusTokens = CinemaTheme.focus
    val context = LocalContext.current
    val reduceMotion = remember(context) { context.animationsDisabled() }
    val trackShape = RoundedCornerShape(CinemaTheme.radii.pill)

    val thumbFraction by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec =
            if (reduceMotion) {
                snap()
            } else {
                tween(durationMillis = focusTokens.durationMs, easing = TriviaEmphasizedEasing)
            },
        label = "tvSwitchThumb",
    )

    val trackColor =
        when {
            !enabled -> colors.disabledFill
            checked -> colors.primary
            else -> colors.surfaceRaised
        }
    val thumbColor =
        when {
            !enabled -> colors.disabled
            checked -> colors.onPrimary
            else -> colors.muted
        }
    val trackBorder = if (!checked && enabled) colors.outlineStrong else Color.Transparent

    Box(
        modifier =
            Modifier
                .size(width = SWITCH_TRACK_WIDTH, height = SWITCH_TRACK_HEIGHT)
                .clip(trackShape)
                .background(trackColor, trackShape)
                .then(
                    if (trackBorder != Color.Transparent) {
                        Modifier.border(ROW_BORDER_WIDTH, trackBorder, trackShape)
                    } else {
                        Modifier
                    },
                ).padding(SWITCH_TRACK_PADDING),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier =
                Modifier
                    .offset {
                        val travelPx = (SWITCH_TRACK_WIDTH - SWITCH_TRACK_PADDING * 2 - SWITCH_THUMB_SIZE).toPx()
                        IntOffset(x = (travelPx * thumbFraction).roundToInt(), y = 0)
                    }.size(SWITCH_THUMB_SIZE)
                    .clip(CircleShape)
                    .background(thumbColor, CircleShape),
        )
    }
}

private val ICON_TILE_SIZE = 40.dp
private val ICON_GLYPH_SIZE = 22.dp
private val ROW_BORDER_WIDTH = 1.dp
private val STATUS_DOT_SIZE = 8.dp
private val CHEVRON_SIZE = 20.dp
private val SWITCH_TRACK_WIDTH = 48.dp
private val SWITCH_TRACK_HEIGHT = 28.dp
private val SWITCH_THUMB_SIZE = 20.dp
private val SWITCH_TRACK_PADDING = 4.dp
