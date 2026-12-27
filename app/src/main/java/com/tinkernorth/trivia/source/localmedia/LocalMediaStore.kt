// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.localmedia

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.trivia.architecture.abstracts.AbstractStateSource
import com.tinkernorth.trivia.core.localmedia.LocalMediaConfig
import com.tinkernorth.trivia.core.localmedia.WebDavUrlNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Current Local Storage / USB / WebDAV NAS source configuration and activation state. */
data class LocalMediaConnectionState(
    val enabled: Boolean = false,
    val config: LocalMediaConfig = LocalMediaConfig(),
) {
    /** True when the local media source is enabled and at least one source (device/USB or WebDAV) is active. */
    val isConnected: Boolean
        get() = enabled && (config.deviceScanEnabled || config.hasWebDav())
}

/**
 * Persists [LocalMediaConfig] and the enabled flag in a dedicated `local_media_connection`
 * SharedPreferences file excluded from cloud backup so NAS credentials never leave the device.
 */
@Singleton
class LocalMediaStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) : AbstractStateSource<LocalMediaConnectionState>(
            initialState = readConnectionState(context, json),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        /** Enables local/USB device scanning while preserving any existing WebDAV configuration. */
        fun enableDeviceLibrary() {
            val updated = state.value.config.copy(deviceScanEnabled = true)
            save(enabled = true, config = updated)
        }

        /** Persists a verified WebDAV folder configuration and enables the local media source. */
        fun saveWebDav(
            normalizedUrl: String,
            username: String,
            password: String,
            label: String?,
        ): LocalMediaConfig {
            val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() } ?: WebDavUrlNormalizer.defaultLabelFor(normalizedUrl)
            val preserveDeviceScan = if (state.value.enabled) state.value.config.deviceScanEnabled else false
            val updated =
                state.value.config.copy(
                    deviceScanEnabled = preserveDeviceScan,
                    webDavUrl = normalizedUrl,
                    webDavUsername = username,
                    webDavPassword = password,
                    webDavLabel = cleanLabel,
                )
            save(enabled = true, config = updated)
            return updated
        }

        /** Updates whether on-device / mounted USB scanning is included in the local library. */
        fun setDeviceScanEnabled(deviceScanEnabled: Boolean) {
            val updated = state.value.config.copy(deviceScanEnabled = deviceScanEnabled)
            val keepEnabled = state.value.enabled && (updated.deviceScanEnabled || updated.hasWebDav())
            save(enabled = keepEnabled, config = updated)
        }

        /** Clears WebDAV credentials and URL while preserving device scanning if still active. */
        fun clearWebDav() {
            val updated =
                state.value.config.copy(
                    webDavUrl = null,
                    webDavUsername = "",
                    webDavPassword = "",
                    webDavLabel = null,
                )
            val keepEnabled = state.value.enabled && updated.deviceScanEnabled
            save(enabled = keepEnabled, config = updated)
        }

        /** Disables the local media source and wipes stored WebDAV credentials. */
        fun disconnect() {
            prefs.edit {
                remove(KEY_ENABLED)
                remove(KEY_CONFIG)
            }
            setState(LocalMediaConnectionState(enabled = false, config = LocalMediaConfig()))
        }

        private fun save(
            enabled: Boolean,
            config: LocalMediaConfig,
        ) {
            val encoded = json.encodeToString(config)
            prefs.edit {
                putBoolean(KEY_ENABLED, enabled)
                putString(KEY_CONFIG, encoded)
            }
            setState(LocalMediaConnectionState(enabled = enabled, config = config))
        }

        companion object {
            const val PREFS_NAME = "local_media_connection"
            const val KEY_ENABLED = "local_media_enabled"
            const val KEY_CONFIG = "local_media_config"
        }
    }

private fun readConnectionState(
    context: Context,
    json: Json,
): LocalMediaConnectionState {
    val prefs = context.getSharedPreferences(LocalMediaStore.PREFS_NAME, Context.MODE_PRIVATE)
    val enabled = readBooleanSafely(prefs, LocalMediaStore.KEY_ENABLED)
    val rawConfig = readStringSafely(prefs, LocalMediaStore.KEY_CONFIG)
    val config = parseValidConfig(rawConfig, json) ?: LocalMediaConfig()
    val effectiveEnabled = enabled && (config.deviceScanEnabled || config.hasWebDav())
    return LocalMediaConnectionState(enabled = effectiveEnabled, config = config)
}

private fun parseValidConfig(
    raw: String?,
    json: Json,
): LocalMediaConfig? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val decoded =
        try {
            json.decodeFromString<LocalMediaConfig>(text)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    val rawUrl = decoded.webDavUrl?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedUrl = rawUrl?.let(WebDavUrlNormalizer::normalizeOrNull)
    return if (rawUrl != null && normalizedUrl == null) {
        decoded.copy(
            webDavUrl = null,
            webDavUsername = "",
            webDavPassword = "",
            webDavLabel = null,
        )
    } else {
        decoded.copy(
            webDavUrl = normalizedUrl,
            webDavLabel =
                normalizedUrl?.let { url ->
                    decoded.webDavLabel?.trim()?.takeIf { it.isNotEmpty() } ?: WebDavUrlNormalizer.defaultLabelFor(url)
                },
        )
    }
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

private fun readBooleanSafely(
    prefs: SharedPreferences,
    key: String,
): Boolean =
    try {
        prefs.getBoolean(key, false)
    } catch (_: ClassCastException) {
        false
    }
