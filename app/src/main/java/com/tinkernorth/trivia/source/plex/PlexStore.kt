// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.plex

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.trivia.architecture.abstracts.AbstractStateSource
import com.tinkernorth.trivia.core.plex.PlexServerConfig
import com.tinkernorth.trivia.core.plex.PlexUrlNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Current Plex Media Server connection state persisted across app launches. */
sealed interface PlexConnectionState {
    data object Disconnected : PlexConnectionState

    data class Connected(
        val config: PlexServerConfig,
    ) : PlexConnectionState
}

/**
 * Persists authenticated Plex server configuration and a stable per-installation
 * `X-Plex-Client-Identifier` UUID in a dedicated `plex_connection` SharedPreferences file.
 */
@Singleton
class PlexStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) : AbstractStateSource<PlexConnectionState>(
            initialState = readConnectionState(context, json),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        private val clientIdLock = Any()

        /** Saves an authenticated [PlexServerConfig] and publishes [PlexConnectionState.Connected]. */
        fun saveConnection(config: PlexServerConfig) {
            val encoded = json.encodeToString(config)
            prefs.edit {
                putString(KEY_SERVER_CONFIG, encoded)
                if (config.clientIdentifier.isNotBlank()) {
                    putString(KEY_CLIENT_IDENTIFIER, config.clientIdentifier)
                }
            }
            setState(PlexConnectionState.Connected(config))
        }

        /** Disconnects from Plex, clearing stored server credentials while preserving [clientIdentifier]. */
        fun disconnect() {
            prefs.edit {
                remove(KEY_SERVER_CONFIG)
            }
            setState(PlexConnectionState.Disconnected)
        }

        /** Returns this installation's stable Plex client UUID, generating and persisting one on first use. */
        fun clientIdentifier(): String =
            synchronized(clientIdLock) {
                val existing = readStringSafely(prefs, KEY_CLIENT_IDENTIFIER)?.trim()?.takeIf { it.isNotEmpty() }
                if (existing != null) {
                    existing
                } else {
                    val created = UUID.randomUUID().toString()
                    prefs.edit { putString(KEY_CLIENT_IDENTIFIER, created) }
                    created
                }
            }

        companion object {
            const val PREFS_NAME = "plex_connection"
            const val KEY_SERVER_CONFIG = "server_config"
            const val KEY_CLIENT_IDENTIFIER = "client_identifier"
        }
    }

private fun readConnectionState(
    context: Context,
    json: Json,
): PlexConnectionState {
    val prefs = context.getSharedPreferences(PlexStore.PREFS_NAME, Context.MODE_PRIVATE)
    val raw = readStringSafely(prefs, PlexStore.KEY_SERVER_CONFIG)
    return parseValidConfig(raw, json)?.let(PlexConnectionState::Connected)
        ?: PlexConnectionState.Disconnected
}

private fun parseValidConfig(
    raw: String?,
    json: Json,
): PlexServerConfig? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val config =
        try {
            json.decodeFromString<PlexServerConfig>(text)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    val validUrl = PlexUrlNormalizer.normalizeOrNull(config.serverUrl) != null
    val validCredentials =
        config.machineIdentifier.isNotBlank() &&
            config.authToken.isNotBlank() &&
            config.clientIdentifier.isNotBlank()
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
