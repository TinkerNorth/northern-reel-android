// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.kit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.ui.common.qrModulesOf
import com.tinkernorth.trivia.ui.common.qrPlacementOf
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import kotlin.math.min

/**
 * Renders [url] as a crisp, scanner-verified QR code (`qrModulesOf`) inside a pure-white rounded
 * card with at least a 4-module quiet zone (`qrPlacementOf`) so any phone scans it reliably across
 * a dark living room. Pure black modules on pure white guarantee maximum 21:1 scanner contrast.
 */
@Composable
fun TvQrCodeCard(
    url: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    qrSize: Dp = DEFAULT_QR_SIZE,
) {
    val colors = CinemaTheme.colors
    val modules = remember(url) { qrModulesOf(url) }
    val qrCardShape = RoundedCornerShape(CinemaTheme.radii.card)

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
    ) {
        Box(
            modifier =
                Modifier
                    .clip(qrCardShape)
                    .background(colors.qrLight, qrCardShape)
                    .border(QR_FRAME_BORDER, colors.cardStroke, qrCardShape)
                    .padding(QR_FRAME_PADDING)
                    .semantics { contentDescription = caption ?: url },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(qrSize)) {
                val sidePx = min(size.width, size.height).toInt().coerceAtLeast(1)
                val placement = qrPlacementOf(sidePx, modules.size)
                val step = placement.modulePx.toFloat()
                val offset = placement.offsetPx.toFloat()
                val moduleSize = Size(step, step)

                drawRect(color = colors.qrLight)
                for (y in 0 until modules.size) {
                    val top = offset + y * step
                    for (x in 0 until modules.size) {
                        if (!modules.isDark(x, y)) continue
                        drawRect(
                            color = colors.qrDark,
                            topLeft = Offset(offset + x * step, top),
                            size = moduleSize,
                        )
                    }
                }
            }
        }

        if (!caption.isNullOrBlank()) {
            Text(
                text = caption,
                style = CinemaTheme.type.mono,
                color = colors.onSurface,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private val DEFAULT_QR_SIZE = 200.dp
private val QR_FRAME_PADDING = 8.dp
private val QR_FRAME_BORDER = 1.dp
