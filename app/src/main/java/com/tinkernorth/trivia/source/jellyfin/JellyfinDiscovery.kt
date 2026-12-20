// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.jellyfin

import android.util.Log
import com.tinkernorth.trivia.core.jellyfin.DiscoveredJellyfinServer
import com.tinkernorth.trivia.core.jellyfin.JellyfinUrlNormalizer
import com.tinkernorth.trivia.di.MonotonicClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** Discovers Jellyfin servers advertising on the local network. */
interface JellyfinDiscoveryGateway {
    suspend fun discover(timeoutMs: Long = DEFAULT_DISCOVERY_TIMEOUT_MS): List<DiscoveredJellyfinServer>
}

/**
 * Broadcasts Jellyfin's UDP auto-discovery probe (`"who is JellyfinServer?"` to
 * `255.255.255.255:7359`) and collects unique servers responding before [timeoutMs] elapses.
 */
class UdpJellyfinDiscovery(
    private val json: Json,
    private val io: CoroutineDispatcher,
    private val clock: MonotonicClock,
    private val localNetworkAllowed: () -> Boolean,
) : JellyfinDiscoveryGateway {
    override suspend fun discover(timeoutMs: Long): List<DiscoveredJellyfinServer> =
        withContext(io) {
            if (!localNetworkAllowed()) return@withContext emptyList()
            val boundedTimeout = timeoutMs.coerceAtLeast(MIN_TIMEOUT_MS)
            val discovered = LinkedHashMap<String, DiscoveredJellyfinServer>()
            val deadlineMs = clock.nowMs() + boundedTimeout
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    sendProbe(socket)
                    collectResponses(socket, deadlineMs, discovered)
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "LAN discovery blocked by security policy: ${e.message}")
            } catch (e: IOException) {
                Log.w(TAG, "LAN discovery I/O error: ${e.message}")
            }
            discovered.values.toList()
        }

    private fun sendProbe(socket: DatagramSocket) {
        val payload = JELLYFIN_DISCOVERY_MESSAGE.toByteArray(Charsets.UTF_8)
        val broadcastAddress = InetAddress.getByName(BROADCAST_ADDRESS)
        val packet = DatagramPacket(payload, payload.size, broadcastAddress, JELLYFIN_DISCOVERY_PORT)
        socket.send(packet)
    }

    private suspend fun collectResponses(
        socket: DatagramSocket,
        deadlineMs: Long,
        discovered: MutableMap<String, DiscoveredJellyfinServer>,
    ) {
        val buffer = ByteArray(RECEIVE_BUFFER_BYTES)
        while (true) {
            currentCoroutineContext().ensureActive()
            val remainingMs = deadlineMs - clock.nowMs()
            if (remainingMs <= 0L) break
            socket.soTimeout = remainingMs.coerceAtMost(SOCKET_SLICE_MS).toInt().coerceAtLeast(1)
            val packet = DatagramPacket(buffer, buffer.size)
            val received = receiveOne(socket, packet) ?: continue
            parseDiscoveryPacket(received, json)?.let { server ->
                discovered.putIfAbsent(server.id, server)
            }
        }
    }

    private fun receiveOne(
        socket: DatagramSocket,
        packet: DatagramPacket,
    ): String? =
        try {
            socket.receive(packet)
            String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
        } catch (_: SocketTimeoutException) {
            null
        }
}

@Serializable
private data class DiscoveryPayloadDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("Address") val address: String? = null,
    @SerialName("EndpointAddress") val endpointAddress: String? = null,
)

/** Parses a single UDP discovery JSON packet into a [DiscoveredJellyfinServer], or null when malformed. */
internal fun parseDiscoveryPacket(
    payload: String,
    json: Json,
): DiscoveredJellyfinServer? {
    val dto = decodeDiscoveryDto(payload.trim(), json) ?: return null
    val id = dto.id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val rawAddress =
        dto.address?.trim()?.takeIf { it.isNotEmpty() }
            ?: dto.endpointAddress?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedAddress = rawAddress?.let(JellyfinUrlNormalizer::normalizeOrNull) ?: return null
    val name = dto.name?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_DISCOVERED_NAME
    return DiscoveredJellyfinServer(
        id = id,
        name = name,
        address = normalizedAddress,
    )
}

private fun decodeDiscoveryDto(
    trimmed: String,
    json: Json,
): DiscoveryPayloadDto? {
    if (trimmed.isEmpty()) return null
    return try {
        json.decodeFromString<DiscoveryPayloadDto>(trimmed)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

const val DEFAULT_DISCOVERY_TIMEOUT_MS = 2_500L
const val JELLYFIN_DISCOVERY_PORT = 7359
const val JELLYFIN_DISCOVERY_MESSAGE = "who is JellyfinServer?"

private const val TAG = "JellyfinDiscovery"
private const val BROADCAST_ADDRESS = "255.255.255.255"
private const val RECEIVE_BUFFER_BYTES = 4096
private const val SOCKET_SLICE_MS = 250L
private const val MIN_TIMEOUT_MS = 100L
private const val DEFAULT_DISCOVERED_NAME = "Jellyfin Server"
