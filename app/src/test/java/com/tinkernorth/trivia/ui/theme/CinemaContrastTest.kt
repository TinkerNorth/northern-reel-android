// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.em
import com.tinkernorth.trivia.architecture.testing.appModuleDir
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Automated WCAG 2.1 contrast and 10-foot legibility gate for the unified Dish / Satellite /
 * TinkerNorth dark design system. Parses the real single-source-of-truth hexes straight from
 * `values/colors_primitives.xml` and `values/colors.xml` as a pure JVM unit test.
 */
class CinemaContrastTest {
    private val resValues = File(appModuleDir(), "src/main/res/values")

    private val semanticColors: Map<String, Color> by lazy { loadSemanticColors(resValues) }

    private fun token(name: String): Color =
        checkNotNull(semanticColors[name]) { "Missing semantic colour token '$name' in values/colors.xml" }

    @Test
    fun `token files load real Dish semantic colours so an empty sweep cannot pass by accident`() {
        assertTrue("Expected semantic colours from values/colors.xml", semanticColors.size >= MIN_SEMANTIC_COLORS)
        assertEquals(0.0, relativeLuminance(Color.Black), DELTA)
        assertEquals(1.0, relativeLuminance(Color.White), DELTA)
        assertEquals(21.0, contrastRatio(Color.Black, Color.White), DELTA)
        assertEquals(1.0, contrastRatio(token("colorBackground"), token("colorBackground")), DELTA)
    }

    @Test
    fun `onSurface ink meets WCAG AA and AAA across background, surface and surfaceDim`() {
        val onSurface = token("colorOnSurface")
        val surfaces =
            listOf(
                "colorBackground" to token("colorBackground"),
                "colorSurface" to token("colorSurface"),
                "colorSurfaceDim" to token("colorSurfaceDim"),
            )

        for ((bgName, bg) in surfaces) {
            val ratio = contrastRatio(onSurface, bg)
            assertTrue(
                "colorOnSurface on $bgName contrast was ${"%.2f".format(ratio)}:1 (expected >= $AA_TEXT_RATIO:1)",
                ratio >= AA_TEXT_RATIO,
            )
            assertTrue(
                "colorOnSurface on $bgName contrast was ${"%.2f".format(ratio)}:1 (expected >= $AAA_TEXT_RATIO:1)",
                ratio >= AAA_TEXT_RATIO,
            )
        }
    }

    @Test
    fun `muted, primary, supportText and status inks meet WCAG AA 4_5 to 1 on background and surface`() {
        val textTokens =
            listOf(
                "colorMuted" to token("colorMuted"),
                "colorPrimary" to token("colorPrimary"),
                "colorSupportText" to token("colorSupportText"),
                "colorSuccess" to token("colorSuccess"),
                "colorWarning" to token("colorWarning"),
                "colorError" to token("colorError"),
            )
        val surfaces =
            listOf(
                "colorBackground" to token("colorBackground"),
                "colorSurface" to token("colorSurface"),
            )

        for ((fgName, fg) in textTokens) {
            for ((bgName, bg) in surfaces) {
                val ratio = contrastRatio(fg, bg)
                assertTrue(
                    "$fgName on $bgName contrast was ${"%.2f".format(ratio)}:1 (expected >= $AA_TEXT_RATIO:1)",
                    ratio >= AA_TEXT_RATIO,
                )
            }
        }
    }

