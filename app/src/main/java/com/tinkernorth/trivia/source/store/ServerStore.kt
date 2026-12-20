// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.trivia.architecture.abstracts.AbstractStateSource
import com.tinkernorth.trivia.core.net.DEFAULT_SERVER_ADDRESS
import com.tinkernorth.trivia.core.net.ServerAddress
import com.tinkernorth.trivia.core.net.normaliseServerAddress
import com.tinkernorth.trivia.di.AllowCleartext
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The server the app loads trivia from (docs/api.md, "The server address"): the [address] in its
 * normalised form, and the [catalogUrl] it leads to.
 */
data class ServerState(
    val address: String,
    val catalogUrl: String,
) {
    /** True for northern-reel.tinkernorth.com, however it was typed. */
    val isDefault: Boolean get() = catalogUrl == DEFAULT_SERVER.catalogUrl
}

/** The server the app uses until the host picks another. */
val DEFAULT_SERVER = ServerState(address = DEFAULT_SERVER_ADDRESS, catalogUrl = "$DEFAULT_SERVER_ADDRESS/v1/catalog.json")

/**
 * The server the host picked, kept in the cloud-backed user preferences so it comes back with a restored
 * device. Only usable addresses are stored, in their normalised form. A stored value this build cannot
 * use reads as the default server: a debug build's plain http address restored into a release build,
 * or a damaged file.
 */
@Singleton
class ServerStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @param:AllowCleartext private val allowCleartext: Boolean,
    ) : AbstractStateSource<ServerState>(
            initialState = readServerState(context, allowCleartext),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        val isDefault: Boolean get() = state.value.isDefault

        /**
         * Makes [input] the server when it is a usable address, and returns what normaliseServerAddress made
         * of it. An Invalid address changes nothing, so the server dialog can say what to fix and stay open.
         * An address that leads to the default server's catalog is the default server.
         */
        fun setAddress(input: String): ServerAddress {
            val normalised = normaliseServerAddress(input, allowCleartext)
            if (normalised is ServerAddress.Valid) save(ServerState(normalised.address, normalised.catalogUrl))
            return normalised
        }

        fun resetToDefault() {
            prefs.edit { remove(KEY_SERVER_ADDRESS) }
            setState(DEFAULT_SERVER)
        }

        // The default is never stored, so it reads the same whichever way the host typed it.
        private fun save(server: ServerState) {
            if (server.isDefault) {
                resetToDefault()
                return
            }
            prefs.edit { putString(KEY_SERVER_ADDRESS, server.address) }
            setState(server)
        }

        companion object {
            // Storage keys are user-facing through cloud backup of user_preferences.xml; renaming one is
            // a schema migration.
            const val PREFS_NAME = "user_preferences"
            const val KEY_SERVER_ADDRESS = "server_address"
        }
    }

/** The server a stored address stands for: the default when nothing usable is stored. */
internal fun serverStateFromStorage(
    stored: String?,
    allowCleartext: Boolean,
): ServerState {
    val valid = stored?.let { normaliseServerAddress(it, allowCleartext) } as? ServerAddress.Valid ?: return DEFAULT_SERVER
    return ServerState(valid.address, valid.catalogUrl)
}

private fun readServerState(
    context: Context,
    allowCleartext: Boolean,
): ServerState {
    val prefs = context.getSharedPreferences(ServerStore.PREFS_NAME, Context.MODE_PRIVATE)
    // A value of another type under the key, which only a damaged file can hold, makes getString throw.
    val stored =
        try {
            prefs.getString(ServerStore.KEY_SERVER_ADDRESS, null)
        } catch (_: ClassCastException) {
            null
        }
    return serverStateFromStorage(stored, allowCleartext)
}
