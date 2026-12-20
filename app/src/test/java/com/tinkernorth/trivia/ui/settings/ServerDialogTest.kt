// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.settings

import com.tinkernorth.trivia.core.net.AddressProblem
import com.tinkernorth.trivia.core.net.ServerAddress
import com.tinkernorth.trivia.core.net.normaliseServerAddress
import com.tinkernorth.trivia.ui.common.EnglishStrings
import org.junit.Assert.assertEquals
import org.junit.Test

// The server address error copy shown under the field.
class ServerDialogTest {
    private val strings = EnglishStrings()

    // What the dialog says under the field for [typed] in a release build.
    private fun errorFor(typed: String): String {
        val address = normaliseServerAddress(typed, allowCleartext = false) as ServerAddress.Invalid
        return strings.string(addressProblemMessageOf(address.problem))
    }

    @Test
    fun `every problem with an address has its own words`() {
        val messages = AddressProblem.entries.map(::addressProblemMessageOf)

        assertEquals(AddressProblem.entries.size, messages.distinct().size)
    }

    @Test
    fun `the words under the field say what to fix in what was typed`() {
        assertEquals("Enter the server's address.", errorFor("   "))
        assertEquals("Northern Reel connects to servers over https:// only.", errorFor("http://trivia.example.com"))
        assertEquals("Use an address that starts with https://.", errorFor("ftp://trivia.example.com"))
        assertEquals("The address needs a server name, such as trivia.example.com.", errorFor("https://"))
        assertEquals("Leave the user name and password out of the address.", errorFor("https://host:secret@trivia.example.com"))
        assertEquals("Leave out the part from ? or # onwards.", errorFor("trivia.example.com/?pack=night"))
        assertEquals("That isn't a web address.", errorFor("trivia.example.com:99999"))
        assertEquals(
            "The address has a space or another character a web address can't hold.",
            errorFor("trivia example.com"),
        )
    }
}
