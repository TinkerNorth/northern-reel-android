// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.graphics.scale
import androidx.core.net.toUri
import com.tinkernorth.trivia.core.media.isWithinPixelLimits
import com.tinkernorth.trivia.core.media.sampleSizeFor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.UUID

/**
 * Extracts downsampled frames from local, USB, SAF `content://`, and authenticated remote video
 * URIs via [MediaMetadataRetriever] and persists thumbnails atomically into the artwork disk cache.
 */
internal object LocalVideoThumbnailDecoder {
    fun isVideoThumbUrl(url: String): Boolean = url.startsWith(VIDEO_THUMB_PREFIX, ignoreCase = true)

    fun videoTargetFromUrl(url: String): String? {
        val raw =
            if (isVideoThumbUrl(url)) {
                url.substring(VIDEO_THUMB_PREFIX.length).trim()
            } else {
                url.trim()
            }
        return raw.takeIf { it.isNotEmpty() }
    }

    fun isLocalImageUrl(url: String): Boolean {
        if (!url.startsWith(FILE_URL_PREFIX, ignoreCase = true)) return false
        return extensionOfUrl(url) in LOCAL_IMAGE_EXTENSIONS
    }

    fun isLocalVideoUrl(url: String): Boolean {
        if (url.startsWith(CONTENT_URL_PREFIX, ignoreCase = true)) return true
        if (!url.startsWith(FILE_URL_PREFIX, ignoreCase = true)) return false
        return extensionOfUrl(url) in LOCAL_VIDEO_EXTENSIONS
    }

