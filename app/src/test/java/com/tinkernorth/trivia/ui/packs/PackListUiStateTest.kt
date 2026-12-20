// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.packs

import com.tinkernorth.trivia.core.model.Catalog
import com.tinkernorth.trivia.core.model.PackEntry
import com.tinkernorth.trivia.source.catalog.CatalogProblem
import com.tinkernorth.trivia.source.catalog.CatalogState
import com.tinkernorth.trivia.ui.common.EnglishStrings
import com.tinkernorth.trivia.ui.common.resolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

// What the pack list shows for each catalog state, read as the host reads it.
class PackListUiStateTest {
    private val english = EnglishStrings()

    private fun ready(
        vararg entries: PackEntry,
        stale: CatalogProblem? = null,
    ) = CatalogState.Ready(catalogOf(*entries), stale)

    private fun contentOf(
        state: CatalogState,
        serverIsDefault: Boolean = true,
        language: Locale = Locale.ENGLISH,
    ): PackListContent = packListContentOf(state, serverIsDefault, language)

    private fun cardsOf(
        vararg entries: PackEntry,
        language: Locale = Locale.ENGLISH,
    ): List<PackCard> = (contentOf(ready(*entries), language = language) as PackListContent.Ready).cards

    private fun detailsOf(entry: PackEntry): String? = cardsOf(entry).single().details?.resolve(english)

    @Test
    fun `the list loads until the catalog arrives`() {
        assertEquals(PackListContent.Loading, contentOf(CatalogState.Idle))
        assertEquals(PackListContent.Loading, contentOf(CatalogState.Loading))
    }

    @Test
    fun `a catalog shows its packs in its own order, each with its title and description`() {
        val cards = cardsOf(entry("night", description = "Films."), entry("space"))

        assertEquals(listOf("night", "space"), cards.map(PackCard::id))
        assertEquals(listOf("Pack night", "Pack space"), cards.map(PackCard::title))
        assertEquals(listOf("Films.", null), cards.map(PackCard::description))
    }

    @Test
    fun `a card carries the entry's cover`() {
        assertEquals(COVER_URL, cardsOf(entry("night", cover = COVER_URL)).single().cover)
        assertNull(cardsOf(entry("night")).single().cover)
    }

    @Test
    fun `every card keeps room for a cover when any pack has one, and none does when no pack has one`() {
        assertEquals(listOf(true, true), cardsOf(entry("night", cover = COVER_URL), entry("space")).map(PackCard::coverSpace))
        assertEquals(listOf(false, false), cardsOf(entry("night"), entry("space")).map(PackCard::coverSpace))
    }

    @Test
    fun `packs in the host's language come first, then those that do not say, then the rest, each in catalog order`() {
        val cards =
            cardsOf(
                entry("french-a", language = "fr"),
                entry("unsaid-a"),
                entry("english-a", language = "en"),
                entry("german", language = "de"),
                entry("english-b", language = "en-GB"),
                entry("unsaid-b"),
                entry("french-b", language = "fr-CA"),
            )

        assertEquals(
            listOf("english-a", "english-b", "unsaid-a", "unsaid-b", "french-a", "german", "french-b"),
            cards.map(PackCard::id),
        )
    }

    @Test
    fun `languages compare without their region, so a Brazilian pack suits a Portuguese device`() {
        val cards =
            cardsOf(entry("english", language = "en"), entry("brazil", language = "pt-BR"), language = Locale.forLanguageTag("pt-PT"))

        assertEquals(listOf("brazil", "english"), cards.map(PackCard::id))
        assertNull(cards.first().details)
    }

    @Test
    fun `the details line joins the audience, the question count and another language with middle dots`() {
        assertEquals(
            "Ages 6 and up · 12 questions · French",
            detailsOf(entry("night", audience = "Ages 6 and up", questions = 12, language = "fr")),
        )
    }

    @Test
    fun `the details line counts one question in the singular`() {
        assertEquals("1 question", detailsOf(entry("night", questions = 1)))
        assertEquals("0 questions", detailsOf(entry("night", questions = 0)))
    }

    @Test
    fun `the details line keeps only what the server gives`() {
        assertEquals("Ages 8 and up", detailsOf(entry("night", audience = "Ages 8 and up", language = "en")))
        assertEquals("60 questions", detailsOf(entry("night", questions = 60)))
        assertNull(detailsOf(entry("night", language = "en")))
    }

