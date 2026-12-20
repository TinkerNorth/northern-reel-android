// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.donate

import com.tinkernorth.trivia.architecture.testing.appModuleDir
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Google Play's Payments policy: an app Google Play distributes takes payment through Play's billing
 * system and never points anywhere else to pay. The GitHub build's ways to leave a tip live in src/github
 * alone, so nothing under src/main, which both builds ship, or src/play may name one: not in code, not in
 * a resource, not in an asset.
 */
class PaymentRailGuardTest {
    private val moduleDir = appModuleDir()

    private fun sweptFiles(): List<File> =
        PLAY_SOURCE_SETS
            .map { File(moduleDir, "src/$it") }
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension in TEXT_EXTENSIONS }.toList() }

    private fun relative(file: File): String = file.relativeTo(moduleDir).path.replace(File.separatorChar, '/')

    @Test
    fun `the shared and the Play sources are read, so an empty sweep cannot pass by accident`() {
        val read = sweptFiles().map(::relative)

        assertTrue(read.toString(), "src/main/res/values/strings_donate.xml" in read)
        assertTrue(read.toString(), "src/play/res/values/strings_donate.xml" in read)
        assertTrue(read.toString(), "src/play/java/com/tinkernorth/trivia/ui/donate/DonateActivity.kt" in read)
        assertTrue(read.toString(), "src/play/assets/licenses/licenses.json" in read)
    }

    @Test
    fun `the rule catches every other way to pay, however its address is written`() {
        listOf(
            "https://ko-fi.com/tinkernorth",
            "HTTPS://KO-FI.COM/TINKERNORTH",
            "https://www.buymeacoffee.com/tinkernorth",
            "https://github.com/sponsors/TinkerNorth",
            "https://tinkernorth.com/donate",
            "tinkernorth.com/donate/",
        ).forEach { assertTrue(it, namesAnotherWayToPay(it)) }
    }

    @Test
    fun `the rule lets the app's own addresses and Google Play's through`() {
        listOf(
            "https://northern-reel.tinkernorth.com/privacy/",
            "https://github.com/TinkerNorth/northern-reel-android",
            "https://play.google.com/store/account/subscriptions?sku=supporter_monthly",
            "tinkernorth.com hosts the rest",
        ).forEach { assertFalse(it, namesAnotherWayToPay(it)) }
    }

    @Test
    fun `the rule finds every way the GitHub build offers, so it is the rule that would catch one`() {
        val github = File(moduleDir, "src/github/res/values/strings_donate.xml").readText()

        OTHER_WAYS_TO_PAY.forEach { assertTrue(it, github.contains(it)) }
        assertTrue(namesAnotherWayToPay(github))
    }

    @Test
    fun `nothing the Play build ships names another way to pay`() {
        val offenders = sweptFiles().filter { namesAnotherWayToPay(it.readText()) }.map(::relative)

        assertEquals(emptyList<String>(), offenders)
    }
}

private fun namesAnotherWayToPay(text: String): Boolean = OTHER_WAYS_TO_PAY.any { text.contains(it, ignoreCase = true) }

// The ways to leave a tip the GitHub build offers, and the page on tinkernorth.com that lists them.
private val OTHER_WAYS_TO_PAY = listOf("ko-fi.com", "buymeacoffee.com", "github.com/sponsors", "tinkernorth.com/donate")

private val PLAY_SOURCE_SETS = listOf("main", "play")

private val TEXT_EXTENSIONS = setOf("kt", "xml", "json", "txt", "md")
