// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.res

import com.tinkernorth.trivia.architecture.testing.appModuleDir
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure JVM architecture guard for Compose TV UI files: every Compose colour comes strictly from
 * the XML semantic tokens in `values/colors.xml` via `CinemaTheme.colors`, with zero hardcoded
 * colour literals, zero primitive colour references, zero ad-hoc screen alpha hacks, and zero
 * regressions to removed gold accents or ambient gradient canvases.
 */
class ComposeTokenRulesTest {
    private val uiRoot = File(appModuleDir(), "src/main/java/com/tinkernorth/trivia/ui")
    private val resValues = File(appModuleDir(), "src/main/res/values")

    private fun composeUiFiles(): List<File> {
        val dirFiles =
            COMPOSE_DIRECTORIES.flatMap { dir ->
                val folder = File(uiRoot, dir)
                if (folder.isDirectory) {
                    folder.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
                } else {
                    emptyList()
                }
            }
        val extraFiles =
            EXTRA_COMPOSE_FILES
                .map { File(uiRoot, it) }
                .filter { it.isFile }
        return (dirFiles + extraFiles).distinctBy { it.canonicalPath }.sortedBy { it.canonicalPath }
    }

    private fun screenComposeFiles(): List<File> {
        val dirFiles =
            SCREEN_DIRECTORIES.flatMap { dir ->
                val folder = File(uiRoot, dir)
                if (folder.isDirectory) {
                    folder.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
                } else {
                    emptyList()
                }
            }
        val extraFiles =
            EXTRA_COMPOSE_FILES
                .map { File(uiRoot, it) }
                .filter { it.isFile }
        return (dirFiles + extraFiles).distinctBy { it.canonicalPath }.sortedBy { it.canonicalPath }
    }

