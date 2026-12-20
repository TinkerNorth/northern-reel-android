// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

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
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.stremio.StremioConfig
import com.tinkernorth.trivia.core.stremio.StremioFailure
import com.tinkernorth.trivia.core.stremio.StremioResult
import com.tinkernorth.trivia.core.stremio.StremioUrlNormalizer
import com.tinkernorth.trivia.source.system.LOCAL_NETWORK_PERMISSION
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import com.tinkernorth.trivia.source.system.isLocalNetworkPermissionEnforced
import com.tinkernorth.trivia.ui.kit.TvHeaderBar
import com.tinkernorth.trivia.ui.kit.TvOutlinedField
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.TvStatusBadge
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import kotlinx.coroutines.launch

/**
 * 10-foot Stremio setup pane: one-click Cinemeta catalog activation plus live Stremio Android TV
 * (`com.stremio.one`) install badge on the left, and custom addon manifest entry on the right.
 */
@Composable
internal fun StremioConnectPane(
    initialConfig: StremioConfig?,
    stremioInstalled: Boolean,
    actions: StremioConnectActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cinemetaFocus = remember { FocusRequester() }

    var hasLocalNet by remember { mutableStateOf(hasLocalNetworkPermission(context)) }
    var showLocalNetBanner by remember { mutableStateOf(false) }

    var manifestUrl by remember(initialConfig) {
        mutableStateOf(
            initialConfig
                ?.addonManifestUrl
                ?.takeUnless { it == StremioConfig.DEFAULT_CINEMETA_MANIFEST_URL }
                .orEmpty(),
        )
    }
    var connectingAddon by remember { mutableStateOf(false) }
    var addonErrorRes by remember { mutableStateOf<Int?>(null) }

    val localNetLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            hasLocalNet = granted || hasLocalNetworkPermission(context)
            if (hasLocalNet) showLocalNetBanner = false
        }

    LaunchedEffect(Unit) {
        runCatching { cinemetaFocus.requestFocus() }
    }

    val needsLocalNetGrant = isLocalNetworkPermissionEnforced() && !hasLocalNet

    fun connectAddon() {
        if (connectingAddon || manifestUrl.isBlank()) return
        val normalized =
            when (val res = StremioUrlNormalizer.normalize(manifestUrl, localNetworkAllowed = true)) {
                is StremioResult.Success -> res.value.manifestUrl
                is StremioResult.Error -> {
                    addonErrorRes = stremioFailureMessageRes(res.failure)
                    return
                }
            }
        if (needsLocalNetGrant && StremioUrlNormalizer.requiresLocalNetworkPermission(normalized)) {
            showLocalNetBanner = true
            addonErrorRes = R.string.sources_local_net_needed
            localNetLauncher.launch(LOCAL_NETWORK_PERMISSION)
            return
        }
        connectingAddon = true
        addonErrorRes = null
        scope.launch {
            when (val result = actions.onConnectAddon(normalized)) {
                is StremioResult.Success -> {
                    connectingAddon = false
                    actions.onConnected()
                }
                is StremioResult.Error -> {
                    connectingAddon = false
                    addonErrorRes = stremioFailureMessageRes(result.failure)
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
            eyebrow = stringResource(R.string.sources_stremio_eyebrow),
            eyebrowIconRes = R.drawable.ic_source_stremio,
            title = stringResource(R.string.sources_stremio_title),
            subtitle = stringResource(R.string.sources_stremio_subtitle),
        )

        if (showLocalNetBanner && needsLocalNetGrant) {
            SourceLocalNetworkBanner(onAllow = { localNetLauncher.launch(LOCAL_NETWORK_PERMISSION) })
        }

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxl),
        ) {
            StremioCinemetaPanel(
                stremioInstalled = stremioInstalled,
                connectingAddon = connectingAddon,
                buttonFocus = cinemetaFocus,
                onConnectCinemeta = {
                    actions.onConnectCinemeta()
                    actions.onConnected()
                },
                modifier = Modifier.weight(STREMIO_CINEMETA_COL_WEIGHT),
            )

            StremioCustomAddonPanel(
                manifestUrl = manifestUrl,
                connecting = connectingAddon,
                errorRes = addonErrorRes,
                onManifestUrlChange = {
                    manifestUrl = it
                    addonErrorRes = null
                },
                onConnectAddon = ::connectAddon,
                modifier = Modifier.weight(STREMIO_CUSTOM_COL_WEIGHT),
            )
        }
    }
}

