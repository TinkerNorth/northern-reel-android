// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.core.sources.isRealSource
import com.tinkernorth.trivia.source.kodi.KodiConnectionState
import com.tinkernorth.trivia.source.stremio.StremioConnectionState
import com.tinkernorth.trivia.ui.common.ContextStringLookup
import com.tinkernorth.trivia.ui.common.resolve
import com.tinkernorth.trivia.ui.kit.TvCinematicBackdrop
import com.tinkernorth.trivia.ui.kit.TvDestructiveButton
import com.tinkernorth.trivia.ui.kit.TvGhostButton
import com.tinkernorth.trivia.ui.kit.TvHeaderBar
import com.tinkernorth.trivia.ui.kit.TvLeadingIconTile
import com.tinkernorth.trivia.ui.kit.TvListRow
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.TvStatusBadge
import com.tinkernorth.trivia.ui.kit.TvTonalButton
import com.tinkernorth.trivia.ui.menu.JellyfinConnectScreen
import com.tinkernorth.trivia.ui.settings.ConnectionCheck
import com.tinkernorth.trivia.ui.settings.connectionStatusOf
import com.tinkernorth.trivia.ui.theme.CinemaTheme

private data class ConnectionsListState(
    val connectedSources: List<SourceSummary>,
    val availableKinds: List<MediaSourceKind>,
    val triviaServerUrl: String,
    val isDefaultTriviaServer: Boolean,
    val triviaServerStatus: ConnectionCheck,
)

private data class ConnectionsListActions(
    val onSelectActive: (MediaSourceKind) -> Unit,
    val onOpenSource: (MediaSourceKind) -> Unit,
    val onRequestDisconnect: (MediaSourceKind) -> Unit,
    val onOpenTriviaServer: () -> Unit,
)

private data class SourceDetailCallbacks(
    val onConnected: () -> Unit,
    val onReconnect: () -> Unit,
    val onRequestDisconnect: (MediaSourceKind) -> Unit,
    val onReturnToList: () -> Unit,
)

/**
 * Dish-style 10-foot Connections screen listing connected movie libraries, unconnected sources to
 * add, and the configured Trivia server, routing cleanly into each source's management or pairing
 * pane with native TV remote Back navigation.
 */
