// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.di

import android.content.Context
import com.tinkernorth.trivia.BuildConfig
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.core.stremio.StremioClient
import com.tinkernorth.trivia.source.stremio.StremioRepository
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
 * Wires the Stremio addon HTTP client and binds [StremioRepository] into the shared
 * `Set<MediaSourceProvider>` multibinding consumed by `MediaSourceHub`.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class StremioModule {
    @Binds
    @IntoSet
    abstract fun bindStremioSourceProvider(provider: StremioRepository): MediaSourceProvider

    companion object {
        @Provides
        @Singleton
        fun provideStremioClient(
            json: Json,
            @ApplicationContext context: Context,
        ): StremioClient =
            StremioClient(
                json = json,
                appVersion = BuildConfig.VERSION_NAME,
                localNetworkAllowed = { hasLocalNetworkPermission(context) },
            )
    }
}
