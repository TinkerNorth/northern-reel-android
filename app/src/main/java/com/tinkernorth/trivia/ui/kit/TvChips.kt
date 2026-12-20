// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import androidx.compose.ui.semantics.selected as semanticsSelected

/**
 * D-pad focusable Dish selection chip (`8dp` control radius, `46dp` min height). Uses calm
 * `primaryDark` when selected (lifting to `primary` on focus) and `surface` + `1dp` `outline` at
 * rest, dropping the inner border when focused so `tvFocusableSurface` draws a single crisp ring.
 */
@Composable
fun TvChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.control)
    var isFocused by remember { mutableStateOf(false) }

    val containerColor =
        when {
            selected && isFocused -> colors.primary
            selected -> colors.primaryDark
            isFocused -> colors.surfaceDim
            else -> colors.surface
        }
    val contentColor =
        when {
            selected -> colors.onPrimary
            isFocused -> colors.onSurfaceStrong
            else -> colors.onSurface
        }
    val borderColor =
        when {
            selected || isFocused -> Color.Transparent
            else -> colors.outline
        }

    Box(
        modifier =
            modifier
                .semantics {
                    role = Role.RadioButton
                    semanticsSelected = selected
                }.tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    focusedScale = CinemaTheme.focus.buttonScale,
                    onFocusChanged = { isFocused = it },
                ).clip(shape)
                .background(containerColor, shape)
                .then(
                    if (borderColor != Color.Transparent) {
                        Modifier.border(CHIP_BORDER_WIDTH, borderColor, shape)
                    } else {
                        Modifier
                    },
                ).defaultMinSize(minHeight = CHIP_MIN_HEIGHT)
                .padding(horizontal = CHIP_PADDING_HORIZONTAL, vertical = CHIP_PADDING_VERTICAL),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = CinemaTheme.type.chip,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Quiet borderless Dish status chip (`4dp` radius) for restrained state tags (`Online`, `Offline`,
 * `4K UHD`). Preserves the 14sp floor for sofa legibility without loud neon borders.
 */
@Composable
fun TvStatusBadge(
    label: String,
    modifier: Modifier = Modifier,
    color: Color = CinemaTheme.colors.primary,
    fillColor: Color = CinemaTheme.colors.primaryFill,
) {
    val shape = RoundedCornerShape(CinemaTheme.radii.chip)

    Box(
        modifier =
            modifier
                .clip(shape)
                .background(fillColor, shape)
                .padding(horizontal = BADGE_PADDING_HORIZONTAL, vertical = BADGE_PADDING_VERTICAL),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = CinemaTheme.type.eyebrow,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val CHIP_MIN_HEIGHT = 46.dp
private val CHIP_PADDING_HORIZONTAL = 18.dp
private val CHIP_PADDING_VERTICAL = 10.dp
private val CHIP_BORDER_WIDTH = 1.dp
private val BADGE_PADDING_HORIZONTAL = 10.dp
private val BADGE_PADDING_VERTICAL = 4.dp
