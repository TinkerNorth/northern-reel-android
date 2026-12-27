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
import androidx.collection.LruCache
import com.tinkernorth.trivia.core.jellyfin.JellyfinUrlNormalizer
import com.tinkernorth.trivia.core.media.isWithinPixelLimits
import com.tinkernorth.trivia.core.media.sampleSizeFor
import com.tinkernorth.trivia.core.net.BYTES_PER_MB
import com.tinkernorth.trivia.core.net.UriParts
import com.tinkernorth.trivia.core.net.hostOf
import com.tinkernorth.trivia.core.net.isDowngrade
import com.tinkernorth.trivia.core.net.isWellFormedAuthority
import com.tinkernorth.trivia.core.net.resolveReference
import com.tinkernorth.trivia.core.net.splitUriReference
import com.tinkernorth.trivia.core.net.toUriString
import com.tinkernorth.trivia.core.session.sha256Hex
import com.tinkernorth.trivia.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Loads Movie Night cinema artwork — bundled CC0 demo artwork (`asset:///demo_movies/...`),
 * remote media-server posters/backdrops (`http://` / `https://` with optional per-prefix auth
 * headers), and local/USB video thumbnails (`video-thumb://`, `content://`, `file://`) — with 4K
 * wide-colour (`DISPLAY_P3`) decoding, power-of-two downsampling, in-flight deduplication, a disk
 * cache under `cacheDir/jellyfin_art/`, and an in-memory [LruCache] capped at 48 MiB. Never throws
 * on IO, malformed URLs, or decode failures.
 */
