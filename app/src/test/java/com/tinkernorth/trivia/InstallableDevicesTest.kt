// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia

import com.tinkernorth.trivia.architecture.testing.androidAttribute
import com.tinkernorth.trivia.architecture.testing.elementsNamed
import com.tinkernorth.trivia.architecture.testing.shippedManifests
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Google Play offers the app to each device that has every feature its manifests require. TVs come
 * first, but the same build is for phones and tablets too, so no feature that only a TV has, or that
 * only a phone has, may be required.
 */
class InstallableDevicesTest {
    private val manifests = shippedManifests()

    private fun requiredValuesOf(feature: String): List<String> =
        manifests
            .flatMap { it.elementsNamed("uses-feature") }
            .filter { it.androidAttribute("name") == feature }
            .map { it.androidAttribute("required") }

    private fun launcherCategories(): Set<String> =
        manifests
            .flatMap { it.elementsNamed("intent-filter") }
            .filter { filter -> filter.elementsNamed("action").any { it.androidAttribute("name") == ACTION_MAIN } }
            .flatMap { it.elementsNamed("category") }
            .map { it.androidAttribute("name") }
            .toSet()

    @Test
    fun `phones and tablets can install the app, because the TV's Leanback is declared optional`() {
        assertEquals(listOf("false"), requiredValuesOf(LEANBACK))
    }

    @Test
    fun `TVs can install the app, because no kind of touchscreen is required`() {
        assertEquals(listOf("false"), requiredValuesOf(TOUCHSCREEN))
        assertEquals(listOf("false"), requiredValuesOf(FAKETOUCH))
    }

    @Test
    fun `the app opens from a phone's launcher and from the TV's`() {
        val categories = launcherCategories()
        assertTrue("no phone launcher entry in $categories", CATEGORY_LAUNCHER in categories)
        assertTrue("no TV launcher entry in $categories", CATEGORY_LEANBACK_LAUNCHER in categories)
    }
}

private const val LEANBACK = "android.software.leanback"
private const val TOUCHSCREEN = "android.hardware.touchscreen"
private const val FAKETOUCH = "android.hardware.faketouch"
private const val ACTION_MAIN = "android.intent.action.MAIN"
private const val CATEGORY_LAUNCHER = "android.intent.category.LAUNCHER"
private const val CATEGORY_LEANBACK_LAUNCHER = "android.intent.category.LEANBACK_LAUNCHER"
