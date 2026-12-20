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
 * The token files' own rules: the brand's type floor, the closed TextAppearance set and the two
 * colour tiers. Each is one edit away from breaking without a sound (a 12sp primitive, a text
 * appearance that inherits its font from Material, a semantic colour holding a raw hex), and
 * neither aapt2 nor lint has an opinion about any of them.
 */
class DesignTokenRulesTest {
    private val res = File(appModuleDir(), "src/main/res")

    private fun valuesFiles(): List<File> =
        res
            .listFiles()
            .orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values") }
            .flatMap { folder -> folder.listFiles().orEmpty().filter { it.extension == "xml" } }

    private fun read(name: String): String = File(res, "values/$name").readText()

    private fun primitiveColours(): Set<String> = declaredNames(read("colors_primitives.xml"), "color")

    // ── Sweep ───────────────────────────────────────────────────────────────

    @Test
    fun `the token files are found, so an empty sweep cannot pass by accident`() {
        assertTrue("no sp size was read", valuesFiles().sumOf { spSizes(it.readText()).size } > 0)
        assertTrue("no text appearance was read", textAppearances(read("text_appearance.xml")).size >= MIN_TEXT_APPEARANCES)
        assertTrue("no semantic colour was read", colourValues(read("colors.xml")).isNotEmpty())
        assertTrue("no primitive colour was read", "navy_900" in primitiveColours())
    }

    // ── Type floor ──────────────────────────────────────────────────────────

    @Test
    fun `the sp rule reads every sp value a values file can hold`() {
        assertEquals(listOf(12.0, 14.5), spSizes("""<dimen name="a">12sp</dimen> <item name="android:textSize">14.5sp</item>"""))
        assertEquals(emptyList<Double>(), spSizes("""<dimen name="a">12dp</dimen> <dimen name="b">@dimen/text_14</dimen>"""))
    }

    @Test
    fun `nothing is set under 14sp, because the smallest text still has to read from a sofa`() {
        val tooSmall =
            valuesFiles().flatMap { file ->
                spSizes(file.readText()).filter { it < MIN_TEXT_SP }.map { "${file.parentFile?.name}/${file.name}: ${it}sp" }
            }
        assertEquals(emptyList<String>(), tooSmall)
    }

    // ── Closed TextAppearance set ───────────────────────────────────────────

    @Test
    fun `the text appearance rule catches a role that inherits or leaves an attribute out`() {
        val primitives = setOf("nord4")
        val complete =
            """<style name="TextAppearance.Trivia.Ok" parent="">$SIZE_ITEM$COLOUR_ITEM$FONT_ITEM$STYLE_ITEM</style>"""
        val inherits =
            """<style name="TextAppearance.Trivia.Inherits" parent="TextAppearance.Material3.BodyLarge">""" +
                """$SIZE_ITEM$COLOUR_ITEM$FONT_ITEM$STYLE_ITEM</style>"""
        val noFont = """<style name="TextAppearance.Trivia.NoFont" parent="">$SIZE_ITEM$COLOUR_ITEM$STYLE_ITEM</style>"""
        val rawSize =
            """<style name="TextAppearance.Trivia.RawSize" parent="">$COLOUR_ITEM$FONT_ITEM$STYLE_ITEM""" +
                """<item name="android:textSize">@dimen/text_14</item></style>"""
        val primitiveColour =
            """<style name="TextAppearance.Trivia.Primitive" parent="">$SIZE_ITEM$FONT_ITEM$STYLE_ITEM""" +
                """<item name="android:textColor">@color/nord4</item></style>"""
        val styles = textAppearances("<resources>$complete$inherits$noFont$rawSize$primitiveColour</resources>")
        assertEquals(
            listOf("Inherits", "NoFont", "RawSize", "Primitive"),
            styles.filter { openRole(it, primitives) != null }.map { it.name.substringAfterLast('.') },
        )
    }

    @Test
    fun `every text appearance enumerates its own size, colour, font and style from the token tiers`() {
        val primitives = primitiveColours()
        val open = textAppearances(read("text_appearance.xml")).mapNotNull { openRole(it, primitives) }
        assertEquals(emptyList<String>(), open)
    }

    // ── Colour tiers ────────────────────────────────────────────────────────