@Singleton
class RemoteArtworkLoader internal constructor(
    private val memoryCacheBytes: Int,
    private val io: CoroutineDispatcher,
    private val diskCacheDir: () -> File,
    private val decodeAsset: (String, Int, Int) -> Bitmap?,
    private val decodeFile: (File, Int, Int) -> Bitmap?,
    private val decodeVideoThumbnail: (String, Int, Int, Map<String, String>) -> Bitmap? = { _, _, _, _ -> null },
    private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + io),
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher io: CoroutineDispatcher,
        appScope: CoroutineScope,
    ) : this(
        memoryCacheBytes = artworkCacheBytes(memoryClassOf(context)),
        io = io,
        diskCacheDir = { File(context.cacheDir, DISK_CACHE_DIR) },
        decodeAsset = { assetPath, maxW, maxH -> decodeAssetBitmap(context, assetPath, maxW, maxH) },
        decodeFile = ::decodeFileBitmap,
        decodeVideoThumbnail = { targetUrl, maxW, maxH, headers ->
            LocalVideoThumbnailDecoder.decodeLocalOrVideoBitmap(context, targetUrl, maxW, maxH, headers)
        },
        appScope = appScope,
    )

    private val memoryCache = ArtworkMemoryCache(memoryCacheBytes)
    private val inFlight = ConcurrentHashMap<CacheKey, Deferred<Bitmap?>>()
    private val urlHeaders = ConcurrentHashMap<String, Map<String, String>>()
    private val diskLock = Any()

    /**
     * Registers HTTP request [headers] to attach whenever loading artwork whose URL matches
     * [urlPrefix] (such as authenticated Kodi `/image/...`, Emby, Plex, or WebDAV endpoints).
     * Passing an empty header map removes any registration for [urlPrefix].
     */
    fun registerUrlHeaders(
        urlPrefix: String,
        headers: Map<String, String>,
    ) {
        val normalizedPrefix = urlPrefix.trim()
        if (normalizedPrefix.isEmpty()) return
        val cleaned =
            headers
                .filterKeys { it.isNotBlank() }
                .mapKeys { (key, _) -> key.trim() }
        if (cleaned.isEmpty()) {
            urlHeaders.remove(normalizedPrefix)
        } else {
            urlHeaders[normalizedPrefix] = cleaned
        }
    }

    /** Removes any registered HTTP headers for [urlPrefix]. */
    fun clearUrlHeaders(urlPrefix: String) {
        val normalizedPrefix = urlPrefix.trim()
        if (normalizedPrefix.isNotEmpty()) {
            urlHeaders.remove(normalizedPrefix)
        }
    }

    /** Resolves merged HTTP headers matching [url], with longer prefixes taking precedence. */
    internal fun headersForUrl(url: String): Map<String, String> {
        if (urlHeaders.isEmpty()) return emptyMap()
        val matches =
            urlHeaders.entries
                .filter { (prefix, _) -> urlMatchesHeaderPrefix(url, prefix) }
                .sortedWith(
                    compareBy<Map.Entry<String, Map<String, String>>> { (prefix, _) ->
                        urlTailOf(splitUriReference(prefix)).length
                    }.thenBy { (prefix, _) -> prefix.length },
                )
        if (matches.isEmpty()) return emptyMap()
        val merged = LinkedHashMap<String, String>()
        for ((_, headers) in matches) {
            merged.putAll(headers)
        }
        return merged
    }

    /**
     * Loads [url] scaled down to fit within [maxWidth] x [maxHeight] (power-of-two sampling) using
     * wide-colour `DISPLAY_P3` on API 26+. Returns null when [url] is blank, unsupported, unreachable,
     * or cannot be decoded.
     */
    suspend fun load(
        url: String?,
        maxWidth: Int = DEFAULT_MAX_WIDTH,
        maxHeight: Int = DEFAULT_MAX_HEIGHT,
    ): Bitmap? {
        val normalized = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val targetWidth = maxWidth.coerceAtLeast(1)
        val targetHeight = maxHeight.coerceAtLeast(1)
        val key = CacheKey(normalized, targetWidth, targetHeight)
        cachedBitmap(key)?.let { return it }
        return sharedLoadFor(key).await()
    }

    private fun sharedLoadFor(key: CacheKey): Deferred<Bitmap?> {
        inFlight[key]?.let { return it }
        val created =
            appScope.async(io, start = CoroutineStart.LAZY) {
                cachedBitmap(key) ?: fetchAndDecode(key.url, key.maxWidth, key.maxHeight)?.also { bitmap ->
                    memoryCache.put(key, bitmap)
                }
            }
        val existing = inFlight.putIfAbsent(key, created)
        if (existing != null) {
            created.cancel()
            return existing
        }
        created.invokeOnCompletion { inFlight.remove(key, created) }
        created.start()
        return created
    }

    /** Returns an already-decoded bitmap from memory without blocking or doing IO. */
    fun peek(
        url: String?,
        maxWidth: Int = DEFAULT_MAX_WIDTH,
        maxHeight: Int = DEFAULT_MAX_HEIGHT,
    ): Bitmap? {
        val normalized = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return cachedBitmap(CacheKey(normalized, maxWidth.coerceAtLeast(1), maxHeight.coerceAtLeast(1)))
    }

    private fun cachedBitmap(key: CacheKey): Bitmap? =
        memoryCache.get(key)?.takeUnless { bitmap ->
            val recycled = bitmap.isRecycled
            if (recycled) memoryCache.remove(key)
            recycled
        }

    private fun fetchAndDecode(
        url: String,
        maxWidth: Int,
        maxHeight: Int,
    ): Bitmap? =
        try {
            when {
                url.startsWith(ASSET_URL_PREFIX) -> assetPathFromUrl(url)?.let { decodeAsset(it, maxWidth, maxHeight) }
                isRemoteArtworkUrl(url) -> loadRemote(url, maxWidth, maxHeight)
                LocalVideoThumbnailDecoder.isVideoThumbUrl(url) -> loadVideoThumb(url, maxWidth, maxHeight)
                LocalVideoThumbnailDecoder.isLocalImageUrl(url) ->
                    LocalVideoThumbnailDecoder.localFileFromUrl(url)?.let { decodeFile(it, maxWidth, maxHeight) }
                LocalVideoThumbnailDecoder.isLocalVideoUrl(url) -> loadVideoThumb(url, maxWidth, maxHeight)
                else -> null
            }
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "Artwork decode ran out of memory", e)
            memoryCache.evictAll()
            null
        } catch (e: IOException) {
            Log.w(TAG, "Artwork IO failed", e)
            null
        } catch (e: SecurityException) {
            Log.w(TAG, "Artwork access denied", e)
            null
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Invalid artwork request", e)
            null
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Artwork loader in invalid state", e)
            null
        }

    private fun loadRemote(
        url: String,
        maxWidth: Int,
        maxHeight: Int,
    ): Bitmap? {
        val cacheFolder = diskCacheDir()
        val cacheFile = File(cacheFolder, artworkDiskCacheName(url))
        decodeCachedFile(cacheFile, maxWidth, maxHeight)?.let { return it }
        val downloaded = downloadArtworkToCache(url, cacheFile, cacheFolder)
        if (!downloaded) return null
        return decodeFile(cacheFile, maxWidth, maxHeight)
    }

    private fun downloadArtworkToCache(
        url: String,
        cacheFile: File,
        cacheFolder: File,
        maxBytes: Long = MAX_REMOTE_ARTWORK_BYTES,
        timeoutMs: Int = NETWORK_TIMEOUT_MS,
    ): Boolean {
        if (!isAllowedRemoteUrl(url)) return false
        val parent = cacheFile.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) return false
        val partial = File(cacheFile.path + ".${UUID.randomUUID()}$PARTIAL_SUFFIX")
        val downloaded = streamToPartial(url, partial, maxBytes, timeoutMs, headersForUrl(url))
        val committed =
            if (downloaded) {
                commitPartialToCache(partial, cacheFile, cacheFolder)
            } else {
                false
            }
        if (!committed) partial.delete()
        return committed
    }

    private fun commitPartialToCache(
        partial: File,
        cacheFile: File,
        cacheFolder: File,
    ): Boolean =
        synchronized(diskLock) {
            if (cacheFile.exists()) cacheFile.delete()
            val renamed = partial.renameTo(cacheFile)
            if (renamed) trimDiskCacheLocked(cacheFolder)
            renamed
        }

    private fun streamToPartial(
        initialUrl: String,
        partial: File,
        maxBytes: Long,
        timeoutMs: Int,
        initialHeaders: Map<String, String>,
    ): Boolean {
        var currentUrl = initialUrl
        var currentHeaders = initialHeaders
        for (hop in 0..MAX_REDIRECTS) {
            val parsedUrl = if (isAllowedRemoteUrl(currentUrl)) parseRemoteUrl(currentUrl) else null
            if (parsedUrl == null) return false
            when (val outcome = executeHop(parsedUrl, partial, maxBytes, timeoutMs, currentHeaders)) {
                is HopOutcome.Done -> return outcome.success
                is HopOutcome.Redirect -> {
                    val nextUrl = if (hop < MAX_REDIRECTS) resolveRedirectTarget(currentUrl, outcome.location) else null
                    if (nextUrl == null) return false
                    val preserveHeaders = sameOrigin(currentUrl, nextUrl) || isSameHostHttpsUpgrade(currentUrl, nextUrl)
                    currentHeaders = if (preserveHeaders) headersForUrl(nextUrl).ifEmpty { currentHeaders } else emptyMap()
                    currentUrl = nextUrl
                }
            }
        }
        return false
    }

    private fun loadVideoThumb(
        url: String,
        maxWidth: Int,
        maxHeight: Int,
    ): Bitmap? {
        val target = LocalVideoThumbnailDecoder.videoTargetFromUrl(url) ?: return null
        val cacheFolder = diskCacheDir()
        val cacheFile = File(cacheFolder, artworkDiskCacheName(url))
        decodeCachedFile(cacheFile, maxWidth, maxHeight)?.let { return it }
        val extracted = decodeVideoThumbnail(target, maxWidth, maxHeight, headersForUrl(target)) ?: return null
        synchronized(diskLock) {
            if (LocalVideoThumbnailDecoder.saveBitmapToDiskCache(extracted, cacheFile)) {
                trimDiskCacheLocked(cacheFolder)
            }
        }
        return extracted
    }

    private fun decodeCachedFile(
        cacheFile: File,
        maxWidth: Int,
        maxHeight: Int,
    ): Bitmap? {
        if (!cacheFile.isFile || cacheFile.length() <= 0L) return null
        decodeFile(cacheFile, maxWidth, maxHeight)?.let { bitmap ->
            cacheFile.setLastModified(System.currentTimeMillis())
            return bitmap
        }
        cacheFile.delete()
        return null
    }

    private fun trimDiskCacheLocked(cacheFolder: File) {
        val files = cacheFolder.listFiles()?.filter { it.isFile && !it.name.endsWith(PARTIAL_SUFFIX) }.orEmpty()
        var totalBytes = files.sumOf(File::length)
        if (totalBytes <= MAX_DISK_CACHE_BYTES) return
        for (file in files.sortedBy(File::lastModified)) {
            if (totalBytes <= MAX_DISK_CACHE_BYTES) break
            val size = file.length()
            if (file.delete()) totalBytes -= size
        }
    }

    private sealed interface HopOutcome {
        data class Done(
            val success: Boolean,
        ) : HopOutcome

        data class Redirect(
            val location: String,
        ) : HopOutcome
    }

    private data class CacheKey(
        val url: String,
        val maxWidth: Int,
        val maxHeight: Int,
    )

    private class ArtworkMemoryCache(
        maxBytes: Int,
    ) : LruCache<CacheKey, Bitmap>(maxBytes.coerceAtLeast(1)) {
        override fun sizeOf(
            key: CacheKey,
            value: Bitmap,
        ): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    companion object {
        private fun memoryClassOf(context: Context): Int = context.getSystemService(ActivityManager::class.java)?.memoryClass ?: 0

        private fun decodeAssetBitmap(
            context: Context,
            assetPath: String,
            maxWidth: Int,
            maxHeight: Int,
        ): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.assets.open(assetPath).use { stream -> BitmapFactory.decodeStream(stream, null, bounds) }
            val sampleSize = validatedSampleSize(bounds, maxWidth, maxHeight) ?: return null
            val options = wideColorDecodeOptions(sampleSize)
            return context.assets.open(assetPath).use { stream -> BitmapFactory.decodeStream(stream, null, options) }
        }

        private fun decodeFileBitmap(
            file: File,
            maxWidth: Int,
            maxHeight: Int,
        ): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val sampleSize = validatedSampleSize(bounds, maxWidth, maxHeight) ?: return null
            return BitmapFactory.decodeFile(file.path, wideColorDecodeOptions(sampleSize))
        }

        private fun validatedSampleSize(
            bounds: BitmapFactory.Options,
            maxWidth: Int,
            maxHeight: Int,
        ): Int? {
            val sourceWidth = bounds.outWidth
            val sourceHeight = bounds.outHeight
            if (!isWithinPixelLimits(sourceWidth, sourceHeight)) return null
            return sampleSizeFor(sourceWidth, sourceHeight, maxWidth, maxHeight, fitInside = true)
        }

        private fun wideColorDecodeOptions(sampleSize: Int): BitmapFactory.Options =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
                }
            }

        private fun parseRemoteUrl(url: String): URL? =
            try {
                URI(url).toURL()
            } catch (e: URISyntaxException) {
                Log.w(TAG, "Malformed artwork URI", e)
                null
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Invalid artwork URL", e)
                null
            }

        private fun executeHop(
            parsedUrl: URL,
            partial: File,
            maxBytes: Long,
            timeoutMs: Int,
            headers: Map<String, String>,
        ): HopOutcome {
            var connection: HttpURLConnection? = null
            return try {
                connection =
                    (parsedUrl.openConnection() as? HttpURLConnection)?.apply {
                        connectTimeout = timeoutMs
                        readTimeout = timeoutMs
                        instanceFollowRedirects = false
                        requestMethod = "GET"
                        for ((headerName, headerValue) in headers) {
                            setRequestProperty(headerName, headerValue)
                        }
                    }
                val active = connection ?: return HopOutcome.Done(false)
                val status = active.responseCode
                when {
                    status in HTTP_OK_START..HTTP_OK_END ->
                        HopOutcome.Done(active.inputStream.use { input -> copyCapped(input, partial, maxBytes) })
                    status in HTTP_REDIRECT_CODES -> {
                        val location = active.getHeaderField(HEADER_LOCATION)?.trim()?.takeIf { it.isNotEmpty() }
                        if (location != null) HopOutcome.Redirect(location) else HopOutcome.Done(false)
                    }
                    else -> HopOutcome.Done(false)
                }
            } catch (e: IOException) {
                Log.w(TAG, "Artwork download failed", e)
                HopOutcome.Done(false)
            } catch (e: SecurityException) {
                Log.w(TAG, "Artwork download refused", e)
                HopOutcome.Done(false)
            } finally {
                connection?.disconnect()
            }
        }

        private fun copyCapped(
            input: InputStream,
            target: File,
            maxBytes: Long,
        ): Boolean {
            var total = 0L
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            FileOutputStream(target).use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) return false
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
            return total > 0L
        }

        internal fun isAllowedRemoteUrl(url: String): Boolean {
            val origin = normalizedHttpOrigin(splitUriReference(url)) ?: return false
            return origin.scheme == HTTPS_SCHEME || JellyfinUrlNormalizer.isCleartextHostAllowed(url)
        }

        internal fun isSameHostHttpsUpgrade(
            fromUrl: String,
            toUrl: String,
        ): Boolean {
            val fromOrigin = normalizedHttpOrigin(splitUriReference(fromUrl))
            val toOrigin = normalizedHttpOrigin(splitUriReference(toUrl))
            return fromOrigin != null &&
                toOrigin != null &&
                fromOrigin.scheme == HTTP_SCHEME &&
                toOrigin.scheme == HTTPS_SCHEME &&
                fromOrigin.host == toOrigin.host
        }

        private fun sameOrigin(
            firstUrl: String,
            secondUrl: String,
        ): Boolean {
            val firstOrigin = normalizedHttpOrigin(splitUriReference(firstUrl))
            val secondOrigin = normalizedHttpOrigin(splitUriReference(secondUrl))
            return firstOrigin != null && firstOrigin == secondOrigin
        }

        internal fun resolveRedirectTarget(
            currentUrl: String,
            location: String,
        ): String? {
            val resolved = resolveReference(splitUriReference(currentUrl), splitUriReference(location))
            val targetUrl = resolved.toUriString()
            val allowed =
                isRemoteArtworkUrl(targetUrl) &&
                    !isDowngrade(currentUrl, targetUrl) &&
                    isAllowedRemoteUrl(targetUrl)
            return targetUrl.takeIf { allowed }
        }
    }
}

