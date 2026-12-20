// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.trivia.architecture.abstracts.AbstractStateSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** First-run welcome and Connections notice progress stored in user preferences. */
data class OnboardingState(
    val welcomeCompleted: Boolean = false,
    val connectionsNoticeDismissed: Boolean = false,
)

/**
 * Tracks whether the host has completed the first-run welcome guide or dismissed the quiet
 * Connections notice on the home screen. Backed by `user_preferences` so choices restore cleanly
 * across devices via cloud backup without disturbing slideshow preferences.
 */
@Singleton
class OnboardingStore internal constructor(
    private val prefs: SharedPreferences,
) : AbstractStateSource<OnboardingState>(
        initialState = readOnboardingState(prefs),
    ) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    /** Marks the first-run welcome guide as completed so future launches open straight to Home. */
    fun markWelcomeCompleted() {
        if (state.value.welcomeCompleted) return
        prefs.edit { putBoolean(KEY_WELCOME_COMPLETED, true) }
        setState { it.copy(welcomeCompleted = true) }
    }

    /** Dismisses the quiet Connections notice card on the home screen permanently. */
    fun dismissConnectionsNotice() {
        if (state.value.connectionsNoticeDismissed) return
        prefs.edit { putBoolean(KEY_CONNECTIONS_NOTICE_DISMISSED, true) }
        setState { it.copy(connectionsNoticeDismissed = true) }
    }

    companion object {
        // Stored in cloud-backed user_preferences.xml; do not rename existing keys.
        const val PREFS_NAME = "user_preferences"
        const val KEY_WELCOME_COMPLETED = "onboarding_welcome_completed"
        const val KEY_CONNECTIONS_NOTICE_DISMISSED = "onboarding_connections_notice_dismissed"
    }
}

private fun readOnboardingState(prefs: SharedPreferences): OnboardingState =
    OnboardingState(
        welcomeCompleted = prefs.flagOrFalse(OnboardingStore.KEY_WELCOME_COMPLETED),
        connectionsNoticeDismissed = prefs.flagOrFalse(OnboardingStore.KEY_CONNECTIONS_NOTICE_DISMISSED),
    )

private fun SharedPreferences.flagOrFalse(key: String): Boolean =
    try {
        if (contains(key)) getBoolean(key, false) else false
    } catch (_: ClassCastException) {
        false
    }
