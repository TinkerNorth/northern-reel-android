// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.di

import android.content.Context
import com.tinkernorth.trivia.BuildConfig
import com.tinkernorth.trivia.core.kodi.KodiClient
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.source.kodi.KodiRepository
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
 * Wires the Kodi JSON-RPC client and binds [KodiRepository] into the shared
 * `Set<MediaSourceProvider>` multibinding consumed by `MediaSourceHub`.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class KodiModule {
    @Binds
    @IntoSet
    abstract fun bindKodiSourceProvider(provider: KodiRepository): MediaSourceProvider

    companion object {
        @Provides
        @Singleton
        fun provideKodiClient(
            json: Json,
            @ApplicationContext context: Context,
        ): KodiClient =
            KodiClient(
                json = json,
                appVersion = BuildConfig.VERSION_NAME,
                localNetworkAllowed = { hasLocalNetworkPermission(context) },
            )
    }
}
