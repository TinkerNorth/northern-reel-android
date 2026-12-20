// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.common

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import com.tinkernorth.trivia.architecture.testing.appModuleDir
import com.tinkernorth.trivia.core.content.APP_JSON
import com.tinkernorth.trivia.ui.licenses.LicenseManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

// Every web address the app can show as a QR code is drawn the way QrCodeView draws it, then read back
// with a scanner's decoder, so a code that a phone could not read fails here rather than on a sofa.
class QrCodeTest {
    @Test
    fun `the web addresses are found, so an empty sweep cannot pass by accident`() {
        val addresses = webAddresses()

        assertTrue(addresses.toString(), PRIVACY in addresses)
        assertTrue(addresses.toString(), SOURCE in addresses)
        assertTrue(addresses.toString(), "https://www.apache.org/licenses/LICENSE-2.0.txt" in addresses)
        SUPPORT_PAGES.forEach { assertTrue(addresses.toString(), it in addresses) }
    }

    @Test
    fun `Google Play's page for this app's monthly plan reads back from its QR code`() {
        val template = urlStrings(File(appModuleDir(), "src/play/res/values/strings_donate.xml")).single()
        val page = String.format(template, "supporter_monthly", "com.tinkernorth.northernreel")

        assertEquals(
            "https://play.google.com/store/account/subscriptions?sku=supporter_monthly&package=com.tinkernorth.northernreel",
            page,
        )
        MODULE_SIZES_PX.forEach { modulePx -> assertEquals("$page at $modulePx px", page, detect(qrModulesOf(page), modulePx)) }
    }

    @Test
    fun `every web address the app shows reads back from its QR code at the sizes a screen draws it`() {
        webAddresses().forEach { address ->
            val modules = qrModulesOf(address)
            MODULE_SIZES_PX.forEach { modulePx -> assertEquals("$address at $modulePx px", address, detect(modules, modulePx)) }
        }
    }

    @Test
    fun `a code still reads at one pixel per module, the smallest a square can draw it`() {
        webAddresses().forEach { address ->
            assertEquals(address, decodePure(qrModulesOf(address), modulePx = 1))
        }
    }

    @Test
    fun `the encoder's own mask is kept whenever its code reads`() {
        val preferred = encoderChoiceOf(PRIVACY)
        val modules = qrModulesOf(PRIVACY)

        assertEquals(preferred.size, modules.size)
        for (y in 0 until modules.size) {
            for (x in 0 until modules.size) assertEquals("($x, $y)", preferred.isDark(x, y), modules.isDark(x, y))
        }
    }

    @Test
    fun `a code whose best scoring mask a scanner cannot find is drawn with a mask it can`() {
        assertThrows(NotFoundException::class.java) { detect(encoderChoiceOf(UNSCANNABLE_PREFERRED_MASK), modulePx = 6) }
        assertEquals(UNSCANNABLE_PREFERRED_MASK, detect(qrModulesOf(UNSCANNABLE_PREFERRED_MASK), modulePx = 6))
    }

    @Test
    fun `modules are as large as fit while leaving a quiet zone of four modules on every side`() {
        val modules = qrModulesOf(SOURCE).size
        val withQuietZone = modules + 2 * QR_QUIET_ZONE_MODULES
        for (side in withQuietZone..MAX_SIDE_PX) {
            val placement = qrPlacementOf(side, modules)
            val farMargin = side - placement.offsetPx - modules * placement.modulePx
            assertTrue("side $side", placement.offsetPx >= QR_QUIET_ZONE_MODULES * placement.modulePx)
            assertTrue("side $side", farMargin >= QR_QUIET_ZONE_MODULES * placement.modulePx)
            assertTrue("side $side", (placement.modulePx + 1) * withQuietZone > side)
        }
    }

    // The code exactly as the encoder scores it best, before the app reads it back.
    private fun encoderChoiceOf(text: String): QrModules {
        val matrix = Encoder.encode(text, ErrorCorrectionLevel.M).matrix
        val size = matrix.width
        return QrModules(size, BooleanArray(size * size) { matrix.get(it % size, it / size) == DARK })
    }

    // Found and read the way a phone's scanner does it: the code located by its corner squares.
    private fun detect(
        modules: QrModules,
        modulePx: Int,
    ): String = QRCodeReader().decode(bitmapOf(modules, modulePx)).text

    // Read as a clean, upright code: checks the modules and the quiet zone at sizes too small to locate.
    private fun decodePure(
        modules: QrModules,
        modulePx: Int,
    ): String = QRCodeReader().decode(bitmapOf(modules, modulePx), mapOf(DecodeHintType.PURE_BARCODE to true)).text

    private fun bitmapOf(
        modules: QrModules,
        modulePx: Int,
    ): BinaryBitmap {
        val (pixels, side) = qrPixelsOf(modules, modulePx)
        return BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
    }

    // The addresses the app shows and opens: every url_* string in every source set, and every licence
    // address in the flavors' licences lists.
    private fun webAddresses(): Set<String> = urlStringsInSources() + licenseAddresses()

    private fun urlStringsInSources(): Set<String> =
        File(appModuleDir(), "src")
            .walkTopDown()
            .filter(::isStringsFile)
            .flatMap(::urlStrings)
            .toSet()

    private fun licenseAddresses(): Set<String> =
        listOf("github", "play")
            .map { File(appModuleDir(), "src/$it/assets/licenses/licenses.json").readText() }
            .flatMap { APP_JSON.decodeFromString(LicenseManifest.serializer(), it).libraries }
            .flatMap { library -> library.licenses.mapNotNull { it.url } }
            .toSet()

    private fun isStringsFile(file: File): Boolean {
        val folder = file.parentFile?.name.orEmpty()
        return file.isFile && file.name.startsWith("strings") && file.extension == "xml" && folder.startsWith("values")
    }

    private fun urlStrings(file: File): List<String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val strings = document.getElementsByTagName("string")
        return List(strings.length) { strings.item(it) as Element }
            .filter { it.getAttribute("name").startsWith("url_") }
            .map { it.textContent.trim() }
    }

    private companion object {
        const val PRIVACY = "https://northern-reel.tinkernorth.com/privacy/"
        const val SOURCE = "https://github.com/TinkerNorth/northern-reel-android"

        // A URL whose ZXing best-scoring mask cannot be located by QRCodeReader at 6 px.
        const val UNSCANNABLE_PREFERRED_MASK = "https://example.com/p/4884"

        // The GitHub build's ways to leave a tip and the page that lists them, which a TV shows as codes.
        val SUPPORT_PAGES =
            listOf(
                "https://tinkernorth.com/donate",
                "https://github.com/sponsors/TinkerNorth",
                "https://ko-fi.com/tinkernorth",
                "https://buymeacoffee.com/tinkernorth",
            )

        // From a phone's 200dp code (about 5 px a module) to a 4K TV's (about 16).
        val MODULE_SIZES_PX = listOf(4, 6, 10, 16)
        const val MAX_SIDE_PX = 800
        const val DARK: Byte = 1
    }
}
