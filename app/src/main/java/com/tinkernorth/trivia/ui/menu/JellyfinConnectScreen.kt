// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.jellyfin.DiscoveredJellyfinServer
import com.tinkernorth.trivia.core.jellyfin.JellyfinFailure
import com.tinkernorth.trivia.core.jellyfin.JellyfinResult
import com.tinkernorth.trivia.core.jellyfin.JellyfinServerConfig
import com.tinkernorth.trivia.core.jellyfin.JellyfinUrlNormalizer
import com.tinkernorth.trivia.core.jellyfin.PublicServerInfo
import com.tinkernorth.trivia.core.jellyfin.QuickConnectState
import com.tinkernorth.trivia.source.system.LOCAL_NETWORK_PERMISSION
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import com.tinkernorth.trivia.source.system.isLocalNetworkPermissionEnforced
import com.tinkernorth.trivia.ui.kit.TvCard
import com.tinkernorth.trivia.ui.kit.TvChoiceChip
import com.tinkernorth.trivia.ui.kit.TvCinematicBackdrop
import com.tinkernorth.trivia.ui.kit.TvGhostButton
import com.tinkernorth.trivia.ui.kit.TvHeaderBar
import com.tinkernorth.trivia.ui.kit.TvOutlinedField
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvQrCodeCard
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.sources.JellyfinConnectActions
import com.tinkernorth.trivia.ui.sources.SOURCES_BACKDROP_DIM
import com.tinkernorth.trivia.ui.sources.SOURCES_LIST_PAD_H
import com.tinkernorth.trivia.ui.sources.SOURCES_LIST_PAD_V
import com.tinkernorth.trivia.ui.sources.SOURCES_SPINNER_SIZE
import com.tinkernorth.trivia.ui.sources.SOURCES_SPINNER_STROKE
import com.tinkernorth.trivia.ui.sources.SOURCES_WAIT_SPINNER_SIZE
import com.tinkernorth.trivia.ui.sources.SOURCES_WAIT_SPINNER_STROKE
import com.tinkernorth.trivia.ui.sources.SourceLocalNetworkBanner
import com.tinkernorth.trivia.ui.sources.SourcePinTiles
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.HttpURLConnection

private data class SelectedJellyfinServer(
    val url: String,
    val name: String,
)

private data class JellyfinPickerState(
    val discoveredServers: List<DiscoveredJellyfinServer>,
    val discovering: Boolean,
    val needsLocalNetworkGrant: Boolean,
)

private data class JellyfinPickerActions(
    val onRequestLocalNetwork: () -> Unit,
    val onDiscoverServers: () -> Unit,
    val onProbeServer: suspend (String) -> JellyfinResult<PublicServerInfo>,
    val onServerSelected: (SelectedJellyfinServer) -> Unit,
)

private enum class JellyfinAuthTab {
    QuickConnect,
    Password,
    ApiKey,
}

private sealed interface QuickConnectUiState {
    data object Loading : QuickConnectUiState

    data class Ready(
        val state: QuickConnectState,
    ) : QuickConnectUiState

    data object Disabled : QuickConnectUiState

    data class Failed(
        @param:StringRes val messageRes: Int,
    ) : QuickConnectUiState
}

/**
 * 10-foot Jellyfin TV pairing flow: UDP LAN server discovery and manual address entry, followed by
 * Quick Connect (6 mono PIN tiles + companion 200dp QR code + 3-second polling), Username/Password
 * sign-in, or API Key authentication.
 */
