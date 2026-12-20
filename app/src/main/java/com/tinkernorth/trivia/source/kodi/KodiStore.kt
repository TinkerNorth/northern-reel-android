// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.kodi

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.trivia.architecture.abstracts.AbstractStateSource
import com.tinkernorth.trivia.core.kodi.KodiServerConfig
import com.tinkernorth.trivia.core.kodi.KodiUrlNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Current Kodi JSON-RPC server connection state persisted across app launches. */
sealed interface KodiConnectionState {
    data object Disconnected : KodiConnectionState

    data class Connected(
        val config: KodiServerConfig,
    ) : KodiConnectionState
}

/**
 * Persists the connected Kodi JSON-RPC server configuration in a dedicated `kodi_connection`
 * SharedPreferences file excluded from cloud backup so credentials never leave the device.
 */
@Singleton
class KodiStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) : AbstractStateSource<KodiConnectionState>(
            initialState = readConnectionState(context, json),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        /** Saves [config] to preferences and publishes [KodiConnectionState.Connected]. */
        fun saveConnection(config: KodiServerConfig) {
            val encoded = json.encodeToString(config)
            prefs.edit {
                putString(KEY_SERVER_CONFIG, encoded)
            }
            setState(KodiConnectionState.Connected(config))
        }

        /** Clears stored Kodi credentials and publishes [KodiConnectionState.Disconnected]. */
        fun disconnect() {
            prefs.edit {
                remove(KEY_SERVER_CONFIG)
            }
            setState(KodiConnectionState.Disconnected)
        }

        companion object {
            const val PREFS_NAME = "kodi_connection"
            const val KEY_SERVER_CONFIG = "server_config"
        }
    }

private fun readConnectionState(
    context: Context,
    json: Json,
): KodiConnectionState {
    val prefs = context.getSharedPreferences(KodiStore.PREFS_NAME, Context.MODE_PRIVATE)
    val raw = readStringSafely(prefs, KodiStore.KEY_SERVER_CONFIG)
    return parseValidConfig(raw, json)?.let(KodiConnectionState::Connected)
        ?: KodiConnectionState.Disconnected
}

private fun parseValidConfig(
    raw: String?,
    json: Json,
): KodiServerConfig? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val config =
        try {
            json.decodeFromString<KodiServerConfig>(text)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    val normalizedUrl = KodiUrlNormalizer.normalizeOrNull(config.serverUrl) ?: return null
    val resolvedName = config.serverName.trim().ifEmpty { KodiServerConfig.DEFAULT_SERVER_NAME }
    return config.copy(
        serverUrl = normalizedUrl,
        serverName = resolvedName,
    )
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