internal fun artworkCacheBytes(memoryClassMb: Int): Int {
    if (memoryClassMb <= 0) return MAX_MEMORY_CACHE_BYTES
    val sixthOfHeap = memoryClassMb.toLong() * BYTES_PER_MB / MEMORY_DIVISOR
    return sixthOfHeap.coerceAtMost(MAX_MEMORY_CACHE_BYTES.toLong()).coerceAtLeast(1L).toInt()
}

internal fun assetPathFromUrl(url: String): String? {
    if (!url.startsWith(ASSET_URL_PREFIX)) return null
    val path = url.removePrefix(ASSET_URL_PREFIX).trimStart('/')
    return path.takeIf { it.isNotEmpty() && ".." !in it && '\\' !in it }
}

internal fun isRemoteArtworkUrl(url: String): Boolean =
    url.startsWith(HTTP_PREFIX, ignoreCase = true) || url.startsWith(HTTPS_PREFIX, ignoreCase = true)

internal fun urlMatchesHeaderPrefix(
    url: String,
    prefix: String,
): Boolean {
    val urlParts = splitUriReference(url)
    val prefixParts = splitUriReference(prefix)
    val urlOrigin = normalizedHttpOrigin(urlParts)
    val prefixOrigin = normalizedHttpOrigin(prefixParts)
    if (urlOrigin != null && prefixOrigin != null) {
        return urlOrigin == prefixOrigin && tailMatchesPrefix(urlTailOf(urlParts), urlTailOf(prefixParts))
    }
    return tailMatchesPrefix(url, prefix)
}

