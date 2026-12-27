// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tinkernorth.trivia.BuildConfig
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.net.DEFAULT_SERVER_ADDRESS
import com.tinkernorth.trivia.core.net.ServerAddress
import com.tinkernorth.trivia.core.net.normaliseServerAddress
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.ui.common.ContextStringLookup
import com.tinkernorth.trivia.ui.common.StatusTone
import com.tinkernorth.trivia.ui.common.resolve
import com.tinkernorth.trivia.ui.common.shortUrlOf
import com.tinkernorth.trivia.ui.kit.TvChoiceChip
import com.tinkernorth.trivia.ui.kit.TvGhostButton
import com.tinkernorth.trivia.ui.kit.TvHeaderBar
import com.tinkernorth.trivia.ui.kit.TvLeadingIconTile
import com.tinkernorth.trivia.ui.kit.TvOutlinedField
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.TvStatusBadge
import com.tinkernorth.trivia.ui.settings.ConnectionCheck
import com.tinkernorth.trivia.ui.settings.addressProblemMessageOf
import com.tinkernorth.trivia.ui.settings.connectionStatusOf
import com.tinkernorth.trivia.ui.theme.CinemaTheme

/** Display order for real user-configurable movie library sources in Connections. */
internal val HUB_SOURCE_ORDER: List<MediaSourceKind> =
    listOf(
        MediaSourceKind.JELLYFIN,
        MediaSourceKind.PLEX,
        MediaSourceKind.EMBY,
        MediaSourceKind.KODI,
        MediaSourceKind.LOCAL_MEDIA,
        MediaSourceKind.STREMIO,
    )

/** Static localized display copy associated with each configurable [MediaSourceKind]. */
internal data class SourceDisplayMeta(
    @param:StringRes val nameRes: Int,
    @param:StringRes val eyebrowRes: Int,
    @param:StringRes val descriptionRes: Int,
)

/** Callbacks wired to [SourceManagePane] for activating, reconnecting or disconnecting a source. */
internal data class SourceManageActions(
    val onSelectLocalPlayer: (LocalPlayerTarget) -> Unit,
    val onUseSource: () -> Unit,
    val onReconnect: () -> Unit,
    val onDisconnect: () -> Unit,
)

/** Callbacks wired to [TriviaServerEditDialog] for saving, resetting and checking the trivia server. */
internal data class TriviaServerDialogActions(
    val onSave: (String) -> ServerAddress,
    val onUseDefault: () -> Unit,
    val onDismiss: () -> Unit,
    val onCheckConnection: ((String) -> Unit)? = null,
)

/** Maps each [MediaSourceKind] to its canonical single-tone Dish vector icon resource. */
@DrawableRes
internal fun sourceIconRes(kind: MediaSourceKind): Int =
    when (kind) {
        MediaSourceKind.JELLYFIN -> R.drawable.ic_source_jellyfin
        MediaSourceKind.PLEX -> R.drawable.ic_source_plex
        MediaSourceKind.EMBY -> R.drawable.ic_source_emby
        MediaSourceKind.KODI -> R.drawable.ic_source_kodi
        MediaSourceKind.LOCAL_MEDIA -> R.drawable.ic_source_local
        MediaSourceKind.STREMIO -> R.drawable.ic_source_stremio
        MediaSourceKind.DEMO -> R.drawable.ic_film
    }

internal fun sourceDisplayMeta(kind: MediaSourceKind): SourceDisplayMeta =
    when (kind) {
        MediaSourceKind.JELLYFIN ->
            SourceDisplayMeta(
                nameRes = R.string.sources_name_jellyfin,
                eyebrowRes = R.string.cinema_jf_eyebrow,
                descriptionRes = R.string.sources_desc_jellyfin,
            )
        MediaSourceKind.PLEX ->
            SourceDisplayMeta(
                nameRes = R.string.sources_name_plex,
                eyebrowRes = R.string.sources_plex_eyebrow,
                descriptionRes = R.string.sources_desc_plex,
            )
        MediaSourceKind.EMBY ->
            SourceDisplayMeta(
                nameRes = R.string.sources_name_emby,
                eyebrowRes = R.string.sources_emby_eyebrow,
                descriptionRes = R.string.sources_desc_emby,
            )
        MediaSourceKind.KODI ->
            SourceDisplayMeta(
                nameRes = R.string.sources_name_kodi,
                eyebrowRes = R.string.sources_kodi_eyebrow,
                descriptionRes = R.string.sources_desc_kodi,
            )
        MediaSourceKind.LOCAL_MEDIA ->
            SourceDisplayMeta(
                nameRes = R.string.sources_name_local,
                eyebrowRes = R.string.sources_local_eyebrow,
                descriptionRes = R.string.sources_desc_local,
            )
        MediaSourceKind.STREMIO ->
            SourceDisplayMeta(
                nameRes = R.string.sources_name_stremio,
                eyebrowRes = R.string.sources_stremio_eyebrow,
                descriptionRes = R.string.sources_desc_stremio,
            )
        MediaSourceKind.DEMO ->
            SourceDisplayMeta(
                nameRes = R.string.sources_try_demo,
                eyebrowRes = R.string.sources_hub_eyebrow,
                descriptionRes = R.string.sources_hub_subtitle,
            )
    }