    @Test
    fun `every semantic colour points at a primitive, never at a raw value or another role`() {
        val primitives = primitiveColours()
        val offenders =
            colourValues(read("colors.xml"))
                .filterNot { (_, value) -> value.removePrefix(COLOUR_REF).let { value.startsWith(COLOUR_REF) && it in primitives } }
                .map { (name, value) -> "$name = $value" }
        assertEquals(emptyList<String>(), offenders)
    }

    private data class TextAppearance(
        val name: String,
        val parent: String?,
        val items: Map<String, String>,
    )

    // Null when the role is closed; otherwise the reason it is not.
    private fun openRole(
        style: TextAppearance,
        primitives: Set<String>,
    ): String? {
        val size = style.items["android:textSize"].orEmpty()
        val colour = style.items["android:textColor"].orEmpty()
        val reasons =
            listOfNotNull(
                "inherits ${style.parent}".takeIf { style.parent != "" },
                "misses ${REQUIRED_ITEMS - style.items.keys}".takeIf { !style.items.keys.containsAll(REQUIRED_ITEMS) },
                "size $size is not a text role".takeUnless { TEXT_ROLE.matches(size) },
                "colour $colour is not a semantic colour".takeUnless {
                    colour.startsWith(COLOUR_REF) && colour.removePrefix(COLOUR_REF) !in primitives
                },
                "font ${style.items["android:fontFamily"]} is not a bundled font".takeUnless {
                    style.items["android:fontFamily"].orEmpty().startsWith(FONT_REF)
                },
            )
        return if (reasons.isEmpty()) null else "${style.name}: ${reasons.joinToString()}"
    }

    private fun textAppearances(xml: String): List<TextAppearance> =
        elementsOf(xml)
            .filter { it.tagName == "style" && it.getAttribute("name").startsWith(TEXT_APPEARANCE) }
            .map { style ->
                val items = elementsUnder(style).associate { it.getAttribute("name") to it.textContent.trim() }
                val parent = if (style.hasAttribute("parent")) style.getAttribute("parent") else null
                TextAppearance(style.getAttribute("name"), parent, items)
            }

    private fun colourValues(xml: String): List<Pair<String, String>> =
        elementsOf(xml)
            .filter { it.tagName == "color" }
            .map { it.getAttribute("name") to it.textContent.trim() }

    private companion object {
        const val MIN_TEXT_SP = 14.0
        const val MIN_TEXT_APPEARANCES = 6
        const val TEXT_APPEARANCE = "TextAppearance.Trivia."
        const val COLOUR_REF = "@color/"
        const val FONT_REF = "@font/"
        const val SIZE_ITEM = """<item name="android:textSize">@dimen/text_body</item>"""
        const val COLOUR_ITEM = """<item name="android:textColor">@color/colorMuted</item>"""
        const val FONT_ITEM = """<item name="android:fontFamily">@font/inter</item>"""
        const val STYLE_ITEM = """<item name="android:textStyle">normal</item>"""

        val REQUIRED_ITEMS = setOf("android:textSize", "android:textColor", "android:fontFamily", "android:textStyle")

        // Role-named text sizes (text_body), not the value-encoded primitives (text_14).
        val TEXT_ROLE = Regex("""@dimen/text_[a-z][a-z_]*""")
    }
}

private val SP_SIZE = Regex(""">\s*(-?\d+(?:\.\d+)?)sp\s*<""")

private fun spSizes(xml: String): List<Double> =
    SP_SIZE
        .findAll(xml)
        .map { it.groupValues[1].toDouble() }
        .toList()

private fun declaredNames(
    xml: String,
    tag: String,
): Set<String> =
    elementsOf(xml)
        .filter { it.tagName == tag }
        .map { it.getAttribute("name") }
        .toSet()

private fun elementsUnder(element: Element): List<Element> {
    val nodes = element.getElementsByTagName("item")
    return List(nodes.length) { nodes.item(it) as Element }
}

private fun elementsOf(xml: String): List<Element> {
    val factory =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(DISALLOW_DOCTYPE, true)
        }
    val document = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    val nodes = document.getElementsByTagName("*")
    return List(nodes.length) { nodes.item(it) as Element }
}

private const val DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl"