@Composable
fun SourcesConnectScreen(
    viewModel: SourcesConnectViewModel,
    onSourceReady: () -> Unit,
    modifier: Modifier = Modifier,
    initialSource: MediaSourceKind? = null,
    finishOnConnect: Boolean = false,
    onCheckTriviaServer: (String) -> Unit = { viewModel.checkTriviaServer(it) },
) {
    val summaries by viewModel.sourceSummaries.collectAsStateWithLifecycle()
    val connectedSources by viewModel.connectedSources.collectAsStateWithLifecycle()
    val availableSources by viewModel.availableSources.collectAsStateWithLifecycle()
    val triviaServerUrl by viewModel.triviaServerUrl.collectAsStateWithLifecycle()
    val isDefaultTriviaServer by viewModel.isDefaultTriviaServer.collectAsStateWithLifecycle()
    val triviaServerStatus by viewModel.triviaServerStatus.collectAsStateWithLifecycle()

    val summariesByKind = remember(summaries) { summaries.associateBy { it.kind } }
    val orderedConnected =
        remember(connectedSources) {
            connectedSources.sortedWith(
                compareByDescending<SourceSummary> { it.active }
                    .thenBy { HUB_SOURCE_ORDER.indexOf(it.kind).takeIf { idx -> idx >= 0 } ?: Int.MAX_VALUE },
            )
        }
    val orderedAvailableKinds =
        remember(availableSources) {
            val availableSet = availableSources.map { it.kind }.toSet()
            HUB_SOURCE_ORDER.filter { it in availableSet }
        }

    var selectedSource by remember(initialSource) {
        mutableStateOf(initialSource?.takeIf { it.isRealSource })
    }
    var reconnecting by remember(initialSource) { mutableStateOf(false) }
    var pendingDisconnect by remember { mutableStateOf<MediaSourceKind?>(null) }
    var showTriviaServerDialog by remember { mutableStateOf(false) }

    val activeKind = selectedSource
    val activeSummary = activeKind?.let { kind -> summariesByKind[kind] ?: disconnectedSummary(kind) }

    fun returnToList() {
        reconnecting = false
        selectedSource = null
    }

    fun handleSourceConnected() {
        if (finishOnConnect) onSourceReady() else returnToList()
    }

    BackHandler(enabled = activeKind != null) {
        if (reconnecting && activeSummary?.connected == true) {
            reconnecting = false
        } else {
            returnToList()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (activeKind == null || activeSummary == null) {
            TvCinematicBackdrop(bitmap = null, dimStrength = SOURCES_BACKDROP_DIM)
            ConnectionsListView(
                state =
                    ConnectionsListState(
                        connectedSources = orderedConnected,
                        availableKinds = orderedAvailableKinds,
                        triviaServerUrl = triviaServerUrl,
                        isDefaultTriviaServer = isDefaultTriviaServer,
                        triviaServerStatus = triviaServerStatus,
                    ),
                actions =
                    ConnectionsListActions(
                        onSelectActive = viewModel::selectActiveSource,
                        onOpenSource = { kind ->
                            reconnecting = false
                            selectedSource = kind
                        },
                        onRequestDisconnect = { kind -> pendingDisconnect = kind },
                        onOpenTriviaServer = { showTriviaServerDialog = true },
                    ),
            )
        } else {
            SourceDetailPane(
                viewModel = viewModel,
                summary = activeSummary,
                reconnecting = reconnecting,
                callbacks =
                    SourceDetailCallbacks(
                        onConnected = ::handleSourceConnected,
                        onReconnect = { reconnecting = true },
                        onRequestDisconnect = { kind -> pendingDisconnect = kind },
                        onReturnToList = ::returnToList,
                    ),
            )
        }

        pendingDisconnect?.let { kind ->
            SourceDisconnectConfirmDialog(
                sourceName = stringResource(sourceDisplayMeta(kind).nameRes),
                onConfirm = {
                    viewModel.disconnectSource(kind)
                    pendingDisconnect = null
                    if (selectedSource == kind) returnToList()
                },
                onDismiss = { pendingDisconnect = null },
            )
        }

        if (showTriviaServerDialog) {
            TriviaServerEditDialog(
                currentAddress = triviaServerUrl,
                isDefault = isDefaultTriviaServer,
                checkStatus = triviaServerStatus,
                actions =
                    TriviaServerDialogActions(
                        onSave = viewModel::setTriviaServer,
                        onUseDefault = {
                            viewModel.resetTriviaServer()
                            showTriviaServerDialog = false
                        },
                        onDismiss = {
                            viewModel.clearTriviaServerCheck()
                            showTriviaServerDialog = false
                        },
                        onCheckConnection = onCheckTriviaServer,
                    ),
            )
        }
    }
}

@Composable
private fun SourceDetailPane(
    viewModel: SourcesConnectViewModel,
    summary: SourceSummary,
    reconnecting: Boolean,
    callbacks: SourceDetailCallbacks,
) {
    val context = LocalContext.current
    val localPlayerTarget by viewModel.localPlayerTarget.collectAsStateWithLifecycle()
    val installedPlayers =
        remember(context, viewModel) {
            viewModel.installedExternalPlayers(context).toSet()
        }

    if (summary.connected && !reconnecting) {
        TvCinematicBackdrop(bitmap = null, dimStrength = SOURCES_BACKDROP_DIM)
        SourceManagePane(
            summary = summary,
            localPlayerTarget = localPlayerTarget,
            installedExternalPlayers = installedPlayers,
            actions =
                SourceManageActions(
                    onSelectLocalPlayer = viewModel::setLocalPlayerTarget,
                    onUseSource = {
                        viewModel.selectActiveSource(summary.kind)
                        callbacks.onConnected()
                    },
                    onReconnect = callbacks.onReconnect,
                    onDisconnect = { callbacks.onRequestDisconnect(summary.kind) },
                ),
        )
        return
    }

    SourceConnectFlowPane(
        kind = summary.kind,
        viewModel = viewModel,
        localPlayerTarget = localPlayerTarget,
        installedPlayers = installedPlayers,
        onConnected = callbacks.onConnected,
        onUnknownSource = callbacks.onReturnToList,
    )
}

@Composable
private fun SourceConnectFlowPane(
    kind: MediaSourceKind,
    viewModel: SourcesConnectViewModel,
    localPlayerTarget: LocalPlayerTarget,
    installedPlayers: Set<LocalPlayerTarget>,
    onConnected: () -> Unit,
    onUnknownSource: () -> Unit,
) {
    val context = LocalContext.current

    if (kind == MediaSourceKind.JELLYFIN) {
        val discovered by viewModel.jellyfinDiscoveredServers.collectAsStateWithLifecycle()
        val discovering by viewModel.jellyfinDiscovering.collectAsStateWithLifecycle()
        JellyfinConnectScreen(
            discoveredServers = discovered,
            discovering = discovering,
            actions =
                JellyfinConnectActions(
                    onDiscoverServers = viewModel::discoverJellyfin,
                    onProbeServer = viewModel::probeJellyfin,
                    onStartQuickConnect = viewModel::startQuickConnect,
                    onPollQuickConnect = viewModel::pollQuickConnect,
                    onCompleteQuickConnect = viewModel::completeQuickConnect,
                    onLoginWithPassword = viewModel::loginJellyfinPassword,
                    onLoginWithApiKey = viewModel::loginJellyfinApiKey,
                    onConnected = onConnected,
                ),
            modifier = Modifier.fillMaxSize(),
        )
        return
    }

    TvCinematicBackdrop(bitmap = null, dimStrength = SOURCES_BACKDROP_DIM)

    when (kind) {
        MediaSourceKind.PLEX -> {
            val discovered by viewModel.plexDiscoveredServers.collectAsStateWithLifecycle()
            val discovering by viewModel.plexDiscovering.collectAsStateWithLifecycle()
            PlexConnectPane(
                discoveredServers = discovered,
                discovering = discovering,
                actions =
                    PlexConnectActions(
                        onDiscoverLocal = viewModel::discoverPlexLocal,
                        onStartPin = viewModel::startPlexPin,
                        onPollPinAndServers = viewModel::pollPlexPinAndServers,
                        onConnectResource = viewModel::connectPlexResource,
                        onConnectManual = viewModel::connectPlexManual,
                        onConnected = onConnected,
                    ),
            )
        }
        MediaSourceKind.EMBY -> {
            val discovered by viewModel.embyDiscoveredServers.collectAsStateWithLifecycle()
            val discovering by viewModel.embyDiscovering.collectAsStateWithLifecycle()
            EmbyConnectPane(
                discoveredServers = discovered,
                discovering = discovering,
                actions =
                    EmbyConnectActions(
                        onDiscoverServers = viewModel::discoverEmby,
                        onProbeServer = viewModel::probeEmby,
                        onLoginWithPassword = viewModel::loginEmbyPassword,
                        onLoginWithApiKey = viewModel::loginEmbyApiKey,
                        onConnected = onConnected,
                    ),
            )
        }
        MediaSourceKind.KODI -> {
            val kodiState by viewModel.kodiConnectionState.collectAsStateWithLifecycle()
            KodiConnectPane(
                initialConfig = (kodiState as? KodiConnectionState.Connected)?.config,
                actions =
                    KodiConnectActions(
                        onConnectLocal = viewModel::connectKodiLocal,
                        onConnectRemote = viewModel::connectKodi,
                        onConnected = onConnected,
                    ),
            )
        }
        MediaSourceKind.LOCAL_MEDIA -> {
            val localMediaState by viewModel.localMediaConnectionState.collectAsStateWithLifecycle()
            LocalMediaConnectPane(
                initialConfig = localMediaState.config,
                selectedPlayerTarget = localPlayerTarget,
                installedExternalPlayers = installedPlayers,
                actions =
                    LocalMediaConnectActions(
                        onEnableLocalDevice = viewModel::enableLocalDevice,
                        onConnectWebDav = viewModel::connectWebDav,
                        onSelectLocalPlayer = viewModel::setLocalPlayerTarget,
                        onConnected = onConnected,
                    ),
            )
        }
        MediaSourceKind.STREMIO -> {
            val stremioState by viewModel.stremioConnectionState.collectAsStateWithLifecycle()
            val stremioInstalled = remember(context, viewModel) { viewModel.isStremioInstalled(context) }
            StremioConnectPane(
                initialConfig = (stremioState as? StremioConnectionState.Connected)?.config,
                stremioInstalled = stremioInstalled,
                actions =
                    StremioConnectActions(
                        onConnectCinemeta = { viewModel.connectStremioCinemeta() },
                        onConnectAddon = viewModel::connectStremioAddon,
                        onConnected = onConnected,
                    ),
            )
        }
        MediaSourceKind.JELLYFIN,
        MediaSourceKind.DEMO,
        -> onUnknownSource()
    }
}

@Composable
private fun ConnectionsListView(
    state: ConnectionsListState,
    actions: ConnectionsListActions,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val lookup = remember(context) { ContextStringLookup(context) }
    val firstItemFocus = remember { FocusRequester() }
    val triviaStatusLine = remember(state.triviaServerStatus) { connectionStatusOf(state.triviaServerStatus) }

    LaunchedEffect(Unit) {
        runCatching { firstItemFocus.requestFocus() }
    }

    val triviaSubtitle =
        if (state.isDefaultTriviaServer) {
            stringResource(R.string.connections_trivia_default_note, state.triviaServerUrl)
        } else {
            state.triviaServerUrl
        }
    val triviaDotColor =
        when (state.triviaServerStatus) {
            is ConnectionCheck.Connected -> colors.success
            is ConnectionCheck.Failed -> colors.error
            ConnectionCheck.Checking, ConnectionCheck.Idle -> colors.muted
        }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .padding(
                    horizontal = CinemaTheme.space.safeHorizontal,
                    vertical = CinemaTheme.space.safeVertical,
                ),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier =
                Modifier
                    .widthIn(max = CONNECTIONS_MAX_WIDTH)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(CinemaTheme.space.sm),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxl),
        ) {
            TvHeaderBar(
                eyebrow = stringResource(R.string.cinema_brand_lockup),
                title = stringResource(R.string.connections_title),
                subtitle = stringResource(R.string.connections_subtitle),
            )

            if (state.connectedSources.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md)) {
                    TvSectionEyebrow(
                        text = stringResource(R.string.connections_section_connected),
                        iconRes = R.drawable.ic_connections,
                    )
                    state.connectedSources.forEachIndexed { index, summary ->
                        ConnectedSourceCard(
                            summary = summary,
                            primaryActionFocus = if (index == 0) firstItemFocus else null,
                            onSetActive = { actions.onSelectActive(summary.kind) },
                            onManage = { actions.onOpenSource(summary.kind) },
                            onDisconnect = { actions.onRequestDisconnect(summary.kind) },
                        )
                    }
                }
            }

            if (state.availableKinds.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md)) {
                    TvSectionEyebrow(text = stringResource(R.string.connections_section_add))
                    Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm)) {
                        state.availableKinds.forEachIndexed { index, kind ->
                            val meta = sourceDisplayMeta(kind)
                            val rowModifier =
                                if (state.connectedSources.isEmpty() && index == 0) {
                                    Modifier.focusRequester(firstItemFocus)
                                } else {
                                    Modifier
                                }
                            TvListRow(
                                title = stringResource(meta.nameRes),
                                subtitle = stringResource(meta.descriptionRes),
                                iconRes = sourceIconRes(kind),
                                onClick = { actions.onOpenSource(kind) },
                                modifier = rowModifier,
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md)) {
                TvSectionEyebrow(
                    text = stringResource(R.string.connections_section_trivia),
                    iconRes = R.drawable.ic_server,
                )
                val triviaRowModifier =
                    if (state.connectedSources.isEmpty() && state.availableKinds.isEmpty()) {
                        Modifier.focusRequester(firstItemFocus)
                    } else {
                        Modifier
                    }
                TvListRow(
                    title = stringResource(R.string.cinema_settings_cat_trivia),
                    subtitle = triviaSubtitle,
                    iconRes = R.drawable.ic_server,
                    statusDotColor = triviaDotColor,
                    statusText = triviaStatusLine?.text?.resolve(lookup),
                    onClick = actions.onOpenTriviaServer,
                    modifier = triviaRowModifier,
                )
            }
        }
    }
}