@Composable
fun JellyfinConnectScreen(
    discoveredServers: List<DiscoveredJellyfinServer>,
    discovering: Boolean,
    actions: JellyfinConnectActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var hasLocalNet by remember { mutableStateOf(hasLocalNetworkPermission(context)) }
    var selectedServer by remember { mutableStateOf<SelectedJellyfinServer?>(null) }

    val localNetLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            hasLocalNet = granted || hasLocalNetworkPermission(context)
            if (hasLocalNet) {
                actions.onDiscoverServers()
            }
        }

    LaunchedEffect(hasLocalNet) {
        if (hasLocalNet && selectedServer == null) {
            actions.onDiscoverServers()
        }
    }

    BackHandler(enabled = selectedServer != null) {
        selectedServer = null
    }

    Box(modifier = modifier.fillMaxSize()) {
        TvCinematicBackdrop(bitmap = null, dimStrength = SOURCES_BACKDROP_DIM)

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(
                        horizontal = CinemaTheme.space.safeHorizontal,
                        vertical = CinemaTheme.space.safeVertical,
                    ),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xl),
        ) {
            val activeServer = selectedServer
            if (activeServer == null) {
                TvHeaderBar(
                    eyebrow = stringResource(R.string.cinema_jf_eyebrow),
                    eyebrowIconRes = R.drawable.ic_source_jellyfin,
                    title = stringResource(R.string.cinema_jf_title),
                    subtitle = stringResource(R.string.cinema_jf_subtitle),
                )

                ServerPickerStep(
                    state =
                        JellyfinPickerState(
                            discoveredServers = discoveredServers,
                            discovering = discovering,
                            needsLocalNetworkGrant = isLocalNetworkPermissionEnforced() && !hasLocalNet,
                        ),
                    actions =
                        JellyfinPickerActions(
                            onRequestLocalNetwork = { localNetLauncher.launch(LOCAL_NETWORK_PERMISSION) },
                            onDiscoverServers = actions.onDiscoverServers,
                            onProbeServer = actions.onProbeServer,
                            onServerSelected = { selectedServer = it },
                        ),
                    modifier = Modifier.weight(1f),
                )
            } else {
                TvHeaderBar(
                    eyebrow = stringResource(R.string.cinema_jf_eyebrow),
                    eyebrowIconRes = R.drawable.ic_source_jellyfin,
                    title = stringResource(R.string.cinema_jf_auth_title, activeServer.name),
                    subtitle = activeServer.url,
                )

                ServerSignInStep(
                    server = activeServer,
                    actions = actions,
                    onChangeServer = { selectedServer = null },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ServerPickerStep(
    state: JellyfinPickerState,
    actions: JellyfinPickerActions,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val scope = rememberCoroutineScope()

    var manualInput by remember { mutableStateOf("") }
    var probing by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    val manualUrlFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { manualUrlFocus.requestFocus() }
    }

    fun probeAndContinue(
        rawUrl: String,
        fallbackName: String? = null,
    ) {
        if (probing) return
        val normalized =
            when (val res = JellyfinUrlNormalizer.normalize(rawUrl)) {
                is JellyfinResult.Success -> res.value
                is JellyfinResult.Error -> {
                    errorRes = jellyfinFailureMessageRes(res.failure)
                    return
                }
            }
        if (state.needsLocalNetworkGrant && JellyfinUrlNormalizer.requiresLocalNetworkPermission(normalized)) {
            errorRes = R.string.cinema_jf_local_net_needed
            actions.onRequestLocalNetwork()
            return
        }
        probing = true
        errorRes = null
        scope.launch {
            when (val probe = actions.onProbeServer(normalized)) {
                is JellyfinResult.Success -> {
                    val serverName = probe.value.serverName.trim()
                    val name = serverName.ifEmpty { fallbackName ?: normalized }
                    probing = false
                    actions.onServerSelected(SelectedJellyfinServer(url = normalized, name = name))
                }
                is JellyfinResult.Error -> {
                    probing = false
                    errorRes = jellyfinFailureMessageRes(probe.failure)
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
    ) {
        if (state.needsLocalNetworkGrant) {
            SourceLocalNetworkBanner(
                onAllow = actions.onRequestLocalNetwork,
                messageRes = R.string.cinema_jf_local_net_needed,
                actionRes = R.string.cinema_jf_allow_local_net,
            )
        }

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxl),
        ) {
            // Left column: UDP LAN discovered servers.
            TvPanel(
                elevated = false,
                modifier = Modifier.weight(DISCOVERY_COL_WEIGHT),
            ) {
                TvSectionEyebrow(text = stringResource(R.string.cinema_jf_found_eyebrow))

                if (state.discovering) {
                    Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm)) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = colors.primary,
                            trackColor = colors.surfaceDim,
                        )
                        Text(
                            text = stringResource(R.string.cinema_jf_scanning),
                            style = CinemaTheme.type.detail,
                            color = colors.muted,
                        )
                    }
                }

                if (state.discoveredServers.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false),
                        contentPadding = PaddingValues(horizontal = SOURCES_LIST_PAD_H, vertical = SOURCES_LIST_PAD_V),
                        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                    ) {
                        items(state.discoveredServers, key = { "${it.id}:${it.address}" }) { server ->
                            TvCard(
                                onClick = { probeAndContinue(server.address, server.name) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = server.name.ifBlank { server.address },
                                    style = CinemaTheme.type.title,
                                    color = colors.onSurfaceStrong,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = server.address,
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
                        text = stringResource(R.string.cinema_jf_none_found),
                        style = CinemaTheme.type.body,
                        color = colors.muted,
                    )
                }

                Spacer(modifier = Modifier.height(CinemaTheme.space.xs))

                TvSecondaryButton(
                    text = stringResource(R.string.cinema_jf_scan_again),
                    onClick = {
                        if (state.needsLocalNetworkGrant) {
                            actions.onRequestLocalNetwork()
                        } else {
                            actions.onDiscoverServers()
                        }
                    },
                    enabled = !state.discovering,
                )
            }

            // Right column: manual server URL entry.
            TvPanel(
                elevated = false,
                modifier = Modifier.weight(MANUAL_COL_WEIGHT),
            ) {
                TvSectionEyebrow(text = stringResource(R.string.cinema_jf_manual_eyebrow))

                TvOutlinedField(
                    value = manualInput,
                    onValueChange = {
                        manualInput = it
                        errorRes = null
                    },
                    label = stringResource(R.string.server_dialog_hint),
                    placeholder = stringResource(R.string.cinema_jf_address_hint),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Go,
                        ),
                    keyboardActions = KeyboardActions(onGo = { probeAndContinue(manualInput) }),
                    isError = errorRes != null,
                    modifier = Modifier.focusRequester(manualUrlFocus),
                )

                errorRes?.let { resId ->
                    Text(
                        text = stringResource(resId),
                        style = CinemaTheme.type.detail,
                        color = colors.error,
                    )
                }

                Spacer(modifier = Modifier.height(CinemaTheme.space.xs))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TvPrimaryButton(
                        text = stringResource(R.string.cinema_jf_connect_server),
                        onClick = { probeAndContinue(manualInput) },
                        enabled = !probing && manualInput.isNotBlank(),
                    )
                    if (probing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(SOURCES_SPINNER_SIZE),
                            color = colors.primary,
                            strokeWidth = SOURCES_SPINNER_STROKE,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerSignInStep(
    server: SelectedJellyfinServer,
    actions: JellyfinConnectActions,
    onChangeServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var activeTab by remember(server.url) { mutableStateOf(JellyfinAuthTab.QuickConnect) }
    val firstTabFocus = remember { FocusRequester() }

    LaunchedEffect(server.url) {
        runCatching { firstTabFocus.requestFocus() }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xl),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md)) {
                TvChoiceChip(
                    label = stringResource(R.string.cinema_jf_tab_quick_connect),
                    selected = activeTab == JellyfinAuthTab.QuickConnect,
                    onClick = { activeTab = JellyfinAuthTab.QuickConnect },
                    modifier = Modifier.focusRequester(firstTabFocus),
                )
                TvChoiceChip(
                    label = stringResource(R.string.cinema_jf_tab_password),
                    selected = activeTab == JellyfinAuthTab.Password,
                    onClick = { activeTab = JellyfinAuthTab.Password },
                )
                TvChoiceChip(
                    label = stringResource(R.string.cinema_jf_tab_api_key),
                    selected = activeTab == JellyfinAuthTab.ApiKey,
                    onClick = { activeTab = JellyfinAuthTab.ApiKey },
                )
            }

            TvGhostButton(
                text = stringResource(R.string.cinema_jf_change_server),
                onClick = onChangeServer,
            )
        }

        when (activeTab) {
            JellyfinAuthTab.QuickConnect ->
                QuickConnectTab(
                    serverUrl = server.url,
                    actions = actions,
                    onSwitchToPassword = { activeTab = JellyfinAuthTab.Password },
                    onSwitchToApiKey = { activeTab = JellyfinAuthTab.ApiKey },
                )
            JellyfinAuthTab.Password ->
                PasswordLoginTab(
                    serverUrl = server.url,
                    onLogin = actions.onLoginWithPassword,
                    onConnected = actions.onConnected,
                )
            JellyfinAuthTab.ApiKey ->
                ApiKeyLoginTab(
                    serverUrl = server.url,
                    onLogin = actions.onLoginWithApiKey,
                    onConnected = actions.onConnected,
                )
        }
    }
}

