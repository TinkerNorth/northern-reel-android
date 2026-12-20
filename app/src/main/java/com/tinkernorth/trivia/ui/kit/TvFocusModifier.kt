// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.kit

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.tinkernorth.trivia.ui.common.animationsDisabled
import com.tinkernorth.trivia.ui.theme.CinemaFocus
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import com.tinkernorth.trivia.ui.theme.TriviaEmphasizedEasing
import kotlinx.coroutines.launch

/**
 * Viewport scroll framing tuned for 10-foot D-pad rails and lists: keeps focused items cushioned
 * away from viewport edges so their focus lift and crisp outer focus ring are never clipped.
 */
val TvBringIntoViewSpec: BringIntoViewSpec =
    object : BringIntoViewSpec {
        override fun calculateScrollDistance(
            offset: Float,
            size: Float,
            containerSize: Float,
        ): Float {
            val leadingCushion = containerSize * VIEWPORT_CUSHION_FRACTION
            val trailingEdge = containerSize - leadingCushion
            val itemEnd = offset + size
            return when {
                offset < leadingCushion -> offset - leadingCushion
                itemEnd > trailingEdge -> itemEnd - trailingEdge
                else -> 0f
            }
        }
    }

/**
 * Applies the calm Dish / TinkerNorth TV D-pad focus treatment to a surface:
 * - Emphasized-easing scale lift (`150ms`, zero spring overshoot), snapping immediately when
 *   system animations are disabled (`animationsDisabled()`).
 * - Elevated z-index while focused so lifted surfaces paint above neighbouring items.
 * - Concentric `3dp` `colors.background` separator gap plus crisp `3dp` solid `colors.focus`
 *   outer ring with zero diffuse glow or halo blur.
 * - Expanded `BringIntoViewRequester` framing so scrollable containers never clip the ring.
 *
 * Passing `onClick = null` keeps the surface D-pad focusable without click semantics (for example,
 * unavailable items a remote must still reach to read).
 */
fun Modifier.tvFocusableSurface(
    shape: Shape,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    focusedScale: Float = DEFAULT_CARD_SCALE,
    interactionSource: MutableInteractionSource? = null,
    onFocusChanged: ((Boolean) -> Unit)? = null,
): Modifier =
    composed {
        val colors = CinemaTheme.colors
        val focusTokens = CinemaTheme.focus
        val context = LocalContext.current
        val density = LocalDensity.current
        val reduceMotion = remember(context) { context.animationsDisabled() }
        val resolvedInteraction = interactionSource ?: remember { MutableInteractionSource() }
        val bringIntoViewRequester = remember { BringIntoViewRequester() }
        val scope = rememberCoroutineScope()

        var isFocused by remember { mutableStateOf(false) }
        var itemSize by remember { mutableStateOf(IntSize.Zero) }

        val motionSpec = focusAnimationSpec(reduceMotion, focusTokens)
        val scale by animateFloatAsState(
            targetValue = if (isFocused) focusedScale else 1f,
            animationSpec = motionSpec,
            label = "tvFocusScale",
        )
        val focusProgress by animateFloatAsState(
            targetValue = if (isFocused) 1f else 0f,
            animationSpec = motionSpec,
            label = "tvFocusRing",
        )

        val ringStyle =
            FocusRingStyle(
                ringColor = colors.focus,
                gapColor = colors.background,
            )
        val bringIntoViewPadPx = with(density) { BRING_INTO_VIEW_PAD.toPx() }

        this
            .zIndex(if (isFocused) FOCUSED_Z_INDEX else 0f)
            .onSizeChanged { itemSize = it }
            .bringIntoViewRequester(bringIntoViewRequester)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }.tvFocusRingDraw(shape, focusTokens, ringStyle) { focusProgress }
            .onFocusChanged { state ->
                val focused = state.isFocused
                if (focused != isFocused) {
                    isFocused = focused
                    onFocusChanged?.invoke(focused)
                    if (focused && itemSize.width > 0 && itemSize.height > 0) {
                        scope.launch {
                            bringIntoViewRequester.bringIntoView(expandedFocusRect(itemSize, bringIntoViewPadPx))
                        }
                    }
                }
            }.tvInteraction(onClick, enabled, resolvedInteraction)
    }

