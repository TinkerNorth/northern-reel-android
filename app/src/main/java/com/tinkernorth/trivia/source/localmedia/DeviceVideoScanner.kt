// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.localmedia

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import com.tinkernorth.trivia.core.localmedia.FilenameMovieParser
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceMovie
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** One video discovered on local storage or a mounted USB drive with its `MediaStore` timestamp. */
data class ScannedDeviceVideo(
    val movie: SourceMovie,
    val dateAddedEpochMs: Long = 0L,
)

/** Abstraction over Android `MediaStore` video scanning for deterministic unit tests. */
interface DeviceVideoScannerGateway {
    /** Returns true when runtime storage access for local/USB video scanning has been granted. */
    fun hasStoragePermission(): Boolean = true

    /** Returns movie-candidate videos discovered on internal storage and mounted USB volumes. */
    fun scanVideos(): List<ScannedDeviceVideo>
}

/**
 * Scans Android `MediaStore.Video.Media.EXTERNAL_CONTENT_URI` (covering internal Movies/Downloads
 * and mounted USB storage volumes indexed by Android TV) into unified [SourceMovie] entries.
 *
 * Gracefully catches [SecurityException] when storage permission has not yet been granted and
 * returns an empty list instead of crashing.
 */
@Singleton
class DeviceVideoScanner
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : DeviceVideoScannerGateway {
        override fun hasStoragePermission(): Boolean = DeviceVideoScanner.hasStoragePermission(context)

        override fun scanVideos(): List<ScannedDeviceVideo> =
            try {
                context.contentResolver
                    .query(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        PROJECTION,
                        null,
                        null,
                        SORT_ORDER,
                    )?.use(::readVideosFromCursor)
                    .orEmpty()
            } catch (e: SecurityException) {
                Log.w(TAG, "Storage permission not granted for local video scan", e)
                emptyList()
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "MediaStore query rejected", e)
                emptyList()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "MediaStore query failed", e)
                emptyList()
            }

        private fun readVideosFromCursor(cursor: Cursor): List<ScannedDeviceVideo> {
            val idCol = cursor.getColumnIndex(MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
            val titleCol = cursor.getColumnIndex(MediaStore.Video.Media.TITLE)
            val durationCol = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
            val widthCol = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
            val heightCol = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
            val dateAddedCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
            val sizeCol = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
            if (idCol < 0) return emptyList()

            val results = ArrayList<ScannedDeviceVideo>(cursor.count.coerceAtLeast(0))
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 1L
                val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty().trim() else ""
                val fallbackTitle = if (titleCol >= 0) cursor.getString(titleCol).orEmpty().trim() else ""
                if (size <= 0L || (displayName.isEmpty() && fallbackTitle.isEmpty())) continue
                if (displayName.isNotEmpty() && '.' in displayName && !FilenameMovieParser.isSupportedVideoFile(displayName)) {
                    continue
                }
                val durationMs = if (durationCol >= 0) cursor.getLong(durationCol) else 0L
                val width = if (widthCol >= 0) cursor.getInt(widthCol) else 0
                val height = if (heightCol >= 0) cursor.getInt(heightCol) else 0
                val dateAddedSec = if (dateAddedCol >= 0) cursor.getLong(dateAddedCol) else 0L
                val rawName = displayName.ifEmpty { fallbackTitle }
                val parsed = FilenameMovieParser.parseFilename(rawName)
                val contentUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id).toString()
                val movie =
                    SourceMovie(
                        id = "$DEVICE_ID_PREFIX$id",
                        sourceKind = MediaSourceKind.LOCAL_MEDIA,
                        name = parsed.title.ifBlank { fallbackTitle.ifBlank { rawName } },
                        year = parsed.year,
                        runtimeTicks = durationMs.takeIf { it > 0L }?.let(SourceMovie::millisToTicks),
                        officialRating = null,
                        communityRating = null,
                        overview = null,
                        genres = emptyList(),
                        primaryImageUrl = "$VIDEO_THUMB_PREFIX$contentUri",
                        backdropImageUrl = null,
                        videoBadge = FilenameMovieParser.mergeVideoBadge(parsed.videoBadge, width, height),
                        audioBadge = parsed.audioBadge,
                        played = false,
                        isDemo = false,
                        externalPlaybackUri = contentUri,
                    )
                results += ScannedDeviceVideo(movie = movie, dateAddedEpochMs = dateAddedSec * MILLIS_PER_SECOND)
            }
            return results
        }

        companion object {
            /** True when runtime video storage access has been granted for this Android API level. */
            fun hasStoragePermission(context: Context): Boolean =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    isGranted(context, Manifest.permission.READ_MEDIA_VIDEO) ||
                        isGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    isGranted(context, Manifest.permission.READ_MEDIA_VIDEO)
                } else {
                    isGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
                }

            private fun isGranted(
                context: Context,
                permission: String,
            ): Boolean = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

            private val PROJECTION =
                arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.TITLE,
                    MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.WIDTH,
                    MediaStore.Video.Media.HEIGHT,
                    MediaStore.Video.Media.DATE_ADDED,
                    MediaStore.Video.Media.SIZE,
                )

            private const val TAG = "DeviceVideoScanner"
            private const val SORT_ORDER = "${MediaStore.Video.Media.DATE_ADDED} DESC"
            private const val DEVICE_ID_PREFIX = "device:"
            private const val VIDEO_THUMB_PREFIX = "video-thumb://"
            private const val MILLIS_PER_SECOND = 1_000L
        }
    }
