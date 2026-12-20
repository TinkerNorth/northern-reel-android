// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.kit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.ui.common.shortUrlOf
import com.tinkernorth.trivia.ui.theme.CinemaTheme

/**
 * Unified Compose TV QR link dialog: renders [url] as a crisp `200dp` black-on-white QR code
 * beside the title, optional eyebrow/body/hint copy, and action bar with initial D-pad focus
 * pinned to the Close button.
 */
@Composable
fun TvQrDialog(
    title: String,
    url: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    body: String? = null,
    hint: String? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val colors = CinemaTheme.colors
    val closeFocus = remember { FocusRequester() }
    val resolvedHint = hint ?: stringResource(R.string.qr_hint)

    LaunchedEffect(Unit) {
        runCatching { closeFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        TvPanel(
            elevated = true,
            modifier = modifier.widthIn(min = QR_DIALOG_MIN_WIDTH, max = QR_DIALOG_MAX_WIDTH),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxl),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                ) {
                    if (!eyebrow.isNullOrBlank()) {
                        TvSectionEyebrow(text = eyebrow)
                    }
                    Text(
                        text = title,
                        style = CinemaTheme.type.headline,
                        color = colors.onSurfaceStrong,
                    )
                    if (!body.isNullOrBlank()) {
                        Text(
                            text = body,
                            style = CinemaTheme.type.body,
                            color = colors.onSurface,
                        )
                    }
                    Text(
                        text = resolvedHint,
                        style = CinemaTheme.type.detail,
                        color = colors.muted,
                    )
                    Spacer(modifier = Modifier.height(CinemaTheme.space.sm))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!secondaryActionLabel.isNullOrBlank() && onSecondaryAction != null) {
                            TvSecondaryButton(
                                text = secondaryActionLabel,
                                onClick = onSecondaryAction,
                            )
                        }
                        TvPrimaryButton(
                            text = stringResource(R.string.action_close),
                            onClick = onDismiss,
                            modifier = Modifier.focusRequester(closeFocus),
                        )
                    }
                }

                TvQrCodeCard(
                    url = url,
                    caption = shortUrlOf(url),
                    qrSize = QR_DIALOG_CODE_SIZE,
                )
            }
        }
    }
}

private val QR_DIALOG_MIN_WIDTH = 560.dp
private val QR_DIALOG_MAX_WIDTH = 740.dp
private val QR_DIALOG_CODE_SIZE = 200.dp
