// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.colorResource
import com.tinkernorth.trivia.R

/** CompositionLocal providing the active [CinemaColors]. */
val LocalCinemaColors =
    staticCompositionLocalOf<CinemaColors> {
        error("CinemaColors must be provided via CinemaTheme")
    }

/** CompositionLocal providing the active [CinemaTypography]. */
val LocalCinemaTypography = staticCompositionLocalOf { DefaultCinemaTypography }

/** CompositionLocal providing the active [CinemaSpacing]. */
val LocalCinemaSpacing = staticCompositionLocalOf { DefaultCinemaSpacing }

/** CompositionLocal providing the active [CinemaRadii]. */
val LocalCinemaRadii = staticCompositionLocalOf { DefaultCinemaRadii }

/** CompositionLocal providing the active [CinemaFocus]. */
val LocalCinemaFocus = staticCompositionLocalOf { DefaultCinemaFocus }

/** Ergonomic accessors for the active Dish / Satellite / TinkerNorth TV design system tokens. */
object CinemaTheme {
    val colors: CinemaColors
        @Composable
        @ReadOnlyComposable
        get() = LocalCinemaColors.current

    val type: CinemaTypography
        @Composable
        @ReadOnlyComposable
        get() = LocalCinemaTypography.current

    val space: CinemaSpacing
        @Composable
        @ReadOnlyComposable
        get() = LocalCinemaSpacing.current

    val radii: CinemaRadii
        @Composable
        @ReadOnlyComposable
        get() = LocalCinemaRadii.current

    val focus: CinemaFocus
        @Composable
        @ReadOnlyComposable
        get() = LocalCinemaFocus.current
}

/**
 * Resolves the complete [CinemaColors] token set strictly from `values/colors.xml` semantic
 * resources so Compose surfaces and XML screens (Splash, Donate, Licences) stay bit-identical.
 */
@Composable
fun rememberTriviaColors(): CinemaColors =
    CinemaColors(
        surfaces =
            SurfaceColors(
                background = colorResource(R.color.colorBackground),
                surface = colorResource(R.color.colorSurface),
                surfaceDim = colorResource(R.color.colorSurfaceDim),
                surfaceRaised = colorResource(R.color.colorSurfaceBright),
                scrim = colorResource(R.color.colorOverlayScrim),
                backdropScrim = colorResource(R.color.colorBackdropScrim),
            ),
        content =
            ContentColors(
                onBackground = colorResource(R.color.colorOnBackground),
                onSurface = colorResource(R.color.colorOnSurface),
                onSurfaceStrong = colorResource(R.color.colorOnSurfaceStrong),
                muted = colorResource(R.color.colorMuted),
                disabled = colorResource(R.color.colorDisabled),
                disabledFill = colorResource(R.color.colorDisabledFill),
            ),
        brand =
            BrandColors(
                primary = colorResource(R.color.colorPrimary),
                primaryDark = colorResource(R.color.colorPrimaryDark),
                primaryFill = colorResource(R.color.colorPrimaryFill),
                onPrimary = colorResource(R.color.colorOnPrimary),
                brandGlyph = colorResource(R.color.colorBrandGlyph),
                iconContainerFill = colorResource(R.color.colorIconContainerFill),
                focus = colorResource(R.color.colorFocus),
                qrDark = colorResource(R.color.colorQrDark),
                qrLight = colorResource(R.color.colorQrLight),
            ),
        borders =
            BorderColors(
                cardStroke = colorResource(R.color.colorCardStroke),
                outline = colorResource(R.color.colorOutline),
                outlineStrong = colorResource(R.color.colorOutlineStrong),
                outlineVariant = colorResource(R.color.colorOutlineVariant),
            ),
        status =
            StatusColors(
                success = colorResource(R.color.colorSuccess),
                successFill = colorResource(R.color.colorSuccessFill),
                warning = colorResource(R.color.colorWarning),
                warningFill = colorResource(R.color.colorWarningFill),
                error = colorResource(R.color.colorError),
                errorFill = colorResource(R.color.colorErrorFill),
            ),
        supportColors =
            SupportColors(
                support = colorResource(R.color.colorSupport),
                supportFill = colorResource(R.color.colorSupportFill),
                supportText = colorResource(R.color.colorSupportText),
                onSupport = colorResource(R.color.colorOnSupport),
            ),
    )

