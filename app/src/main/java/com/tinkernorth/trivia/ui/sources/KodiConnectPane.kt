// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.kodi.KodiFailure
import com.tinkernorth.trivia.core.kodi.KodiResult
import com.tinkernorth.trivia.core.kodi.KodiServerConfig
import com.tinkernorth.trivia.core.kodi.KodiUrlNormalizer
import com.tinkernorth.trivia.source.system.LOCAL_NETWORK_PERMISSION
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import com.tinkernorth.trivia.source.system.isLocalNetworkPermissionEnforced
import com.tinkernorth.trivia.ui.kit.TvHeaderBar
import com.tinkernorth.trivia.ui.kit.TvOutlinedField
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import kotlinx.coroutines.launch

/**
 * 10-foot Kodi JSON-RPC setup pane: one-click local TV connection (`http://127.0.0.1:8080`) with
 * an inline HTTP-control setup tip on the left, and custom LAN / HTPC address plus optional
 * Basic Auth credentials on the right.
 */
@Composable
internal fun KodiConnectPane(
    initialConfig: KodiServerConfig?,
    actions: KodiConnectActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val localButtonFocus = remember { FocusRequester() }

    var hasLocalNet by remember { mutableStateOf(hasLocalNetworkPermission(context)) }
    var showLocalNetBanner by remember { mutableStateOf(false) }
    var prefilledRemoteUrl by remember(initialConfig) {
        mutableStateOf(
            initialConfig
                ?.serverUrl
                ?.takeUnless { it == KodiUrlNormalizer.DEFAULT_LOCAL_URL }
                .orEmpty(),
        )
    }

    val localNetLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            hasLocalNet = granted || hasLocalNetworkPermission(context)
            if (hasLocalNet) showLocalNetBanner = false
        }

    LaunchedEffect(Unit) {
        runCatching { localButtonFocus.requestFocus() }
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
            eyebrow = stringResource(R.string.sources_kodi_eyebrow),
            eyebrowIconRes = R.drawable.ic_source_kodi,
            title = stringResource(R.string.sources_kodi_title),
            subtitle = stringResource(R.string.sources_kodi_subtitle),
        )

        if (showLocalNetBanner && needsLocalNetGrant) {
            SourceLocalNetworkBanner(onAllow = { localNetLauncher.launch(LOCAL_NETWORK_PERMISSION) })
        }

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxl),
        ) {
            KodiLocalPanel(
                buttonFocus = localButtonFocus,
                onConnectLocal = actions.onConnectLocal,
                onUnauthorized = {
                    if (prefilledRemoteUrl.isBlank()) {
                        prefilledRemoteUrl = KodiUrlNormalizer.DEFAULT_LOCAL_URL
                    }
                },
                onConnected = actions.onConnected,
                modifier = Modifier.weight(KODI_LOCAL_COL_WEIGHT),
            )

            KodiRemotePanel(
                initialUrl = prefilledRemoteUrl,
                initialUsername = initialConfig?.username.orEmpty(),
                needsLocalNetworkGrant = needsLocalNetGrant,
                onRequestLocalNetwork = {
                    showLocalNetBanner = true
                    localNetLauncher.launch(LOCAL_NETWORK_PERMISSION)
                },
                onConnectRemote = actions.onConnectRemote,
                onConnected = actions.onConnected,
                modifier = Modifier.weight(KODI_REMOTE_COL_WEIGHT),
            )
        }
    }
}

