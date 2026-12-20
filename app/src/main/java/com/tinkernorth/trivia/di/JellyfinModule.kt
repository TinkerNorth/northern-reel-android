// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.di

import android.content.Context
import com.tinkernorth.trivia.BuildConfig
import com.tinkernorth.trivia.core.jellyfin.JellyfinClient
import com.tinkernorth.trivia.source.jellyfin.JellyfinDiscoveryGateway
import com.tinkernorth.trivia.source.jellyfin.UdpJellyfinDiscovery
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.serialization.json.Json
import javax.inject.Singleton

/** Wires the Jellyfin HTTP client and UDP LAN discovery gateway into the application singleton graph. */
@Module
@InstallIn(SingletonComponent::class)
object JellyfinModule {
    @Provides
    @Singleton
    fun provideJellyfinClient(
        json: Json,
        @ApplicationContext context: Context,
    ): JellyfinClient =
        JellyfinClient(
            json = json,
            appVersion = BuildConfig.VERSION_NAME,
            localNetworkAllowed = { hasLocalNetworkPermission(context) },
        )

    @Provides
    @Singleton
    fun provideJellyfinDiscoveryGateway(
        json: Json,
        @ApplicationContext context: Context,
        @IoDispatcher io: CoroutineDispatcher,
        clock: MonotonicClock,
    ): JellyfinDiscoveryGateway =
        UdpJellyfinDiscovery(
            json = json,
            io = io,
            clock = clock,
            localNetworkAllowed = { hasLocalNetworkPermission(context) },
        )
}
