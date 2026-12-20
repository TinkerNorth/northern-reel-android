// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

import androidx.activity.compose.BackHandler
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
import com.tinkernorth.trivia.core.emby.DiscoveredEmbyServer
import com.tinkernorth.trivia.core.emby.EmbyFailure
import com.tinkernorth.trivia.core.emby.EmbyPublicServerInfo
import com.tinkernorth.trivia.core.emby.EmbyResult
import com.tinkernorth.trivia.core.emby.EmbyServerConfig
import com.tinkernorth.trivia.core.emby.EmbyUrlNormalizer
import com.tinkernorth.trivia.source.system.LOCAL_NETWORK_PERMISSION
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import com.tinkernorth.trivia.source.system.isLocalNetworkPermissionEnforced
import com.tinkernorth.trivia.ui.kit.TvCard
import com.tinkernorth.trivia.ui.kit.TvChoiceChip
import com.tinkernorth.trivia.ui.kit.TvGhostButton
import com.tinkernorth.trivia.ui.kit.TvHeaderBar
import com.tinkernorth.trivia.ui.kit.TvOutlinedField
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import kotlinx.coroutines.launch

private data class SelectedEmbyServer(
    val url: String,
    val name: String,
)

private data class EmbyPickerState(
    val discoveredServers: List<DiscoveredEmbyServer>,
    val discovering: Boolean,
    val needsLocalNetworkGrant: Boolean,
)

private data class EmbyPickerActions(
    val onRequestLocalNetwork: () -> Unit,
    val onDiscoverServers: () -> Unit,
    val onProbeServer: suspend (String) -> EmbyResult<EmbyPublicServerInfo>,
    val onServerSelected: (SelectedEmbyServer) -> Unit,
)

private enum class EmbyAuthTab {
    Password,
    ApiKey,
}

/**
 * 10-foot Emby setup pane: UDP LAN server discovery and manual URL probe, followed by Username &
 * Password or Emby API Key authentication.
 */
