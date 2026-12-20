// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.di

import com.tinkernorth.trivia.core.sources.MediaSourceProvider
import com.tinkernorth.trivia.source.sources.JellyfinSourceAdapter
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * Multibinding module that registers [MediaSourceProvider] implementations into the shared
 * `Set<MediaSourceProvider>` consumed by `MediaSourceHub`. Additional sources contribute their own
 * `@Binds @IntoSet` bindings in dedicated modules without modifying existing providers.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SourcesModule {
    @Binds
    @IntoSet
    abstract fun bindJellyfinSourceProvider(provider: JellyfinSourceAdapter): MediaSourceProvider
}
