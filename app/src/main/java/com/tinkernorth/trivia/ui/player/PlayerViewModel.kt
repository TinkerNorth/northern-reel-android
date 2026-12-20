// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.trivia.di.MonotonicClock
import com.tinkernorth.trivia.source.session.PreparationCoordinator
import com.tinkernorth.trivia.source.session.SessionCoordinator
import com.tinkernorth.trivia.source.session.SessionPhase
import com.tinkernorth.trivia.source.store.SlideshowPreferences
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * The player screen's state: the session coordinator's state and the preparation's progress mapped by
 * playerUiStateOf, with the one thing the screen adds, whether the leave dialog is up. The show itself
 * lives in the coordinator, so a screen made again (a display-mode switch on a TV) only draws it again;
 * the commands go straight through to it.
 */
@HiltViewModel
class PlayerViewModel
    @Inject
    constructor(
        private val coordinator: SessionCoordinator,
        private val preparation: PreparationCoordinator,
        private val clock: MonotonicClock,
        private val preferencesStore: SlideshowPreferencesStore,
    ) : ViewModel() {
        private val leave = MutableStateFlow<LeaveRequest?>(null)
        private val manualTransition = MutableStateFlow(false)

        val preferences: StateFlow<SlideshowPreferences> = preferencesStore.state

        val manualTransitionRequested: StateFlow<Boolean> = manualTransition.asStateFlow()

        init {
            // A kept session is read back before the first state below is made: otherwise that state
            // says nothing is on, and the screen closes on a session it was opened to show.
            coordinator.restoreIfNeeded()
        }

        val uiState: StateFlow<PlayerUiState> =
            combine(coordinator.state, preparation.progress, leave) { model, progress, request ->
                playerUiStateOf(model, progress, clock.nowMs(), request)
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), currentState())

        /** The state as it stands this instant, for a key that has to act on it before the next frame. */
        fun currentState(): PlayerUiState = playerUiStateOf(coordinator.state.value, preparation.progress.value, clock.nowMs(), leave.value)

        fun start() = coordinator.startPrepared()

        fun pause() = coordinator.pause()

        fun resume() = coordinator.resume()

        fun next() = coordinator.next()

        fun previous() = coordinator.previous()

        fun startOver() = coordinator.startOver()

        fun retry() = coordinator.retry()

        fun cancelPreparation() = coordinator.cancelPreparation()

        fun onHostStarted(): Boolean = coordinator.onHostStarted()

        fun onClockChanged() = coordinator.onClockChanged()

        /** The player went out of sight (Home, another app, the TV turned off): the show pauses where it is. */
        fun onHostStopped() = coordinator.onHostStopped()

        /** A tap on the slide: a playing show pauses, a paused one plays on. */
        fun togglePause() {
            when (coordinator.state.value.phase) {
                SessionPhase.Playing -> coordinator.pause()
                SessionPhase.Paused -> coordinator.resume()
                else -> Unit
            }
        }

        /** Brings up the leave dialog; a playing show pauses under it. */
        fun askToLeave(fromPlaying: Boolean) {
            // The request goes first, so the show is never paused without it and the overlay never flashes.
            leave.value = LeaveRequest(fromPlaying)
            if (fromPlaying) coordinator.pause()
        }

        /** Stay (or Back on the dialog): the show is as it was before the dialog came up. */
        fun stay() {
            if (leave.value?.fromPlaying == true) coordinator.resume()
            leave.value = null
        }

        /** Pause for later: the show stays paused where it is, to pick up from the main menu. */
        fun pauseForLater() {
            coordinator.pause()
            leave.value = null
        }

        /** Stop: the trivia ends, and its session goes. */
        fun stop() {
            leave.value = null
            manualTransition.value = false
            coordinator.stop()
        }

        /** Jumps straight from active trivia into the Pre-Movie Cinema Transition. */
        fun startTransitionNow() {
            leave.value = null
            manualTransition.value = true
            coordinator.skipToMovieTime()
        }

        private companion object {
            // Long enough to outlast a screen being made again, short enough to stop soon after it goes.
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