@Composable
internal fun EmbyConnectPane(
    discoveredServers: List<DiscoveredEmbyServer>,
    discovering: Boolean,
    actions: EmbyConnectActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var hasLocalNet by remember { mutableStateOf(hasLocalNetworkPermission(context)) }
    var selectedServer by remember { mutableStateOf<SelectedEmbyServer?>(null) }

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
        val activeServer = selectedServer
        if (activeServer == null) {
            TvHeaderBar(
                eyebrow = stringResource(R.string.sources_emby_eyebrow),
                eyebrowIconRes = R.drawable.ic_source_emby,
                title = stringResource(R.string.sources_emby_title),
                subtitle = stringResource(R.string.sources_emby_subtitle),
            )

            EmbyServerPickerStep(
                state =
                    EmbyPickerState(
                        discoveredServers = discoveredServers,
                        discovering = discovering,
                        needsLocalNetworkGrant = isLocalNetworkPermissionEnforced() && !hasLocalNet,
                    ),
                actions =
                    EmbyPickerActions(
                        onRequestLocalNetwork = { localNetLauncher.launch(LOCAL_NETWORK_PERMISSION) },
                        onDiscoverServers = actions.onDiscoverServers,
                        onProbeServer = actions.onProbeServer,
                        onServerSelected = { selectedServer = it },
                    ),
                modifier = Modifier.weight(1f),
            )
        } else {
            TvHeaderBar(
                eyebrow = stringResource(R.string.sources_emby_eyebrow),
                eyebrowIconRes = R.drawable.ic_source_emby,
                title = stringResource(R.string.sources_emby_auth_title, activeServer.name),
                subtitle = activeServer.url,
            )

            EmbySignInStep(
                server = activeServer,
                actions = actions,
                onChangeServer = { selectedServer = null },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun EmbyServerPickerStep(
    state: EmbyPickerState,
    actions: EmbyPickerActions,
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
            when (val res = EmbyUrlNormalizer.normalize(rawUrl)) {
                is EmbyResult.Success -> res.value
                is EmbyResult.Error -> {
                    errorRes = embyFailureMessageRes(res.failure)
                    return
                }
            }
        if (state.needsLocalNetworkGrant && EmbyUrlNormalizer.requiresLocalNetworkPermission(normalized)) {
            errorRes = R.string.sources_local_net_needed
            actions.onRequestLocalNetwork()
            return
        }
        probing = true
        errorRes = null
        scope.launch {
            when (val probe = actions.onProbeServer(normalized)) {
                is EmbyResult.Success -> {
                    val serverName = probe.value.serverName.trim()
                    val name = serverName.ifEmpty { fallbackName ?: normalized }
                    probing = false
                    actions.onServerSelected(SelectedEmbyServer(url = normalized, name = name))
                }
                is EmbyResult.Error -> {
                    probing = false
                    errorRes = embyFailureMessageRes(probe.failure)
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
    ) {
        if (state.needsLocalNetworkGrant) {
            SourceLocalNetworkBanner(onAllow = actions.onRequestLocalNetwork)
        }

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxl),
        ) {
            // Left column: UDP LAN discovered Emby servers.
            TvPanel(
                elevated = false,
                modifier = Modifier.weight(EMBY_DISCOVERY_COL_WEIGHT),
            ) {
                TvSectionEyebrow(text = stringResource(R.string.sources_found_eyebrow))

                if (state.discovering) {
                    Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm)) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = colors.primary,
                            trackColor = colors.surfaceDim,
                        )
                        Text(
                            text = stringResource(R.string.sources_emby_scanning),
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
                        text = stringResource(R.string.sources_emby_none_found),
                        style = CinemaTheme.type.body,
                        color = colors.muted,
                    )
                }

                Spacer(modifier = Modifier.height(CinemaTheme.space.xs))

                TvSecondaryButton(
                    text = stringResource(R.string.sources_scan_again),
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

            // Right column: manual Emby server URL.
            TvPanel(
                elevated = false,
                modifier = Modifier.weight(EMBY_MANUAL_COL_WEIGHT),
            ) {
                TvSectionEyebrow(text = stringResource(R.string.sources_emby_manual_eyebrow))

                TvOutlinedField(
                    value = manualInput,
                    onValueChange = {
                        manualInput = it
                        errorRes = null
                    },
                    label = stringResource(R.string.server_dialog_hint),
                    placeholder = stringResource(R.string.sources_emby_address_hint),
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
                        text = stringResource(R.string.sources_emby_continue),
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
private fun EmbySignInStep(
    server: SelectedEmbyServer,
    actions: EmbyConnectActions,
    onChangeServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var activeTab by remember(server.url) { mutableStateOf(EmbyAuthTab.Password) }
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
                    label = stringResource(R.string.sources_emby_tab_password),
                    selected = activeTab == EmbyAuthTab.Password,
                    onClick = { activeTab = EmbyAuthTab.Password },
                    modifier = Modifier.focusRequester(firstTabFocus),
                )
                TvChoiceChip(
                    label = stringResource(R.string.sources_emby_tab_api_key),
                    selected = activeTab == EmbyAuthTab.ApiKey,
                    onClick = { activeTab = EmbyAuthTab.ApiKey },
                )
            }

            TvGhostButton(
                text = stringResource(R.string.sources_emby_change_server),
                onClick = onChangeServer,
            )
        }

        when (activeTab) {
            EmbyAuthTab.Password ->
                EmbyPasswordLoginTab(
                    serverUrl = server.url,
                    onLogin = actions.onLoginWithPassword,
                    onConnected = actions.onConnected,
                )
            EmbyAuthTab.ApiKey ->
                EmbyApiKeyLoginTab(
                    serverUrl = server.url,
                    onLogin = actions.onLoginWithApiKey,
                    onConnected = actions.onConnected,
                )
        }
    }
}

@Composable
private fun EmbyPasswordLoginTab(
    serverUrl: String,
    onLogin: suspend (String, String, String) -> EmbyResult<EmbyServerConfig>,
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
                is EmbyResult.Success -> {
                    submitting = false
                    onConnected()
                }
                is EmbyResult.Error -> {
                    submitting = false
                    errorRes = embyFailureMessageRes(res.failure)
                }
            }
        }
    }

    TvPanel(
        elevated = false,
        modifier = Modifier.widthIn(max = EMBY_AUTH_FORM_MAX_WIDTH).fillMaxWidth(),
    ) {
        TvOutlinedField(
            value = username,
            onValueChange = {
                username = it
                errorRes = null
            },
            label = stringResource(R.string.sources_username_label),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            isError = errorRes != null,
        )

        TvOutlinedField(
            value = password,
            onValueChange = {
                password = it
                errorRes = null
            },
            label = stringResource(R.string.sources_password_label),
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
                    stringResource(
                        if (submitting) {
                            R.string.sources_emby_signing_in
                        } else {
                            R.string.sources_emby_sign_in
                        },
                    ),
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
private fun EmbyApiKeyLoginTab(
    serverUrl: String,
    onLogin: suspend (String, String) -> EmbyResult<EmbyServerConfig>,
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
                is EmbyResult.Success -> {
                    submitting = false
                    onConnected()
                }
                is EmbyResult.Error -> {
                    submitting = false
                    errorRes = embyFailureMessageRes(res.failure)
                }
            }
        }
    }

    TvPanel(
        elevated = false,
        modifier = Modifier.widthIn(max = EMBY_AUTH_FORM_MAX_WIDTH).fillMaxWidth(),
    ) {
        TvOutlinedField(
            value = apiKey,
            onValueChange = {
                apiKey = it
                errorRes = null
            },
            label = stringResource(R.string.sources_emby_api_key_label),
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
                    stringResource(
                        if (submitting) {
                            R.string.sources_emby_signing_in
                        } else {
                            R.string.sources_emby_sign_in
                        },
                    ),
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
private fun embyFailureMessageRes(failure: EmbyFailure): Int =
    when (failure) {
        EmbyFailure.InvalidUrl -> R.string.sources_emby_error_invalid_url
        EmbyFailure.LocalNetworkRequired -> R.string.sources_local_net_needed
        EmbyFailure.Unauthorized -> R.string.sources_emby_error_unauthorized
        EmbyFailure.Timeout -> R.string.sources_emby_error_timeout
        is EmbyFailure.Unreachable,
        is EmbyFailure.Http,
        EmbyFailure.InvalidResponse,
        -> R.string.sources_emby_error_unreachable
    }

private const val EMBY_DISCOVERY_COL_WEIGHT = 1.1f
private const val EMBY_MANUAL_COL_WEIGHT = 1.0f
private val EMBY_AUTH_FORM_MAX_WIDTH = 560.dp
