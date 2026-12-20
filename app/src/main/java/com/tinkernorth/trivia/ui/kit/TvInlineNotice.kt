// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.ui.theme.CinemaTheme

/**
 * Canonical non-focusable Dish / TinkerNorth inline notice row for quiet reminders (support
 * reminder, update availability). The container itself never takes focus; its action buttons sit
 * in canonical order (dismiss on the left, positive action on the right), and the middle copy
 * column takes `Modifier.weight(1f)` so headlines and copy never clip prematurely.
 */
@Composable
fun TvInlineNotice(
    title: String,
    body: String,
    @DrawableRes iconRes: Int,
    primaryActionLabel: String,
    onPrimaryAction: () -> Unit,
    modifier: Modifier = Modifier,
    dismissActionLabel: String? = null,
    onDismissAction: (() -> Unit)? = null,
    isSupport: Boolean = false,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.card)
    val borderColor = if (isSupport) colors.support else colors.outline
    val iconTint = if (isSupport) colors.supportText else colors.primary
    val iconContainer = if (isSupport) colors.errorFill else colors.iconContainerFill
    val bodyColor = if (isSupport) colors.supportText else colors.muted

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surface, shape)
                .border(NOTICE_BORDER_WIDTH, borderColor, shape)
                .padding(horizontal = CinemaTheme.space.xl, vertical = CinemaTheme.space.lg),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvLeadingIconTile(
            iconRes = iconRes,
            tint = iconTint,
            containerColor = iconContainer,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
        ) {
            Text(
                text = title,
                style = CinemaTheme.type.title,
                color = colors.onSurfaceStrong,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = body,
                style = CinemaTheme.type.detail,
                color = bodyColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val dismissLabel = dismissActionLabel?.takeIf { it.isNotBlank() }
        val hasDismiss = dismissLabel != null && onDismissAction != null
        val primaryEdgeModifier =
            Modifier.focusProperties {
                right = FocusRequester.Cancel
                if (!hasDismiss) left = FocusRequester.Cancel
            }

        Row(
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (dismissLabel != null && onDismissAction != null) {
                TvSecondaryButton(
                    text = dismissLabel,
                    onClick = onDismissAction,
                    modifier = Modifier.focusProperties { left = FocusRequester.Cancel },
                )
            }
            if (isSupport) {
                TvSupportButton(
                    text = primaryActionLabel,
                    onClick = onPrimaryAction,
                    iconRes = null,
                    modifier = primaryEdgeModifier,
                )
            } else {
                TvPrimaryButton(
                    text = primaryActionLabel,
                    onClick = onPrimaryAction,
                    modifier = primaryEdgeModifier,
                )
            }
        }
    }
}

private val NOTICE_BORDER_WIDTH = 1.dp
