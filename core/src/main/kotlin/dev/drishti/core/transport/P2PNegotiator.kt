package dev.drishti.core.transport

import dev.drishti.core.protocol.UdpReflection
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal data class P2PNegotiationResult(
    val upgraded: Boolean,
    val transport: Transport,
)

/** Result of the host-side relay -> direct UDP upgrade helper. */
data class HostP2PResult(
    val upgraded: Boolean,
    val transport: Transport,
)

/**
 * Host-side relay -> direct UDP upgrade helper for the Android host engine. Checks the relay
 * transport's [P2PRelayEndpoint] capability and runs the same hole-punch negotiation as the
 * controller, falling back to the unchanged relay transport when P2P is unavailable or fails.
 */
suspend fun upgradeHostRelayToP2P(
    relay: Transport,
    timeoutMs: Long = 3000L,
): HostP2PResult {
    val endpoint = relay as? P2PRelayEndpoint ?: return HostP2PResult(false, relay)
    val port = endpoint.udpReflectorPort
    if (!endpoint.supportsP2P || port == null || port !in 1..65535) {
        return HostP2PResult(false, relay)
    }
    val result = P2PNegotiator.tryUpgradeAsync(
        relay = relay,
        isHost = true,
        relayHost = endpoint.relayHost,
        udpReflectorPort = port,
        timeoutMs = timeoutMs,
    )
    return HostP2PResult(result.upgraded, result.transport)
}

/**
 * Attempts to upgrade a paired relay session to a direct UDP path using relay-mediated candidate
 * exchange and simultaneous hole punching. Mirrors the Windows P2PNegotiator protocol and falls
 * back cleanly to relay when probing or validation fails.
 */
internal object P2PNegotiator {
    private const val PREFIX = "drishti-p2p:"
    private const val PROTOCOL_VERSION = 1
    private const val PROBE_INTERVAL_MS = 70L
    private const val ABORT_CONFIRM_MS = 600L
    private const val SUCCESS_GRACE_MS = 35L
    private const val MAX_CANDIDATES = 8
    private const val PROBE_PACKET_SIZE = 13
    private const val PROBE_OPCODE = 'P'.code.toByte()
    private const val ACK_OPCODE = 'A'.code.toByte()
    private val probeMagic = "DRP1".toByteArray(Charsets.US_ASCII)
    private val secureRandom = SecureRandom()
    private val json = Json {
        encodeDefaults = false
        ignoreUnknownKeys = true
    }

