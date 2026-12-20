// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.donate

import com.tinkernorth.trivia.architecture.testing.appModuleDir
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Where the support reminder may stand: on the main menu and on the end screen, between trivia, and
 * never in the player, over a trivia that plays or waits paused. The Compose surfaces that render it
 * are pinned to `ui/menu/` and `ui/end/`, no XML layout carries a donate reminder, and `ui/player/`
 * never references it.
 */
class DonatePillPlacementTest {
    private val moduleDir = appModuleDir()

    private fun layoutFiles(): List<File> =
        SOURCE_SETS
            .map { File(moduleDir, "src/$it/res") }
            .filter { it.isDirectory }
            .flatMap { res -> res.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("layout") } }
            .flatMap { it.listFiles().orEmpty().filter { file -> file.extension == "xml" } }

    private fun productionKotlinFiles(): List<File> =
        SOURCE_SETS
            .map { File(moduleDir, "src/$it/java") }
            .filter { it.isDirectory }
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }

    private fun relative(file: File): String = file.relativeTo(moduleDir).path.replace(File.separatorChar, '/')

    private fun playerSources(): List<File> =
        File(moduleDir, "src/main/java/com/tinkernorth/trivia/ui/player")
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()

    @Test
    fun `the layouts and UI sources are read, so an empty sweep cannot pass by accident`() {
        val layouts = layoutFiles().map(::relative)
        val sources = productionKotlinFiles().map(::relative)

        assertTrue(layouts.contains("src/main/res/layout/activity_player.xml"))
        assertTrue(playerSources().any { it.name == "PlayerActivity.kt" })
        assertTrue(sources.contains("src/main/java/com/tinkernorth/trivia/ui/menu/MovieNightLobbyScreen.kt"))
        assertTrue(sources.contains("src/main/java/com/tinkernorth/trivia/ui/end/EndScreen.kt"))
    }

    @Test
    fun `the support reminder renders only in ui menu and ui end`() {
        val headlineRenderers =
            productionKotlinFiles()
                .filter { it.readText().contains(REMINDER_HEADLINE) }
                .map(::relative)
                .toSet()

        assertEquals(
            setOf(
                "src/main/java/com/tinkernorth/trivia/ui/menu/MovieNightLobbyScreen.kt",
                "src/main/java/com/tinkernorth/trivia/ui/end/EndScreen.kt",
            ),
            headlineRenderers,
        )

        val stateReferences =
            productionKotlinFiles()
                .filter { it.readText().contains(REMINDER_STATE_PROPERTY) }
                .map(::relative)
                .toSet()

        assertTrue("supportReminder must be wired in ui/menu and ui/end", stateReferences.isNotEmpty())
        assertTrue(
            "supportReminder appeared outside ui/menu/ and ui/end/: $stateReferences",
            stateReferences.all { path -> ALLOWED_PACKAGES.any(path::startsWith) },
        )
    }

    @Test
    fun `no XML layout carries a donate reminder`() {
        val offenders =
            layoutFiles()
                .filter { file ->
                    val content = file.readText()
                    content.contains(LEGACY_REMINDER_LAYOUT) || content.contains(REMINDER_HEADLINE)
                }.map(::relative)

        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `the player never binds or references the support reminder`() {
        val offenders = playerSources().filter { source -> REMINDER_NAMES.any(source.readText()::contains) }.map(::relative)

        assertEquals(emptyList<String>(), offenders)
    }
}

private const val LEGACY_REMINDER_LAYOUT = "view_donate_pill"
private const val REMINDER_HEADLINE = "donate_bar_headline"
private const val REMINDER_STATE_PROPERTY = "supportReminder"

private val ALLOWED_PACKAGES =
    listOf(
        "src/main/java/com/tinkernorth/trivia/ui/menu/",
        "src/main/java/com/tinkernorth/trivia/ui/end/",
    )

private val REMINDER_NAMES =
    listOf(
        "ViewDonatePillBinding",
        "DonatePill",
        "donatePill",
        REMINDER_STATE_PROPERTY,
        REMINDER_HEADLINE,
    )

private val SOURCE_SETS = listOf("main", "github", "play", "debug")