    @Test
    fun `solid primary and support CTA fills meet WCAG AA and primary CTA exceeds 12 to 1`() {
        val onPrimaryOnDark = contrastRatio(token("colorOnPrimary"), token("colorPrimaryDark"))
        assertTrue(
            "colorOnPrimary on colorPrimaryDark was ${"%.2f".format(onPrimaryOnDark)}:1 (expected >= $AA_TEXT_RATIO:1)",
            onPrimaryOnDark >= AA_TEXT_RATIO,
        )

        val onPrimaryOnPrimary = contrastRatio(token("colorOnPrimary"), token("colorPrimary"))
        assertTrue(
            "colorOnPrimary on colorPrimary was ${"%.2f".format(onPrimaryOnPrimary)}:1 (expected >= $PRIMARY_CTA_RATIO:1)",
            onPrimaryOnPrimary >= PRIMARY_CTA_RATIO,
        )

        val onSupportOnFill = contrastRatio(token("colorOnSupport"), token("colorSupportFill"))
        assertTrue(
            "colorOnSupport on colorSupportFill was ${"%.2f".format(onSupportOnFill)}:1 (expected >= $AA_TEXT_RATIO:1)",
            onSupportOnFill >= AA_TEXT_RATIO,
        )
    }

    @Test
    fun `translucent status and primary fills preserve WCAG AA contrast over dark surfaces`() {
        val tintedPairs =
            listOf(
                Triple("colorPrimary over colorPrimaryFill", token("colorPrimary"), token("colorPrimaryFill")),
                Triple("colorOnSurface over colorPrimaryFill", token("colorOnSurface"), token("colorPrimaryFill")),
                Triple("colorSuccess over colorSuccessFill", token("colorSuccess"), token("colorSuccessFill")),
                Triple("colorWarning over colorWarningFill", token("colorWarning"), token("colorWarningFill")),
                Triple("colorError over colorErrorFill", token("colorError"), token("colorErrorFill")),
            )
        val surfaces =
            listOf(
                "colorBackground" to token("colorBackground"),
                "colorSurface" to token("colorSurface"),
            )

        for ((label, fg, tint) in tintedPairs) {
            for ((bgName, surface) in surfaces) {
                val composited = tint.compositeOver(surface)
                val ratio = contrastRatio(fg, composited)
                assertTrue(
                    "$label on $bgName was ${"%.2f".format(ratio)}:1 (expected >= $AA_TEXT_RATIO:1)",
                    ratio >= AA_TEXT_RATIO,
                )
            }
        }
    }

    @Test
    fun `focus ring meets WCAG UI contrast and QR extremes hit 21 to 1`() {
        val focus = token("colorFocus")
        val surfaces =
            listOf(
                "colorBackground" to token("colorBackground"),
                "colorSurface" to token("colorSurface"),
            )

        for ((bgName, bg) in surfaces) {
            val ratio = contrastRatio(focus, bg)
            assertTrue(
                "colorFocus on $bgName contrast was ${"%.2f".format(ratio)}:1 (expected >= $AA_UI_RATIO:1)",
                ratio >= AA_UI_RATIO,
            )
        }

        assertEquals(21.0, contrastRatio(token("colorQrDark"), token("colorQrLight")), DELTA)
    }

    @Test
    fun `every Cinema and Material typography role respects the 14sp ten-foot floor and Dish eyebrow tracking`() {
        val cinemaRoles =
            listOf(
                "hero" to DefaultCinemaTypography.hero,
                "display" to DefaultCinemaTypography.display,
                "headline" to DefaultCinemaTypography.headline,
                "title" to DefaultCinemaTypography.title,
                "body" to DefaultCinemaTypography.body,
                "detail" to DefaultCinemaTypography.detail,
                "eyebrow" to DefaultCinemaTypography.eyebrow,
                "mono" to DefaultCinemaTypography.mono,
                "button" to DefaultCinemaTypography.button,
                "chip" to DefaultCinemaTypography.chip,
            )

        for ((name, style) in cinemaRoles) {
            assertTrue(
                "CinemaTypography.$name fontSize ${style.fontSize.value}sp is below ${MIN_TV_FONT_SP}sp",
                style.fontSize.value >= MIN_TV_FONT_SP,
            )
            assertTrue(
                "CinemaTypography.$name lineHeight ${style.lineHeight.value}sp < fontSize ${style.fontSize.value}sp",
                style.lineHeight.value >= style.fontSize.value,
            )
        }

        assertEquals(RobotoMonoFamily, DefaultCinemaTypography.eyebrow.fontFamily)
        assertEquals(0.12.em, DefaultCinemaTypography.eyebrow.letterSpacing)

        val material = DefaultCinemaTypography.toMaterialTypography()
        val materialRoles =
            listOf(
                material.displayLarge,
                material.displayMedium,
                material.displaySmall,
                material.headlineLarge,
                material.headlineMedium,
                material.headlineSmall,
                material.titleLarge,
                material.titleMedium,
                material.titleSmall,
                material.bodyLarge,
                material.bodyMedium,
                material.bodySmall,
                material.labelLarge,
                material.labelMedium,
                material.labelSmall,
            )
        for (style in materialRoles) {
            assertTrue(
                "Material Typography slot fontSize ${style.fontSize.value}sp is below ${MIN_TV_FONT_SP}sp",
                style.fontSize.value >= MIN_TV_FONT_SP,
            )
        }
    }

