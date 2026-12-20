// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.ui.theme.CinemaTheme

/**
 * Primary 10-foot CTA button: calm Dish cyan (`primaryDark`, `#2C93AD`) at rest lifting to signal
 * cyan (`primary`, `#4FE3FF`) on focus with deep navy ink (`onPrimary`, 5.57:1 -> 13.04:1),
 * `8dp` control radius and `52dp` minimum height.
 */
@Composable
fun TvPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null,
) {
    val colors = CinemaTheme.colors
    TvButtonShell(
        text = text,
        onClick = onClick,
        palette =
            ButtonPalette(
                container = if (enabled) colors.primaryDark else colors.disabledFill,
                focusedContainer = colors.primary,
                content = if (enabled) colors.onPrimary else colors.disabled,
                focusedContent = colors.onPrimary,
                border = Color.Transparent,
                focusedBorder = Color.Transparent,
            ),
        modifier = modifier,
        enabled = enabled,
        iconRes = iconRes,
    )
}

/**
 * Secondary outlined button: transparent container with a calm `1dp` `outline` border at rest and
 * `onSurface` ink. Drops the inner border while focused so `tvFocusableSurface` draws a single
 * crisp outer focus ring with zero double-border clutter.
 */
@Composable
fun TvSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null,
) {
    val colors = CinemaTheme.colors
    TvButtonShell(
        text = text,
        onClick = onClick,
        palette =
            ButtonPalette(
                container = Color.Transparent,
                focusedContainer = colors.surfaceDim,
                content = if (enabled) colors.onSurface else colors.disabled,
                focusedContent = colors.onSurfaceStrong,
                border = if (enabled) colors.outline else colors.outlineVariant,
                focusedBorder = Color.Transparent,
            ),
        modifier = modifier,
        enabled = enabled,
        iconRes = iconRes,
    )
}

/**
 * Tonal button: calm 14% signal cyan container (`primaryFill`) with `primary` ink (`9.12:1` AAA
 * over `navy_800`), `8dp` control radius.
 */
@Composable
fun TvTonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null,
) {
    val colors = CinemaTheme.colors
    TvButtonShell(
        text = text,
        onClick = onClick,
        palette =
            ButtonPalette(
                container = if (enabled) colors.primaryFill else colors.disabledFill,
                focusedContainer = colors.primaryFill,
                content = if (enabled) colors.primary else colors.disabled,
                focusedContent = colors.primary,
                border = Color.Transparent,
                focusedBorder = Color.Transparent,
            ),
        modifier = modifier,
        enabled = enabled,
        iconRes = iconRes,
    )
}

/** Quiet tertiary ghost button: transparent with `muted` ink lifting to `onSurface` on focus. */
@Composable
fun TvGhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null,
) {
    val colors = CinemaTheme.colors
    TvButtonShell(
        text = text,
        onClick = onClick,
        palette =
            ButtonPalette(
                container = Color.Transparent,
                focusedContainer = colors.surfaceDim,
                content = if (enabled) colors.muted else colors.disabled,
                focusedContent = colors.onSurface,
                border = Color.Transparent,
                focusedBorder = Color.Transparent,
            ),
        modifier = modifier,
        enabled = enabled,
        iconRes = iconRes,
    )
}

/**
 * TinkerNorth support red CTA button (`supportFill` with `onSupport` ink, 4.63:1 WCAG AA),
 * matching `Widget.Trivia.Button.Support` (`8dp` control radius) with optional heart vector icon.
 */
@Composable
fun TvSupportButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = R.drawable.ic_heart,
) {
    val colors = CinemaTheme.colors
    TvButtonShell(
        text = text,
        onClick = onClick,
        palette =
            ButtonPalette(
                container = if (enabled) colors.supportFill else colors.disabledFill,
                focusedContainer = colors.supportFill,
                content = if (enabled) colors.onSupport else colors.disabled,
                focusedContent = colors.onSupport,
                border = Color.Transparent,
                focusedBorder = Color.Transparent,
            ),
        modifier = modifier,
        enabled = enabled,
        iconRes = iconRes,
    )
}

/** Destructive action button (`errorFill` tint with high-contrast `error` coral ink). */
@Composable
fun TvDestructiveButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null,
) {
    val colors = CinemaTheme.colors
    TvButtonShell(
        text = text,
        onClick = onClick,
        palette =
            ButtonPalette(
                container = if (enabled) colors.errorFill else colors.disabledFill,
                focusedContainer = colors.errorFill,
                content = if (enabled) colors.error else colors.disabled,
                focusedContent = colors.error,
                border = if (enabled) colors.error.copy(alpha = DESTRUCTIVE_BORDER_ALPHA) else colors.outlineVariant,
                focusedBorder = Color.Transparent,
            ),
        modifier = modifier,
        enabled = enabled,
        iconRes = iconRes,
    )
}

private data class ButtonPalette(
    val container: Color,
    val focusedContainer: Color,
    val content: Color,
    val focusedContent: Color,
    val border: Color,
    val focusedBorder: Color,
)

@Composable
private fun TvButtonShell(
    text: String,
    onClick: () -> Unit,
    palette: ButtonPalette,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null,
) {
    val shape = RoundedCornerShape(CinemaTheme.radii.control)
    var isFocused by remember { mutableStateOf(false) }

    val activeContainer = if (isFocused && enabled) palette.focusedContainer else palette.container
    val activeContent = if (isFocused && enabled) palette.focusedContent else palette.content
    val activeBorder = if (isFocused && enabled) palette.focusedBorder else palette.border

    Row(
        modifier =
            modifier
                .semantics { role = Role.Button }
                .tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    enabled = enabled,
                    focusedScale = CinemaTheme.focus.buttonScale,
                    onFocusChanged = { isFocused = it },
                ).clip(shape)
                .background(activeContainer, shape)
                .then(
                    if (activeBorder != Color.Transparent) {
                        Modifier.border(BUTTON_BORDER_WIDTH, activeBorder, shape)
                    } else {
                        Modifier
                    },
                ).defaultMinSize(minHeight = BUTTON_MIN_HEIGHT)
                .padding(horizontal = BUTTON_PADDING_HORIZONTAL, vertical = BUTTON_PADDING_VERTICAL),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = activeContent,
                modifier = Modifier.size(BUTTON_ICON_SIZE),
            )
        }
        Text(
            text = text,
            style = CinemaTheme.type.button,
            color = activeContent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val BUTTON_MIN_HEIGHT = 52.dp
private val BUTTON_PADDING_HORIZONTAL = 24.dp
private val BUTTON_PADDING_VERTICAL = 14.dp
private val BUTTON_BORDER_WIDTH = 1.dp
private val BUTTON_ICON_SIZE = 20.dp
private const val DESTRUCTIVE_BORDER_ALPHA = 0.35f