/**
 * Root theme for Trivia TV Compose surfaces. Pins every Material 3 colour, shape and typography
 * slot to the XML-backed Dish / Satellite / TinkerNorth dark tokens and provides [LocalCinemaColors],
 * [LocalCinemaTypography], [LocalCinemaSpacing], [LocalCinemaRadii] and [LocalCinemaFocus].
 */
@Composable
fun CinemaTheme(
    colors: CinemaColors = rememberTriviaColors(),
    typography: CinemaTypography = DefaultCinemaTypography,
    spacing: CinemaSpacing = DefaultCinemaSpacing,
    radii: CinemaRadii = DefaultCinemaRadii,
    focus: CinemaFocus = DefaultCinemaFocus,
    content: @Composable () -> Unit,
) {
    val colorScheme = rememberMaterialColorScheme(colors)
    val materialTypography = typography.toMaterialTypography()
    val shapes = radii.toMaterialShapes()

    CompositionLocalProvider(
        LocalCinemaColors provides colors,
        LocalCinemaTypography provides typography,
        LocalCinemaSpacing provides spacing,
        LocalCinemaRadii provides radii,
        LocalCinemaFocus provides focus,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = shapes,
            typography = materialTypography,
        ) {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                content()
            }
        }
    }
}

@Composable
private fun rememberMaterialColorScheme(colors: CinemaColors): ColorScheme =
    darkColorScheme(
        primary = colors.primary,
        onPrimary = colors.onPrimary,
        primaryContainer = colorResource(R.color.colorPrimaryContainer),
        onPrimaryContainer = colors.onSurfaceStrong,
        secondary = colors.primaryDark,
        onSecondary = colors.onPrimary,
        secondaryContainer = colors.surfaceDim,
        onSecondaryContainer = colors.onSurfaceStrong,
        tertiary = colors.warning,
        onTertiary = colors.onPrimary,
        tertiaryContainer = colorResource(R.color.colorTertiaryContainer),
        onTertiaryContainer = colors.onSurfaceStrong,
        background = colors.background,
        onBackground = colors.onBackground,
        surface = colors.surface,
        onSurface = colors.onSurface,
        surfaceVariant = colors.surfaceDim,
        onSurfaceVariant = colors.muted,
        surfaceDim = colors.surfaceDim,
        surfaceBright = colors.surfaceRaised,
        surfaceContainerLowest = colors.background,
        surfaceContainerLow = colorResource(R.color.colorSurfaceContainerLow),
        surfaceContainer = colors.surface,
        surfaceContainerHigh = colorResource(R.color.colorSurfaceContainerHigh),
        surfaceContainerHighest = colors.surfaceDim,
        outline = colors.outline,
        outlineVariant = colors.outlineVariant,
        error = colors.error,
        onError = colors.onPrimary,
        errorContainer = colorResource(R.color.colorErrorContainer),
        onErrorContainer = colors.onSurfaceStrong,
        scrim = colors.scrim,
        inverseSurface = colors.onSurfaceStrong,
        inverseOnSurface = colors.background,
        inversePrimary = colorResource(R.color.colorPrimaryInverse),
    )

private fun CinemaRadii.toMaterialShapes(): Shapes =
    Shapes(
        extraSmall = RoundedCornerShape(chip),
        small = RoundedCornerShape(control),
        medium = RoundedCornerShape(card),
        large = RoundedCornerShape(panel),
        extraLarge = RoundedCornerShape(panel),
    )
