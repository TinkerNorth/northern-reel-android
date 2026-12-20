// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import androidx.compose.ui.semantics.selected as semanticsSelected

/**
 * Interactive flat Dish surface card (`navy_800` -> `navy_700` on focus) with `1dp` cyan hairline
 * border, crisp `tvFocusableSurface` focus ring, and optional selected highlight. Passing
 * `onClick = null` keeps the card D-pad focusable without click semantics so unavailable rows can
 * still be reached and read by a remote.
 */
@Composable
fun TvCard(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.card)
    var isFocused by remember { mutableStateOf(false) }

    val baseSurface = if (isFocused) colors.surfaceDim else colors.surface
    val borderColor =
        when {
            selected -> colors.primary
            isFocused -> colors.outline
            else -> colors.cardStroke
        }
    val borderWidth = if (selected) CARD_BORDER_SELECTED else CARD_BORDER_REST

    Box(
        modifier =
            modifier
                .semantics { semanticsSelected = selected }
                .tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    enabled = enabled,
                    focusedScale = CinemaTheme.focus.cardScale,
                    onFocusChanged = { isFocused = it },
                ).clip(shape)
                .background(baseSurface, shape)
                .then(if (selected) Modifier.background(colors.primaryFill, shape) else Modifier)
                .border(borderWidth, borderColor, shape),
    ) {
        Column(
            modifier = Modifier.padding(CinemaTheme.space.xl),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            content = content,
        )
        if (selected) {
            SelectedCheckChip(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(CinemaTheme.space.md),
            )
        }
    }
}

/**
 * 16:9 Dish trivia-pack media card: renders the pack's full-bleed 16:9 API cover artwork on top
 * (or a flat Dish trivia mark when the pack has no cover) above a crisp bottom metadata tray, with
 * calm D-pad focus scaling, hairline border, and high-contrast selected check badge.
 */
@Composable
fun TvPackCard(
    title: String,
    subtitle: String?,
    statusText: String,
    statusColor: Color,
    coverBitmap: ImageBitmap?,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    playable: Boolean = true,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.card)
    var isFocused by remember { mutableStateOf(false) }

    val baseSurface = if (isFocused) colors.surfaceDim else colors.surface
    val borderColor =
        when {
            selected -> colors.primary
            isFocused -> colors.outline
            else -> colors.cardStroke
        }
    val borderWidth = if (selected) CARD_BORDER_SELECTED else CARD_BORDER_REST

    Box(
        modifier =
            modifier
                .semantics { semanticsSelected = selected }
                .tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    focusedScale = CinemaTheme.focus.cardScale,
                    onFocusChanged = { isFocused = it },
                ).clip(shape)
                .background(baseSurface, shape)
                .then(if (selected) Modifier.background(colors.primaryFill, shape) else Modifier)
                .border(borderWidth, borderColor, shape),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(PACK_COVER_ASPECT_RATIO)
                        .background(colors.surfaceDim),
                contentAlignment = Alignment.Center,
            ) {
                if (coverBitmap != null) {
                    Image(
                        bitmap = coverBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alpha = if (playable) 1f else PACK_DISABLED_COVER_ALPHA,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_trivia),
                        contentDescription = null,
                        tint = if (playable) colors.primary else colors.disabled,
                        modifier = Modifier.size(PACK_PLACEHOLDER_ICON_SIZE),
                    )
                }
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(CARD_BORDER_REST)
                        .background(colors.cardStroke),
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CinemaTheme.space.md, vertical = PACK_TRAY_PAD_V),
                verticalArrangement = Arrangement.spacedBy(PACK_TRAY_GAP),
            ) {
                Text(
                    text = title,
                    style = CinemaTheme.type.button,
                    color = if (playable) colors.onSurfaceStrong else colors.disabled,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = CinemaTheme.type.detail,
                        color = if (playable) colors.onSurface else colors.disabled,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = statusText,
                    style = CinemaTheme.type.detail,
                    color = statusColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            SelectedCheckChip(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(CinemaTheme.space.sm),
            )
        }
    }
}

/**
 * Clean 2:3 movie poster card (`156dp x 234dp` default) with `10dp` corners, `1dp` resting
 * hairline border, flat `surfaceDim` placeholder with `@drawable/ic_film` vector while artwork
 * loads, proportional bottom readability scrim, and calm `1.04x` D-pad lift.
 */
@Composable
fun TvPosterCard(
    title: String,
    subtitle: String?,
    bitmap: ImageBitmap?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badges: List<String> = emptyList(),
    onFocused: () -> Unit = {},
    selected: Boolean = false,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.poster)
    val borderColor = if (selected) colors.primary else colors.cardStroke
    val borderWidth = if (selected) CARD_BORDER_SELECTED else POSTER_BORDER_WIDTH

    Box(
        modifier =
            modifier
                .size(width = POSTER_DEFAULT_WIDTH, height = POSTER_DEFAULT_HEIGHT)
                .semantics { semanticsSelected = selected }
                .tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    focusedScale = CinemaTheme.focus.posterScale,
                    onFocusChanged = { focused -> if (focused) onFocused() },
                ).clip(shape)
                .background(colors.surfaceDim, shape)
                .border(borderWidth, borderColor, shape),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            PosterPlaceholder()
        }

        if (badges.isNotEmpty()) {
            PosterTopBadges(badges = badges)
        }
        PosterBottomOverlay(title = title, subtitle = subtitle)
    }
}