private data class FocusRingStyle(
    val ringColor: Color,
    val gapColor: Color,
)

private fun focusAnimationSpec(
    reduceMotion: Boolean,
    focusTokens: CinemaFocus,
): AnimationSpec<Float> =
    if (reduceMotion) {
        snap()
    } else {
        tween(durationMillis = focusTokens.durationMs, easing = TriviaEmphasizedEasing)
    }

private fun Modifier.tvInteraction(
    onClick: (() -> Unit)?,
    enabled: Boolean,
    interactionSource: MutableInteractionSource,
): Modifier =
    if (onClick != null) {
        clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = onClick,
        )
    } else {
        focusable(
            enabled = enabled,
            interactionSource = interactionSource,
        )
    }

private fun expandedFocusRect(
    size: IntSize,
    padPx: Float,
): Rect =
    Rect(
        left = -padPx,
        top = -padPx,
        right = size.width + padPx,
        bottom = size.height + padPx,
    )

private fun Modifier.tvFocusRingDraw(
    shape: Shape,
    focusTokens: CinemaFocus,
    style: FocusRingStyle,
    progressProvider: () -> Float,
): Modifier =
    drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val metrics =
            FocusRingMetrics(
                ringWidthPx = focusTokens.ringWidth.toPx(),
                ringGapPx = focusTokens.ringGap.toPx(),
            )
        onDrawWithContent {
            drawFocusRing(outline, metrics, style, progressProvider())
        }
    }

private data class FocusRingMetrics(
    val ringWidthPx: Float,
    val ringGapPx: Float,
)

private fun ContentDrawScope.drawFocusRing(
    outline: Outline,
    metrics: FocusRingMetrics,
    style: FocusRingStyle,
    progress: Float,
) {
    drawContent()

    if (progress > FOCUS_DRAW_EPSILON) {
        drawConcentricFocusLayer(
            outline = outline,
            expandPx = metrics.ringGapPx / 2f,
            strokePx = metrics.ringGapPx,
            color = style.gapColor.copy(alpha = progress),
        )
        drawConcentricFocusLayer(
            outline = outline,
            expandPx = metrics.ringGapPx + metrics.ringWidthPx / 2f,
            strokePx = metrics.ringWidthPx,
            color = style.ringColor.copy(alpha = progress),
        )
    }
}

private fun DrawScope.drawConcentricFocusLayer(
    outline: Outline,
    expandPx: Float,
    strokePx: Float,
    color: Color,
) {
    when (outline) {
        is Outline.Rounded -> {
            val baseX = outline.roundRect.topLeftCornerRadius.x
            val baseY = outline.roundRect.topLeftCornerRadius.y
            drawRoundRect(
                color = color,
                topLeft = Offset(-expandPx, -expandPx),
                size = Size(size.width + expandPx * 2f, size.height + expandPx * 2f),
                cornerRadius = CornerRadius(baseX + expandPx, baseY + expandPx),
                style = Stroke(width = strokePx),
            )
        }
        is Outline.Rectangle -> {
            drawRect(
                color = color,
                topLeft = Offset(-expandPx, -expandPx),
                size = Size(size.width + expandPx * 2f, size.height + expandPx * 2f),
                style = Stroke(width = strokePx),
            )
        }
        is Outline.Generic -> {
            drawOutline(
                outline = outline,
                color = color,
                style = Stroke(width = strokePx),
            )
        }
    }
}

private const val DEFAULT_CARD_SCALE = 1.03f
private const val VIEWPORT_CUSHION_FRACTION = 0.12f
private const val FOCUSED_Z_INDEX = 1f
private const val FOCUS_DRAW_EPSILON = 0.005f
private val BRING_INTO_VIEW_PAD = 20.dp