@Composable
internal fun SourceStatusPill(
    summary: SourceSummary,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    when {
        summary.active ->
            TvStatusBadge(
                label = stringResource(R.string.sources_status_active),
                color = colors.primary,
                fillColor = colors.primaryFill,
                modifier = modifier,
            )
        summary.connected ->
            TvStatusBadge(
                label = stringResource(R.string.sources_status_connected),
                color = colors.success,
                fillColor = colors.successFill,
                modifier = modifier,
            )
        else ->
            TvStatusBadge(
                label = stringResource(R.string.sources_status_setup),
                color = colors.muted,
                fillColor = colors.surfaceDim,
                modifier = modifier,
            )
    }
}

/**
 * Connected source management pane shown when managing an already configured movie library,
 * offering activation, reconfiguration and confirmed disconnection.
 */
@Composable
internal fun SourceManagePane(
    summary: SourceSummary,
    localPlayerTarget: LocalPlayerTarget,
    installedExternalPlayers: Set<LocalPlayerTarget>,
    actions: SourceManageActions,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val meta = sourceDisplayMeta(summary.kind)
    val primaryFocus = remember { FocusRequester() }

    LaunchedEffect(summary.kind) {
        runCatching { primaryFocus.requestFocus() }
    }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .padding(
                    horizontal = CinemaTheme.space.safeHorizontal,
                    vertical = CinemaTheme.space.safeVertical,
                ),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xl),
    ) {
        TvHeaderBar(
            eyebrow = stringResource(meta.eyebrowRes),
            eyebrowIconRes = sourceIconRes(summary.kind),
            title = summary.serverName?.takeIf { it.isNotBlank() } ?: stringResource(meta.nameRes),
            subtitle = summary.subtitle?.takeIf { it.isNotBlank() } ?: stringResource(meta.descriptionRes),
        )

        TvPanel(
            elevated = false,
            modifier = Modifier.widthIn(max = MANAGE_PANEL_MAX_WIDTH).fillMaxWidth(),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SourceStatusPill(summary = summary)
                Text(
                    text =
                        stringResource(
                            if (summary.active) {
                                R.string.sources_manage_active_detail
                            } else {
                                R.string.sources_manage_connected_detail
                            },
                        ),
                    style = CinemaTheme.type.body,
                    color = colors.onSurface,
                )
            }

            if (summary.kind == MediaSourceKind.LOCAL_MEDIA) {
                Spacer(modifier = Modifier.height(CinemaTheme.space.xs))
                LocalPlayerSelectorRow(
                    selectedTarget = localPlayerTarget,
                    installedExternalPlayers = installedExternalPlayers,
                    onSelectTarget = actions.onSelectLocalPlayer,
                )
            }

            Spacer(modifier = Modifier.height(CinemaTheme.space.sm))

            Row(
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!summary.active) {
                    TvPrimaryButton(
                        text = stringResource(R.string.connections_set_active),
                        onClick = actions.onUseSource,
                        modifier = Modifier.focusRequester(primaryFocus),
                    )
                    TvSecondaryButton(
                        text = stringResource(R.string.sources_reconnect),
                        onClick = actions.onReconnect,
                    )
                } else {
                    TvPrimaryButton(
                        text = stringResource(R.string.sources_reconnect),
                        onClick = actions.onReconnect,
                        modifier = Modifier.focusRequester(primaryFocus),
                    )
                }
                TvGhostButton(
                    text = stringResource(R.string.sources_disconnect),
                    onClick = actions.onDisconnect,
                )
            }
        }
    }
}

