// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.plex.DiscoveredPlexServer
import com.tinkernorth.trivia.core.plex.PlexFailure
import com.tinkernorth.trivia.core.plex.PlexPinState
import com.tinkernorth.trivia.core.plex.PlexResourceServer
import com.tinkernorth.trivia.core.plex.PlexResult
import com.tinkernorth.trivia.core.plex.PlexServerConfig
import com.tinkernorth.trivia.core.plex.PlexUrlNormalizer
import com.tinkernorth.trivia.source.system.LOCAL_NETWORK_PERMISSION
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import com.tinkernorth.trivia.source.system.isLocalNetworkPermissionEnforced
import com.tinkernorth.trivia.ui.kit.TvCard
import com.tinkernorth.trivia.ui.kit.TvChoiceChip
import com.tinkernorth.trivia.ui.kit.TvHeaderBar
import com.tinkernorth.trivia.ui.kit.TvOutlinedField
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvQrCodeCard
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.TvStatusBadge
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private enum class PlexSetupTab {
    TvCode,
    LocalManual,
}

private sealed interface PlexPinUiState {
    data object Loading : PlexPinUiState

    data class WaitingForLink(
        val pin: PlexPinState,
    ) : PlexPinUiState

    data class SelectServer(
        val servers: List<PlexResourceServer>,
    ) : PlexPinUiState

    data object EmptyServers : PlexPinUiState

    data class Failed(
        @param:StringRes val messageRes: Int,
    ) : PlexPinUiState
}

private data class PlexManualDiscoveryState(
    val discoveredServers: List<DiscoveredPlexServer>,
    val discovering: Boolean,
    val needsLocalNetworkGrant: Boolean,
)

private data class PlexManualFormState(
    val serverUrl: String,
    val authToken: String,
    val connecting: Boolean,
    @param:StringRes val errorRes: Int?,
)

private data class PlexManualFormCallbacks(
    val onServerUrlChange: (String) -> Unit,
    val onAuthTokenChange: (String) -> Unit,
    val onSubmit: () -> Unit,
)

/**
 * 10-foot Plex setup pane offering 4-character TV PIN pairing with 200dp QR code and 2.5s
 * auto-polling (plus server selection preferring local LAN), alongside GDM discovery and manual
 * `X-Plex-Token` sign-in.
 */
@Composable
internal fun PlexConnectPane(
    discoveredServers: List<DiscoveredPlexServer>,
    discovering: Boolean,
    actions: PlexConnectActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var hasLocalNet by remember { mutableStateOf(hasLocalNetworkPermission(context)) }
    var activeTab by remember { mutableStateOf(PlexSetupTab.TvCode) }
    val firstTabFocus = remember { FocusRequester() }

    val localNetLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            hasLocalNet = granted || hasLocalNetworkPermission(context)
            if (hasLocalNet && activeTab == PlexSetupTab.LocalManual) {
                actions.onDiscoverLocal()
            }
        }

    LaunchedEffect(Unit) {
        runCatching { firstTabFocus.requestFocus() }
    }

    LaunchedEffect(activeTab, hasLocalNet) {
        if (activeTab == PlexSetupTab.LocalManual && hasLocalNet) {
            actions.onDiscoverLocal()
        }
    }

    val needsLocalNetGrant = isLocalNetworkPermissionEnforced() && !hasLocalNet

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .padding(
                    horizontal = CinemaTheme.space.safeHorizontal,
                    vertical = CinemaTheme.space.safeVertical,
                ),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
    ) {
        TvHeaderBar(
            eyebrow = stringResource(R.string.sources_plex_eyebrow),
            eyebrowIconRes = R.drawable.ic_source_plex,
            title = stringResource(R.string.sources_plex_title),
            subtitle = stringResource(R.string.sources_plex_subtitle),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md)) {
            TvChoiceChip(
                label = stringResource(R.string.sources_plex_tab_pin),
                selected = activeTab == PlexSetupTab.TvCode,
                onClick = { activeTab = PlexSetupTab.TvCode },
                modifier = Modifier.focusRequester(firstTabFocus),
            )
            TvChoiceChip(
                label = stringResource(R.string.sources_plex_tab_manual),
                selected = activeTab == PlexSetupTab.LocalManual,
                onClick = { activeTab = PlexSetupTab.LocalManual },
            )
        }

        when (activeTab) {
            PlexSetupTab.TvCode ->
                PlexPinCodeTab(
                    needsLocalNetworkGrant = needsLocalNetGrant,
                    onRequestLocalNetwork = { localNetLauncher.launch(LOCAL_NETWORK_PERMISSION) },
                    actions = actions,
                    onSwitchToManual = { activeTab = PlexSetupTab.LocalManual },
                    modifier = Modifier.weight(1f),
                )
            PlexSetupTab.LocalManual ->
                PlexManualTab(
                    discovery =
                        PlexManualDiscoveryState(
                            discoveredServers = discoveredServers,
                            discovering = discovering,
                            needsLocalNetworkGrant = needsLocalNetGrant,
                        ),
                    onRequestLocalNetwork = { localNetLauncher.launch(LOCAL_NETWORK_PERMISSION) },
                    actions = actions,
                    modifier = Modifier.weight(1f),
                )
        }
    }
}

