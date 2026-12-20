// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.stremio

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.trivia.architecture.abstracts.AbstractStateSource
import com.tinkernorth.trivia.core.stremio.StremioClient
import com.tinkernorth.trivia.core.stremio.StremioConfig
import com.tinkernorth.trivia.core.stremio.StremioUrlNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Current Stremio addon connection state persisted across app launches. */
sealed interface StremioConnectionState {
    data object Disconnected : StremioConnectionState

    data class Connected(
        val config: StremioConfig,
    ) : StremioConnectionState
}

/**
 * Persists the configured [StremioConfig] (either built-in Cinemeta or a custom Stremio addon) in
 * a dedicated `stremio_connection` SharedPreferences file.
 */
@Singleton
class StremioStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) : AbstractStateSource<StremioConnectionState>(
            initialState = readConnectionState(context, json),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        /** Saves [config] and publishes [StremioConnectionState.Connected]. */
        fun saveConnection(config: StremioConfig) {
            val encoded = json.encodeToString(config)
            prefs.edit {
                putString(KEY_ADDON_CONFIG, encoded)
            }
            setState(StremioConnectionState.Connected(config))
        }

        /** Clears the saved Stremio addon configuration and publishes [StremioConnectionState.Disconnected]. */
        fun disconnect() {
            prefs.edit {
                remove(KEY_ADDON_CONFIG)
            }
            setState(StremioConnectionState.Disconnected)
        }

        companion object {
            const val PREFS_NAME = "stremio_connection"
            const val KEY_ADDON_CONFIG = "addon_config"
        }
    }

private fun readConnectionState(
    context: Context,
    json: Json,
): StremioConnectionState {
    val prefs = context.getSharedPreferences(StremioStore.PREFS_NAME, Context.MODE_PRIVATE)
    val raw = readStringSafely(prefs, StremioStore.KEY_ADDON_CONFIG)
    return parseValidConfig(raw, json)?.let(StremioConnectionState::Connected)
        ?: StremioConnectionState.Disconnected
}

private fun parseValidConfig(
    raw: String?,
    json: Json,
): StremioConfig? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val config =
        try {
            json.decodeFromString<StremioConfig>(text)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    val validUrl = StremioUrlNormalizer.normalizeOrNull(config.addonManifestUrl) != null
    val validFields =
        config.addonName.isNotBlank() &&
            StremioClient.isValidCatalogId(config.catalogId)
    return config.takeIf { validUrl && validFields }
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
