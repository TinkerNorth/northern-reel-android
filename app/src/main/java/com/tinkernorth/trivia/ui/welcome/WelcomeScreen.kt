// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.welcome

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.ui.kit.TvLeadingIconTile
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.theme.CinemaTheme

/**
 * Calm first-run and Settings-revisit Welcome guide designed for a 960x540dp Android TV canvas
 * with zero vertical scrolling. Introduces offline-ready trivia first and optional movie library
 * connections second, pinning initial D-pad focus to the primary CTA.
 */
@Composable
fun WelcomeScreen(
    isGuideMode: Boolean,
    onGetStarted: () -> Unit,
    onConnectSource: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val space = CinemaTheme.space
    val primaryFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { primaryFocus.requestFocus() }
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(colors.background)
                .padding(
                    horizontal = space.safeHorizontal,
                    vertical = space.safeVertical,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = WELCOME_MAX_WIDTH),
            verticalArrangement = Arrangement.spacedBy(space.xxl),
        ) {
            WelcomeHeader()

            TvPanel(modifier = Modifier.fillMaxWidth()) {
                WELCOME_CAPABILITIES.forEach { item ->
                    WelcomeCapabilityRow(item = item)
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(space.lg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvPrimaryButton(
                    text =
                        stringResource(
                            if (isGuideMode) R.string.welcome_cta_done else R.string.welcome_cta_start,
                        ),
                    onClick = onGetStarted,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
                TvSecondaryButton(
                    text = stringResource(R.string.welcome_cta_connect),
                    iconRes = R.drawable.ic_connections,
                    onClick = onConnectSource,
                )
            }
        }
    }
}

@Composable
private fun WelcomeHeader() {
    val colors = CinemaTheme.colors
    val space = CinemaTheme.space

    Row(
        horizontalArrangement = Arrangement.spacedBy(space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(WELCOME_MARK_SIZE),
        )
        Column(verticalArrangement = Arrangement.spacedBy(space.xs)) {
            TvSectionEyebrow(
                text = stringResource(R.string.cinema_brand_lockup),
                color = colors.primary,
            )
            Text(
                text = stringResource(R.string.welcome_title),
                style = CinemaTheme.type.hero,
                color = colors.onSurfaceStrong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WelcomeCapabilityRow(item: WelcomeCapability) {
    val colors = CinemaTheme.colors
    val space = CinemaTheme.space

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(space.lg),
        verticalAlignment = Alignment.Top,
    ) {
        TvLeadingIconTile(iconRes = item.iconRes)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(space.xs),
        ) {
            Text(
                text = stringResource(item.titleRes),
                style = CinemaTheme.type.title,
                color = colors.onSurfaceStrong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(item.bodyRes),
                style = CinemaTheme.type.detail,
                color = colors.muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private data class WelcomeCapability(
    @param:DrawableRes val iconRes: Int,
    @param:StringRes val titleRes: Int,
    @param:StringRes val bodyRes: Int,
)

private val WELCOME_CAPABILITIES: List<WelcomeCapability> =
    listOf(
        WelcomeCapability(
            iconRes = R.drawable.ic_trivia,
            titleRes = R.string.welcome_item_trivia_title,
            bodyRes = R.string.welcome_item_trivia_body,
        ),
        WelcomeCapability(
            iconRes = R.drawable.ic_play,
            titleRes = R.string.welcome_item_offline_title,
            bodyRes = R.string.welcome_item_offline_body,
        ),
        WelcomeCapability(
            iconRes = R.drawable.ic_connections,
            titleRes = R.string.welcome_item_movies_title,
            bodyRes = R.string.welcome_item_movies_body,
        ),
    )

private val WELCOME_MAX_WIDTH = 820.dp
private val WELCOME_MARK_SIZE = 96.dp
