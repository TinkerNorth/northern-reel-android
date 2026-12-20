// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.licenses

import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.architecture.testing.appModuleDir
import com.tinkernorth.trivia.ui.common.EnglishStrings
import com.tinkernorth.trivia.ui.common.UiText
import com.tinkernorth.trivia.ui.common.resolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LicenseRowsTest {
    private val strings = EnglishStrings()

    private fun UiText?.text(): String? = this?.resolve(strings)

    private fun rows(
        vararg libraries: LibraryCredit,
        hasLiteRtNotices: Boolean = false,
    ): List<LicenseRow> = licenseRowsOf(LicenseManifest(libraries.toList()), hasLiteRtNotices, CC_BY_4, APACHE_2)

    private fun List<LicenseRow>.credits(): List<LicenseRow.Credit> = filterIsInstance<LicenseRow.Credit>()

    @Test
    fun `the bundled media and the model come first, then the libraries in the list's order`() {
        val rows = rows(library("b"), library("a"))

        assertEquals(LicenseRow.Section(R.string.licenses_section_media), rows.first())
        assertEquals(
            listOf(
                "Inter",
                "Roboto Mono",
                "Nord",
                "Default music",
                "Selfie segmentation model",
                "GNU Lesser General Public License v3.0",
                "GNU General Public License v3.0",
                "Library b",
                "Library a",
            ),
            rows.credits().map { it.title.text() },
        )
        assertEquals(
            LicenseRow.Section(R.string.licenses_section_libraries),
            rows[
                rows.indexOfFirst { it.key == "library:org.example:b" } -
                    1,
            ],
        )
    }

    @Test
    fun `the typefaces open their licence text bundled with the app`() {
        val fonts = rows().credits().take(2)

        assertEquals(
            listOf(LicenseAssets.INTER_LICENSE, LicenseAssets.ROBOTO_MONO_LICENSE),
            fonts.map { (it.opens as LicenseLink.Text).assetPath },
        )
        fonts.forEach { assertEquals("SIL Open Font License 1.1", it.license.text()) }
    }

    @Test
    fun `the music is credited with its licence and the note that it was changed`() {
        val music = rows().credits().single { it.key == "music:sneaky-snitch" }

        assertTrue(
            music.about
                .text()
                .orEmpty()
                .startsWith("“Sneaky Snitch” Kevin MacLeod (incompetech.com)."),
        )
        assertTrue(
            music.about
                .text()
                .orEmpty()
                .endsWith("Trimmed, normalised and looped for Northern Reel."),
        )
        assertEquals("Creative Commons Attribution 4.0", music.license.text())
        assertEquals(CC_BY_4, music.url)
        assertEquals(LicenseLink.Web(CC_BY_4), music.opens)
    }

    @Test
    fun `the model is credited under Apache 2_0`() {
        val model = rows().credits().single { it.key == "model:selfie-segmentation" }

        assertEquals("Apache License 2.0", model.license.text())
        assertEquals(LicenseLink.Web(APACHE_2), model.opens)
    }

    @Test
    fun `the runtime's notices are listed only once the build carries them`() {
        assertTrue(rows().none { it.key == "notices:litert" })

        val notices = rows(hasLiteRtNotices = true).credits().single { it.key == "notices:litert" }
        assertEquals(LicenseLink.Text(LicenseAssets.LITERT_NOTICES), notices.opens)
    }

    @Test
    fun `a library shows its coordinates, its licences by name and the first licence's address, which it opens`() {
        val credit =
            rows(
                library("core", LicenseCredit("Apache-2.0", "https://www.apache.org/licenses/LICENSE-2.0.txt"), LicenseCredit("MIT", null)),
            ).credits().last()

        assertEquals("Library core", credit.title.text())
        assertEquals("org.example:core 1.2.3", credit.about.text())
        assertEquals("Apache-2.0; MIT", credit.license.text())
        assertEquals("https://www.apache.org/licenses/LICENSE-2.0.txt", credit.url)
        assertEquals(LicenseLink.Web("https://www.apache.org/licenses/LICENSE-2.0.txt"), credit.opens)
    }

    @Test
    fun `a library whose licence has no address opens nothing`() {
        val credit = rows(library("core", LicenseCredit("Public domain", null))).credits().last()

        assertNull(credit.url)
        assertNull(credit.opens)
    }

    @Test
    fun `every row is known by its own key`() {
        val rows = rows(library("a"), library("b"), hasLiteRtNotices = true)

        assertEquals(rows.size, rows.map { it.key }.distinct().size)
    }

    @Test
    fun `every bundled text a row opens is in the app's assets`() {
        val assets = File(appModuleDir(), "src/main/assets")
        val project = appModuleDir().parentFile
        val generatedFrom =
            mapOf(
                LicenseAssets.TRIVIA_LGPL to File(project, "LICENSE"),
                LicenseAssets.TRIVIA_GPL to File(project, "COPYING.GPL3"),
            )
        val list = rows()
        val section = list.indexOf(LicenseRow.Section(R.string.app_name))
        assertTrue(section >= 0)
        assertEquals(listOf("trivia:lgpl", "trivia:gpl"), list.drop(section + 1).take(2).map { it.key })
        list.credits().mapNotNull { (it.opens as? LicenseLink.Text)?.assetPath }.forEach { path ->
            assertTrue(path, (generatedFrom[path] ?: File(assets, path)).isFile)
            assertTrue(path, isLicenseAsset(path))
        }
        assertTrue(isLicenseAsset(LicenseAssets.LITERT_NOTICES))
    }

    private fun library(
        artifact: String,
        vararg licenses: LicenseCredit,
    ): LibraryCredit =
        LibraryCredit(
            group = "org.example",
            artifact = artifact,
            version = "1.2.3",
            name = "Library $artifact",
            licenses = licenses.toList().ifEmpty { listOf(LicenseCredit("Apache-2.0", APACHE_2)) },
        )

    private companion object {
        const val CC_BY_4 = "https://creativecommons.org/licenses/by/4.0/"
        const val APACHE_2 = "https://www.apache.org/licenses/LICENSE-2.0"
    }
}