    suspend fun tryUpgradeAsync(
        relay: Transport,
        isHost: Boolean,
        relayHost: String,
        udpReflectorPort: Int,
        timeoutMs: Long = 3000L,
    ): P2PNegotiationResult = withContext(Dispatchers.IO) {
        if (udpReflectorPort !in 1..65535) {
            return@withContext P2PNegotiationResult(false, relay)
        }
        val totalMs = timeoutMs.coerceIn(150L, 15_000L).toInt()
        val messages = Channel<P2PMessage>(Channel.UNLIMITED)
        val pending = ConcurrentLinkedQueue<TransportFrame>()
        val relayClosed = AtomicBoolean(false)
        val readerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val reader = readerScope.launch {
            try {
                while (isActive) {
                    val frame = relay.receive() ?: break
                    val message = (frame as? TransportFrame.Text)?.let { parseRelayMessage(it.value) }
                    if (message != null) {
                        messages.trySend(message)
                    } else {
                        pending.add(frame)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Cancellation or relay closure ends the reader.
            } finally {
                relayClosed.set(true)
                messages.close()
            }
        }

        var upgradedTransport: Transport? = null
        try {
            upgradedTransport = negotiateCore(
                relay = relay,
                isHost = isHost,
                relayHost = relayHost,
                udpReflectorPort = udpReflectorPort,
                totalMs = totalMs,
                messages = messages,
                relayClosed = relayClosed,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            upgradedTransport = null
        } finally {
            readerScope.cancel()
            withContext(NonCancellable) {
                withTimeoutOrNull(500L) { reader.join() }
            }
        }

        if (upgradedTransport != null) {
            P2PNegotiationResult(true, upgradedTransport)
        } else {
            val fallback: Transport = if (pending.isEmpty()) relay else ReplayTransport(relay, pending)
            P2PNegotiationResult(false, fallback)
        }
    }

    private suspend fun negotiateCore(
        relay: Transport,
        isHost: Boolean,
        relayHost: String,
        udpReflectorPort: Int,
        totalMs: Int,
        messages: Channel<P2PMessage>,
        relayClosed: AtomicBoolean,
    ): UdpTransport? {
        val deadline = System.currentTimeMillis() + totalMs
        var socket: DatagramSocket? = null
        try {
            val reflector = resolveIPv4(relayHost) ?: return null
            socket = openSocket()
            val activeSocket = socket ?: return null
            val localPort = activeSocket.localPort
            val reflectBudget = (totalMs * 0.25).toInt().coerceIn(80, 800)
            val publicEndpoint = reflect(activeSocket, reflector, udpReflectorPort, reflectBudget)
            val ownNonce = ByteArray(16).also { secureRandom.nextBytes(it) }
            val ownCandidates = buildCandidates(publicEndpoint, localPort)
            val ownOffer = P2PMessage(
                type = "offer",
                version = PROTOCOL_VERSION,
                nonce = toHex(ownNonce),
                candidates = ownCandidates,
            )
            if (!sendRelayText(relay, PREFIX + json.encodeToString(P2PMessage.serializer(), ownOffer))) {
                return null
            }

            var peerOffer: P2PMessage? = null
            while (System.currentTimeMillis() < deadline && !relayClosed.get()) {
                while (true) {
                    val result = messages.tryReceive()
                    if (!result.isSuccess) break
                    val message = result.getOrThrow()
                    when (message.type) {
                        "abort" -> {
                            sendRelayText(relay, PREFIX + "{\"type\":\"abort\"}")
                            return null
                        }

                        "offer" -> peerOffer = message
                    }
                    if (peerOffer != null) break
                }
                if (peerOffer != null) break
                delay(10L)
            }

            val peerNonce = fromHex16(peerOffer?.nonce)
            val peerEndpoints = parseCandidates(peerOffer?.candidates)
            if (peerOffer == null ||
                peerNonce == null ||
                ownCandidates.isEmpty() ||
                peerEndpoints.isEmpty()
            ) {
                abortAndConfirm(relay, messages, relayClosed)
                return null
            }

            val hostNonce = if (isHost) ownNonce else peerNonce
            val controllerNonce = if (isHost) peerNonce else ownNonce
            val sessionToken = deriveToken(hostNonce, controllerNonce)
            val probePacket = buildProbePacket(PROBE_OPCODE, sessionToken)
            val ackPacket = buildProbePacket(ACK_OPCODE, sessionToken)
            val receiveBuffer = ByteArray(512)

            var localReady = false
            var sentCommit = false
            var peerCommitted = false
            var committedAt = 0L
            var peerAddress: InetAddress? = null
            var peerPort = 0
            var lastProbeAt = 0L
            var success = false

            while (System.currentTimeMillis() < deadline && !relayClosed.get()) {
                currentCoroutineContext().ensureActive()
                var aborted = false
                while (true) {
                    val result = messages.tryReceive()
                    if (!result.isSuccess) break
                    val message = result.getOrThrow()
                    when (message.type) {
                        "abort" -> aborted = true
                        "commit" -> peerCommitted = true
                    }
                }
                if (aborted) {
                    sendRelayText(relay, PREFIX + "{\"type\":\"abort\"}")
                    return null
                }

                if (localReady && !sentCommit) {
                    if (!sendRelayText(relay, PREFIX + "{\"type\":\"commit\"}")) {
                        break
                    }
                    sentCommit = true
                }
                if (localReady && sentCommit && peerCommitted) {
                    if (committedAt == 0L) {
                        committedAt = System.currentTimeMillis()
                    } else if (System.currentTimeMillis() - committedAt >= SUCCESS_GRACE_MS) {
                        success = true
                        break
                    }
                }

                val now = System.currentTimeMillis()
                if (now - lastProbeAt >= PROBE_INTERVAL_MS) {
                    lastProbeAt = now
                    for ((address, port) in peerEndpoints) {
                        try {
                            activeSocket.send(DatagramPacket(probePacket, probePacket.size, address, port))
                        } catch (_: IOException) {
                            // Retry on the next interval.
                        }
                    }
                }

                try {
                    activeSocket.soTimeout = 10
                    while (true) {
                        val packet = DatagramPacket(receiveBuffer, receiveBuffer.size)
                        try {
                            activeSocket.receive(packet)
                        } catch (_: SocketTimeoutException) {
                            break
                        } catch (_: SocketException) {
                            break
                        }
                        val opcode = parseProbePacket(packet.data, packet.length, sessionToken) ?: continue
                        if (opcode == PROBE_OPCODE) {
                            try {
                                activeSocket.send(DatagramPacket(ackPacket, ackPacket.size, packet.address, packet.port))
                            } catch (_: IOException) {
                                // Peer will keep probing.
                            }
                        } else if (opcode == ACK_OPCODE) {
                            localReady = true
                            peerAddress = packet.address
                            peerPort = packet.port
                        }
                    }
                } catch (_: IOException) {
                    // Transient ICMP errors are ignored.
                }
                delay(10L)
            }

            val selectedAddress = peerAddress
            if (success && selectedAddress != null && peerPort in 1..65535) {
                socket = null
                return UdpTransport(
                    socket = JavaUdpDatagramSocket(activeSocket),
                    remoteAddress = selectedAddress,
                    remotePort = peerPort,
                    sessionToken = sessionToken,
                )
            }

            abortAndConfirm(relay, messages, relayClosed)
            return null
        } finally {
            if (socket != null) {
                try {
                    socket.close()
                } catch (_: Exception) {
                    // ignored
                }
            }
        }
    }

    private suspend fun abortAndConfirm(
        relay: Transport,
        messages: Channel<P2PMessage>,
        relayClosed: AtomicBoolean,
    ) {
        sendRelayText(relay, PREFIX + "{\"type\":\"abort\"}")
        val waitUntil = System.currentTimeMillis() + ABORT_CONFIRM_MS
        while (System.currentTimeMillis() < waitUntil && !relayClosed.get()) {
            while (true) {
                val result = messages.tryReceive()
                if (!result.isSuccess) break
                if (result.getOrThrow().type == "abort") {
                    return
                }
            }
            delay(10L)
        }
    }

    private suspend fun sendRelayText(relay: Transport, text: String): Boolean {
        return try {
            relay.sendText(text)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun openSocket(): DatagramSocket {
        val socket = DatagramSocket(null)
        socket.reuseAddress = false
        socket.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0))
        return socket
    }

    private fun resolveIPv4(host: String): Inet4Address? {
        return try {
            InetAddress.getAllByName(host)
                .firstNotNullOfOrNull { UdpReflection.normalizeIPv4(it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun reflect(
        socket: DatagramSocket,
        reflector: InetAddress,
        reflectorPort: Int,
        timeoutMs: Int,
    ): InetSocketAddress? {
        val nonce = ByteArray(UdpReflection.NONCE_SIZE).also { secureRandom.nextBytes(it) }
        val request = UdpReflection.buildRequest(nonce)
        val buffer = ByteArray(512)
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastSend = 0L
        try {
            while (System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (now - lastSend >= 120L) {
                    lastSend = now
                    socket.send(DatagramPacket(request, request.size, reflector, reflectorPort))
                }
                socket.soTimeout = 40
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    if (packet.address == reflector && packet.port == reflectorPort) {
                        val parsed = UdpReflection.tryParseResponse(buffer.copyOf(packet.length), nonce)
                        if (parsed != null) {
                            return parsed
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    // Send again / keep waiting until the reflection budget expires.
                } catch (_: SocketException) {
                    // Transient ICMP errors from a previous send are ignored.
                }
            }
        } catch (_: IOException) {
            // Reflection failure simply means no public candidate.
        }
        return null
    }

    private fun buildCandidates(publicEndpoint: InetSocketAddress?, localPort: Int): List<String> {
        val result = ArrayList<String>()
        fun add(address: InetAddress?, port: Int) {
            val ipv4 = address?.let { UdpReflection.normalizeIPv4(it) } ?: return
            if (port !in 1..65535 || ipv4.isAnyLocalAddress || ipv4.isMulticastAddress) {
                return
            }
            val text = "${ipv4.hostAddress}:$port"
            if (text !in result && result.size < MAX_CANDIDATES) {
                result.add(text)
            }
        }

        if (publicEndpoint != null) {
            add(publicEndpoint.address, publicEndpoint.port)
        }
        if (localPort in 1..65535) {
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                while (interfaces != null && interfaces.hasMoreElements()) {
                    val networkInterface = interfaces.nextElement()
                    val addresses = networkInterface.inetAddresses
                    while (addresses.hasMoreElements()) {
                        val raw = addresses.nextElement()
                        val ipv4 = UdpReflection.normalizeIPv4(raw) ?: continue
                        if (!ipv4.isLoopbackAddress &&
                            !ipv4.isLinkLocalAddress &&
                            !ipv4.isAnyLocalAddress &&
                            !ipv4.isMulticastAddress
                        ) {
                            add(ipv4, localPort)
                        }
                    }
                }
            } catch (_: Exception) {
                // Local candidates are best effort.
            }
        }
        return result
    }

    private fun parseCandidates(candidates: List<String>?): List<Pair<InetAddress, Int>> {
        if (candidates == null) return emptyList()
        val result = ArrayList<Pair<InetAddress, Int>>()
        val seen = HashSet<String>()
        for (candidate in candidates) {
            if (result.size >= MAX_CANDIDATES) break
            val colon = candidate.lastIndexOf(':')
            if (colon <= 0 || colon == candidate.lastIndex) continue
            val host = candidate.substring(0, colon)
            val port = candidate.substring(colon + 1).toIntOrNull() ?: continue
            if (port !in 1..65535) continue
            val address = parseIPv4Literal(host) ?: continue
            val key = "${address.hostAddress}:$port"
            if (seen.add(key)) {
                result.add(address to port)
            }
        }
        return result
    }

    private fun parseIPv4Literal(host: String): Inet4Address? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0..3) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() }) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            bytes[i] = value.toByte()
        }
        return InetAddress.getByAddress(bytes) as? Inet4Address
    }

    private fun deriveToken(hostNonce: ByteArray, controllerNonce: ByteArray): Long {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("drishti/p2p/v1".toByteArray(Charsets.US_ASCII))
        digest.update(hostNonce)
        digest.update(controllerNonce)
        return ByteBuffer.wrap(digest.digest()).long
    }

    private fun buildProbePacket(opcode: Byte, token: Long): ByteArray {
        val packet = ByteArray(PROBE_PACKET_SIZE)
        probeMagic.copyInto(packet, 0)
        packet[4] = opcode
        ByteBuffer.wrap(packet).putLong(5, token)
        return packet
    }

    private fun parseProbePacket(data: ByteArray, length: Int, token: Long): Byte? {
        if (length != PROBE_PACKET_SIZE) return null
        for (i in probeMagic.indices) {
            if (data[i] != probeMagic[i]) return null
        }
        if (ByteBuffer.wrap(data).getLong(5) != token) return null
        val opcode = data[4]
        return if (opcode == PROBE_OPCODE || opcode == ACK_OPCODE) opcode else null
    }

    private fun parseRelayMessage(text: String): P2PMessage? {
        if (!text.startsWith(PREFIX)) return null
        return try {
            val parsed = json.decodeFromString(P2PMessage.serializer(), text.substring(PREFIX.length))
            if (parsed.type !in setOf("offer", "commit", "abort")) null else parsed
        } catch (_: Exception) {
            null
        }
    }

    private fun toHex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val builder = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val value = b.toInt() and 0xFF
            builder.append(digits[value ushr 4])
            builder.append(digits[value and 0x0F])
        }
        return builder.toString()
    }

    private fun fromHex16(hex: String?): ByteArray? {
        if (hex == null || hex.length != 32) return null
        val out = ByteArray(16)
        for (i in 0 until 16) {
            val high = hex[i * 2].digitToIntOrNull(16) ?: return null
            val low = hex[i * 2 + 1].digitToIntOrNull(16) ?: return null
            out[i] = ((high shl 4) or low).toByte()
        }
        return out
    }

    @Serializable
    private data class P2PMessage(
        val type: String = "",
        val version: Int? = null,
        val nonce: String? = null,
        val candidates: List<String>? = null,
    )
}

/** Replays frames consumed during P2P negotiation back to the session before delegating. */
internal class ReplayTransport(
    private val inner: Transport,
    private val pending: ConcurrentLinkedQueue<TransportFrame>,
) : Transport {
    override val kind: TransportKind
        get() = inner.kind

    override suspend fun sendText(text: String) = inner.sendText(text)

    override suspend fun sendBinary(data: ByteArray) = inner.sendBinary(data)

    override suspend fun receive(): TransportFrame? = pending.poll() ?: inner.receive()

    override fun close() {
        inner.close()
    }
}
