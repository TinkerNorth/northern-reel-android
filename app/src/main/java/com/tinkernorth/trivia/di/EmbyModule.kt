// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.di

import android.content.Context
import com.tinkernorth.trivia.BuildConfig
import com.tinkernorth.trivia.core.emby.EmbyClient
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.source.emby.EmbyDiscovery
import com.tinkernorth.trivia.source.emby.EmbyDiscoveryGateway
import com.tinkernorth.trivia.source.emby.EmbyRepository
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

/**
 * Wires the Emby HTTP client, UDP LAN discovery gateway, and [MediaSourceProvider] multibinding
 * into the application singleton graph.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class EmbyModule {
    @Binds
    @Singleton
    abstract fun bindEmbyDiscoveryGateway(discovery: EmbyDiscovery): EmbyDiscoveryGateway

    @Binds
    @IntoSet
    abstract fun bindEmbySourceProvider(provider: EmbyRepository): MediaSourceProvider

    companion object {
        @Provides
        @Singleton
        fun provideEmbyClient(
            json: Json,
            @ApplicationContext context: Context,
        ): EmbyClient =
            EmbyClient(
                json = json,
                appVersion = BuildConfig.VERSION_NAME,
                localNetworkAllowed = { hasLocalNetworkPermission(context) },
            )
    }
}
