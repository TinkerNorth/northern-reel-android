// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.emby

import android.content.Context
import android.util.Log
import com.tinkernorth.trivia.core.emby.DiscoveredEmbyServer
import com.tinkernorth.trivia.core.emby.EmbyUrlNormalizer
import com.tinkernorth.trivia.di.IoDispatcher
import com.tinkernorth.trivia.di.MonotonicClock
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import dagger.hilt.android.qualifiers.ApplicationContext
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
import javax.inject.Inject
import javax.inject.Singleton

/** Discovers Emby servers advertising on the local network. */
interface EmbyDiscoveryGateway {
    suspend fun discover(timeoutMs: Long = DEFAULT_EMBY_DISCOVERY_TIMEOUT_MS): List<DiscoveredEmbyServer>
}

/**
 * Broadcasts Emby's UDP auto-discovery probe (`"who is EmbyServer?"` to
 * `255.255.255.255:7359`) and collects unique servers responding before [timeoutMs] elapses.
 */
@Singleton
class EmbyDiscovery internal constructor(
    private val json: Json,
    private val io: CoroutineDispatcher,
    private val clock: MonotonicClock,
    private val localNetworkAllowed: () -> Boolean,
) : EmbyDiscoveryGateway {
    @Inject
    constructor(
        json: Json,
        @ApplicationContext context: Context,
        @IoDispatcher io: CoroutineDispatcher,
        clock: MonotonicClock,
    ) : this(
        json = json,
        io = io,
        clock = clock,
        localNetworkAllowed = { hasLocalNetworkPermission(context) },
    )

    override suspend fun discover(timeoutMs: Long): List<DiscoveredEmbyServer> =
        withContext(io) {
            if (!localNetworkAllowed()) return@withContext emptyList()
            val boundedTimeout = timeoutMs.coerceAtLeast(MIN_TIMEOUT_MS)
            val discovered = LinkedHashMap<String, DiscoveredEmbyServer>()
            val deadlineMs = clock.nowMs() + boundedTimeout
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    sendProbe(socket)
                    collectResponses(socket, deadlineMs, discovered)
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Emby LAN discovery blocked by security policy: ${e.message}")
            } catch (e: IOException) {
                Log.w(TAG, "Emby LAN discovery I/O error: ${e.message}")
            }
            discovered.values.toList()
        }

    private fun sendProbe(socket: DatagramSocket) {
        val payload = EMBY_DISCOVERY_MESSAGE.toByteArray(Charsets.UTF_8)
        val broadcastAddress = InetAddress.getByName(BROADCAST_ADDRESS)
        val packet = DatagramPacket(payload, payload.size, broadcastAddress, EMBY_DISCOVERY_PORT)
        socket.send(packet)
    }

    private suspend fun collectResponses(
        socket: DatagramSocket,
        deadlineMs: Long,
        discovered: MutableMap<String, DiscoveredEmbyServer>,
    ) {
        val buffer = ByteArray(RECEIVE_BUFFER_BYTES)
        while (true) {
            currentCoroutineContext().ensureActive()
            val remainingMs = deadlineMs - clock.nowMs()
            if (remainingMs <= 0L) break
            socket.soTimeout = remainingMs.coerceAtMost(SOCKET_SLICE_MS).toInt().coerceAtLeast(1)
            val packet = DatagramPacket(buffer, buffer.size)
            val received = receiveOne(socket, packet) ?: continue
            parseEmbyDiscoveryPacket(received, json)?.let { server ->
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
private data class EmbyDiscoveryPayloadDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("Address") val address: String? = null,
    @SerialName("EndpointAddress") val endpointAddress: String? = null,
)

/** Parses a single Emby UDP discovery JSON packet into a [DiscoveredEmbyServer], or null when malformed. */
internal fun parseEmbyDiscoveryPacket(
    payload: String,
    json: Json,
): DiscoveredEmbyServer? {
    val dto = decodeDiscoveryDto(payload.trim(), json) ?: return null
    val id = dto.id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val rawAddress =
        dto.address?.trim()?.takeIf { it.isNotEmpty() }
            ?: dto.endpointAddress?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedAddress = rawAddress?.let(EmbyUrlNormalizer::normalizeOrNull) ?: return null
    val name = dto.name?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_DISCOVERED_NAME
    return DiscoveredEmbyServer(
        id = id,
        name = name,
        address = normalizedAddress,
    )
}

private fun decodeDiscoveryDto(
    trimmed: String,
    json: Json,
): EmbyDiscoveryPayloadDto? {
    if (trimmed.isEmpty()) return null
    return try {
        json.decodeFromString<EmbyDiscoveryPayloadDto>(trimmed)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

const val DEFAULT_EMBY_DISCOVERY_TIMEOUT_MS = 2_500L
const val EMBY_DISCOVERY_PORT = 7359
const val EMBY_DISCOVERY_MESSAGE = "who is EmbyServer?"

private const val TAG = "EmbyDiscovery"
private const val BROADCAST_ADDRESS = "255.255.255.255"
private const val RECEIVE_BUFFER_BYTES = 4096
private const val SOCKET_SLICE_MS = 250L
private const val MIN_TIMEOUT_MS = 100L
private const val DEFAULT_DISCOVERED_NAME = "Emby Server"
