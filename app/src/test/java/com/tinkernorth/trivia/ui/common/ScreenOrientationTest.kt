// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.common

import com.tinkernorth.trivia.architecture.testing.androidAttribute
import com.tinkernorth.trivia.architecture.testing.elementsNamed
import com.tinkernorth.trivia.architecture.testing.shippedManifests
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every screen is laid out for a TV, and on a phone held upright its titles and buttons are cut short,
 * so each one turns to landscape, either way up, wherever it runs. A TV is landscape already.
 */
class ScreenOrientationTest {
    private val activities = shippedManifests().flatMap { it.elementsNamed("activity") }

    @Test
    fun `the manifests' screens are read, so an empty sweep cannot pass by accident`() {
        assertTrue("no activity was read", activities.isNotEmpty())
    }

    @Test
    fun `every screen of a shipped build is held in landscape, either way up`() {
        val notLandscape =
            activities
                .filterNot { it.androidAttribute("screenOrientation") == SENSOR_LANDSCAPE }
                .map { it.androidAttribute("name") }
        assertEquals(emptyList<String>(), notLandscape)
    }
}

private const val SENSOR_LANDSCAPE = "sensorLandscape"
