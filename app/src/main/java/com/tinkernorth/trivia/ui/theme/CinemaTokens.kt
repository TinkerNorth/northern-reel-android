// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Emphasized deceleration curve matching `res/interpolator/trivia_ease_emphasized.xml`
 * (`cubic-bezier(0.2, 0, 0, 1)`): crisp start with a calm, overshoot-free settle.
 */
val TriviaEmphasizedEasing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** Surface and scrim semantic colour group backed by `values/colors.xml`. */
@Immutable
data class SurfaceColors(
    val background: Color,
    val surface: Color,
    val surfaceDim: Color,
    val surfaceRaised: Color,
    val scrim: Color,
    val backdropScrim: Color,
)

/** Text and disabled content semantic colour group backed by `values/colors.xml`. */
@Immutable
data class ContentColors(
    val onBackground: Color,
    val onSurface: Color,
    val onSurfaceStrong: Color,
    val muted: Color,
    val disabled: Color,
    val disabledFill: Color,
)

/** Brand signal, focus and QR extreme semantic colour group backed by `values/colors.xml`. */
@Immutable
data class BrandColors(
    val primary: Color,
    val primaryDark: Color,
    val primaryFill: Color,
    val onPrimary: Color,
    val brandGlyph: Color,
    val iconContainerFill: Color,
    val focus: Color,
    val qrDark: Color,
    val qrLight: Color,
)

/** Structural stroke and outline semantic colour group backed by `values/colors.xml`. */
@Immutable
data class BorderColors(
    val cardStroke: Color,
    val outline: Color,
    val outlineStrong: Color,
    val outlineVariant: Color,
)

/** Status semantic colour group backed by `values/colors.xml`. */
@Immutable
data class StatusColors(
    val success: Color,
    val successFill: Color,
    val warning: Color,
    val warningFill: Color,
    val error: Color,
    val errorFill: Color,
)

/** TinkerNorth support red semantic colour group backed by `values/colors.xml`. */
@Immutable
data class SupportColors(
    val support: Color,
    val supportFill: Color,
    val supportText: Color,
    val onSupport: Color,
)

/**
 * Tier 2 semantic colour tokens for the unified Dish / Satellite / TinkerNorth dark design system.
 * Constructed strictly from XML semantic colour resources via [rememberTriviaColors] so Compose
 * and XML screens share one single source of truth with zero hardcoded hex literals.
 */
@Immutable
data class CinemaColors(
    val surfaces: SurfaceColors,
    val content: ContentColors,
    val brand: BrandColors,
    val borders: BorderColors,
    val status: StatusColors,
    val supportColors: SupportColors,
) {
    val background: Color get() = surfaces.background
    val surface: Color get() = surfaces.surface
    val surfaceDim: Color get() = surfaces.surfaceDim
    val surfaceRaised: Color get() = surfaces.surfaceRaised
    val scrim: Color get() = surfaces.scrim
    val backdropScrim: Color get() = surfaces.backdropScrim

    val onBackground: Color get() = content.onBackground
    val onSurface: Color get() = content.onSurface
    val onSurfaceStrong: Color get() = content.onSurfaceStrong
    val muted: Color get() = content.muted
    val disabled: Color get() = content.disabled
    val disabledFill: Color get() = content.disabledFill

    val primary: Color get() = brand.primary
    val primaryDark: Color get() = brand.primaryDark
    val primaryFill: Color get() = brand.primaryFill
    val onPrimary: Color get() = brand.onPrimary
    val brandGlyph: Color get() = brand.brandGlyph
    val iconContainerFill: Color get() = brand.iconContainerFill
    val focus: Color get() = brand.focus
    val qrDark: Color get() = brand.qrDark
    val qrLight: Color get() = brand.qrLight

    val cardStroke: Color get() = borders.cardStroke
    val outline: Color get() = borders.outline
    val outlineStrong: Color get() = borders.outlineStrong
    val outlineVariant: Color get() = borders.outlineVariant

    val success: Color get() = status.success
    val successFill: Color get() = status.successFill
    val warning: Color get() = status.warning
    val warningFill: Color get() = status.warningFill
    val error: Color get() = status.error
    val errorFill: Color get() = status.errorFill

    val support: Color get() = supportColors.support
    val supportFill: Color get() = supportColors.supportFill
    val supportText: Color get() = supportColors.supportText
    val onSupport: Color get() = supportColors.onSupport
}

/** Tier 2 spacing and exact 5% TV overscan safe-margin tokens (960x540dp canvas). */
@Immutable
data class CinemaSpacing(
    val safeHorizontal: Dp = 48.dp,
    val safeVertical: Dp = 27.dp,
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 20.dp,
    val xxl: Dp = 24.dp,
    val xxxl: Dp = 32.dp,
) {
    val section: Dp get() = 40.dp
}

/** Default 10-foot spacing scale. */
val DefaultCinemaSpacing = CinemaSpacing()

/** Tier 2 graduated Dish corner radius tokens. */
@Immutable
data class CinemaRadii(
    val chip: Dp = 4.dp,
    val control: Dp = 8.dp,
    val tile: Dp = 8.dp,
    val card: Dp = 10.dp,
    val poster: Dp = 10.dp,
    val panel: Dp = 12.dp,
    val pill: Dp = 999.dp,
)

/** Default graduated corner radii scale. */
val DefaultCinemaRadii = CinemaRadii()

/** Tier 2 D-pad focus geometry and calm emphasized-easing motion tokens. */
@Immutable
data class CinemaFocus(
    val ringWidth: Dp = 3.dp,
    val ringGap: Dp = 3.dp,
    val cardScale: Float = 1.03f,
    val posterScale: Float = 1.04f,
    val buttonScale: Float = 1.02f,
    val durationMs: Int = 150,
)

/** Default D-pad focus parameters. */
val DefaultCinemaFocus = CinemaFocus()
