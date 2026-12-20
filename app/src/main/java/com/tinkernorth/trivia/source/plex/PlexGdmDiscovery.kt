// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.plex

import android.content.Context
import android.util.Log
import com.tinkernorth.trivia.core.plex.DiscoveredPlexServer
import com.tinkernorth.trivia.core.plex.PlexUrlNormalizer
import com.tinkernorth.trivia.di.IoDispatcher
import com.tinkernorth.trivia.di.MonotonicClock
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.inject.Singleton

/** Discovers Plex Media Servers advertising on the local network via GDM UDP probes. */
interface PlexDiscoveryGateway {
    suspend fun discover(timeoutMs: Long = DEFAULT_PLEX_DISCOVERY_TIMEOUT_MS): List<DiscoveredPlexServer>
}

/**
 * Broadcasts Plex's GDM UDP discovery probe (`"M-SEARCH * HTTP/1.1\r\n\r\n"`) to both multicast
 * `239.0.0.250:32414` and broadcast `255.255.255.255:32414`, collecting unique servers responding
 * before [timeoutMs] elapses.
 */
@Singleton
class PlexGdmDiscovery internal constructor(
    private val io: CoroutineDispatcher,
    private val clock: MonotonicClock,
    private val localNetworkAllowed: () -> Boolean,
) : PlexDiscoveryGateway {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher io: CoroutineDispatcher,
        clock: MonotonicClock,
    ) : this(
        io = io,
        clock = clock,
        localNetworkAllowed = { hasLocalNetworkPermission(context) },
    )

    override suspend fun discover(timeoutMs: Long): List<DiscoveredPlexServer> =
        withContext(io) {
            if (!localNetworkAllowed()) return@withContext emptyList()
            val boundedTimeout = timeoutMs.coerceAtLeast(MIN_TIMEOUT_MS)
            val discovered = LinkedHashMap<String, DiscoveredPlexServer>()
            val deadlineMs = clock.nowMs() + boundedTimeout
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    sendProbes(socket)
                    collectResponses(socket, deadlineMs, discovered)
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Plex GDM discovery blocked by security policy: ${e.message}")
            } catch (e: IOException) {
                Log.w(TAG, "Plex GDM discovery I/O error: ${e.message}")
            }
            discovered.values.toList()
        }

    private fun sendProbes(socket: DatagramSocket) {
        val payload = PLEX_GDM_SEARCH_MESSAGE.toByteArray(Charsets.UTF_8)
        for (target in GDM_TARGETS) {
            try {
                val targetAddress = InetAddress.getByName(target)
                val packet = DatagramPacket(payload, payload.size, targetAddress, PLEX_GDM_PORT)
                socket.send(packet)
            } catch (e: IOException) {
                Log.w(TAG, "Plex GDM probe send failed for $target: ${e.message}")
            }
        }
    }

    private suspend fun collectResponses(
        socket: DatagramSocket,
        deadlineMs: Long,
        discovered: MutableMap<String, DiscoveredPlexServer>,
    ) {
        val buffer = ByteArray(RECEIVE_BUFFER_BYTES)
        while (true) {
            currentCoroutineContext().ensureActive()
            val remainingMs = deadlineMs - clock.nowMs()
            if (remainingMs <= 0L) break
            socket.soTimeout = remainingMs.coerceAtMost(SOCKET_SLICE_MS).toInt().coerceAtLeast(1)
            val packet = DatagramPacket(buffer, buffer.size)
            val received = receiveOne(socket, packet) ?: continue
            parseGdmResponse(received.payload, received.senderAddress)?.let { server ->
                discovered.putIfAbsent(server.machineIdentifier, server)
            }
        }
    }

    private fun receiveOne(
        socket: DatagramSocket,
        packet: DatagramPacket,
    ): ReceivedDatagram? =
        try {
            socket.receive(packet)
            ReceivedDatagram(
                payload = String(packet.data, packet.offset, packet.length, Charsets.UTF_8),
                senderAddress = packet.address?.hostAddress,
            )
        } catch (_: SocketTimeoutException) {
            null
        }

    private data class ReceivedDatagram(
        val payload: String,
        val senderAddress: String?,
    )
}

/**
 * Parses a single Plex GDM UDP response payload into a [DiscoveredPlexServer], or null when the
 * packet is malformed or does not identify a Plex Media Server.
 */
internal fun parseGdmResponse(
    payload: String,
    senderAddress: String?,
): DiscoveredPlexServer? {
    val trimmed = payload.trim()
    if (trimmed.isEmpty()) return null
    val headers = LinkedHashMap<String, String>()
    for (rawLine in trimmed.lineSequence()) {
        val colon = rawLine.indexOf(':')
        if (colon <= 0) continue
        val key = rawLine.substring(0, colon).trim().lowercase()
        val value = rawLine.substring(colon + 1).trim()
        if (key.isNotEmpty() && value.isNotEmpty()) {
            headers.putIfAbsent(key, value)
        }
    }
    val contentType = headers[HEADER_CONTENT_TYPE]
    if (contentType != null && !contentType.contains(CONTENT_TYPE_PLEX_MARKER, ignoreCase = true)) {
        return null
    }
    val machineId = headers[HEADER_RESOURCE_ID]?.takeIf { it.isNotEmpty() } ?: return null
    val resolvedAddress =
        senderAddress?.trim()?.takeIf { it.isNotEmpty() }
            ?: headers[HEADER_HOST]?.takeIf { it.isNotEmpty() }
            ?: return null
    val port =
        headers[HEADER_PORT]
            ?.toIntOrNull()
            ?.takeIf { it in MIN_PORT..MAX_PORT }
            ?: PlexUrlNormalizer.DEFAULT_HTTP_PORT
    val name = headers[HEADER_NAME]?.takeIf { it.isNotEmpty() } ?: DEFAULT_DISCOVERED_NAME
    return DiscoveredPlexServer(
        name = name,
        machineIdentifier = machineId,
        address = resolvedAddress,
        port = port,
    )
}

const val DEFAULT_PLEX_DISCOVERY_TIMEOUT_MS = 2_500L
const val PLEX_GDM_PORT = 32_414
const val PLEX_GDM_MULTICAST_ADDRESS = "239.0.0.250"
const val PLEX_GDM_BROADCAST_ADDRESS = "255.255.255.255"
const val PLEX_GDM_SEARCH_MESSAGE = "M-SEARCH * HTTP/1.1\r\n\r\n"

private val GDM_TARGETS = listOf(PLEX_GDM_MULTICAST_ADDRESS, PLEX_GDM_BROADCAST_ADDRESS)

private const val TAG = "PlexGdmDiscovery"
private const val HEADER_CONTENT_TYPE = "content-type"
private const val HEADER_RESOURCE_ID = "resource-identifier"
private const val HEADER_NAME = "name"
private const val HEADER_PORT = "port"
private const val HEADER_HOST = "host"
private const val CONTENT_TYPE_PLEX_MARKER = "plex"
private const val RECEIVE_BUFFER_BYTES = 4096
private const val SOCKET_SLICE_MS = 250L
private const val MIN_TIMEOUT_MS = 100L
private const val MIN_PORT = 1
private const val MAX_PORT = 65_535
private const val DEFAULT_DISCOVERED_NAME = "Plex Media Server"