internal fun artworkDiskCacheName(url: String): String = "${sha256Hex(url.toByteArray())}$CACHE_FILE_SUFFIX"

private data class NormalizedOrigin(
    val scheme: String,
    val host: String,
    val port: Int,
)

private fun normalizedHttpOrigin(parts: UriParts): NormalizedOrigin? {
    val scheme = parts.scheme?.lowercase()
    val defaultPort =
        when (scheme) {
            HTTP_SCHEME -> HTTP_DEFAULT_PORT
            HTTPS_SCHEME -> HTTPS_DEFAULT_PORT
            else -> null
        }
    val authority = parts.authority?.takeIf { isWellFormedAuthority(it) }
    val host = authority?.let(::hostOf)?.lowercase()
    val port = if (authority != null && defaultPort != null) portOfAuthority(authority, defaultPort) else null
    return if (scheme != null && host != null && port != null) {
        NormalizedOrigin(scheme = scheme, host = host, port = port)
    } else {
        null
    }
}

private fun portOfAuthority(
    authority: String,
    defaultPort: Int,
): Int? {
    val hostAndPort = authority.substringAfterLast('@')
    val afterHost = if (hostAndPort.startsWith('[')) hostAndPort.substringAfter(']') else hostAndPort
    val portText = afterHost.substringAfter(':', missingDelimiterValue = "")
    return if (portText.isEmpty()) defaultPort else portText.toIntOrNull()
}

