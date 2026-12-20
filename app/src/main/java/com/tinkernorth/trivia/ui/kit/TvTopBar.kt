// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.tinkernorth.trivia.ui.theme.CinemaTheme

/**
 * Clean 10-foot television header bar with optional tracked eyebrow, crisp Inter Bold headline,
 * muted supporting subtitle, and optional trailing status or action content. Omits phone-style
 * back arrows so TV headers align flush to the 48dp overscan grid.
 */
@Composable
fun TvHeaderBar(
    eyebrow: String?,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    @DrawableRes eyebrowIconRes: Int? = null,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = CinemaTheme.colors

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxl),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
        ) {
            if (!eyebrow.isNullOrBlank()) {
                TvSectionEyebrow(
                    text = eyebrow,
                    iconRes = eyebrowIconRes,
                    color = colors.muted,
                )
            }
            Text(
                text = title,
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = CinemaTheme.type.body,
                    color = colors.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (trailingContent != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                verticalAlignment = Alignment.CenterVertically,
                content = trailingContent,
            )
        }
    }
}
