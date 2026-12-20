// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.jellyfin

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.trivia.architecture.abstracts.AbstractStateSource
import com.tinkernorth.trivia.core.jellyfin.JellyfinServerConfig
import com.tinkernorth.trivia.core.jellyfin.JellyfinUrlNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Current Jellyfin connection mode persisted across app launches. */
sealed interface JellyfinConnectionState {
    data object Disconnected : JellyfinConnectionState

    data object DemoMode : JellyfinConnectionState

    data class Connected(
        val config: JellyfinServerConfig,
    ) : JellyfinConnectionState
}

/**
 * Persists Jellyfin server credentials and a stable per-device UUID in a dedicated `jellyfin_store`
 * SharedPreferences file excluded from cloud backup so access tokens never leave the device.
 */
@Singleton
class JellyfinStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) : AbstractStateSource<JellyfinConnectionState>(
            initialState = readConnectionState(context, json),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        private val deviceIdLock = Any()

        /** Saves an authenticated Jellyfin server configuration and publishes [JellyfinConnectionState.Connected]. */
        fun saveConnection(config: JellyfinServerConfig) {
            val encoded = json.encodeToString(config)
            prefs.edit {
                putString(KEY_MODE, MODE_CONNECTED)
                putString(KEY_SERVER_CONFIG, encoded)
                if (config.deviceId.isNotBlank()) {
                    putString(KEY_DEVICE_ID, config.deviceId)
                }
            }
            setState(JellyfinConnectionState.Connected(config))
        }

        /** Switches into the bundled CC0 demo library mode and clears stored server credentials. */
        fun enableDemoMode() {
            prefs.edit {
                putString(KEY_MODE, MODE_DEMO)
                remove(KEY_SERVER_CONFIG)
            }
            setState(JellyfinConnectionState.DemoMode)
        }

        /** Disconnects from Jellyfin or Demo mode, clearing stored credentials while preserving [deviceId]. */
        fun disconnect() {
            prefs.edit {
                putString(KEY_MODE, MODE_DISCONNECTED)
                remove(KEY_SERVER_CONFIG)
            }
            setState(JellyfinConnectionState.Disconnected)
        }

        /** Returns this installation's stable random UUID, generating and persisting one on first use. */
        fun deviceId(): String =
            synchronized(deviceIdLock) {
                val existing = readStringSafely(prefs, KEY_DEVICE_ID)?.trim()?.takeIf { it.isNotEmpty() }
                if (existing != null) {
                    existing
                } else {
                    val created = UUID.randomUUID().toString()
                    prefs.edit { putString(KEY_DEVICE_ID, created) }
                    created
                }
            }

        companion object {
            const val PREFS_NAME = "jellyfin_store"
            const val KEY_MODE = "connection_mode"
            const val KEY_SERVER_CONFIG = "server_config"
            const val KEY_DEVICE_ID = "device_id"

            private const val MODE_DISCONNECTED = "disconnected"
            private const val MODE_DEMO = "demo"
            private const val MODE_CONNECTED = "connected"
        }
    }

private fun readConnectionState(
    context: Context,
    json: Json,
): JellyfinConnectionState {
    val prefs = context.getSharedPreferences(JellyfinStore.PREFS_NAME, Context.MODE_PRIVATE)
    return when (readStringSafely(prefs, JellyfinStore.KEY_MODE)) {
        "demo" -> JellyfinConnectionState.DemoMode
        "connected" -> {
            val raw = readStringSafely(prefs, JellyfinStore.KEY_SERVER_CONFIG)
            parseValidConfig(raw, json)?.let(JellyfinConnectionState::Connected)
                ?: JellyfinConnectionState.Disconnected
        }
        else -> JellyfinConnectionState.Disconnected
    }
}

private fun parseValidConfig(
    raw: String?,
    json: Json,
): JellyfinServerConfig? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val config =
        try {
            json.decodeFromString<JellyfinServerConfig>(text)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    val validUrl = JellyfinUrlNormalizer.normalizeOrNull(config.serverUrl) != null
    val validCredentials =
        config.userId.isNotBlank() &&
            config.accessToken.isNotBlank() &&
            config.deviceId.isNotBlank()
    return config.takeIf { validUrl && validCredentials }
}

private fun readStringSafely(
    prefs: SharedPreferences,
    key: String,
): String? =
    try {
        prefs.getString(key, null)
    } catch (_: ClassCastException) {
        null
    }
