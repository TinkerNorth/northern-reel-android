// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.ui.common.ContextStringLookup
import com.tinkernorth.trivia.ui.common.StatusTone
import com.tinkernorth.trivia.ui.common.resolve
import com.tinkernorth.trivia.ui.kit.TvGhostButton
import com.tinkernorth.trivia.ui.kit.TvLeadingIconTile
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.TvStatusBadge
import com.tinkernorth.trivia.ui.kit.TvToggleRow
import com.tinkernorth.trivia.ui.sources.HUB_SOURCE_ORDER
import com.tinkernorth.trivia.ui.sources.LocalPlayerSelectorRow
import com.tinkernorth.trivia.ui.sources.sourceDisplayMeta
import com.tinkernorth.trivia.ui.sources.sourceIconRes
import com.tinkernorth.trivia.ui.theme.CinemaTheme

/**
 * Unified Connections pane in Settings combining movie libraries status + Manage CTA, local TV
 * auto-play, shared local video player selector, and Trivia server configuration.
 */
@Composable
internal fun MovieSourcesSettingsPane(
    model: SettingsScreenModel,
    actions: SettingsScreenActions,
    onOpenChangeServer: () -> Unit,
) {
    val orderedConnected =
        remember(model.connectedSources) {
            model.connectedSources.sortedWith(
                compareByDescending<SourceSummary> { it.active }
                    .thenBy { HUB_SOURCE_ORDER.indexOf(it.kind).takeIf { idx -> idx >= 0 } ?: Int.MAX_VALUE },
            )
        }
    val remoteAutoPlay = model.slideshowPrefs.jellyfinRemoteAutoPlay

    TvSectionEyebrow(
        text = stringResource(R.string.settings_cat_connections).uppercase(LocalLocale.current.platformLocale),
        iconRes = R.drawable.ic_connections,
    )

    MovieLibrariesSummaryCard(
        connectedSources = orderedConnected,
        onOpenConnections = actions.onOpenConnections,
    )

    TvToggleRow(
        title = stringResource(R.string.cinema_settings_autoplay_title),
        subtitle = stringResource(R.string.cinema_settings_autoplay_body),
        checked = remoteAutoPlay,
        onCheckedChange = actions.onSetRemoteAutoPlay,
    )

    TvPanel(elevated = false, modifier = Modifier.fillMaxWidth()) {
        LocalPlayerSelectorRow(
            selectedTarget = model.slideshowPrefs.localPlayerTarget,
            installedExternalPlayers = model.installedExternalPlayers,
            onSelectTarget = actions.onSetLocalPlayerTarget,
            title = stringResource(R.string.cinema_settings_local_player_title),
            subtitle = stringResource(R.string.cinema_settings_local_player_body),
            wrap = true,
        )
    }

    TriviaServerCard(
        uiState = model.serverState,
        onOpenChangeServer = onOpenChangeServer,
        onUseDefault = actions.onUseDefaultServer,
        onCheckConnection = actions.onCheckConnection,
    )
}

@Composable
private fun MovieLibrariesSummaryCard(
    connectedSources: List<SourceSummary>,
    onOpenConnections: () -> Unit,
) {
    val colors = CinemaTheme.colors

    TvPanel(elevated = false, modifier = Modifier.fillMaxWidth()) {
        if (connectedSources.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_no_movie_library),
                style = CinemaTheme.type.title,
                color = colors.onSurfaceStrong,
            )
            Text(
                text = stringResource(R.string.home_notice_connections_body),
                style = CinemaTheme.type.detail,
                color = colors.muted,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md)) {
                connectedSources.forEach { summary ->
                    ConnectedLibraryLine(summary = summary)
                }
            }
        }

        Spacer(modifier = Modifier.height(CinemaTheme.space.xs))

        TvPrimaryButton(
            text = stringResource(R.string.settings_manage_connections),
            iconRes = R.drawable.ic_connections,
            onClick = onOpenConnections,
        )
    }
}

@Composable
private fun ConnectedLibraryLine(summary: SourceSummary) {
    val colors = CinemaTheme.colors
    val meta = sourceDisplayMeta(summary.kind)
    val providerName = stringResource(meta.nameRes)
    val serverTitle =
        summary.serverName?.takeIf { it.isNotBlank() }
            ?: summary.subtitle?.takeIf { it.isNotBlank() }
            ?: providerName
    val count = summary.movieCount
    val detailLine =
        if (count != null) {
            pluralStringResource(R.plurals.connections_source_movies_count, count, providerName, count)
        } else {
            val secondary = summary.subtitle?.takeIf { it.isNotBlank() && it != serverTitle }
            if (secondary != null) {
                stringResource(R.string.dot_join, providerName, secondary)
            } else {
                providerName
            }
        }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvLeadingIconTile(iconRes = sourceIconRes(summary.kind))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(STATUS_DOT_SIZE)
                            .clip(CircleShape)
                            .background(colors.success, CircleShape),
                )
                Text(
                    text = serverTitle,
                    style = CinemaTheme.type.title,
                    color = colors.onSurfaceStrong,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (summary.active) {
                    TvStatusBadge(
                        label = stringResource(R.string.sources_status_active),
                        color = colors.primary,
                        fillColor = colors.primaryFill,
                    )
                }
            }
            Text(
                text = detailLine,
                style = CinemaTheme.type.detail,
                color = colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TriviaServerCard(
    uiState: SettingsUiState,
    onOpenChangeServer: () -> Unit,
    onUseDefault: () -> Unit,
    onCheckConnection: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val lookup = remember(context) { ContextStringLookup(context) }
    val currentServerText = remember(uiState.server, lookup) { serverLineOf(uiState.server).resolve(lookup) }
    val useDefaultText = remember(lookup) { useDefaultServerLine().resolve(lookup) }
    val checkLine = remember(uiState.check) { connectionStatusOf(uiState.check) }

    TvPanel(elevated = false, modifier = Modifier.fillMaxWidth()) {
        TvSectionEyebrow(
            text = stringResource(R.string.settings_section_server),
            iconRes = R.drawable.ic_server,
        )

        Text(
            text = currentServerText,
            style = CinemaTheme.type.mono,
            color = colors.onSurfaceStrong,
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
        ) {
            TvSecondaryButton(
                text = stringResource(R.string.settings_change_server),
                onClick = onOpenChangeServer,
            )
            TvSecondaryButton(
                text = stringResource(R.string.settings_check_connection),
                onClick = onCheckConnection,
            )
            if (!uiState.server.isDefault) {
                TvGhostButton(
                    text = useDefaultText,
                    onClick = onUseDefault,
                )
            }
        }

        checkLine?.let { status ->
            val statusColor =
                when (status.tone) {
                    StatusTone.Pending -> colors.muted
                    StatusTone.Success -> colors.success
                    StatusTone.Failure -> colors.error
                }
            Text(
                text = status.text.resolve(lookup),
                style = CinemaTheme.type.body,
                color = statusColor,
            )
        }
    }
}

private val STATUS_DOT_SIZE = 8.dp
