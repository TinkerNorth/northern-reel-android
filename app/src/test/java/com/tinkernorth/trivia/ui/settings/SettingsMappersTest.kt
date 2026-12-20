// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.settings

import com.tinkernorth.trivia.source.catalog.CatalogProblem
import com.tinkernorth.trivia.source.store.DEFAULT_SERVER
import com.tinkernorth.trivia.source.store.ServerState
import com.tinkernorth.trivia.ui.common.EnglishStrings
import com.tinkernorth.trivia.ui.common.StatusLine
import com.tinkernorth.trivia.ui.common.StatusTone
import com.tinkernorth.trivia.ui.common.UiText
import com.tinkernorth.trivia.ui.common.resolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// What Settings says, in the app's English words.
class SettingsMappersTest {
    private val strings = EnglishStrings()

    private fun UiText.text(): String = resolve(strings)

    @Test
    fun `the default server is marked as the default`() {
        assertEquals("https://northern-reel.tinkernorth.com (default)", serverLineOf(DEFAULT_SERVER).text())
    }

    @Test
    fun `another server shows as its address alone`() {
        val other = ServerState("https://trivia.example.com/club", "https://trivia.example.com/club/v1/catalog.json")

        assertEquals("https://trivia.example.com/club", serverLineOf(other).text())
    }

    @Test
    fun `the way back to the default server names it the short way`() {
        assertEquals("Use the default server (northern-reel.tinkernorth.com)", useDefaultServerLine().text())
    }

    @Test
    fun `nothing is said about the connection before the host checks it`() {
        assertNull(connectionStatusOf(ConnectionCheck.Idle))
    }

    @Test
    fun `a check under way is a muted line`() {
        val line = checkNotNull(connectionStatusOf(ConnectionCheck.Checking))

        assertEquals("Checking…", line.text.text())
        assertEquals(StatusTone.Pending, line.tone)
    }

    @Test
    fun `a server that answers is connected, with its packs counted`() {
        val three = checkNotNull(connectionStatusOf(ConnectionCheck.Connected(packs = 3)))
        val one = checkNotNull(connectionStatusOf(ConnectionCheck.Connected(packs = 1)))
        val none = checkNotNull(connectionStatusOf(ConnectionCheck.Connected(packs = 0)))

        assertEquals("Connected. 3 packs available.", three.text.text())
        assertEquals("Connected. 1 pack available.", one.text.text())
        assertEquals("Connected. This server doesn't list any trivia packs yet.", none.text.text())
        assertEquals(listOf(StatusTone.Success), listOf(three, one, none).map(StatusLine::tone).distinct())
    }

    @Test
    fun `a server that fails is described in the pack list's words`() {
        val unreachable = checkNotNull(connectionStatusOf(ConnectionCheck.Failed(CatalogProblem.Unreachable)))
        val permission = checkNotNull(connectionStatusOf(ConnectionCheck.Failed(CatalogProblem.LocalNetworkPermissionNeeded)))

        assertEquals("The server couldn't be reached. Check the connection, then try again.", unreachable.text.text())
        assertEquals(
            "Northern Reel needs permission to reach devices on your local network. Allow it in the system settings, then try again.",
            permission.text.text(),
        )
        assertEquals(StatusTone.Failure, unreachable.tone)
    }

    @Test
    fun `every failure has its own words`() {
        val lines = CatalogProblem.entries.map { checkNotNull(connectionStatusOf(ConnectionCheck.Failed(it))).text.text() }

        assertEquals(CatalogProblem.entries.size, lines.distinct().size)
    }

    @Test
    fun `the version reads as the version name and the build number`() {
        assertEquals("1.2.3 · build 10203", versionLineOf("1.2.3", 10203).text())
        assertEquals("0.0.0 · build 1", versionLineOf("0.0.0", 1).text())
    }
}