/** Shared playback target selector for Local, USB & WebDAV NAS movies across Connections and Settings. */
@Composable
internal fun LocalPlayerSelectorRow(
    selectedTarget: LocalPlayerTarget,
    installedExternalPlayers: Set<LocalPlayerTarget>,
    onSelectTarget: (LocalPlayerTarget) -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    wrap: Boolean = false,
) {
    val colors = CinemaTheme.colors

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
    ) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                style = CinemaTheme.type.title,
                color = colors.onSurfaceStrong,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = CinemaTheme.type.detail,
                    color = colors.muted,
                )
            }
        } else {
            TvSectionEyebrow(text = stringResource(R.string.sources_local_player_eyebrow))
        }

        if (wrap) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(vertical = CHIP_WRAP_PAD_V),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            ) {
                LocalPlayerTarget.entries.forEach { target ->
                    val baseLabel = stringResource(localPlayerLabelRes(target))
                    val label =
                        if (target in installedExternalPlayers) {
                            stringResource(R.string.sources_local_player_installed, baseLabel)
                        } else {
                            baseLabel
                        }
                    TvChoiceChip(
                        label = label,
                        selected = selectedTarget == target,
                        onClick = { onSelectTarget(target) },
                    )
                }
            }
        } else {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = CHIP_RAIL_PAD_H, vertical = CHIP_RAIL_PAD_V),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            ) {
                items(LocalPlayerTarget.entries, key = { it.storageKey }) { target ->
                    val baseLabel = stringResource(localPlayerLabelRes(target))
                    val label =
                        if (target in installedExternalPlayers) {
                            stringResource(R.string.sources_local_player_installed, baseLabel)
                        } else {
                            baseLabel
                        }
                    TvChoiceChip(
                        label = label,
                        selected = selectedTarget == target,
                        onClick = { onSelectTarget(target) },
                    )
                }
            }
        }
    }
}

/** Android 17+ local network permission prompt banner shared across LAN media source panes. */
@Composable
internal fun SourceLocalNetworkBanner(
    onAllow: () -> Unit,
    modifier: Modifier = Modifier,
    @StringRes messageRes: Int = R.string.sources_local_net_needed,
    @StringRes actionRes: Int = R.string.sources_allow_local_net,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.card)

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surface, shape)
                .border(BANNER_BORDER, colors.warning, shape)
                .padding(horizontal = CinemaTheme.space.xl, vertical = CinemaTheme.space.md),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvLeadingIconTile(
            iconRes = R.drawable.ic_connections,
            tint = colors.warning,
            containerColor = colors.warningFill,
        )
        Text(
            text = stringResource(messageRes),
            style = CinemaTheme.type.body,
            color = colors.onSurfaceStrong,
            modifier = Modifier.weight(1f),
        )
        TvSecondaryButton(
            text = stringResource(actionRes),
            onClick = onAllow,
        )
    }
}

/**
 * Calm Dish pairing code tiles (`surfaceDim` + `1dp` `outline`, `primary` mono digits) shared by
 * Jellyfin Quick Connect (6 digits, split 3 + 3) and Plex TV codes (4 characters).
 */