@Composable
private fun PlexPinCodeTab(
    needsLocalNetworkGrant: Boolean,
    onRequestLocalNetwork: () -> Unit,
    actions: PlexConnectActions,
    onSwitchToManual: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    var attempt by remember { mutableIntStateOf(0) }
    var pinUiState by remember(attempt) { mutableStateOf<PlexPinUiState>(PlexPinUiState.Loading) }

    LaunchedEffect(attempt) {
        pinUiState = PlexPinUiState.Loading
        when (val started = actions.onStartPin()) {
            is PlexResult.Error -> {
                pinUiState = PlexPinUiState.Failed(plexFailureMessageRes(started.failure))
            }
            is PlexResult.Success -> {
                val pin = started.value
                pinUiState = PlexPinUiState.WaitingForLink(pin)
                while (isActive) {
                    delay(PLEX_PIN_POLL_MS)
                    when (val polled = actions.onPollPinAndServers(pin.pinId)) {
                        is PlexResult.Success -> {
                            val servers = polled.value
                            if (servers != null) {
                                pinUiState =
                                    if (servers.isEmpty()) {
                                        PlexPinUiState.EmptyServers
                                    } else {
                                        PlexPinUiState.SelectServer(sortPlexServersPreferringLocal(servers))
                                    }
                                return@LaunchedEffect
                            }
                        }
                        is PlexResult.Error -> {
                            val terminal =
                                polled.failure == PlexFailure.PinExpired ||
                                    polled.failure == PlexFailure.Unauthorized
                            if (terminal) {
                                pinUiState = PlexPinUiState.Failed(plexFailureMessageRes(polled.failure))
                                return@LaunchedEffect
                            }
                        }
                    }
                }
            }
        }
    }

    when (val state = pinUiState) {
        PlexPinUiState.Loading ->
            TvPanel(elevated = false, modifier = modifier.fillMaxWidth()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(SOURCES_SPINNER_SIZE),
                        color = colors.primary,
                        strokeWidth = SOURCES_SPINNER_STROKE,
                    )
                    Text(
                        text = stringResource(R.string.sources_plex_pin_waiting),
                        style = CinemaTheme.type.body,
                        color = colors.onSurface,
                    )
                }
            }
        is PlexPinUiState.WaitingForLink ->
            PlexPinReadyPanel(
                code = state.pin.code,
                onNewCode = { attempt++ },
                modifier = modifier.fillMaxWidth(),
            )
        is PlexPinUiState.SelectServer ->
            PlexServerSelectPanel(
                servers = state.servers,
                needsLocalNetworkGrant = needsLocalNetworkGrant,
                onRequestLocalNetwork = onRequestLocalNetwork,
                onConnectResource = actions.onConnectResource,
                onConnected = actions.onConnected,
                modifier = modifier.fillMaxWidth(),
            )
        PlexPinUiState.EmptyServers ->
            TvPanel(elevated = false, modifier = modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.sources_plex_servers_empty),
                    style = CinemaTheme.type.body,
                    color = colors.onSurfaceStrong,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md)) {
                    TvPrimaryButton(
                        text = stringResource(R.string.sources_plex_tab_manual),
                        onClick = onSwitchToManual,
                    )
                    TvSecondaryButton(
                        text = stringResource(R.string.sources_plex_pin_new_code),
                        onClick = { attempt++ },
                    )
                }
            }
        is PlexPinUiState.Failed ->
            TvPanel(elevated = false, modifier = modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(state.messageRes),
                    style = CinemaTheme.type.body,
                    color = colors.error,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md)) {
                    TvPrimaryButton(
                        text = stringResource(R.string.sources_plex_pin_new_code),
                        onClick = { attempt++ },
                    )
                    TvSecondaryButton(
                        text = stringResource(R.string.sources_plex_tab_manual),
                        onClick = onSwitchToManual,
                    )
                }
            }
    }
}