    private companion object {
        const val MIN_SEMANTIC_COLORS = 30
        const val DELTA = 0.0001
        const val AA_TEXT_RATIO = 4.5
        const val AAA_TEXT_RATIO = 7.0
        const val PRIMARY_CTA_RATIO = 12.0
        const val AA_UI_RATIO = 3.0
        const val MIN_TV_FONT_SP = 14f
    }
}

private fun loadSemanticColors(valuesDir: File): Map<String, Color> {
    val primitives =
        colorEntriesOf(File(valuesDir, "colors_primitives.xml").readText())
            .associate { (name, hex) -> name to parseArgbColor(hex) }
    val semanticRefs = colorEntriesOf(File(valuesDir, "colors.xml").readText())
    return semanticRefs.associate { (name, value) ->
        val primitiveName = value.removePrefix(COLOR_REF_PREFIX)
        check(value.startsWith(COLOR_REF_PREFIX) && primitiveName in primitives) {
            "Semantic colour '$name' ('$value') must reference a primitive in colors_primitives.xml"
        }
        name to primitives.getValue(primitiveName)
    }
}

private fun colorEntriesOf(xml: String): List<Pair<String, String>> {
    val factory =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(DISALLOW_DOCTYPE, true)
        }
    val document = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    val nodes = document.getElementsByTagName("color")
    return List(nodes.length) { index ->
        val element = nodes.item(index) as Element
        element.getAttribute("name") to element.textContent.trim()
    }
}

private fun parseArgbColor(hex: String): Color {
    val clean = hex.removePrefix("#")
    val argb =
        when (clean.length) {
            6 -> 0xFF000000L or clean.toLong(16)
            8 -> clean.toLong(16)
            else -> error("Unsupported colour hex literal: $hex")
        }
    return Color(argb)
}

private fun contrastRatio(
    first: Color,
    second: Color,
): Double {
    val lumA = relativeLuminance(first)
    val lumB = relativeLuminance(second)
    return (max(lumA, lumB) + WCAG_FLARE) / (min(lumA, lumB) + WCAG_FLARE)
}

private fun relativeLuminance(color: Color): Double {
    val srgb = color.convert(ColorSpaces.Srgb)
    return RED_WEIGHT * linearChannel(srgb.red.toDouble()) +
        GREEN_WEIGHT * linearChannel(srgb.green.toDouble()) +
        BLUE_WEIGHT * linearChannel(srgb.blue.toDouble())
}

private fun linearChannel(value: Double): Double =
    if (value <= LINEAR_KNEE) {
        value / LINEAR_SLOPE
    } else {
        ((value + GAMMA_OFFSET) / (1.0 + GAMMA_OFFSET)).pow(GAMMA)
    }

private const val COLOR_REF_PREFIX = "@color/"
private const val DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl"
private const val RED_WEIGHT = 0.2126
private const val GREEN_WEIGHT = 0.7152
private const val BLUE_WEIGHT = 0.0722
private const val LINEAR_KNEE = 0.04045
private const val LINEAR_SLOPE = 12.92
private const val GAMMA_OFFSET = 0.055
private const val GAMMA = 2.4
private const val WCAG_FLARE = 0.05
