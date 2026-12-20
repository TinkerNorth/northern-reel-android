// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.media

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import android.util.Log
import android.util.LruCache
import com.tinkernorth.trivia.core.media.bitmapCacheBytes
import com.tinkernorth.trivia.core.media.isWithinPixelLimits
import com.tinkernorth.trivia.core.media.sampleSizeFor
import com.tinkernorth.trivia.core.session.PictureSlot
import com.tinkernorth.trivia.core.session.SlidePicture
import com.tinkernorth.trivia.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.FutureTask
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Every picture a slide draws is decoded here, within what a TV with 1 or 2 GB can afford: the size is
 * read first and a picture over 4096 pixels a side or 16 million pixels is refused before a pixel is
 * decoded, slide pictures are sampled to their place on the artboard, and decoded pictures stay
 * in a cache sized in bytes. Only the current slide and the next are decoded ahead.
 */
@Singleton
class BitmapLoader
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val scope: CoroutineScope,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) {
        private val cache = DecodedCache(bitmapCacheBytes(memoryClassOf(context)))
        private val sizes = SlidePictureSize(context.resources)
        private val inFlight = ConcurrentHashMap<BitmapRequest, FutureTask<Bitmap?>>()
        private val decodeLock = Any()
        private val screenWidthPx: Int
        private val screenHeightPx: Int
        private val lock = Any()
        private var prefetching: Job? = null

        init {
            // Slides are landscape whichever way the device is held, so the long side is the width.
            val metrics = context.resources.displayMetrics
            screenWidthPx = maxOf(metrics.widthPixels, metrics.heightPixels)
            screenHeightPx = minOf(metrics.widthPixels, metrics.heightPixels)
        }

        /**
         * The picture in [file], decoded to cover [widthPx] by [heightPx], or null when it is missing, does
         * not decode or breaks the pixel limits. A decoded copy that is at least that detailed is reused.
         * BLOCKS: call it on the IO dispatcher.
         */
        fun load(
            file: File,
            widthPx: Int = screenWidthPx,
            heightPx: Int = screenHeightPx,
        ): Bitmap? =
            synchronized(decodeLock) {
                // A cover keeps its most detailed decode for cards that ask for it again.
                val key = coverKey(file)
                val cached = cache.get(key)
                if (cached != null && cached.sampleSize <= sampleSizeFor(cached.sourceWidth, cached.sourceHeight, widthPx, heightPx)) {
                    return@synchronized cached.bitmap
                }
                decode(BitmapRequest(file, widthPx, heightPx))?.also { cache.put(key, it) }?.bitmap
            }

        /** Installs a fully decoded cover and its bitmap together. A failure preserves the previous file. Call on IO. */
        internal fun replace(
            candidate: File,
            destination: File,
            widthPx: Int,
            heightPx: Int,
        ): Bitmap? =
            synchronized(decodeLock) {
                val decoded = decode(BitmapRequest(candidate, widthPx, heightPx)) ?: return@synchronized null
                if (!candidate.renameTo(destination)) return@synchronized null
                cache.put(coverKey(destination), decoded)
                decoded.bitmap
            }

        fun peek(file: File): Bitmap? = cache.get(coverKey(file))?.bitmap

        fun request(
            file: File,
            slot: PictureSlot,
        ): BitmapRequest = sizes.request(file, slot)

        fun peek(request: BitmapRequest): Bitmap? = cache.get(request)?.bitmap

        /** The UI and prefetch share each in-flight decode, even when the result is larger than the cache. */
        fun load(request: BitmapRequest): Bitmap? {
            peek(request)?.let { return it }
            val task =
                FutureTask {
                    // Decode one file at a time, so the eight images of a row never allocate together.
                    synchronized(decodeLock) {
                        peek(request) ?: decode(request)?.also { cache.put(request, it) }?.bitmap
                    }
                }
            val existing = inFlight.putIfAbsent(request, task)
            if (existing != null) return existing.get()
            return try {
                task.run()
                task.get()
            } finally {
                inFlight.remove(request, task)
            }
        }

        fun prefetch(
            folder: File,
            pictures: List<SlidePicture>,
        ) {
            synchronized(lock) {
                prefetching?.cancel()
                prefetching =
                    scope.launch(io) {
                        for (picture in pictures) {
                            ensureActive()
                            load(request(File(folder, picture.name), picture.slot))
                        }
                    }
            }
        }

        private fun coverKey(file: File): BitmapRequest = BitmapRequest(file, 0, 0)

        private fun decode(request: BitmapRequest): Decoded? {
            val file = request.file
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val sourceWidth = bounds.outWidth
            val sourceHeight = bounds.outHeight
            if (!isWithinPixelLimits(sourceWidth, sourceHeight)) {
                Log.w(TAG, "picture ${file.name} refused: ${sourceWidth}x$sourceHeight")
                return null
            }
            val sampleSize = sampleSizeFor(sourceWidth, sourceHeight, request.widthPx, request.heightPx, request.fitInside)
            val options =
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
                    }
                }
            val bitmap =
                try {
                    BitmapFactory.decodeFile(file.path, options)
                } catch (e: OutOfMemoryError) {
                    // Within the limits but still too much for this heap right now: make room and skip it.
                    Log.w(TAG, "picture ${file.name} did not fit in memory", e)
                    cache.evictAll()
                    null
                }
            if (bitmap == null) Log.w(TAG, "picture ${file.name} did not decode")
            return bitmap?.let { Decoded(it, sourceWidth, sourceHeight, sampleSize) }
        }
    }

private class Decoded(
    val bitmap: Bitmap,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val sampleSize: Int,
)

private class DecodedCache(
    maxBytes: Int,
) : LruCache<BitmapRequest, Decoded>(maxBytes.coerceAtLeast(1)) {
    override fun sizeOf(
        key: BitmapRequest,
        value: Decoded,
    ): Int = value.bitmap.allocationByteCount
}

private fun memoryClassOf(context: Context): Int = context.getSystemService(ActivityManager::class.java)?.memoryClass ?: 0

private const val TAG = "BitmapLoader"
