// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.net

import android.security.NetworkSecurityPolicy
import android.util.Log
import com.tinkernorth.trivia.BuildConfig
import com.tinkernorth.trivia.di.AllowCleartext
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.UnknownServiceException
import java.security.cert.CertificateException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException

/**
 * What one document request brought back. [bytes] is the body of a 200. A 304 to a request that sent
 * an ETag has no body and no [failure]: the copy the caller holds is still current. [etag] is the
 * response's ETag exactly as sent. [finalUrl] is where the last response came from, after redirects,
 * and so the base of the document's relative URLs. [status] is the HTTP status [finalUrl] answered
 * with, 0 when it gave none.
 */
class DocumentReply(
    val status: Int,
    val bytes: ByteArray?,
    val etag: String?,
    val finalUrl: String,
    val failure: FetchFailure?,
) {
    val notModified: Boolean get() = failure == null && status == HttpURLConnection.HTTP_NOT_MODIFIED
}

/**
 * What one download brought back: [bytesWritten] is the size of the finished file, 0 when [failure]
 * says why there is none. [status] and [finalUrl] are as in [DocumentReply].
 */
data class DownloadReply(
    val status: Int,
    val bytesWritten: Long,
    val finalUrl: String,
    val failure: FetchFailure?,
)

data class DocumentValidator(
    val url: String,
    val etag: String,
) {
    fun headerFor(target: String): String? = etag.takeIf { target == url && isEchoableEtag(it) }
}

/** The User-Agent every request carries (docs/api.md, "Requests"). */
internal fun userAgentFor(versionName: String): String =
    "NorthernReel/$versionName (Android; +https://github.com/TinkerNorth/northern-reel-android)"

/**
 * Whether an ETag can go back to its server unchanged, in If-None-Match: printable ASCII of at most 1024
 * characters. The platform refuses other bytes in a request header, so an ETag holding them is not
 * kept, and that document is fetched in full every time.
 */
internal fun isEchoableEtag(etag: String): Boolean = etag.length in 1..MAX_ETAG_LENGTH && etag.all { it in ' '..'~' }

/**
 * The app's one way onto the network: GET requests through java.net.HttpURLConnection, so on a device
 * Android's own HTTP stack, network security config and certificate store apply. Every request keeps
 * to the contract (docs/api.md, "Addresses and URLs", "Requests" and "Limits"): https only (http too
 * where cleartext is allowed), no user info, at most 5 redirects, followed by hand so each target is
 * checked like the first URL and never from https to http, and bodies capped by their Content-Length
 * before a byte is read and again as they stream in.
 *
 * Never throws: every failure comes back as a [FetchFailure]. A call makes one request per hop and never
 * retries; DocumentGateway adds the one retry documents get. Every method BLOCKS: call it from the IO
 * dispatcher.
 */
