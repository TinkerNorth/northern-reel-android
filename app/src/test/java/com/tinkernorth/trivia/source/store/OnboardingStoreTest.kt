// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.store

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingStoreTest {
    @Test
    fun `fresh install defaults to incomplete welcome and visible connections notice in user_preferences`() {
        val (context, _) = mapBackedPrefs()

        val store = OnboardingStore(context)

        assertEquals(OnboardingState(welcomeCompleted = false, connectionsNoticeDismissed = false), store.state.value)
        verifyOnlyPrefsFile(context, USER_PREFERENCES_FILE)
    }

    @Test
    fun `welcome completion and connections notice dismissal persist independently and reload cleanly`() {
        val (context, backing) = mapBackedPrefs()
        val store = OnboardingStore(context)

        store.markWelcomeCompleted()
        assertTrue(store.state.value.welcomeCompleted)
        assertFalse(store.state.value.connectionsNoticeDismissed)
        assertEquals(true, backing[OnboardingStore.KEY_WELCOME_COMPLETED])
        assertFalse(backing.containsKey(OnboardingStore.KEY_CONNECTIONS_NOTICE_DISMISSED))

        store.dismissConnectionsNotice()
        assertEquals(OnboardingState(welcomeCompleted = true, connectionsNoticeDismissed = true), store.state.value)
        assertEquals(true, backing[OnboardingStore.KEY_CONNECTIONS_NOTICE_DISMISSED])

        val reopened = OnboardingStore(context)
        assertEquals(OnboardingState(welcomeCompleted = true, connectionsNoticeDismissed = true), reopened.state.value)
    }

    @Test
    fun `marking welcome completed and dismissing notice are idempotent`() {
        val (context, backing) = mapBackedPrefs()
        val prefs = context.getSharedPreferences(OnboardingStore.PREFS_NAME, Context.MODE_PRIVATE)
        val store = OnboardingStore(prefs)

        store.markWelcomeCompleted()
        store.markWelcomeCompleted()
        store.dismissConnectionsNotice()
        store.dismissConnectionsNotice()

        assertEquals(OnboardingState(welcomeCompleted = true, connectionsNoticeDismissed = true), store.state.value)
        assertEquals(
            mapOf(
                OnboardingStore.KEY_WELCOME_COMPLETED to true,
                OnboardingStore.KEY_CONNECTIONS_NOTICE_DISMISSED to true,
            ),
            backing.toMap(),
        )
    }

    @Test
    fun `corrupt preference types read safely as false and can be overwritten cleanly`() {
        val damaged =
            mutableMapOf<String, Any?>(
                OnboardingStore.KEY_WELCOME_COMPLETED to "yes",
                OnboardingStore.KEY_CONNECTIONS_NOTICE_DISMISSED to 1,
            )
        val (context, backing) = mapBackedPrefs(damaged)

        val store = OnboardingStore(context)
        assertEquals(OnboardingState(welcomeCompleted = false, connectionsNoticeDismissed = false), store.state.value)

        store.markWelcomeCompleted()
        store.dismissConnectionsNotice()
        assertEquals(OnboardingState(welcomeCompleted = true, connectionsNoticeDismissed = true), store.state.value)
        assertEquals(true, backing[OnboardingStore.KEY_WELCOME_COMPLETED])
        assertEquals(true, backing[OnboardingStore.KEY_CONNECTIONS_NOTICE_DISMISSED])
    }
}