    fun localFileFromUrl(url: String): File? =
        try {
            val parsed = URI(url)
            val path = parsed.path?.takeIf { it.isNotBlank() } ?: return null
            File(path).takeIf { it.isFile }
        } catch (e: URISyntaxException) {
            Log.w(TAG, "Malformed local artwork URI", e)
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    fun saveBitmapToDiskCache(
        bitmap: Bitmap,
        cacheFile: File,
    ): Boolean {
        val parent = cacheFile.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) return false
        val partial = File(cacheFile.path + ".${UUID.randomUUID()}.part")
        val written =
            try {
                FileOutputStream(partial).use { output ->
                    val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, THUMB_JPEG_QUALITY, output)
                    output.flush()
                    ok && partial.length() > 0L
                }
            } catch (e: IOException) {
                Log.w(TAG, "Thumbnail cache write failed", e)
                false
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Thumbnail cache write skipped for recycled bitmap", e)
                false
            }
        val committed =
            if (written) {
                if (cacheFile.exists()) cacheFile.delete()
                partial.renameTo(cacheFile)
            } else {
                false
            }
        if (!committed) partial.delete()
        return committed
    }

    fun decodeLocalOrVideoBitmap(
        context: Context,
        targetUrl: String,
        maxWidth: Int,
        maxHeight: Int,
        headers: Map<String, String>,
    ): Bitmap? {
        if (targetUrl.startsWith(CONTENT_URL_PREFIX, ignoreCase = true)) {
            val uri = targetUrl.toUri()
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            if (mime?.startsWith("image/", ignoreCase = true) == true) {
                return decodeContentImageBitmap(context, uri, maxWidth, maxHeight)
            }
        }
        return extractVideoThumbnailBitmap(context, targetUrl, maxWidth, maxHeight, headers)
    }

    private fun extensionOfUrl(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        val lastSegment = path.substringAfterLast('/')
        val dot = lastSegment.lastIndexOf('.')
        return if (dot > 0) lastSegment.substring(dot + 1).lowercase() else ""
    }

    private fun decodeContentImageBitmap(
        context: Context,
        uri: Uri,
        maxWidth: Int,
        maxHeight: Int,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: return null
        val sourceWidth = bounds.outWidth
        val sourceHeight = bounds.outHeight
        if (!isWithinPixelLimits(sourceWidth, sourceHeight)) return null
        val sampleSize = sampleSizeFor(sourceWidth, sourceHeight, maxWidth, maxHeight, fitInside = true)
        val options =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
                }
            }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, options)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun extractVideoThumbnailBitmap(
        context: Context,
        targetUrl: String,
        maxWidth: Int,
        maxHeight: Int,
        headers: Map<String, String>,
    ): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            if (!setRetrieverSource(retriever, context, targetUrl, headers)) return null
            val timeUs = selectThumbnailTimeUs(retriever)
            val rawFrame = decodeRetrieverFrame(retriever, timeUs, maxWidth, maxHeight) ?: return null
            scaleBitmapToFit(rawFrame, maxWidth, maxHeight)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Video thumbnail extraction failed", e)
            null
        } catch (e: IOException) {
            Log.w(TAG, "Video thumbnail IO failed", e)
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "Video thumbnail ran out of memory", e)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun setRetrieverSource(
        retriever: MediaMetadataRetriever,
        context: Context,
        targetUrl: String,
        headers: Map<String, String>,
    ): Boolean =
        when {
            targetUrl.startsWith(CONTENT_URL_PREFIX, ignoreCase = true) -> {
                retriever.setDataSource(context, targetUrl.toUri())
                true
            }
            targetUrl.startsWith(FILE_URL_PREFIX, ignoreCase = true) -> {
                val file = localFileFromUrl(targetUrl) ?: return false
                retriever.setDataSource(file.path)
                true
            }
            targetUrl.startsWith("/") -> {
                val file = File(targetUrl).takeIf { it.isFile } ?: return false
                retriever.setDataSource(file.path)
                true
            }
            isRemoteArtworkUrl(targetUrl) -> {
                retriever.setDataSource(targetUrl, headers)
                true
            }
            else -> false
        }

    private fun selectThumbnailTimeUs(retriever: MediaMetadataRetriever): Long {
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        if (durationMs <= 0L) return DEFAULT_VIDEO_THUMB_TIME_US
        val durationUs = durationMs * MICROS_PER_MILLI
        val tenthUs = durationUs / THUMB_DURATION_DIVISOR
        return when {
            tenthUs > MAX_VIDEO_THUMB_TIME_US -> MAX_VIDEO_THUMB_TIME_US
            else -> tenthUs.coerceAtLeast(minOf(MIN_VIDEO_THUMB_TIME_US, durationUs / 2L))
        }
    }

    private fun decodeRetrieverFrame(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        maxWidth: Int,
        maxHeight: Int,
    ): Bitmap? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxWidth, maxHeight)
                ?: retriever.getScaledFrameAtTime(ANY_FRAME_TIME_US, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxWidth, maxHeight)
        } else {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(ANY_FRAME_TIME_US, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }

    private fun scaleBitmapToFit(
        bitmap: Bitmap,
        maxWidth: Int,
        maxHeight: Int,
    ): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0 || (width <= maxWidth && height <= maxHeight)) return bitmap
        val scale = minOf(maxWidth.toFloat() / width.toFloat(), maxHeight.toFloat() / height.toFloat())
        val targetWidth = (width * scale).toInt().coerceAtLeast(1)
        val targetHeight = (height * scale).toInt().coerceAtLeast(1)
        val scaled = bitmap.scale(targetWidth, targetHeight)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private const val TAG = "LocalVideoThumbDecoder"
    private const val VIDEO_THUMB_PREFIX = "video-thumb://"
    private const val FILE_URL_PREFIX = "file://"
    private const val CONTENT_URL_PREFIX = "content://"
    private const val THUMB_JPEG_QUALITY = 88
    private const val MICROS_PER_MILLI = 1_000L
    private const val THUMB_DURATION_DIVISOR = 10L
    private const val MIN_VIDEO_THUMB_TIME_US = 1_000_000L
    private const val DEFAULT_VIDEO_THUMB_TIME_US = 10_000_000L
    private const val MAX_VIDEO_THUMB_TIME_US = 300_000_000L
    private const val ANY_FRAME_TIME_US = -1L
    private val LOCAL_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
    private val LOCAL_VIDEO_EXTENSIONS =
        setOf("mp4", "mkv", "avi", "mov", "m4v", "webm", "ts", "m2ts", "wmv", "flv", "3gp", "mpg", "mpeg", "vob", "ogv")
}