    private fun primitiveColorNames(): Set<String> {
        val xml = File(resValues, "colors_primitives.xml").readText()
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeature(DISALLOW_DOCTYPE, true)
            }
        val document = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        val nodes = document.getElementsByTagName("color")
        return List(nodes.length) { index -> (nodes.item(index) as Element).getAttribute("name") }.toSet()
    }

    // ── Sweep ───────────────────────────────────────────────────────────────

    @Test
    fun `the Compose UI sweep finds every expected package and primitive token`() {
        val allFiles = composeUiFiles()
        val screenFiles = screenComposeFiles()
        val names = allFiles.map { it.name }.toSet()
        assertTrue("Expected Compose UI files under ui/", allFiles.size >= MIN_COMPOSE_FILES)
        assertTrue("Expected screen Compose files under ui/", screenFiles.size >= MIN_SCREEN_FILES)
        assertTrue("Expected PreShowTransitionScreen.kt in sweep", "PreShowTransitionScreen.kt" in names)
        assertTrue("Expected PlayerCinemaHud.kt in sweep", "PlayerCinemaHud.kt" in names)
        assertTrue("Expected LocalMoviePlayerActivity.kt in sweep", "LocalMoviePlayerActivity.kt" in names)
        assertTrue("Expected WelcomeScreen.kt in sweep", "WelcomeScreen.kt" in names)
        assertTrue("Expected navy_900 primitive colour", "navy_900" in primitiveColorNames())
    }

    // ── Hardcoded colour literals ───────────────────────────────────────────

    @Test
    fun `the colour literal rule catches hex, RGB, wideColor and parseColor forms`() {
        val sample =
            """
            val a = Color(0xFF060818)
            val b = Color(red = 0.2f, green = 0.5f, blue = 0.9f)
            val c = wideColor(0.2f, 0.9f, 1.0f)
            val d = Color.parseColor("#FFFFFF")
            val ok = colors.background
            """.trimIndent()
        assertEquals(4, hardcodedColorLiterals(sample).size)
    }

    @Test
    fun `no Compose UI file contains hardcoded Color literals, wideColor or Color parseColor`() {
        val offenders =
            composeUiFiles().flatMap { file ->
                hardcodedColorLiterals(file.readText()).map { "${relativeUiPath(file)}: $it" }
            }
        assertEquals(
            "Compose UI colours must flow through values/colors.xml semantic tokens via CinemaTheme.colors",
            emptyList<String>(),
            offenders,
        )
    }

    // ── Screen alpha copy bans ──────────────────────────────────────────────

    @Test
    fun `the alpha copy rule catches ad-hoc alpha overrides on theme colours`() {
        val sample =
            """
            val bad = colors.surface.copy(alpha = 0.6f)
            val ok = state.copy(loading = false)
            """.trimIndent()
        assertEquals(1, alphaCopyUses(sample).size)
    }

    @Test
    fun `no Compose screen applies ad-hoc copy alpha overrides to theme colours`() {
        val offenders =
            screenComposeFiles().flatMap { file ->
                alphaCopyUses(file.readText()).map { "${relativeUiPath(file)}: $it" }
            }
        assertEquals(
            "Screens must use declared semantic alpha tokens rather than ad-hoc .copy(alpha = ...)",
            emptyList<String>(),
            offenders,
        )
    }

    // ── Primitive colour tier enforcement ───────────────────────────────────

    @Test
    fun `the primitive colour rule catches R color primitive refs and allows semantic tokens`() {
        val primitives = setOf("navy_900", "signal_cyan_500")
        val sample =
            """
            val bad = colorResource(R.color.navy_900)
            val ok = colorResource(R.color.colorBackground)
            """.trimIndent()
        assertEquals(listOf("R.color.navy_900"), primitiveColorRefs(sample, primitives))
    }

    @Test
    fun `no Compose UI file references primitive colours directly from colors_primitives`() {
        val primitives = primitiveColorNames()
        val offenders =
            composeUiFiles().flatMap { file ->
                primitiveColorRefs(file.readText(), primitives).map { "${relativeUiPath(file)}: $it" }
            }
        assertEquals(
            "Compose UI must reference semantic colours in colors.xml, never primitives in colors_primitives.xml",
            emptyList<String>(),
            offenders,
        )
    }

    // ── Legacy design regressions ───────────────────────────────────────────

    @Test
    fun `the legacy regression rule catches accentGold and AmbientCinemaCanvas`() {
        val sample = "val x = accentGold; AmbientCinemaCanvas()"
        assertEquals(listOf("accentGold", "AmbientCinemaCanvas"), legacyRegressions(sample))
    }

    @Test
    fun `no Compose UI file reintroduces accentGold or AmbientCinemaCanvas`() {
        val offenders =
            composeUiFiles().flatMap { file ->
                legacyRegressions(file.readText()).map { "${relativeUiPath(file)}: $it" }
            }
        assertEquals(emptyList<String>(), offenders)
    }

    private fun relativeUiPath(file: File): String = file.relativeTo(uiRoot).path

    private companion object {
        const val MIN_COMPOSE_FILES = 20
        const val MIN_SCREEN_FILES = 10
        const val DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl"

        val COMPOSE_DIRECTORIES =
            listOf(
                "theme",
                "kit",
                "welcome",
                "menu",
                "sources",
                "settings",
                "end",
            )

        val SCREEN_DIRECTORIES =
            listOf(
                "welcome",
                "menu",
                "sources",
                "settings",
                "end",
            )

        val EXTRA_COMPOSE_FILES =
            listOf(
                "packs/PackListActivity.kt",
                "player/PreShowTransitionScreen.kt",
                "player/PlayerCinemaHud.kt",
                "player/LocalMoviePlayerActivity.kt",
            )
    }
}

private val HARDCODED_COLOR_REGEX =
    Regex("""\bColor\s*\(\s*0x[0-9A-Fa-f_]+|\bColor\s*\(\s*red\s*=|\bwideColor\s*\(|\bColor\.parseColor\s*\(""")
private val ALPHA_COPY_REGEX = Regex("""\.copy\s*\(\s*alpha\s*=""")
private val R_COLOR_REF_REGEX = Regex("""\bR\.color\.([a-zA-Z0-9_]+)""")
private val LEGACY_REGRESSION_REGEX = Regex("""\b(?:accentGold|AmbientCinemaCanvas)\b""")

private fun hardcodedColorLiterals(source: String): List<String> = HARDCODED_COLOR_REGEX.findAll(source).map { it.value }.toList()

private fun alphaCopyUses(source: String): List<String> = ALPHA_COPY_REGEX.findAll(source).map { it.value }.toList()

private fun primitiveColorRefs(
    source: String,
    primitives: Set<String>,
): List<String> =
    R_COLOR_REF_REGEX
        .findAll(source)
        .filter { it.groupValues[1] in primitives }
        .map { it.value }
        .toList()

private fun legacyRegressions(source: String): List<String> = LEGACY_REGRESSION_REGEX.findAll(source).map { it.value }.toList()
