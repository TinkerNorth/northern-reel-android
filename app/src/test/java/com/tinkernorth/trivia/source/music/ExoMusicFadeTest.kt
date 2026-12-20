// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.music

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExoMusicFadeTest {
    @Test
    fun `exponential fade-out starts at current volume, decreases strictly, and ends at zero`() {
        val steps = 25
        val start = 0.8f
        val curve = (0..steps).map { step -> exponentialFadeVolume(start, step, steps) }

        assertEquals(start, curve.first(), 0.0001f)
        assertEquals(0f, curve.last(), 0f)
        for (index in 1 until curve.size) {
            assertTrue("step $index should be quieter than ${index - 1}", curve[index] < curve[index - 1])
        }
        // Exponential decay drops faster early than linearly.
        assertTrue("midpoint should be well below half volume", curve[steps / 2] < start * 0.25f)
    }

    @Test
    fun `exponential fade-out handles zero, negative, and out-of-range inputs safely`() {
        assertEquals(0f, exponentialFadeVolume(0f, 5, 25), 0f)
        assertEquals(0f, exponentialFadeVolume(-0.2f, 5, 25), 0f)
        assertEquals(0f, exponentialFadeVolume(0.6f, 25, 25), 0f)
        assertEquals(0f, exponentialFadeVolume(0.6f, 30, 25), 0f)
        assertEquals(0f, exponentialFadeVolume(0.6f, 1, 0), 0f)
        assertEquals(1f, exponentialFadeVolume(1.5f, 0, 25), 0.0001f)
    }

    @Test
    fun `music gateway default fadeOutAndStop delegates to stop so test fakes keep working`() {
        var stopped = 0
        val gateway =
            object : MusicGateway {
                override fun setTrack(file: File?) = Unit

                override fun setVolume(volume: Float) = Unit

                override fun play() = Unit

                override fun pause() = Unit

                override fun restart() = Unit

                override fun stop() {
                    stopped += 1
                }

                override fun setFocusLossListener(listener: (() -> Unit)?) = Unit

                override fun setTrackFailureListener(listener: (File) -> Unit) = Unit

                override fun attach(context: Context) = Unit

                override fun detach() = Unit
            }

        gateway.fadeOutAndStop()
        gateway.fadeOutAndStop(1_000L)

        assertEquals(2, stopped)
    }
}
