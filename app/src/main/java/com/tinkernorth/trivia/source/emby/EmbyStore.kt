// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.emby

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.trivia.architecture.abstracts.AbstractStateSource
import com.tinkernorth.trivia.core.emby.EmbyServerConfig
import com.tinkernorth.trivia.core.emby.EmbyUrlNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Current Emby connection state persisted across app launches. */
sealed interface EmbyConnectionState {
    data object Disconnected : EmbyConnectionState

    data class Connected(
        val config: EmbyServerConfig,
    ) : EmbyConnectionState
}

/**
 * Persists Emby server credentials and a stable per-device UUID in a dedicated `emby_connection`
 * SharedPreferences file.
 */
@Singleton
class EmbyStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) : AbstractStateSource<EmbyConnectionState>(
            initialState = readEmbyConnectionState(context, json),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        private val deviceIdLock = Any()

        /** Saves an authenticated Emby server configuration and publishes [EmbyConnectionState.Connected]. */
        fun saveConnection(config: EmbyServerConfig) {
            val encoded = json.encodeToString(config)
            prefs.edit {
                putString(KEY_SERVER_CONFIG, encoded)
                if (config.deviceId.isNotBlank()) {
                    putString(KEY_DEVICE_ID, config.deviceId)
                }
            }
            setState(EmbyConnectionState.Connected(config))
        }

        /** Disconnects from Emby, clearing stored credentials while preserving [deviceId]. */
        fun disconnect() {
            prefs.edit {
                remove(KEY_SERVER_CONFIG)
            }
            setState(EmbyConnectionState.Disconnected)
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
            const val PREFS_NAME = "emby_connection"
            const val KEY_SERVER_CONFIG = "server_config"
            const val KEY_DEVICE_ID = "device_id"
        }
    }

private fun readEmbyConnectionState(
    context: Context,
    json: Json,
): EmbyConnectionState {
    val prefs = context.getSharedPreferences(EmbyStore.PREFS_NAME, Context.MODE_PRIVATE)
    val raw = readStringSafely(prefs, EmbyStore.KEY_SERVER_CONFIG)
    return parseValidEmbyConfig(raw, json)?.let(EmbyConnectionState::Connected)
        ?: EmbyConnectionState.Disconnected
}

private fun parseValidEmbyConfig(
    raw: String?,
    json: Json,
): EmbyServerConfig? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val config =
        try {
            json.decodeFromString<EmbyServerConfig>(text)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    val validUrl = EmbyUrlNormalizer.normalizeOrNull(config.serverUrl) != null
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