@Composable
private fun StremioCinemetaPanel(
    stremioInstalled: Boolean,
    connectingAddon: Boolean,
    buttonFocus: FocusRequester,
    onConnectCinemeta: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors

    TvPanel(elevated = false, modifier = modifier) {
        TvSectionEyebrow(text = stringResource(R.string.sources_stremio_cinemeta_eyebrow))

        TvStatusBadge(
            label =
                stringResource(
                    if (stremioInstalled) {
                        R.string.sources_stremio_installed_badge
                    } else {
                        R.string.sources_stremio_missing_badge
                    },
                ),
            color = if (stremioInstalled) colors.success else colors.warning,
            fillColor = if (stremioInstalled) colors.successFill else colors.warningFill,
        )

        Text(
            text =
                stringResource(
                    if (stremioInstalled) {
                        R.string.sources_stremio_cinemeta_hint_installed
                    } else {
                        R.string.sources_stremio_cinemeta_hint_missing
                    },
                ),
            style = CinemaTheme.type.body,
            color = colors.onSurface,
        )

        Spacer(modifier = Modifier.height(CinemaTheme.space.xs))

        TvPrimaryButton(
            text = stringResource(R.string.sources_stremio_connect_cinemeta),
            onClick = onConnectCinemeta,
            enabled = !connectingAddon,
            modifier = Modifier.focusRequester(buttonFocus),
        )
    }
}

@Composable
private fun StremioCustomAddonPanel(
    manifestUrl: String,
    connecting: Boolean,
    errorRes: Int?,
    onManifestUrlChange: (String) -> Unit,
    onConnectAddon: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors

    TvPanel(elevated = false, modifier = modifier) {
        TvSectionEyebrow(text = stringResource(R.string.sources_stremio_custom_eyebrow))

        Text(
            text = stringResource(R.string.sources_stremio_custom_hint),
            style = CinemaTheme.type.detail,
            color = colors.muted,
        )

        TvOutlinedField(
            value = manifestUrl,
            onValueChange = onManifestUrlChange,
            label = stringResource(R.string.sources_stremio_addon_label),
            placeholder = stringResource(R.string.sources_stremio_addon_hint),
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
            keyboardActions = KeyboardActions(onGo = { onConnectAddon() }),
            isError = errorRes != null,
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
            TvSecondaryButton(
                text =
                    stringResource(
                        if (connecting) {
                            R.string.sources_connecting
                        } else {
                            R.string.sources_stremio_connect_addon
                        },
                    ),
                onClick = onConnectAddon,
                enabled = !connecting && manifestUrl.isNotBlank(),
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
private fun stremioFailureMessageRes(failure: StremioFailure): Int =
    when (failure) {
        StremioFailure.InvalidUrl -> R.string.sources_stremio_error_invalid_url
        StremioFailure.LocalNetworkRequired -> R.string.sources_local_net_needed
        StremioFailure.NoMovieCatalogs -> R.string.sources_stremio_error_no_movies
        StremioFailure.Timeout -> R.string.sources_stremio_error_timeout
        is StremioFailure.Unreachable,
        is StremioFailure.Http,
        StremioFailure.InvalidResponse,
        -> R.string.sources_stremio_error_unreachable
    }

private const val STREMIO_CINEMETA_COL_WEIGHT = 1.0f
private const val STREMIO_CUSTOM_COL_WEIGHT = 1.05f
