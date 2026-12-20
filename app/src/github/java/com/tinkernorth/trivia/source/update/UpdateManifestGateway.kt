// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.update

import android.util.Log
import com.tinkernorth.trivia.BuildConfig
import com.tinkernorth.trivia.core.update.LATEST_MANIFEST_URL
import com.tinkernorth.trivia.core.update.MANIFEST_MAX_BYTES
import com.tinkernorth.trivia.core.update.ParsedManifest
import com.tinkernorth.trivia.core.update.UpdateError
import com.tinkernorth.trivia.core.update.UpdateManifest
import com.tinkernorth.trivia.core.update.parseUpdateManifest
import com.tinkernorth.trivia.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume

sealed interface ManifestFetch {
    data class Ok(
        val manifest: UpdateManifest,
    ) : ManifestFetch

    data class Failed(
        val error: UpdateError,
    ) : ManifestFetch
}

// The boundary to GitHub: one GET of the release permalink, nothing else.
interface UpdateManifestGateway {
    suspend fun fetchLatest(): ManifestFetch
}

// Plain HTTPS through the platform URL stack (system trust anchors; cleartext
// is refused by network_security_config). GitHub answers the permalink with a
// redirect to its download CDN, which the connection follows. What the request
// carries is documented in PRIVACY.md: the User-Agent below and nothing else.
// No cookies, no conditional-request identifiers, no query parameters.
@Singleton
class GitHubManifestGateway
    @Inject
    constructor(
        @IoDispatcher private val io: CoroutineDispatcher,
    ) : UpdateManifestGateway {
        override suspend fun fetchLatest(): ManifestFetch =
            withContext(io) {
                val connection =
                    try {
                        URI(LATEST_MANIFEST_URL).toURL().openConnection() as HttpsURLConnection
                    } catch (_: IOException) {
                        return@withContext ManifestFetch.Failed(UpdateError.Http)
                    }
                suspendCancellableCoroutine<ManifestFetch> { continuation ->
                    continuation.invokeOnCancellation { connection.disconnect() }
                    if (continuation.isActive) continuation.resume(fetchBlocking(connection))
                }
            }

        private fun fetchBlocking(connection: HttpsURLConnection): ManifestFetch =
            try {
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.useCaches = false
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept", "application/json")
                val status = connection.responseCode
                if (status != HttpURLConnection.HTTP_OK) {
                    Log.w(TAG, "update manifest: HTTP $status")
                    ManifestFetch.Failed(UpdateError.Http)
                } else {
                    parsed(connection.inputStream.use { readCapped(it) })
                }
            } catch (_: IOException) {
                Log.w(TAG, "update manifest: fetch failed")
                ManifestFetch.Failed(UpdateError.Http)
            } finally {
                connection.disconnect()
            }

        private fun parsed(body: ByteArray): ManifestFetch =
            when (val result = parseUpdateManifest(body)) {
                is ParsedManifest.Ok -> ManifestFetch.Ok(result.manifest)
                is ParsedManifest.Rejected -> {
                    Log.w(TAG, "update manifest rejected: ${result.error}")
                    ManifestFetch.Failed(UpdateError.ManifestInvalid)
                }
            }

        // Reads just past the cap and stops, so the parser sees an oversize
        // body without the stream being drained on a captive portal's splash.
        private fun readCapped(stream: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(READ_CHUNK_BYTES)
            while (out.size() <= MANIFEST_MAX_BYTES) {
                val n = stream.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }

        private companion object {
            const val TAG = "UpdateManifest"
            const val TIMEOUT_MS = 10_000
            const val READ_CHUNK_BYTES = 8 * 1024
            val USER_AGENT = "NorthernReel/${BuildConfig.VERSION_NAME} (Android)"
        }
    }