private fun urlTailOf(parts: UriParts): String =
    buildString {
        append(parts.path)
        parts.query?.let { append('?').append(it) }
        parts.fragment?.let { append('#').append(it) }
    }

private fun tailMatchesPrefix(
    value: String,
    prefix: String,
): Boolean {
    if (prefix.isEmpty()) return value.isEmpty() || value[0] in HEADER_PREFIX_BOUNDARIES
    if (!value.startsWith(prefix)) return false
    if (prefix.endsWith('/') || value.length == prefix.length) return true
    return value[prefix.length] in HEADER_PREFIX_BOUNDARIES
}

private const val TAG = "RemoteArtworkLoader"
private const val DISK_CACHE_DIR = "jellyfin_art"
private const val ASSET_URL_PREFIX = "asset:///"
private const val HTTP_SCHEME = "http"
private const val HTTPS_SCHEME = "https"
private const val HTTP_PREFIX = "http://"
private const val HTTPS_PREFIX = "https://"
private const val HTTP_DEFAULT_PORT = 80
private const val HTTPS_DEFAULT_PORT = 443
private const val CACHE_FILE_SUFFIX = ".img"
private const val PARTIAL_SUFFIX = ".part"
private const val HEADER_LOCATION = "Location"
private const val MAX_REDIRECTS = 3
private const val DEFAULT_MAX_WIDTH = 1920
private const val DEFAULT_MAX_HEIGHT = 1080
private const val NETWORK_TIMEOUT_MS = 8_000
private const val MAX_MEMORY_CACHE_BYTES = 48 * BYTES_PER_MB
private const val MAX_DISK_CACHE_BYTES = 128L * BYTES_PER_MB
private const val MAX_REMOTE_ARTWORK_BYTES = 16L * BYTES_PER_MB
private const val MEMORY_DIVISOR = 6
private const val COPY_BUFFER_BYTES = 16 * 1024
private const val HTTP_OK_START = 200
private const val HTTP_OK_END = 299
private val HTTP_REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
private val HEADER_PREFIX_BOUNDARIES = setOf('/', '?', '#')
