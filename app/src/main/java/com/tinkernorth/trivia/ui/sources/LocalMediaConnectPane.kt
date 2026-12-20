// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.localmedia.LocalMediaConfig
import com.tinkernorth.trivia.core.localmedia.WebDavFailure
import com.tinkernorth.trivia.core.localmedia.WebDavResult
import com.tinkernorth.trivia.core.localmedia.WebDavUrlNormalizer
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import com.tinkernorth.trivia.source.localmedia.DeviceVideoScanner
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

private data class WebDavFormState(
    val webDavUrl: String,
    val username: String,
    val password: String,
    val connecting: Boolean,
    @param:StringRes val errorRes: Int?,
)

private data class WebDavFormCallbacks(
    val onWebDavUrlChange: (String) -> Unit,
    val onUsernameChange: (String) -> Unit,
    val onPasswordChange: (String) -> Unit,
    val onConnectWebDav: () -> Unit,
)

/**
 * 10-foot Local, USB & WebDAV NAS setup pane: runtime storage permission + device/USB scan and
 * playback player chip selector on the left; WebDAV NAS folder URL and optional Basic Auth
 * credentials on the right.
 */
@Composable
internal fun LocalMediaConnectPane(
    initialConfig: LocalMediaConfig?,
    selectedPlayerTarget: LocalPlayerTarget,
    installedExternalPlayers: Set<LocalPlayerTarget>,
    actions: LocalMediaConnectActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanButtonFocus = remember { FocusRequester() }

    var hasLocalNet by remember { mutableStateOf(hasLocalNetworkPermission(context)) }
    var showLocalNetBanner by remember { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }

    var webDavUrl by remember(initialConfig) { mutableStateOf(initialConfig?.webDavUrl.orEmpty()) }
    var username by remember(initialConfig) { mutableStateOf(initialConfig?.webDavUsername.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var connectingWebDav by remember { mutableStateOf(false) }
    var webDavErrorRes by remember { mutableStateOf<Int?>(null) }

    val storagePermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted || DeviceVideoScanner.hasStoragePermission(context)) {
                permissionDenied = false
                actions.onEnableLocalDevice()
                actions.onConnected()
            } else {
                permissionDenied = true
            }
        }

    val localNetLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            hasLocalNet = granted || hasLocalNetworkPermission(context)
            if (hasLocalNet) showLocalNetBanner = false
        }

    LaunchedEffect(Unit) {
        runCatching { scanButtonFocus.requestFocus() }
    }

    val needsLocalNetGrant = isLocalNetworkPermissionEnforced() && !hasLocalNet

    fun scanDeviceAndUsb() {
        permissionDenied = false
        if (DeviceVideoScanner.hasStoragePermission(context)) {
            actions.onEnableLocalDevice()
            actions.onConnected()
        } else {
            storagePermissionLauncher.launch(requiredVideoStoragePermission())
        }
    }

    fun connectWebDav() {
        if (connectingWebDav || webDavUrl.isBlank()) return
        val normalized =
            when (val res = WebDavUrlNormalizer.normalize(webDavUrl)) {
                is WebDavResult.Success -> res.value
                is WebDavResult.Error -> {
                    webDavErrorRes = webDavFailureMessageRes(res.failure)
                    return
                }
            }
        if (needsLocalNetGrant && WebDavUrlNormalizer.requiresLocalNetworkPermission(normalized)) {
            showLocalNetBanner = true
            webDavErrorRes = R.string.sources_local_net_needed
            localNetLauncher.launch(LOCAL_NETWORK_PERMISSION)
            return
        }
        connectingWebDav = true
        webDavErrorRes = null
        scope.launch {
            when (val result = actions.onConnectWebDav(normalized, username.trim(), password)) {
                is WebDavResult.Success -> {
                    connectingWebDav = false
                    actions.onConnected()
                }
                is WebDavResult.Error -> {
                    connectingWebDav = false
                    webDavErrorRes = webDavFailureMessageRes(result.failure)
                }
            }
        }
    }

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
            eyebrow = stringResource(R.string.sources_local_eyebrow),
            eyebrowIconRes = R.drawable.ic_source_local,
            title = stringResource(R.string.sources_local_title),
            subtitle = stringResource(R.string.sources_local_subtitle),
        )

        if (showLocalNetBanner && needsLocalNetGrant) {
            SourceLocalNetworkBanner(onAllow = { localNetLauncher.launch(LOCAL_NETWORK_PERMISSION) })
        }

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxl),
        ) {
            LocalDevicePanel(
                permissionDenied = permissionDenied,
                selectedPlayerTarget = selectedPlayerTarget,
                installedExternalPlayers = installedExternalPlayers,
                scanButtonFocus = scanButtonFocus,
                onScanDeviceAndUsb = ::scanDeviceAndUsb,
                onSelectLocalPlayer = actions.onSelectLocalPlayer,
                modifier = Modifier.weight(LOCAL_DEVICE_COL_WEIGHT),
            )

            WebDavNasPanel(
                form =
                    WebDavFormState(
                        webDavUrl = webDavUrl,
                        username = username,
                        password = password,
                        connecting = connectingWebDav,
                        errorRes = webDavErrorRes,
                    ),
                callbacks =
                    WebDavFormCallbacks(
                        onWebDavUrlChange = {
                            webDavUrl = it
                            webDavErrorRes = null
                        },
                        onUsernameChange = {
                            username = it
                            webDavErrorRes = null
                        },
                        onPasswordChange = {
                            password = it
                            webDavErrorRes = null
                        },
                        onConnectWebDav = ::connectWebDav,
                    ),
                modifier = Modifier.weight(LOCAL_WEBDAV_COL_WEIGHT),
            )
        }
    }
}