@Composable
private fun QuickConnectTab(
    serverUrl: String,
    actions: JellyfinConnectActions,
    onSwitchToPassword: () -> Unit,
    onSwitchToApiKey: () -> Unit,
) {
    val colors = CinemaTheme.colors
    var attempt by remember(serverUrl) { mutableIntStateOf(0) }
    var qcState by remember(serverUrl, attempt) { mutableStateOf<QuickConnectUiState>(QuickConnectUiState.Loading) }

    LaunchedEffect(serverUrl, attempt) {
        qcState = QuickConnectUiState.Loading
        when (val started = actions.onStartQuickConnect(serverUrl)) {
            is JellyfinResult.Error -> {
                qcState =
                    if (started.failure is JellyfinFailure.QuickConnectDisabled) {
                        QuickConnectUiState.Disabled
                    } else {
                        QuickConnectUiState.Failed(jellyfinFailureMessageRes(started.failure))
                    }
            }
            is JellyfinResult.Success -> {
                var current = started.value
                qcState = QuickConnectUiState.Ready(current)
                while (isActive) {
                    if (current.authenticated) {
                        when (val completed = actions.onCompleteQuickConnect(serverUrl, current.secret)) {
                            is JellyfinResult.Success -> {
                                actions.onConnected()
                                return@LaunchedEffect
                            }
                            is JellyfinResult.Error -> {
                                qcState = QuickConnectUiState.Failed(jellyfinFailureMessageRes(completed.failure))
                                return@LaunchedEffect
                            }
                        }
                    }
                    delay(QUICK_CONNECT_POLL_MS)
                    when (val polled = actions.onPollQuickConnect(serverUrl, current.secret)) {
                        is JellyfinResult.Success -> {
                            current = polled.value
                            qcState = QuickConnectUiState.Ready(current)
                        }
                        is JellyfinResult.Error -> {
                            val terminal =
                                polled.failure is JellyfinFailure.Unauthorized ||
                                    polled.failure == JellyfinFailure.Http(HttpURLConnection.HTTP_NOT_FOUND) ||
                                    polled.failure == JellyfinFailure.Http(HttpURLConnection.HTTP_GONE)
                            if (terminal) {
                                qcState = QuickConnectUiState.Failed(jellyfinFailureMessageRes(polled.failure))
                                return@LaunchedEffect
                            }
                        }
                    }
                }
            }
        }
    }

    TvPanel(
        elevated = false,
        modifier = Modifier.fillMaxWidth(),
    ) {
        when (val state = qcState) {
            QuickConnectUiState.Loading -> {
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
                        text = stringResource(R.string.cinema_jf_qc_waiting),
                        style = CinemaTheme.type.body,
                        color = colors.onSurface,
                    )
                }
            }
            QuickConnectUiState.Disabled -> {
                Text(
                    text = stringResource(R.string.cinema_jf_qc_disabled),
                    style = CinemaTheme.type.body,
                    color = colors.onSurfaceStrong,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md)) {
                    TvPrimaryButton(
                        text = stringResource(R.string.cinema_jf_tab_password),
                        onClick = onSwitchToPassword,
                    )
                    TvSecondaryButton(
                        text = stringResource(R.string.cinema_jf_tab_api_key),
                        onClick = onSwitchToApiKey,
                    )
                }
            }
            is QuickConnectUiState.Failed -> {
                Text(
                    text = stringResource(state.messageRes),
                    style = CinemaTheme.type.body,
                    color = colors.error,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md)) {
                    TvPrimaryButton(
                        text = stringResource(R.string.cinema_jf_qc_new_code),
                        onClick = { attempt++ },
                    )
                    TvSecondaryButton(
                        text = stringResource(R.string.cinema_jf_tab_password),
                        onClick = onSwitchToPassword,
                    )
                }
            }
            is QuickConnectUiState.Ready -> {
                val quickConnectUrl = "${serverUrl.trimEnd('/')}/web/#/quickconnect"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxxl),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
                    ) {
                        TvSectionEyebrow(text = stringResource(R.string.cinema_jf_qc_eyebrow))
                        SourcePinTiles(code = state.state.code)
                        Text(
                            text = stringResource(R.string.cinema_jf_qc_instructions),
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
                                text = stringResource(R.string.cinema_jf_qc_waiting),
                                style = CinemaTheme.type.detail,
                                color = colors.muted,
                            )
                            Spacer(modifier = Modifier.width(CinemaTheme.space.md))
                            TvSecondaryButton(
                                text = stringResource(R.string.cinema_jf_qc_new_code),
                                onClick = { attempt++ },
                            )
                        }
                    }

                    TvQrCodeCard(
                        url = quickConnectUrl,
                        caption = stringResource(R.string.cinema_jf_tab_quick_connect),
                    )
                }
            }
        }
    }
}