@Composable
private fun PlexPinReadyPanel(
    code: String,
    onNewCode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors

    TvPanel(elevated = false, modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxxl),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            ) {
                TvSectionEyebrow(text = stringResource(R.string.sources_plex_pin_eyebrow))
                SourcePinTiles(code = code)
                Text(
                    text = stringResource(R.string.sources_plex_pin_instructions),
                    style = CinemaTheme.type.body,
                    color = colors.onSurface,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(SOURCES_WAIT_SPINNER_SIZE),
                        color = colors.primary,
                        strokeWidth = SOURCES_WAIT_SPINNER_STROKE,
                    )
                    Text(
                        text = stringResource(R.string.sources_plex_pin_waiting),
                        style = CinemaTheme.type.detail,
                        color = colors.muted,
                    )
                    Spacer(modifier = Modifier.width(CinemaTheme.space.sm))
                    TvSecondaryButton(
                        text = stringResource(R.string.sources_plex_pin_new_code),
                        onClick = onNewCode,
                    )
                }
            }

            TvQrCodeCard(
                url = PLEX_LINK_URL,
                caption = stringResource(R.string.sources_plex_link_caption),
            )
        }
    }
}

@Composable
private fun PlexServerSelectPanel(
    servers: List<PlexResourceServer>,
    needsLocalNetworkGrant: Boolean,
    onRequestLocalNetwork: () -> Unit,
    onConnectResource: suspend (PlexResourceServer) -> PlexResult<PlexServerConfig>,
    onConnected: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val scope = rememberCoroutineScope()
    val firstServerFocus = remember { FocusRequester() }

    var connectingId by remember { mutableStateOf<String?>(null) }
    var errorRes by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(servers) {
        if (servers.isNotEmpty()) {
            runCatching { firstServerFocus.requestFocus() }
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
    ) {
        if (needsLocalNetworkGrant) {
            SourceLocalNetworkBanner(onAllow = onRequestLocalNetwork)
        }

        TvPanel(
            elevated = false,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs)) {
                    TvSectionEyebrow(text = stringResource(R.string.sources_plex_servers_eyebrow))
                    Text(
                        text = stringResource(R.string.sources_plex_servers_hint),
                        style = CinemaTheme.type.detail,
                        color = colors.muted,
                    )
                }
                if (connectingId != null) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(SOURCES_SPINNER_SIZE),
                        color = colors.primary,
                        strokeWidth = SOURCES_SPINNER_STROKE,
                    )
                }
            }

            errorRes?.let { resId ->
                Text(
                    text = stringResource(resId),
                    style = CinemaTheme.type.detail,
                    color = colors.error,
                )
            }

            LazyColumn(
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = SOURCES_LIST_PAD_H, vertical = SOURCES_LIST_PAD_V),
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            ) {
                itemsIndexed(servers, key = { _, item -> item.machineIdentifier }) { index, server ->
                    val isLocal = hasLocalPlexUri(server)
                    val cardModifier =
                        if (index == 0) {
                            Modifier.fillMaxWidth().focusRequester(firstServerFocus)
                        } else {
                            Modifier.fillMaxWidth()
                        }
                    TvCard(
                        onClick = {
                            if (connectingId != null) return@TvCard
                            connectingId = server.machineIdentifier
                            errorRes = null
                            scope.launch {
                                when (val result = onConnectResource(server)) {
                                    is PlexResult.Success -> {
                                        connectingId = null
                                        onConnected()
                                    }
                                    is PlexResult.Error -> {
                                        connectingId = null
                                        errorRes = plexFailureMessageRes(result.failure)
                                    }
                                }
                            }
                        },
                        modifier = cardModifier,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = server.name.ifBlank { server.bestUri },
                                style = CinemaTheme.type.title,
                                color = colors.onSurfaceStrong,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TvStatusBadge(
                                label =
                                    stringResource(
                                        if (isLocal) {
                                            R.string.sources_plex_badge_local
                                        } else {
                                            R.string.sources_plex_badge_remote
                                        },
                                    ),
                                color = if (isLocal) colors.success else colors.muted,
                                fillColor = if (isLocal) colors.successFill else colors.surfaceDim,
                            )
                        }
                        Text(
                            text = server.bestUri,
                            style = CinemaTheme.type.mono,
                            color = colors.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlexManualTab(
    discovery: PlexManualDiscoveryState,
    onRequestLocalNetwork: () -> Unit,
    actions: PlexConnectActions,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()

    var serverUrl by remember { mutableStateOf("") }
    var authToken by remember { mutableStateOf("") }
    var connecting by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }

    fun submit() {
        if (connecting || serverUrl.isBlank() || authToken.isBlank()) return
        val normalized =
            when (val norm = PlexUrlNormalizer.normalize(serverUrl)) {
                is PlexResult.Success -> norm.value
                is PlexResult.Error -> {
                    errorRes = plexFailureMessageRes(norm.failure)
                    return
                }
            }
        if (discovery.needsLocalNetworkGrant && PlexUrlNormalizer.requiresLocalNetworkPermission(normalized)) {
            errorRes = R.string.sources_local_net_needed
            onRequestLocalNetwork()
            return
        }
        connecting = true
        errorRes = null
        scope.launch {
            when (val result = actions.onConnectManual(normalized, authToken.trim())) {
                is PlexResult.Success -> {
                    connecting = false
                    actions.onConnected()
                }
                is PlexResult.Error -> {
                    connecting = false
                    errorRes = plexFailureMessageRes(result.failure)
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
    ) {
        if (discovery.needsLocalNetworkGrant) {
            SourceLocalNetworkBanner(onAllow = onRequestLocalNetwork)
        }

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxl),
        ) {
            PlexDiscoveredPanel(
                discovery = discovery,
                onRequestLocalNetwork = onRequestLocalNetwork,
                onDiscoverLocal = actions.onDiscoverLocal,
                onSelectUrl = { selected ->
                    serverUrl = selected
                    errorRes = null
                },
                modifier = Modifier.weight(PLEX_DISCOVERY_COL_WEIGHT),
            )

            PlexManualFormPanel(
                form =
                    PlexManualFormState(
                        serverUrl = serverUrl,
                        authToken = authToken,
                        connecting = connecting,
                        errorRes = errorRes,
                    ),
                callbacks =
                    PlexManualFormCallbacks(
                        onServerUrlChange = {
                            serverUrl = it
                            errorRes = null
                        },
                        onAuthTokenChange = {
                            authToken = it
                            errorRes = null
                        },
                        onSubmit = ::submit,
                    ),
                modifier = Modifier.weight(PLEX_MANUAL_COL_WEIGHT),
            )
        }
    }
}

@Composable
private fun PlexDiscoveredPanel(
    discovery: PlexManualDiscoveryState,
    onRequestLocalNetwork: () -> Unit,
    onDiscoverLocal: () -> Unit,
    onSelectUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors

    TvPanel(elevated = false, modifier = modifier) {
        TvSectionEyebrow(text = stringResource(R.string.sources_found_eyebrow))

        if (discovery.discovering) {
            Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm)) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.primary,
                    trackColor = colors.surfaceDim,
                )
                Text(
                    text = stringResource(R.string.sources_plex_scanning),
                    style = CinemaTheme.type.detail,
                    color = colors.muted,
                )
            }
        }

        if (discovery.discoveredServers.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = SOURCES_LIST_PAD_H, vertical = SOURCES_LIST_PAD_V),
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            ) {
                itemsIndexed(discovery.discoveredServers, key = { _, s -> "${s.machineIdentifier}:${s.address}" }) { _, server ->
                    val url = server.serverUrl()
                    TvCard(
                        onClick = { onSelectUrl(url) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = server.name.ifBlank { url },
                            style = CinemaTheme.type.title,
                            color = colors.onSurfaceStrong,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = url,
                            style = CinemaTheme.type.mono,
                            color = colors.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        } else {
            Text(
                text = stringResource(R.string.sources_plex_none_found),
                style = CinemaTheme.type.body,
                color = colors.muted,
            )
        }

        Spacer(modifier = Modifier.height(CinemaTheme.space.xs))

        TvSecondaryButton(
            text = stringResource(R.string.sources_scan_again),
            onClick = {
                if (discovery.needsLocalNetworkGrant) {
                    onRequestLocalNetwork()
                } else {
                    onDiscoverLocal()
                }
            },
            enabled = !discovery.discovering,
        )
    }
}

@Composable
private fun PlexManualFormPanel(
    form: PlexManualFormState,
    callbacks: PlexManualFormCallbacks,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors

    TvPanel(elevated = false, modifier = modifier) {
        TvSectionEyebrow(text = stringResource(R.string.sources_plex_manual_eyebrow))

        TvOutlinedField(
            value = form.serverUrl,
            onValueChange = callbacks.onServerUrlChange,
            label = stringResource(R.string.server_dialog_hint),
            placeholder = stringResource(R.string.sources_plex_url_hint),
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                ),
            isError = form.errorRes != null,
        )

        TvOutlinedField(
            value = form.authToken,
            onValueChange = callbacks.onAuthTokenChange,
            label = stringResource(R.string.sources_plex_token_label),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { callbacks.onSubmit() }),
            isError = form.errorRes != null,
        )

        form.errorRes?.let { resId ->
            Text(
                text = stringResource(resId),
                style = CinemaTheme.type.detail,
                color = colors.error,
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvPrimaryButton(
                text =
                    stringResource(
                        if (form.connecting) {
                            R.string.sources_connecting
                        } else {
                            R.string.sources_plex_connect_button
                        },
                    ),
                onClick = callbacks.onSubmit,
                enabled = !form.connecting && form.serverUrl.isNotBlank() && form.authToken.isNotBlank(),
            )
            if (form.connecting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(SOURCES_SPINNER_SIZE),
                    color = colors.primary,
                    strokeWidth = SOURCES_SPINNER_STROKE,
                )
            }
        }
    }
}