/**
 * Non-focusable flat opaque Dish container (`navy_800`, or `navy_700` when [elevated] is true)
 * with `1dp` `cardStroke` hairline and `12dp` panel corners.
 */
@Composable
fun TvPanel(
    modifier: Modifier = Modifier,
    elevated: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.panel)
    val fill = if (elevated) colors.surfaceDim else colors.surface

    Column(
        modifier =
            modifier
                .clip(shape)
                .background(fill, shape)
                .border(PANEL_BORDER_WIDTH, colors.cardStroke, shape)
                .padding(CinemaTheme.space.xxl),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        content = content,
    )
}

/**
 * Plain tracked Roboto Mono (`0.12em`) section eyebrow matching Dish's `section_header.xml`, with
 * an optional `18dp` leading vector icon. Strings supply their own capitals so translations decide
 * their own case.
 */
@Composable
fun TvSectionEyebrow(
    text: String,
    modifier: Modifier = Modifier,
    @DrawableRes iconRes: Int? = null,
    color: Color = CinemaTheme.colors.muted,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(EYEBROW_ICON_SIZE),
            )
        }
        Text(
            text = text,
            style = CinemaTheme.type.eyebrow,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BoxScope.PosterTopBadges(badges: List<String>) {
    val colors = CinemaTheme.colors
    val badgeShape = RoundedCornerShape(CinemaTheme.radii.chip)

    Column(
        modifier =
            Modifier
                .align(Alignment.TopEnd)
                .padding(POSTER_INSET),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
        horizontalAlignment = Alignment.End,
    ) {
        badges.take(MAX_POSTER_BADGES).forEach { badge ->
            Box(
                modifier =
                    Modifier
                        .clip(badgeShape)
                        .background(colors.scrim, badgeShape)
                        .padding(horizontal = POSTER_TAG_PAD_H, vertical = POSTER_TAG_PAD_V),
            ) {
                Text(
                    text = compactPosterBadge(badge),
                    style = CinemaTheme.type.eyebrow,
                    color = colors.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun BoxScope.PosterBottomOverlay(
    title: String,
    subtitle: String?,
) {
    val colors = CinemaTheme.colors
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(POSTER_SCRIM_FRACTION)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colorStops =
                            arrayOf(
                                0f to Color.Transparent,
                                0.38f to colors.background.copy(alpha = POSTER_SCRIM_MID_ALPHA),
                                0.78f to colors.background.copy(alpha = POSTER_SCRIM_DEEP_ALPHA),
                                1f to colors.background,
                            ),
                    ),
                ),
    )

    Column(
        modifier =
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = CinemaTheme.space.md, vertical = CinemaTheme.space.md),
        verticalArrangement = Arrangement.spacedBy(POSTER_TEXT_GAP),
    ) {
        Text(
            text = title,
            style = CinemaTheme.type.button,
            color = colors.onSurfaceStrong,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = CinemaTheme.type.detail,
                color = colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SelectedCheckChip(modifier: Modifier = Modifier) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.chip)

    Box(
        modifier =
            modifier
                .size(SELECTED_CHIP_SIZE)
                .clip(shape)
                .background(colors.background.copy(alpha = SELECTED_CHIP_BACKING_ALPHA), shape)
                .background(colors.primaryFill, shape)
                .border(CARD_BORDER_REST, colors.primary, shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_check),
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(SELECTED_CHECK_ICON_SIZE),
        )
    }
}

@Composable
private fun PosterPlaceholder() {
    val colors = CinemaTheme.colors
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.surfaceDim),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_film),
            contentDescription = null,
            tint = colors.muted,
            modifier = Modifier.size(POSTER_PLACEHOLDER_ICON_SIZE),
        )
    }
}

private fun compactPosterBadge(label: String): String =
    label
        .replace("Dolby Vision", "DV", ignoreCase = true)
        .replace("Dolby Atmos", "Atmos", ignoreCase = true)
        .trim()

private val POSTER_DEFAULT_WIDTH = 156.dp
private val POSTER_DEFAULT_HEIGHT = 234.dp
private const val POSTER_SCRIM_FRACTION = 0.45f
private const val POSTER_SCRIM_MID_ALPHA = 0.78f
private const val POSTER_SCRIM_DEEP_ALPHA = 0.94f
private val POSTER_INSET = 8.dp
private val POSTER_TEXT_GAP = 2.dp
private val POSTER_BORDER_WIDTH = 1.dp
private val POSTER_TAG_PAD_H = 8.dp
private val POSTER_TAG_PAD_V = 3.dp
private const val MAX_POSTER_BADGES = 2
private val POSTER_PLACEHOLDER_ICON_SIZE = 32.dp
private val CARD_BORDER_REST = 1.dp
private val CARD_BORDER_SELECTED = 1.5.dp
private val PANEL_BORDER_WIDTH = 1.dp
private val SELECTED_CHIP_SIZE = 24.dp
private val SELECTED_CHECK_ICON_SIZE = 16.dp
private const val SELECTED_CHIP_BACKING_ALPHA = 0.88f
private val EYEBROW_ICON_SIZE = 18.dp
private const val PACK_COVER_ASPECT_RATIO = 16f / 9f
private const val PACK_DISABLED_COVER_ALPHA = 0.45f
private val PACK_PLACEHOLDER_ICON_SIZE = 34.dp
private val PACK_TRAY_PAD_V = 10.dp
private val PACK_TRAY_GAP = 2.dp
