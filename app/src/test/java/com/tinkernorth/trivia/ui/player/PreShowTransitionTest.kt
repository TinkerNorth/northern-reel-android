// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import androidx.compose.animation.core.Animatable
import com.tinkernorth.trivia.core.slideshow.FeaturedMovieInfo
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PreShowTransitionTest {
    @Test
    fun `transition act durations are 30 seconds for phones courtesy and 15 seconds for feature presentation`() {
        assertEquals(30_000, PreShowTimeline.PHONES_ACT_DURATION_MS)
        assertEquals(30, PreShowTimeline.PHONES_TOTAL_SECONDS)
        assertEquals(15_000, PreShowTimeline.FEATURE_ACT_DURATION_MS)
        assertEquals(15, PreShowTimeline.FEATURE_TOTAL_SECONDS)
    }

    @Test
    fun `remainingSeconds rounds up and clamps cleanly across progress boundaries`() {
        assertEquals(30, PreShowTimeline.remainingSeconds(fractionRemaining = 1f, totalSeconds = 30))
        assertEquals(30, PreShowTimeline.remainingSeconds(fractionRemaining = 0.99f, totalSeconds = 30))
        assertEquals(15, PreShowTimeline.remainingSeconds(fractionRemaining = 0.5f, totalSeconds = 30))
        assertEquals(1, PreShowTimeline.remainingSeconds(fractionRemaining = 0.001f, totalSeconds = 30))
        assertEquals(1, PreShowTimeline.remainingSeconds(fractionRemaining = 0f, totalSeconds = 30))
        assertEquals(15, PreShowTimeline.remainingSeconds(fractionRemaining = 1.2f, totalSeconds = 15))
        assertEquals(1, PreShowTimeline.remainingSeconds(fractionRemaining = -0.1f, totalSeconds = 15))
    }

    @Test
    fun `voiceDelayMs gives chimes an opening beat and starts faster when chimes are disabled`() {
        assertTrue(
            PreShowTimeline.voiceDelayMs(TransitionAct.PhonesBumper, chimesEnabled = true) >
                PreShowTimeline.voiceDelayMs(TransitionAct.PhonesBumper, chimesEnabled = false),
        )
        assertTrue(
            PreShowTimeline.voiceDelayMs(TransitionAct.FeaturePresentation, chimesEnabled = true) >
                PreShowTimeline.voiceDelayMs(TransitionAct.FeaturePresentation, chimesEnabled = false),
        )
    }

    @Test
    fun `phones act holds for 30 seconds, plays chime and speech, counts down, and advances to feature presentation`() =
        runTest {
            val audio = FakePreShowAudio()
            val phonesProgress = Animatable(0f)
            val countdownProgress = Animatable(1f)
            val phonesSeconds = mutableListOf<Int>()
            val advancedActs = mutableListOf<TransitionAct>()
            var completed = false

            val job =
                launch {
                    PreShowTimeline.runAct(
                        PreShowActContext(
                            act = TransitionAct.PhonesBumper,
                            config =
                                PreShowTransitionConfig(
                                    movie = PreShowMovieSpec(id = "m1", title = "Dune"),
                                    chimesEnabled = true,
                                    voiceAnnouncementEnabled = true,
                                ),
                            audio = audio,
                            phonesSpoken = "Courtesy announcement",
                            featureSpoken = "Up next: Dune.",
                            reduceMotion = true,
                            phonesProgress = phonesProgress,
                            countdownProgress = countdownProgress,
                            onPhonesSeconds = phonesSeconds::add,
                            onCountdownSeconds = {},
                            onAdvanceAct = advancedActs::add,
                            onComplete = { completed = true },
                        ),
                    )
                }

            runCurrent()
            assertEquals(1, audio.phonesChimesPlayed)
            assertEquals(0, audio.spokenLines.size)
            assertEquals(30, phonesSeconds.first())

            advanceTimeBy(PreShowTimeline.voiceDelayMs(TransitionAct.PhonesBumper, chimesEnabled = true))
            runCurrent()
            assertEquals(listOf("Courtesy announcement"), audio.spokenLines)
            assertTrue(advancedActs.isEmpty())

            advanceTimeBy(28_000L)
            runCurrent()
            assertTrue(advancedActs.isEmpty())
            assertEquals(1, phonesSeconds.last())

            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(listOf(TransitionAct.FeaturePresentation), advancedActs)
            assertFalse(completed)
            assertEquals(1f, phonesProgress.value)
            job.cancel()
        }

    @Test
    fun `feature presentation holds for 15 seconds, plays fanfare and speech, and advances to Launching`() =
        runTest {
            val audio = FakePreShowAudio()
            val phonesProgress = Animatable(1f)
            val countdownProgress = Animatable(1f)
            val featureSeconds = mutableListOf<Int>()
            val advancedActs = mutableListOf<TransitionAct>()
            var completed = false

            val job =
                launch {
                    PreShowTimeline.runAct(
                        PreShowActContext(
                            act = TransitionAct.FeaturePresentation,
                            config =
                                PreShowTransitionConfig(
                                    movie = PreShowMovieSpec(id = "m1", title = "Arrival"),
                                    chimesEnabled = true,
                                    voiceAnnouncementEnabled = true,
                                    isPreview = false,
                                ),
                            audio = audio,
                            phonesSpoken = "Courtesy announcement",
                            featureSpoken = "Up next: Arrival.",
                            reduceMotion = true,
                            phonesProgress = phonesProgress,
                            countdownProgress = countdownProgress,
                            onPhonesSeconds = {},
                            onCountdownSeconds = featureSeconds::add,
                            onAdvanceAct = advancedActs::add,
                            onComplete = { completed = true },
                        ),
                    )
                }

            runCurrent()
            assertEquals(1, audio.featureFanfaresPlayed)
            assertEquals(0, audio.spokenLines.size)
            assertEquals(15, featureSeconds.first())

            advanceTimeBy(PreShowTimeline.voiceDelayMs(TransitionAct.FeaturePresentation, chimesEnabled = true))
            runCurrent()
            assertEquals(listOf("Up next: Arrival."), audio.spokenLines)
            assertTrue(advancedActs.isEmpty())

            advanceTimeBy(13_000L)
            runCurrent()
            assertTrue(advancedActs.isEmpty())
            assertEquals(1, featureSeconds.last())

            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(listOf(TransitionAct.Launching), advancedActs)
            assertFalse(completed)
            assertEquals(0f, countdownProgress.value)
            job.cancel()
        }

    @Test
    fun `preview mode completes directly after 15 second feature presentation without entering Launching`() =
        runTest {
            val audio = FakePreShowAudio()
            val advancedActs = mutableListOf<TransitionAct>()
            var completed = false

            val job =
                launch {
                    PreShowTimeline.runAct(
                        PreShowActContext(
                            act = TransitionAct.FeaturePresentation,
                            config =
                                PreShowTransitionConfig(
                                    movie = PreShowMovieSpec(id = "m1", title = "Interstellar"),
                                    chimesEnabled = false,
                                    voiceAnnouncementEnabled = false,
                                    isPreview = true,
                                ),
                            audio = audio,
                            phonesSpoken = "",
                            featureSpoken = "",
                            reduceMotion = true,
                            phonesProgress = Animatable(1f),
                            countdownProgress = Animatable(1f),
                            onPhonesSeconds = {},
                            onCountdownSeconds = {},
                            onAdvanceAct = advancedActs::add,
                            onComplete = { completed = true },
                        ),
                    )
                }

            advanceTimeBy(14_999L)
            runCurrent()
            assertFalse(completed)

            advanceTimeBy(1L)
            runCurrent()
            assertTrue(completed)
            assertTrue(advancedActs.isEmpty())
            assertEquals(0, audio.featureFanfaresPlayed)
            assertTrue(audio.spokenLines.isEmpty())
            job.cancel()
        }

    @Test
    fun `pinned debug acts hold progress and seconds without auto-advancing or playing audio`() =
        runTest {
            val audio = FakePreShowAudio()
            val phonesProgress = Animatable(0f)
            val phonesSeconds = mutableListOf<Int>()
            val advancedActs = mutableListOf<TransitionAct>()

            PreShowTimeline.runAct(
                PreShowActContext(
                    act = TransitionAct.PhonesBumper,
                    config =
                        PreShowTransitionConfig(
                            movie = PreShowMovieSpec(),
                            chimesEnabled = true,
                            voiceAnnouncementEnabled = true,
                            pinnedDebugAct = TransitionAct.PhonesBumper,
                        ),
                    audio = audio,
                    phonesSpoken = "Courtesy",
                    featureSpoken = "Feature",
                    reduceMotion = true,
                    phonesProgress = phonesProgress,
                    countdownProgress = Animatable(1f),
                    onPhonesSeconds = phonesSeconds::add,
                    onCountdownSeconds = {},
                    onAdvanceAct = advancedActs::add,
                    onComplete = {},
                ),
            )

            assertEquals(0, audio.phonesChimesPlayed)
            assertTrue(audio.spokenLines.isEmpty())
            assertTrue(advancedActs.isEmpty())
            assertTrue(phonesProgress.value > 0f)
            assertTrue(phonesSeconds.single() in 1..30)
        }

    @Test
    fun `toPreShowMovieSpec and toLaunchMovie map featured movie metadata accurately`() {
        val info =
            FeaturedMovieInfo(
                id = "jf-42",
                title = "Blade Runner 2049",
                year = 2017,
                runtimeLabel = "2h 44m",
                officialRating = "R",
                backdropUrl = "https://example.test/bg.jpg",
                posterUrl = "https://example.test/poster.jpg",
                isDemo = false,
                sourceKind = MediaSourceKind.JELLYFIN.storageKey,
            )

        val spec = info.toPreShowMovieSpec()
        assertEquals("2017 · R · 2h 44m", spec.subtitle)
        assertEquals(MediaSourceKind.JELLYFIN, spec.sourceKind)

        val launch = checkNotNull(spec.toLaunchMovie("Fallback"))
        assertEquals("jf-42", launch.id)
        assertEquals("Blade Runner 2049", launch.name)
        assertNull(PreShowMovieSpec(id = null, title = "No Id").toLaunchMovie("Fallback"))
    }

    private class FakePreShowAudio : PreShowAudioSink {
        var phonesChimesPlayed = 0
        var featureFanfaresPlayed = 0
        var stopAllCalls = 0
        val spokenLines = mutableListOf<String>()

        override fun playPhonesChime() {
            phonesChimesPlayed += 1
        }

        override fun playFeatureFanfare() {
            featureFanfaresPlayed += 1
        }

        override fun speak(text: String) {
            spokenLines += text
        }

        override fun stopAll() {
            stopAllCalls += 1
        }
    }
}