@Composable
private fun PasswordLoginTab(
    serverUrl: String,
    onLogin: suspend (String, String, String) -> JellyfinResult<JellyfinServerConfig>,
    onConnected: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val scope = rememberCoroutineScope()

    var username by remember(serverUrl) { mutableStateOf("") }
    var password by remember(serverUrl) { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }

    fun submit() {
        if (submitting || username.isBlank()) return
        submitting = true
        errorRes = null
        scope.launch {
            when (val res = onLogin(serverUrl, username.trim(), password)) {
                is JellyfinResult.Success -> {
                    submitting = false
                    onConnected()
                }
                is JellyfinResult.Error -> {
                    submitting = false
                    errorRes = jellyfinFailureMessageRes(res.failure)
                }
            }
        }
    }

    TvPanel(
        elevated = false,
        modifier = Modifier.widthIn(max = AUTH_FORM_MAX_WIDTH).fillMaxWidth(),
    ) {
        TvOutlinedField(
            value = username,
            onValueChange = {
                username = it
                errorRes = null
            },
            label = stringResource(R.string.cinema_jf_username_label),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            isError = errorRes != null,
        )

        TvOutlinedField(
            value = password,
            onValueChange = {
                password = it
                errorRes = null
            },
            label = stringResource(R.string.cinema_jf_password_label),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            isError = errorRes != null,
        )

        errorRes?.let { resId ->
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
                    if (submitting) {
                        stringResource(R.string.cinema_jf_signing_in)
                    } else {
                        stringResource(R.string.cinema_jf_sign_in)
                    },
                onClick = ::submit,
                enabled = !submitting && username.isNotBlank(),
            )
            if (submitting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(SOURCES_SPINNER_SIZE),
                    color = colors.primary,
                    strokeWidth = SOURCES_SPINNER_STROKE,
                )
            }
        }
    }
}

