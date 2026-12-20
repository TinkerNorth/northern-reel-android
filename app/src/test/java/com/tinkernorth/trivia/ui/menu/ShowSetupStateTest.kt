// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.model.PackEntry
import com.tinkernorth.trivia.source.catalog.BundledPack
import com.tinkernorth.trivia.ui.packs.STARTER_ID
import org.junit.Assert.assertEquals
import org.junit.Test

class ShowSetupStateTest {
    private val allPack =
        SelectableTriviaPack(
            key = "all-movie-trivia",
            entry = PackEntry("all-movie-trivia", "All movie trivia", "https://example.com/all.json", questionCount = 180),
            availabilityRes = R.string.pack_offline,
            playable = true,
        )

    private val halloweenPack =
        SelectableTriviaPack(
            key = "halloween-night",
            entry = PackEntry("halloween-night", "Halloween movie night", "https://example.com/h.json", questionCount = 60),
            availabilityRes = R.string.pack_offline,
            playable = true,
        )

    private val christmasPack =
        SelectableTriviaPack(
            key = "christmas-night",
            entry = PackEntry("christmas-night", "Christmas movie night", "https://example.com/c.json", questionCount = 60),
            availabilityRes = R.string.pack_offline,
            playable = true,
        )

    private val bundledPack =
        SelectableTriviaPack(
            key = STARTER_ID,
            entry = BundledPack.entry,
            availabilityRes = R.string.pack_included,
            playable = true,
            isBundled = true,
        )

    private val onlineCatalogPacks = listOf(allPack, halloweenPack, christmasPack, bundledPack)

    @Test
    fun `defaults to first playable remote pack when opened without an explicit initial pack`() {
        val state = ShowSetupState(allowUntimed = true, initialPackKey = null)

        assertEquals(listOf(allPack), state.resolveSelectedPacks(onlineCatalogPacks))
        assertEquals(setOf("all-movie-trivia"), state.effectiveSelectedKeys(onlineCatalogPacks))
    }

    @Test
    fun `falls back to bundled starter pack when offline`() {
        val state = ShowSetupState(allowUntimed = true, initialPackKey = null)

        assertEquals(listOf(bundledPack), state.resolveSelectedPacks(listOf(bundledPack)))
    }

    @Test
    fun `first pack click replaces implicit default instead of stacking packs, then subsequent clicks multi-select`() {
        val state = ShowSetupState(allowUntimed = true, initialPackKey = null)

        // First pick chooses Halloween alone rather than All + Halloween.
        state.togglePack(halloweenPack, onlineCatalogPacks)
        assertEquals(listOf(halloweenPack), state.resolveSelectedPacks(onlineCatalogPacks))

        // Second pick adds Christmas for a combined show.
        state.togglePack(christmasPack, onlineCatalogPacks)
        assertEquals(listOf(halloweenPack, christmasPack), state.resolveSelectedPacks(onlineCatalogPacks))

        // Tapping Halloween again removes it while keeping Christmas selected.
        state.togglePack(halloweenPack, onlineCatalogPacks)
        assertEquals(listOf(christmasPack), state.resolveSelectedPacks(onlineCatalogPacks))

        // Last remaining selected pack cannot be unselected.
        state.togglePack(christmasPack, onlineCatalogPacks)
        assertEquals(listOf(christmasPack), state.resolveSelectedPacks(onlineCatalogPacks))
    }

    @Test
    fun `opening setup from a specific home pack selects only that pack and allows adding a second`() {
        val state = ShowSetupState(allowUntimed = true, initialPackKey = "halloween-night")

        assertEquals(listOf(halloweenPack), state.resolveSelectedPacks(onlineCatalogPacks))
        state.togglePack(christmasPack, onlineCatalogPacks)
        assertEquals(listOf(halloweenPack, christmasPack), state.resolveSelectedPacks(onlineCatalogPacks))
    }
}