@Composable
private fun KodiLocalPanel(
    buttonFocus: FocusRequester,
    onConnectLocal: suspend () -> KodiResult<KodiServerConfig>,
    onUnauthorized: () -> Unit,
    onConnected: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val scope = rememberCoroutineScope()
    val tipShape = RoundedCornerShape(CinemaTheme.radii.control)

    var connecting by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }

    fun submitLocal() {
        if (connecting) return
        connecting = true
        errorRes = null
        scope.launch {
            when (val result = onConnectLocal()) {
                is KodiResult.Success -> {
                    connecting = false
                    onConnected()
                }
                is KodiResult.Error -> {
                    connecting = false
                    errorRes = kodiFailureMessageRes(result.failure)
                    if (result.failure == KodiFailure.Unauthorized) {
                        onUnauthorized()
                    }
                }
            }
        }
    }

    TvPanel(elevated = false, modifier = modifier) {
        TvSectionEyebrow(text = stringResource(R.string.sources_kodi_local_eyebrow))

        Text(
            text = stringResource(R.string.sources_kodi_local_url),
            style = CinemaTheme.type.mono,
            color = colors.primary,
        )

        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(tipShape)
                    .background(colors.surfaceDim, tipShape)
                    .border(KODI_TIP_BORDER, colors.cardStroke, tipShape)
                    .padding(horizontal = CinemaTheme.space.lg, vertical = CinemaTheme.space.md),
        ) {
            Text(
                text = stringResource(R.string.sources_kodi_local_tip),
                style = CinemaTheme.type.detail,
                color = colors.onSurface,
            )
        }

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
                text =
                    stringResource(
                        if (connecting) {
                            R.string.sources_connecting
                        } else {
                            R.string.sources_kodi_connect_local
                        },
                    ),
                onClick = ::submitLocal,
                enabled = !connecting,
                modifier = Modifier.focusRequester(buttonFocus),
            )
            if (connecting) {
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
private fun KodiRemotePanel(
    initialUrl: String,
    initialUsername: String,
    needsLocalNetworkGrant: Boolean,
    onRequestLocalNetwork: () -> Unit,
    onConnectRemote: suspend (String, String, String) -> KodiResult<KodiServerConfig>,
    onConnected: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val scope = rememberCoroutineScope()

    var remoteUrl by remember(initialUrl) { mutableStateOf(initialUrl) }
    var username by remember(initialUsername) { mutableStateOf(initialUsername) }
    var password by remember { mutableStateOf("") }
    var connecting by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }

    fun submitRemote() {
        if (connecting || remoteUrl.isBlank()) return
        val normalized =
            when (val res = KodiUrlNormalizer.normalize(remoteUrl)) {
                is KodiResult.Success -> res.value
                is KodiResult.Error -> {
                    errorRes = kodiFailureMessageRes(res.failure)
                    return
                }
            }
        if (needsLocalNetworkGrant && KodiUrlNormalizer.requiresLocalNetworkPermission(normalized)) {
            errorRes = R.string.sources_local_net_needed
            onRequestLocalNetwork()
            return
        }
        connecting = true
        errorRes = null
        scope.launch {
            when (val result = onConnectRemote(normalized, username.trim(), password)) {
                is KodiResult.Success -> {
                    connecting = false
                    onConnected()
                }
                is KodiResult.Error -> {
                    connecting = false
                    errorRes = kodiFailureMessageRes(result.failure)
                }
            }
        }
    }

    TvPanel(elevated = false, modifier = modifier) {
        TvSectionEyebrow(text = stringResource(R.string.sources_kodi_remote_eyebrow))

        TvOutlinedField(
            value = remoteUrl,
            onValueChange = {
                remoteUrl = it
                errorRes = null
            },
            label = stringResource(R.string.sources_kodi_address_label),
            placeholder = stringResource(R.string.sources_kodi_url_hint),
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                ),
            isError = errorRes != null,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        ) {
            TvOutlinedField(
                value = username,
                onValueChange = {
                    username = it
                    errorRes = null
                },
                label = stringResource(R.string.sources_username_optional),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                isError = errorRes != null,
                modifier = Modifier.weight(1f),
            )
            TvOutlinedField(
                value = password,
                onValueChange = {
                    password = it
                    errorRes = null
                },
                label = stringResource(R.string.sources_password_optional),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions = KeyboardActions(onDone = { submitRemote() }),
                isError = errorRes != null,
                modifier = Modifier.weight(1f),
            )
        }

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
            TvSecondaryButton(
                text =
                    stringResource(
                        if (connecting) {
                            R.string.sources_connecting
                        } else {
                            R.string.sources_kodi_connect_remote
                        },
                    ),
                onClick = ::submitRemote,
                enabled = !connecting && remoteUrl.isNotBlank(),
            )
            if (connecting) {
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
private fun kodiFailureMessageRes(failure: KodiFailure): Int =
    when (failure) {
        KodiFailure.InvalidUrl -> R.string.sources_kodi_error_invalid_url
        KodiFailure.LocalNetworkRequired -> R.string.sources_local_net_needed
        KodiFailure.Unauthorized -> R.string.sources_kodi_error_unauthorized
        KodiFailure.Timeout -> R.string.sources_kodi_error_timeout
        is KodiFailure.Unreachable,
        is KodiFailure.Http,
        is KodiFailure.RpcError,
        KodiFailure.InvalidResponse,
        -> R.string.sources_kodi_error_unreachable
    }

private const val KODI_LOCAL_COL_WEIGHT = 1.0f
private const val KODI_REMOTE_COL_WEIGHT = 1.08f
private val KODI_TIP_BORDER = 1.dp