@Composable
private fun ApiKeyLoginTab(
    serverUrl: String,
    onLogin: suspend (String, String) -> JellyfinResult<JellyfinServerConfig>,
    onConnected: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val scope = rememberCoroutineScope()

    var apiKey by remember(serverUrl) { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }

    fun submit() {
        if (submitting || apiKey.isBlank()) return
        submitting = true
        errorRes = null
        scope.launch {
            when (val res = onLogin(serverUrl, apiKey.trim())) {
                is JellyfinResult.Success -> {
                    submitting = false
                    onConnected()
                }
                is JellyfinResult.Error -> {
                    submitting = false
                    errorRes = jellyfinFailureMessageRes(res.failure)
                }
            }
        }
    }

    TvPanel(
        elevated = false,
        modifier = Modifier.widthIn(max = AUTH_FORM_MAX_WIDTH).fillMaxWidth(),
    ) {
        TvOutlinedField(
            value = apiKey,
            onValueChange = {
                apiKey = it
                errorRes = null
            },
            label = stringResource(R.string.cinema_jf_api_key_label),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            isError = errorRes != null,
        )

        errorRes?.let { resId ->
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
                    if (submitting) {
                        stringResource(R.string.cinema_jf_signing_in)
                    } else {
                        stringResource(R.string.cinema_jf_sign_in)
                    },
                onClick = ::submit,
                enabled = !submitting && apiKey.isNotBlank(),
            )
            if (submitting) {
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
private fun jellyfinFailureMessageRes(failure: JellyfinFailure): Int =
    when (failure) {
        JellyfinFailure.InvalidUrl -> R.string.cinema_jf_error_invalid_url
        JellyfinFailure.LocalNetworkRequired -> R.string.cinema_jf_local_net_needed
        JellyfinFailure.Unauthorized -> R.string.cinema_jf_error_unauthorized
        JellyfinFailure.QuickConnectDisabled -> R.string.cinema_jf_qc_disabled
        JellyfinFailure.Timeout -> R.string.cinema_jf_error_timeout
        is JellyfinFailure.Unreachable,
        is JellyfinFailure.Http,
        JellyfinFailure.InvalidResponse,
        -> R.string.cinema_jf_error_unreachable
    }

private const val DISCOVERY_COL_WEIGHT = 1.1f
private const val MANUAL_COL_WEIGHT = 1.0f
private const val QUICK_CONNECT_POLL_MS = 3_000L
private val AUTH_FORM_MAX_WIDTH = 560.dp