@Composable
internal fun SourcePinTiles(
    code: String,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val chars = code.trim().replace(" ", "")
    val shape = RoundedCornerShape(CinemaTheme.radii.control)
    val isCompact = chars.length >= PIN_SPLIT_LENGTH
    val tileWidth = if (isCompact) PIN_TILE_COMPACT_WIDTH else PIN_TILE_WIDTH
    val tileHeight = if (isCompact) PIN_TILE_COMPACT_HEIGHT else PIN_TILE_HEIGHT
    val gap = if (isCompact) CinemaTheme.space.sm else CinemaTheme.space.md

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        chars.forEachIndexed { index, ch ->
            if (chars.length == PIN_SPLIT_LENGTH && index == PIN_SPLIT_INDEX) {
                Spacer(modifier = Modifier.width(CinemaTheme.space.md))
            }
            Box(
                modifier =
                    Modifier
                        .size(width = tileWidth, height = tileHeight)
                        .clip(shape)
                        .background(colors.surfaceDim, shape)
                        .border(PIN_TILE_BORDER, colors.outline, shape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = ch.uppercaseChar().toString(),
                    style = CinemaTheme.type.display,
                    color = colors.primary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Shared Trivia server address dialog used by both Connections and Settings, pinning initial D-pad
 * focus cleanly to the URL field and supporting optional inline connection checks.
 */
@Composable
internal fun TriviaServerEditDialog(
    currentAddress: String,
    isDefault: Boolean,
    actions: TriviaServerDialogActions,
    checkStatus: ConnectionCheck = ConnectionCheck.Idle,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val lookup = remember(context) { ContextStringLookup(context) }
    val fieldFocus = remember { FocusRequester() }
    var typed by remember(currentAddress) { mutableStateOf(currentAddress) }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    val statusLine = remember(checkStatus) { connectionStatusOf(checkStatus) }

    LaunchedEffect(Unit) {
        runCatching { fieldFocus.requestFocus() }
    }

    fun attemptSave() {
        when (val result = actions.onSave(typed)) {
            is ServerAddress.Valid -> actions.onDismiss()
            is ServerAddress.Invalid -> errorRes = addressProblemMessageOf(result.problem)
        }
    }

    fun attemptCheck() {
        val check = actions.onCheckConnection ?: return
        when (val result = normaliseServerAddress(typed, allowCleartext = BuildConfig.DEBUG)) {
            is ServerAddress.Valid -> {
                errorRes = null
                check(typed)
            }
            is ServerAddress.Invalid -> errorRes = addressProblemMessageOf(result.problem)
        }
    }

    Dialog(
        onDismissRequest = actions.onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        TvPanel(
            elevated = true,
            modifier = Modifier.widthIn(min = SERVER_DIALOG_MIN_W, max = SERVER_DIALOG_MAX_W),
        ) {
            TvSectionEyebrow(
                text = stringResource(R.string.settings_section_server),
                iconRes = R.drawable.ic_server,
            )
            Text(
                text = stringResource(R.string.settings_change_server),
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
            )
            Text(
                text = stringResource(R.string.server_dialog_helper),
                style = CinemaTheme.type.detail,
                color = colors.muted,
            )
            TvOutlinedField(
                value = typed,
                onValueChange = {
                    typed = it
                    errorRes = null
                },
                label = stringResource(R.string.server_dialog_hint),
                placeholder = shortUrlOf(DEFAULT_SERVER_ADDRESS),
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions = KeyboardActions(onDone = { attemptSave() }),
                isError = errorRes != null,
                modifier = Modifier.focusRequester(fieldFocus),
            )
            errorRes?.let { resId ->
                Text(
                    text = stringResource(resId),
                    style = CinemaTheme.type.detail,
                    color = colors.error,
                )
            }
            if (actions.onCheckConnection != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TvSecondaryButton(
                        text = stringResource(R.string.settings_check_connection),
                        onClick = ::attemptCheck,
                    )
                    statusLine?.let { status ->
                        val statusColor =
                            when (status.tone) {
                                StatusTone.Pending -> colors.muted
                                StatusTone.Success -> colors.success
                                StatusTone.Failure -> colors.error
                            }
                        Text(
                            text = status.text.resolve(lookup),
                            style = CinemaTheme.type.detail,
                            color = statusColor,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(CinemaTheme.space.xs))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isDefault) {
                    TvGhostButton(
                        text = stringResource(R.string.action_use_default_server),
                        onClick = actions.onUseDefault,
                    )
                }
                TvSecondaryButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = actions.onDismiss,
                )
                TvPrimaryButton(
                    text = stringResource(R.string.action_save),
                    onClick = ::attemptSave,
                )
            }
        }
    }
}

@StringRes
internal fun localPlayerLabelRes(target: LocalPlayerTarget): Int =
    when (target) {
        LocalPlayerTarget.BUILT_IN -> R.string.sources_local_player_built_in
        LocalPlayerTarget.VLC -> R.string.sources_local_player_vlc
        LocalPlayerTarget.MPV -> R.string.sources_local_player_mpv
        LocalPlayerTarget.NOVA -> R.string.sources_local_player_nova
        LocalPlayerTarget.JUST_PLAYER -> R.string.sources_local_player_just
        LocalPlayerTarget.MX_PLAYER -> R.string.sources_local_player_mx
        LocalPlayerTarget.SYSTEM_CHOOSER -> R.string.sources_local_player_chooser
    }

internal const val SOURCES_BACKDROP_DIM = 0.72f
internal val SOURCES_SPINNER_SIZE = 24.dp
internal val SOURCES_SPINNER_STROKE = 2.5.dp
internal val SOURCES_WAIT_SPINNER_SIZE = 20.dp
internal val SOURCES_WAIT_SPINNER_STROKE = 2.5.dp
internal val SOURCES_LIST_PAD_H = 8.dp
internal val SOURCES_LIST_PAD_V = 8.dp

private const val PIN_SPLIT_LENGTH = 6
private const val PIN_SPLIT_INDEX = 3
private val MANAGE_PANEL_MAX_WIDTH = 720.dp
private val BANNER_BORDER = 1.dp
private val CHIP_RAIL_PAD_H = 8.dp
private val CHIP_RAIL_PAD_V = 10.dp
private val CHIP_WRAP_PAD_V = 4.dp
private val PIN_TILE_WIDTH = 68.dp
private val PIN_TILE_HEIGHT = 76.dp
private val PIN_TILE_COMPACT_WIDTH = 56.dp
private val PIN_TILE_COMPACT_HEIGHT = 68.dp
private val PIN_TILE_BORDER = 1.dp
private val SERVER_DIALOG_MIN_W = 560.dp
private val SERVER_DIALOG_MAX_W = 680.dp
