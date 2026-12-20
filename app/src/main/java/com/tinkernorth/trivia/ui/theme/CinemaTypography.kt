// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.tinkernorth.trivia.R

/** Bundled Inter static font family for 10-foot headlines, titles, reading copy and buttons. */
val InterFamily =
    FontFamily(
        Font(R.font.inter_regular, FontWeight.Normal),
        Font(R.font.inter_medium, FontWeight.Medium),
        Font(R.font.inter_semibold, FontWeight.SemiBold),
        Font(R.font.inter_bold, FontWeight.Bold),
    )

/** Bundled Roboto Mono static font family for display numerals, eyebrows, chips and technical copy. */
val RobotoMonoFamily =
    FontFamily(
        Font(R.font.roboto_mono_regular, FontWeight.Normal),
        Font(R.font.roboto_mono_semibold, FontWeight.SemiBold),
        Font(R.font.roboto_mono_bold, FontWeight.Bold),
    )

/** Heading and display typography roles. */
@Immutable
data class HeadingTypography(
    val hero: TextStyle,
    val display: TextStyle,
    val headline: TextStyle,
    val title: TextStyle,
)

/** Reading, technical and control typography roles. */
@Immutable
data class BodyTypography(
    val body: TextStyle,
    val detail: TextStyle,
    val eyebrow: TextStyle,
    val mono: TextStyle,
    val button: TextStyle,
    val chip: TextStyle,
)

/**
 * Tier 2 semantic typography roles for a 10-foot television canvas. Every role observes a strict
 * 14sp floor (and 16sp body/detail minimum) so nothing becomes illegible from across a living room.
 */
@Immutable
data class CinemaTypography(
    val headings: HeadingTypography,
    val copy: BodyTypography,
) {
    val hero: TextStyle get() = headings.hero
    val display: TextStyle get() = headings.display
    val headline: TextStyle get() = headings.headline
    val title: TextStyle get() = headings.title

    val body: TextStyle get() = copy.body
    val detail: TextStyle get() = copy.detail
    val eyebrow: TextStyle get() = copy.eyebrow
    val mono: TextStyle get() = copy.mono
    val button: TextStyle get() = copy.button
    val chip: TextStyle get() = copy.chip
}

/** Default 10-foot Dish / Satellite / TinkerNorth typography scale. */
val DefaultCinemaTypography =
    CinemaTypography(
        headings =
            HeadingTypography(
                hero =
                    TextStyle(
                        fontFamily = InterFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 40.sp,
                        lineHeight = 46.sp,
                        letterSpacing = 0.sp,
                    ),
                display =
                    TextStyle(
                        fontFamily = RobotoMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 34.sp,
                        lineHeight = 40.sp,
                        letterSpacing = 0.sp,
                    ),
                headline =
                    TextStyle(
                        fontFamily = InterFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 28.sp,
                        lineHeight = 34.sp,
                        letterSpacing = 0.sp,
                    ),
                title =
                    TextStyle(
                        fontFamily = InterFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 20.sp,
                        lineHeight = 26.sp,
                    ),
            ),
        copy =
            BodyTypography(
                body =
                    TextStyle(
                        fontFamily = InterFamily,
                        fontWeight = FontWeight.Normal,
                        fontSize = 18.sp,
                        lineHeight = 24.sp,
                    ),
                detail =
                    TextStyle(
                        fontFamily = InterFamily,
                        fontWeight = FontWeight.Normal,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                    ),
                eyebrow =
                    TextStyle(
                        fontFamily = RobotoMonoFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        letterSpacing = 0.12.em,
                    ),
                mono =
                    TextStyle(
                        fontFamily = RobotoMonoFamily,
                        fontWeight = FontWeight.Normal,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontFeatureSettings = "tnum",
                    ),
                button =
                    TextStyle(
                        fontFamily = InterFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 18.sp,
                        lineHeight = 22.sp,
                    ),
                chip =
                    TextStyle(
                        fontFamily = RobotoMonoFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                    ),
            ),
    )

/**
 * Maps every Material 3 typography slot onto the 10-foot scale so no Material widget falls
 * back to 11sp or 12sp phone sizes.
 */
fun CinemaTypography.toMaterialTypography(): Typography =
    Typography(
        displayLarge = hero,
        displayMedium = display,
        displaySmall = headline,
        headlineLarge = display,
        headlineMedium = headline,
        headlineSmall = title,
        titleLarge = headline,
        titleMedium = title,
        titleSmall = button,
        bodyLarge = body,
        bodyMedium = detail,
        bodySmall = detail,
        labelLarge = button,
        labelMedium = chip,
        labelSmall = eyebrow,
    )