@Composable
private fun ConnectedSourceCard(
    summary: SourceSummary,
    primaryActionFocus: FocusRequester?,
    onSetActive: () -> Unit,
    onManage: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.card)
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
        modifier =
            modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surface, shape)
                .border(CONNECTED_CARD_BORDER, colors.cardStroke, shape)
                .padding(horizontal = CinemaTheme.space.xl, vertical = CinemaTheme.space.lg),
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

        Row(
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!summary.active) {
                TvTonalButton(
                    text = stringResource(R.string.connections_set_active),
                    onClick = onSetActive,
                    modifier =
                        if (primaryActionFocus != null) {
                            Modifier.focusRequester(primaryActionFocus)
                        } else {
                            Modifier
                        },
                )
            }
            TvSecondaryButton(
                text = stringResource(R.string.connections_manage),
                onClick = onManage,
                modifier =
                    if (summary.active && primaryActionFocus != null) {
                        Modifier.focusRequester(primaryActionFocus)
                    } else {
                        Modifier
                    },
            )
            TvGhostButton(
                text = stringResource(R.string.sources_disconnect),
                onClick = onDisconnect,
            )
        }
    }
}

@Composable
private fun SourceDisconnectConfirmDialog(
    sourceName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val cancelFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { cancelFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        TvPanel(
            elevated = true,
            modifier = Modifier.widthIn(min = CONFIRM_DIALOG_MIN_W, max = CONFIRM_DIALOG_MAX_W),
        ) {
            Text(
                text = stringResource(R.string.connections_disconnect_title, sourceName),
                style = CinemaTheme.type.headline,
                color = colors.onSurfaceStrong,
            )
            Text(
                text = stringResource(R.string.connections_disconnect_body),
                style = CinemaTheme.type.body,
                color = colors.muted,
            )
            Spacer(modifier = Modifier.height(CinemaTheme.space.xs))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvSecondaryButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(cancelFocus),
                )
                TvDestructiveButton(
                    text = stringResource(R.string.sources_disconnect),
                    onClick = onConfirm,
                )
            }
        }
    }
}

private fun disconnectedSummary(kind: MediaSourceKind): SourceSummary =
    SourceSummary(
        kind = kind,
        connected = false,
        active = false,
        subtitle = null,
        serverName = null,
    )

private val CONNECTIONS_MAX_WIDTH = 860.dp
private val CONNECTED_CARD_BORDER = 1.dp
private val STATUS_DOT_SIZE = 8.dp
private val CONFIRM_DIALOG_MIN_W = 480.dp
private val CONFIRM_DIALOG_MAX_W = 600.dp