@Singleton
class TriviaHttpClient internal constructor(
    private val allowCleartext: Boolean,
    private val userAgent: String,
    // Whether the platform lets plain HTTP reach a host: on a device, the network security config.
    private val cleartextPermitted: (host: String) -> Boolean,
    private val connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = READ_TIMEOUT_MS,
) {
    @Inject
    constructor(
        @AllowCleartext allowCleartext: Boolean,
    ) : this(allowCleartext, userAgentFor(BuildConfig.VERSION_NAME), ::isCleartextPermittedByPlatform)

    /**
     * The document at [url], read into memory when it is at most [maxBytes] long. With a [validator], the one
     * saved with the caller's copy, the request carries If-None-Match, so an unchanged document comes
     * back as a 304 without a body.
     */
    fun fetchDocument(
        url: String,
        maxBytes: Int,
        validator: DocumentValidator? = null,
    ): DocumentReply {
        val trail = Trail(url)
        val reply =
            guarded(trail, onFailure = { failure -> DocumentReply(trail.status, null, null, trail.url, failure) }) {
                when (val landing = follow(url, validator, trail)) {
                    is Landing.Stopped -> DocumentReply(trail.status, null, null, trail.url, landing.failure)
                    is Landing.Arrived -> readDocument(landing, maxBytes, trail)
                }
            }
        finish("Document", reply.failure, trail)
        return reply
    }

    /**
     * Saves the file at [url] as [target] when it is at most [maxBytes] long. The body streams into
     * `<target>.tmp`, which becomes [target] in one rename once it is complete, so [target] never holds
     * part of a file; the partial file is deleted whenever the download fails. [target]'s folder must
     * exist.
     */
    fun download(
        url: String,
        target: File,
        maxBytes: Long,
    ): DownloadReply {
        val trail = Trail(url)
        val partial = File(target.path + PARTIAL_FILE_SUFFIX)
        val reply =
            guarded(trail, onFailure = { failure -> DownloadReply(trail.status, 0, trail.url, failure) }) {
                when (val landing = follow(url, null, trail)) {
                    is Landing.Stopped -> DownloadReply(trail.status, 0, trail.url, landing.failure)
                    is Landing.Arrived -> save(landing, target, partial, maxBytes, trail)
                }
            }
        if (reply.failure != null) partial.delete()
        finish("Download", reply.failure, trail)
        return reply
    }

    // Redirects are followed by hand, so every target meets the URL rules (docs/api.md, "Redirects"):
    // up to 5 of them, then the next answer must not be another.
    private fun follow(
        url: String,
        validator: DocumentValidator?,
        trail: Trail,
    ): Landing {
        var target = url
        repeat(MAX_REDIRECTS) {
            when (val hop = request(target, validator?.headerFor(target), trail)) {
                is Landing -> return hop
                is Hop.Redirected -> {
                    val next = redirectTarget(trail.url, hop.location)
                    if (isDowngrade(trail.url, next)) return Landing.Stopped(FetchFailure.SchemeNotAllowed)
                    target = next
                }
            }
        }
        return when (val hop = request(target, validator?.headerFor(target), trail)) {
            is Landing -> hop
            is Hop.Redirected -> Landing.Stopped(FetchFailure.TooManyRedirects)
        }
    }

    // One request to [url]; a redirect answer is closed at once, keeping only where it points.
    private fun request(
        url: String,
        etag: String?,
        trail: Trail,
    ): Hop {
        trail.url = url
        trail.status = NO_STATUS
        val target =
            when (val checked = requestUrlOf(url, allowCleartext)) {
                is RequestUrl.Refused -> return Landing.Stopped(checked.failure)
                is RequestUrl.Usable -> checked.url
            }
        if (target.protocol == CLEARTEXT_PROTOCOL && !canFetchCleartext(target.host)) {
            return Landing.Stopped(FetchFailure.SchemeNotAllowed)
        }
        val connection = target.openConnection() as HttpURLConnection
        trail.connection = connection
        connection.prepare(etag)
        val status = connection.responseCode
        // The platform answers -1 when the reply was not HTTP at all, which is a broken exchange.
        if (status < 0) return Landing.Stopped(FetchFailure.Io)
        trail.status = status
        if (status !in REDIRECT_STATUSES) return Landing.Arrived(connection, status, conditional = etag != null)
        val location = connection.getHeaderField(HEADER_LOCATION)
        trail.release()
        return if (location == null) Landing.Stopped(FetchFailure.Http(status)) else Hop.Redirected(location)
    }

    private fun HttpURLConnection.prepare(etag: String?) {
        connectTimeout = connectTimeoutMs
        readTimeout = readTimeoutMs
        instanceFollowRedirects = false
        useCaches = false
        setRequestProperty(HEADER_USER_AGENT, userAgent)
        // Formats are recognised from their bytes, so a compressed body would only break them.
        setRequestProperty(HEADER_ACCEPT_ENCODING, IDENTITY_ENCODING)
        if (etag != null) setRequestProperty(HEADER_IF_NONE_MATCH, etag)
    }

    private fun readDocument(
        arrival: Landing.Arrived,
        maxBytes: Int,
        trail: Trail,
    ): DocumentReply {
        val status = arrival.status
        val etag = arrival.connection.getHeaderField(HEADER_ETAG)
        if (status == HttpURLConnection.HTTP_OK) {
            val bytes = readBody(arrival.connection, maxBytes, trail)
            val failure = if (bytes == null) FetchFailure.TooLarge else null
            return DocumentReply(status, bytes, etag.takeIf { bytes != null }, trail.url, failure)
        }
        trail.release()
        val isUnchanged = status == HttpURLConnection.HTTP_NOT_MODIFIED && arrival.conditional
        return if (isUnchanged) {
            DocumentReply(status, null, etag, trail.url, null)
        } else {
            DocumentReply(status, null, null, trail.url, FetchFailure.Http(status))
        }
    }

    // Keep the two debug hosts consistent on Android versions with different localhost defaults.
    private fun canFetchCleartext(host: String): Boolean =
        (host.equals("localhost", ignoreCase = true) || host == "127.0.0.1") && cleartextPermitted(host)

    // The body when it fits in [maxBytes], null when it does not: a longer Content-Length is refused
    // before a byte is read, and a body that runs past the limit is cut off there.
    private fun readBody(
        connection: HttpURLConnection,
        maxBytes: Int,
        trail: Trail,
    ): ByteArray? {
        val declared = connection.contentLengthLong
        if (declared > maxBytes) {
            trail.release()
            return null
        }
        val body = ByteArrayOutputStream(if (declared > 0) declared.toInt() else INITIAL_BODY_BYTES)
        val copied = connection.inputStream.use { input -> copyCapped(input, body, maxBytes.toLong(), declared) }
        if (copied == null) {
            trail.release()
            return null
        }
        // Read to the end and closed, the connection may serve the next request.
        trail.connection = null
        return body.toByteArray()
    }

    private fun save(
        arrival: Landing.Arrived,
        target: File,
        partial: File,
        maxBytes: Long,
        trail: Trail,
    ): DownloadReply {
        val connection = arrival.connection
        val refusal =
            when {
                arrival.status != HttpURLConnection.HTTP_OK -> FetchFailure.Http(arrival.status)
                connection.contentLengthLong > maxBytes -> FetchFailure.TooLarge
                else -> null
            }
        if (refusal != null) {
            trail.release()
            return DownloadReply(arrival.status, 0, trail.url, refusal)
        }
        val written = connection.inputStream.use { input -> writePartial(input, partial, maxBytes, connection.contentLengthLong) }
        if (written == null) {
            trail.release()
            return DownloadReply(arrival.status, 0, trail.url, FetchFailure.TooLarge)
        }
        trail.connection = null
        if (!partial.renameTo(target)) return DownloadReply(arrival.status, 0, trail.url, FetchFailure.Io)
        return DownloadReply(arrival.status, written, trail.url, null)
    }

    // The body goes to [partial] and is flushed to the disk before the rename, so a power cut can never
    // leave a renamed file without its bytes.
    private fun writePartial(
        input: InputStream,
        partial: File,
        maxBytes: Long,
        declared: Long,
    ): Long? =
        FileOutputStream(partial).use { output ->
            copyCapped(input, output, maxBytes, declared)?.also { output.fd.sync() }
        }

    // Copies [input] to [output] while it stays within [maxBytes]: the number of bytes, or null as soon
    // as there are more. A body that ends short of its [declared] Content-Length (-1 when there is none)
    // was cut off: Android's stack says so, the JDK's quietly ends the stream, so the count decides.
    private fun copyCapped(
        input: InputStream,
        output: OutputStream,
        maxBytes: Long,
        declared: Long,
    ): Long? {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) {
                if (declared >= 0 && total != declared) throw EOFException("the body ended after $total of $declared bytes")
                return total
            }
            total += read
            if (total > maxBytes) return null
            output.write(buffer, 0, read)
        }
    }

    // Marker: the one place the client catches every exception. HttpURLConnection reports network
    // trouble as IOException, but the platform implementations also throw unchecked exceptions for
    // things a server or a saved value can cause (IllegalArgumentException for a header value they
    // refuse, IllegalStateException, SecurityException). The client promises that no request throws,
    // so each one ends here as a failure kind, with its connection closed.
    @Suppress("TooGenericExceptionCaught")
    private inline fun <T> guarded(
        trail: Trail,
        onFailure: (FetchFailure) -> T,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (e: Exception) {
            trail.release()
            onFailure(failureOf(e))
        }

    // A failed call leaves no connection open, whichever step it stopped at, and says why in the log.
    private fun finish(
        operation: String,
        failure: FetchFailure?,
        trail: Trail,
    ) {
        if (failure == null) return
        trail.release()
        Log.w(TAG, failureSummary(operation, failure, trail.status))
    }

    // Where a call has got to: the URL of its latest hop, that hop's status and its connection while
    // it is open, so a failure at any step reports the right URL and leaves no connection behind.
    private class Trail(
        var url: String,
    ) {
        var status: Int = NO_STATUS
        var connection: HttpURLConnection? = null

        fun release() {
            connection?.disconnect()
            connection = null
        }
    }

    private sealed interface Hop {
        class Redirected(
            val location: String,
        ) : Hop
    }

    private sealed interface Landing : Hop {
        class Arrived(
            val connection: HttpURLConnection,
            val status: Int,
            val conditional: Boolean,
        ) : Landing

        class Stopped(
            val failure: FetchFailure,
        ) : Landing
    }
}