    @Test
    fun `a language is named in the host's own language, as a label`() {
        assertNull(languageLabelOf("en-US", Locale.ENGLISH))
        assertNull(languageLabelOf(null, Locale.ENGLISH))
        assertEquals("French", languageLabelOf("fr", Locale.ENGLISH))
        assertEquals("Portuguese (Brazil)", languageLabelOf("pt-BR", Locale.ENGLISH))
        assertEquals("Anglais", languageLabelOf("en", Locale.FRENCH))
    }

    @Test
    fun `a language the device has no name for is not named`() {
        assertNull(languageLabelOf("qaa", Locale.ENGLISH))
    }

    @Test
    fun `a pack that needs a newer version stays listed but cannot be played`() {
        val cards = cardsOf(entry("old"), entry("new", disabled = true))

        assertEquals(listOf(true, false), cards.map(PackCard::playable))
    }

    @Test
    fun `the last list the app could load shows, marked stale`() {
        val content = contentOf(ready(entry("night"), stale = CatalogProblem.Unreachable)) as PackListContent.Ready

        assertTrue(content.stale)
        assertFalse((contentOf(ready(entry("night"))) as PackListContent.Ready).stale)
    }

    @Test
    fun `a list being read again stays on screen as it was`() {
        val catalog = catalogOf(entry("night"), entry("space"))

        assertEquals(contentOf(CatalogState.Ready(catalog)), contentOf(CatalogState.Ready(catalog, refreshing = true)))
    }

    @Test
    fun `a catalog without packs is empty, stale or not`() {
        assertEquals(PackListContent.Empty(stale = false), contentOf(ready()))
        assertEquals(PackListContent.Empty(stale = true), contentOf(ready(stale = CatalogProblem.Unreachable)))
    }

    @Test
    fun `each failure says why in the host's words`() {
        val expected =
            mapOf(
                CatalogProblem.NoTriviaFound to "No trivia found at this address.",
                CatalogProblem.AccessRefused to "The server refused access.",
                CatalogProblem.Unreachable to "The server couldn't be reached. Check the connection, then try again.",
                CatalogProblem.InsecureConnection to "Couldn't make a secure connection to the server.",
                CatalogProblem.NeedsNewerApp to "This server needs a newer version of Northern Reel.",
                CatalogProblem.NotACatalog to "The server sent a list of packs Northern Reel couldn't read.",
                CatalogProblem.LocalNetworkPermissionNeeded to
                    "Northern Reel needs permission to reach devices on your local network." +
                    " Allow it in the system settings, then try again.",
                CatalogProblem.UnexpectedResponse to "The server sent something Northern Reel didn't expect.",
            )
        assertEquals(CatalogProblem.entries.toSet(), expected.keys)

        for ((problem, words) in expected) {
            val failed = contentOf(CatalogState.Failed(problem)) as PackListContent.Failed
            assertEquals(problem.name, words, failed.message.resolve(english))
        }
    }

    @Test
    fun `every failure but a server too new for the app offers Retry`() {
        for (problem in CatalogProblem.entries) {
            val failed = contentOf(CatalogState.Failed(problem)) as PackListContent.Failed
            assertEquals(problem.name, problem != CatalogProblem.NeedsNewerApp, failed.canRetry)
        }
    }

    @Test
    fun `the default server is offered only while another one is in use`() {
        val failure = CatalogState.Failed(CatalogProblem.NoTriviaFound)

        assertTrue((contentOf(failure, serverIsDefault = false) as PackListContent.Failed).canUseDefault)
        assertFalse((contentOf(failure, serverIsDefault = true) as PackListContent.Failed).canUseDefault)
    }
}

private const val COVER_URL = "https://example.com/v1/covers/night.png"

internal fun entry(
    id: String,
    description: String? = null,
    audience: String? = null,
    questions: Int? = null,
    language: String? = null,
    cover: String? = null,
    disabled: Boolean = false,
): PackEntry =
    PackEntry(
        id = id,
        title = "Pack $id",
        url = "https://example.com/v1/packs/$id.json",
        description = description,
        questionCount = questions,
        language = language,
        audience = audience,
        cover = cover,
        disabled = disabled,
    )

internal fun catalogOf(vararg entries: PackEntry): Catalog = Catalog(entries.toList(), emptyMap(), emptyMap(), null, null)
