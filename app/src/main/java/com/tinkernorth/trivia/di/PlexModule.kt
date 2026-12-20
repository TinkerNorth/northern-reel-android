// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.di

import android.content.Context
import com.tinkernorth.trivia.BuildConfig
import com.tinkernorth.trivia.core.plex.PlexClient
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.source.plex.PlexDiscoveryGateway
import com.tinkernorth.trivia.source.plex.PlexGdmDiscovery
import com.tinkernorth.trivia.source.plex.PlexRepository
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.Json
import javax.inject.Singleton

/** Wires the Plex HTTP client, LAN GDM discovery gateway, and [MediaSourceProvider] multibinding. */
@Module
@InstallIn(SingletonComponent::class)
abstract class PlexModule {
    @Binds
    @Singleton
    abstract fun bindPlexDiscoveryGateway(gateway: PlexGdmDiscovery): PlexDiscoveryGateway

    @Binds
    @IntoSet
    abstract fun bindPlexSourceProvider(provider: PlexRepository): MediaSourceProvider

    companion object {
        @Provides
        @Singleton
        fun providePlexClient(
            json: Json,
            @ApplicationContext context: Context,
        ): PlexClient =
            PlexClient(
                json = json,
                appVersion = BuildConfig.VERSION_NAME,
                localNetworkAllowed = { hasLocalNetworkPermission(context) },
            )
    }
}