@StringRes
private fun plexFailureMessageRes(failure: PlexFailure): Int =
    when (failure) {
        PlexFailure.InvalidUrl -> R.string.sources_plex_error_invalid_url
        PlexFailure.LocalNetworkRequired -> R.string.sources_local_net_needed
        PlexFailure.Unauthorized -> R.string.sources_plex_error_unauthorized
        PlexFailure.PinExpired -> R.string.sources_plex_error_pin_expired
        PlexFailure.NoMovieLibraries -> R.string.sources_plex_error_no_movies
        PlexFailure.Timeout -> R.string.sources_plex_error_timeout
        is PlexFailure.Unreachable,
        is PlexFailure.Http,
        PlexFailure.InvalidResponse,
        -> R.string.sources_plex_error_unreachable
    }

private fun hasLocalPlexUri(server: PlexResourceServer): Boolean {
    if (server.hasLocalConnection) return true
    val candidates = server.allUris.ifEmpty { listOf(server.bestUri) }
    return candidates.any { uri ->
        PlexUrlNormalizer.isLoopbackUrl(uri) || PlexUrlNormalizer.requiresLocalNetworkPermission(uri)
    }
}

private fun sortPlexServersPreferringLocal(servers: List<PlexResourceServer>): List<PlexResourceServer> =
    servers.sortedWith(
        compareByDescending<PlexResourceServer> { hasLocalPlexUri(it) }
            .thenByDescending { it.owned },
    )

private const val PLEX_LINK_URL = "https://plex.tv/link"
private const val PLEX_PIN_POLL_MS = 2_500L
private const val PLEX_DISCOVERY_COL_WEIGHT = 1.0f
private const val PLEX_MANUAL_COL_WEIGHT = 1.1f
