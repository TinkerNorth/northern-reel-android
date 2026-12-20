// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.di

import android.content.Context
import com.tinkernorth.trivia.BuildConfig
import com.tinkernorth.trivia.core.localmedia.WebDavClient
import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.source.localmedia.DeviceVideoScanner
import com.tinkernorth.trivia.source.localmedia.DeviceVideoScannerGateway
import com.tinkernorth.trivia.source.localmedia.LocalMediaRepository
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/**
 * Wires the WebDAV NAS client, binds [DeviceVideoScanner] to [DeviceVideoScannerGateway], and
 * binds [LocalMediaRepository] into the shared `Set<MediaSourceProvider>` multibinding consumed by
 * `MediaSourceHub`.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LocalMediaModule {
    @Binds
    @Singleton
    abstract fun bindDeviceVideoScanner(scanner: DeviceVideoScanner): DeviceVideoScannerGateway

    @Binds
    @IntoSet
    abstract fun bindLocalMediaSourceProvider(provider: LocalMediaRepository): MediaSourceProvider

    companion object {
        @Provides
        @Singleton
        fun provideWebDavClient(
            @ApplicationContext context: Context,
        ): WebDavClient =
            WebDavClient(
                appVersion = BuildConfig.VERSION_NAME,
                localNetworkAllowed = { hasLocalNetworkPermission(context) },
            )
    }
}
