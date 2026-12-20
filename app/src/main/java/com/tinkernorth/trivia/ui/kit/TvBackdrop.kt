// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.kit

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.tinkernorth.trivia.ui.common.animationsDisabled
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import com.tinkernorth.trivia.ui.theme.TriviaEmphasizedEasing

/**
 * Full-bleed TV backdrop canvas.
 *
 * When [bitmap] is null, paints the flat solid `navy_900` (`colors.background`) ground with zero
 * ambient gradients or blobs. When movie fanart [bitmap] is supplied, crossfades smoothly beneath
 * a single clean directional dark readability scrim in `colors.background` so 10-foot copy stays
 * crisp over any still.
 */
@Composable
fun TvCinematicBackdrop(
    bitmap: ImageBitmap?,
    modifier: Modifier = Modifier,
    dimStrength: Float = DEFAULT_DIM_STRENGTH,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val reduceMotion = remember(context) { context.animationsDisabled() }
    val clampedDim = dimStrength.coerceIn(0f, 1f)
    val crossfadeMs = if (reduceMotion) 0 else BACKDROP_CROSSFADE_MS

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(colors.background),
    ) {
        Crossfade(
            targetState = bitmap,
            animationSpec = tween(durationMillis = crossfadeMs, easing = TriviaEmphasizedEasing),
            label = "tvBackdropCrossfade",
        ) { currentBitmap ->
            if (currentBitmap != null) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Image(
                        bitmap = currentBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val ground = colors.background

                        // Uniform floor scrim to keep bright daylight movie frames quiet.
                        drawRect(color = ground.copy(alpha = (clampedDim * FLOOR_DIM_FACTOR).coerceIn(0f, MAX_FLOOR_ALPHA)))

                        // Directional left-to-right hero scrim keeping editorial copy legible.
                        drawRect(
                            brush =
                                Brush.horizontalGradient(
                                    colorStops =
                                        arrayOf(
                                            0.0f to ground.copy(alpha = (clampedDim * LEFT_SCRIM_START).coerceIn(0f, MAX_SCRIM_ALPHA)),
                                            0.45f to ground.copy(alpha = (clampedDim * LEFT_SCRIM_MID).coerceIn(0f, MAX_SCRIM_ALPHA)),
                                            0.80f to ground.copy(alpha = (clampedDim * LEFT_SCRIM_OPEN).coerceIn(0f, MAX_SCRIM_ALPHA)),
                                            1.0f to ground.copy(alpha = (clampedDim * LEFT_SCRIM_END).coerceIn(0f, MAX_SCRIM_ALPHA)),
                                        ),
                                ),
                        )

                        // Bottom-to-top anchor scrim grounding rails and action controls.
                        drawRect(
                            brush =
                                Brush.verticalGradient(
                                    colorStops =
                                        arrayOf(
                                            0.0f to ground.copy(alpha = (clampedDim * TOP_SCRIM_ALPHA).coerceIn(0f, MAX_SCRIM_ALPHA)),
                                            0.55f to ground.copy(alpha = (clampedDim * MID_SCRIM_ALPHA).coerceIn(0f, MAX_SCRIM_ALPHA)),
                                            0.85f to ground.copy(alpha = (clampedDim * LOWER_SCRIM_ALPHA).coerceIn(0f, MAX_SCRIM_ALPHA)),
                                            1.0f to ground,
                                        ),
                                ),
                        )
                    }
                }
            }
        }
    }
}

private const val DEFAULT_DIM_STRENGTH = 0.72f
private const val BACKDROP_CROSSFADE_MS = 350
private const val FLOOR_DIM_FACTOR = 0.45f
private const val MAX_FLOOR_ALPHA = 0.85f
private const val MAX_SCRIM_ALPHA = 0.96f
private const val LEFT_SCRIM_START = 1.25f
private const val LEFT_SCRIM_MID = 0.88f
private const val LEFT_SCRIM_OPEN = 0.30f
private const val LEFT_SCRIM_END = 0.48f
private const val TOP_SCRIM_ALPHA = 0.24f
private const val MID_SCRIM_ALPHA = 0.38f
private const val LOWER_SCRIM_ALPHA = 1.12f
