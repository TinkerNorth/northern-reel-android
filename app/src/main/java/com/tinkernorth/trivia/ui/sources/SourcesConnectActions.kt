// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.sources

import com.tinkernorth.trivia.core.emby.EmbyPublicServerInfo
import com.tinkernorth.trivia.core.emby.EmbyResult
import com.tinkernorth.trivia.core.emby.EmbyServerConfig
import com.tinkernorth.trivia.core.jellyfin.JellyfinResult
import com.tinkernorth.trivia.core.jellyfin.JellyfinServerConfig
import com.tinkernorth.trivia.core.jellyfin.PublicServerInfo
import com.tinkernorth.trivia.core.jellyfin.QuickConnectState
import com.tinkernorth.trivia.core.kodi.KodiResult
import com.tinkernorth.trivia.core.kodi.KodiServerConfig
import com.tinkernorth.trivia.core.localmedia.LocalMediaConfig
import com.tinkernorth.trivia.core.localmedia.WebDavResult
import com.tinkernorth.trivia.core.plex.PlexPinState
import com.tinkernorth.trivia.core.plex.PlexResourceServer
import com.tinkernorth.trivia.core.plex.PlexResult
import com.tinkernorth.trivia.core.plex.PlexServerConfig
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import com.tinkernorth.trivia.core.stremio.StremioConfig
import com.tinkernorth.trivia.core.stremio.StremioResult

/** Async callbacks wiring [com.tinkernorth.trivia.ui.menu.JellyfinConnectScreen] to [SourcesConnectViewModel]. */
data class JellyfinConnectActions(
    val onDiscoverServers: () -> Unit,
    val onProbeServer: suspend (String) -> JellyfinResult<PublicServerInfo>,
    val onStartQuickConnect: suspend (String) -> JellyfinResult<QuickConnectState>,
    val onPollQuickConnect: suspend (String, String) -> JellyfinResult<QuickConnectState>,
    val onCompleteQuickConnect: suspend (String, String) -> JellyfinResult<JellyfinServerConfig>,
    val onLoginWithPassword: suspend (String, String, String) -> JellyfinResult<JellyfinServerConfig>,
    val onLoginWithApiKey: suspend (String, String) -> JellyfinResult<JellyfinServerConfig>,
    val onConnected: () -> Unit,
)

/** Async callbacks wiring [PlexConnectPane] to [SourcesConnectViewModel]. */
internal data class PlexConnectActions(
    val onDiscoverLocal: () -> Unit,
    val onStartPin: suspend () -> PlexResult<PlexPinState>,
    val onPollPinAndServers: suspend (Long) -> PlexResult<List<PlexResourceServer>?>,
    val onConnectResource: suspend (PlexResourceServer) -> PlexResult<PlexServerConfig>,
    val onConnectManual: suspend (String, String) -> PlexResult<PlexServerConfig>,
    val onConnected: () -> Unit,
)

/** Async callbacks wiring [EmbyConnectPane] to [SourcesConnectViewModel]. */
internal data class EmbyConnectActions(
    val onDiscoverServers: () -> Unit,
    val onProbeServer: suspend (String) -> EmbyResult<EmbyPublicServerInfo>,
    val onLoginWithPassword: suspend (String, String, String) -> EmbyResult<EmbyServerConfig>,
    val onLoginWithApiKey: suspend (String, String) -> EmbyResult<EmbyServerConfig>,
    val onConnected: () -> Unit,
)

/** Async callbacks wiring [KodiConnectPane] to [SourcesConnectViewModel]. */
internal data class KodiConnectActions(
    val onConnectLocal: suspend () -> KodiResult<KodiServerConfig>,
    val onConnectRemote: suspend (String, String, String) -> KodiResult<KodiServerConfig>,
    val onConnected: () -> Unit,
)

/** Async callbacks wiring [LocalMediaConnectPane] to [SourcesConnectViewModel]. */
internal data class LocalMediaConnectActions(
    val onEnableLocalDevice: () -> Unit,
    val onConnectWebDav: suspend (String, String, String) -> WebDavResult<LocalMediaConfig>,
    val onSelectLocalPlayer: (LocalPlayerTarget) -> Unit,
    val onConnected: () -> Unit,
)

/** Async callbacks wiring [StremioConnectPane] to [SourcesConnectViewModel]. */
internal data class StremioConnectActions(
    val onConnectCinemeta: () -> Unit,
    val onConnectAddon: suspend (String) -> StremioResult<StremioConfig>,
    val onConnected: () -> Unit,
)