@Composable
private fun LocalDevicePanel(
    permissionDenied: Boolean,
    selectedPlayerTarget: LocalPlayerTarget,
    installedExternalPlayers: Set<LocalPlayerTarget>,
    scanButtonFocus: FocusRequester,
    onScanDeviceAndUsb: () -> Unit,
    onSelectLocalPlayer: (LocalPlayerTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors

    TvPanel(elevated = false, modifier = modifier) {
        TvSectionEyebrow(text = stringResource(R.string.sources_local_device_eyebrow))

        Text(
            text = stringResource(R.string.sources_local_device_hint),
            style = CinemaTheme.type.detail,
            color = colors.onSurface,
        )

        Spacer(modifier = Modifier.height(CinemaTheme.space.xs))

        TvPrimaryButton(
            text = stringResource(R.string.sources_local_scan_cta),
            onClick = onScanDeviceAndUsb,
            modifier = Modifier.focusRequester(scanButtonFocus),
        )

        if (permissionDenied) {
            Text(
                text = stringResource(R.string.sources_local_permission_denied),
                style = CinemaTheme.type.detail,
                color = colors.error,
            )
        }

        Spacer(modifier = Modifier.height(CinemaTheme.space.xs))

        LocalPlayerSelectorRow(
            selectedTarget = selectedPlayerTarget,
            installedExternalPlayers = installedExternalPlayers,
            onSelectTarget = onSelectLocalPlayer,
        )
    }
}

@Composable
private fun WebDavNasPanel(
    form: WebDavFormState,
    callbacks: WebDavFormCallbacks,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors

    TvPanel(elevated = false, modifier = modifier) {
        TvSectionEyebrow(text = stringResource(R.string.sources_webdav_eyebrow))

        TvOutlinedField(
            value = form.webDavUrl,
            onValueChange = callbacks.onWebDavUrlChange,
            label = stringResource(R.string.sources_webdav_url_label),
            placeholder = stringResource(R.string.sources_webdav_url_hint),
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                ),
            isError = form.errorRes != null,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        ) {
            TvOutlinedField(
                value = form.username,
                onValueChange = callbacks.onUsernameChange,
                label = stringResource(R.string.sources_username_optional),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                isError = form.errorRes != null,
                modifier = Modifier.weight(1f),
            )
            TvOutlinedField(
                value = form.password,
                onValueChange = callbacks.onPasswordChange,
                label = stringResource(R.string.sources_password_optional),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions = KeyboardActions(onDone = { callbacks.onConnectWebDav() }),
                isError = form.errorRes != null,
                modifier = Modifier.weight(1f),
            )
        }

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
            TvSecondaryButton(
                text =
                    stringResource(
                        if (form.connecting) {
                            R.string.sources_connecting
                        } else {
                            R.string.sources_webdav_connect_cta
                        },
                    ),
                onClick = callbacks.onConnectWebDav,
                enabled = !form.connecting && form.webDavUrl.isNotBlank(),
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
private fun webDavFailureMessageRes(failure: WebDavFailure): Int =
    when (failure) {
        WebDavFailure.InvalidUrl -> R.string.sources_webdav_error_invalid_url
        WebDavFailure.LocalNetworkRequired -> R.string.sources_local_net_needed
        WebDavFailure.Unauthorized -> R.string.sources_webdav_error_unauthorized
        WebDavFailure.NotFound -> R.string.sources_webdav_error_not_found
        WebDavFailure.Timeout -> R.string.sources_webdav_error_timeout
        is WebDavFailure.Unreachable,
        is WebDavFailure.Http,
        WebDavFailure.InvalidResponse,
        -> R.string.sources_webdav_error_unreachable
    }

private fun requiredVideoStoragePermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_VIDEO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

private const val LOCAL_DEVICE_COL_WEIGHT = 1.05f
private const val LOCAL_WEBDAV_COL_WEIGHT = 1.0f