internal fun failureSummary(
    operation: String,
    failure: FetchFailure,
    status: Int,
): String = "$operation failed: $failure (HTTP $status)"

// Asked before every plain HTTP request. Trivia servers allow cleartext only to loopback in debug
// builds; Jellyfin LAN discovery uses its own local-network policy in JellyfinClient.
private fun isCleartextPermittedByPlatform(host: String): Boolean =
    (host.equals("localhost", ignoreCase = true) || host == "127.0.0.1") &&
        NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host)

/** The kind of failure an exception from the HTTP stack stands for. */
internal fun failureOf(error: Exception): FetchFailure =
    when {
        error is SocketTimeoutException -> FetchFailure.Timeout
        error.causes().any { it is SSLException || it is CertificateException } -> FetchFailure.Tls
        // How OkHttp refuses cleartext that a network security config does not allow.
        error is UnknownServiceException -> FetchFailure.SchemeNotAllowed
        else -> FetchFailure.Io
    }

// An exception and the chain of its causes, bounded in case a chain loops.
private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }.take(MAX_CAUSES)

internal const val CONNECT_TIMEOUT_MS = 10_000
internal const val READ_TIMEOUT_MS = 15_000

// A download in progress is `<target>.tmp`; the session sweep removes any a crash leaves behind.
internal const val PARTIAL_FILE_SUFFIX = ".tmp"

private const val TAG = "TriviaHttpClient"
private const val NO_STATUS = 0
private const val MAX_ETAG_LENGTH = 1024
private const val MAX_CAUSES = 8
private const val INITIAL_BODY_BYTES = 16 * 1024
private const val COPY_BUFFER_BYTES = 16 * 1024
private const val HTTP_TEMPORARY_REDIRECT = 307
private const val HTTP_PERMANENT_REDIRECT = 308
private val REDIRECT_STATUSES =
    setOf(
        HttpURLConnection.HTTP_MOVED_PERM,
        HttpURLConnection.HTTP_MOVED_TEMP,
        HttpURLConnection.HTTP_SEE_OTHER,
        HTTP_TEMPORARY_REDIRECT,
        HTTP_PERMANENT_REDIRECT,
    )

private const val HEADER_USER_AGENT = "User-Agent"
private const val HEADER_ACCEPT_ENCODING = "Accept-Encoding"
private const val HEADER_IF_NONE_MATCH = "If-None-Match"
private const val HEADER_ETAG = "ETag"
private const val HEADER_LOCATION = "Location"
private const val IDENTITY_ENCODING = "identity"
private const val CLEARTEXT_PROTOCOL = "http"
