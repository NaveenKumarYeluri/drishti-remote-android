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
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.StandardProtocolFamily
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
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
    val retainsRelay: Boolean = false,
)

/** Result of the host-side relay -> direct UDP upgrade helper. */
data class HostP2PResult(
    val upgraded: Boolean,
    val transport: Transport,
    val retainsRelay: Boolean = false,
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
    return HostP2PResult(result.upgraded, result.transport, result.retainsRelay)
}

/**
 * Attempts to upgrade a paired relay session to a direct UDP path using relay-mediated candidate
 * exchange and simultaneous hole punching. Mirrors the Windows P2PNegotiator protocol and falls
 * back cleanly to relay when probing or validation fails.
 */
internal object P2PNegotiator {
    private const val PREFIX = "drishti-p2p:"
    private const val PROTOCOL_VERSION = 3
    private const val LEGACY_PROTOCOL_VERSION = 1
    private const val PROBE_INTERVAL_MS = 70L
    private const val ABORT_CONFIRM_MS = 600L
    private const val SUCCESS_GRACE_MS = 35L
    private const val MAX_CANDIDATES = 8
    private const val MAX_PEER_SOCKET_ID = 15
    private const val SOCKETS_PER_FAMILY = 2
    private const val LEGACY_PROBE_PACKET_SIZE = 13
    private const val PROBE_PACKET_SIZE = 15
    private const val PROBE_OPCODE = 'P'.code.toByte()
    private const val ACK_OPCODE = 'A'.code.toByte()
    private val legacyProbeMagic = "DRP1".toByteArray(Charsets.US_ASCII)
    private val probeMagic = "DRP2".toByteArray(Charsets.US_ASCII)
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
        val fallbackFrames = Channel<TransportFrame>(Channel.UNLIMITED)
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
                        fallbackFrames.trySend(frame)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Cancellation or relay closure ends the reader.
            } finally {
                relayClosed.set(true)
                messages.close()
                fallbackFrames.close()
            }
        }

        var negotiated: NegotiatedUdp? = null
        var keepReaderAlive = false
        try {
            negotiated = negotiateCore(
                relay = relay,
                isHost = isHost,
                relayHost = relayHost,
                udpReflectorPort = udpReflectorPort,
                totalMs = totalMs,
                messages = messages,
                relayClosed = relayClosed,
            )
            if (negotiated?.failover == true) {
                keepReaderAlive = true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            negotiated = null
        } finally {
            if (!keepReaderAlive) {
                readerScope.cancel()
                withContext(NonCancellable) {
                    withTimeoutOrNull(500L) { reader.join() }
                }
            }
        }

        val upgraded = negotiated
        if (upgraded != null) {
            if (upgraded.failover) {
                // Keep the relay reader alive so the relayed session can take over if UDP drops.
                val fallback = PumpedRelayTransport(relay, fallbackFrames, readerScope)
                val failoverTransport = FailoverTransport(upgraded.transport, fallback)
                P2PNegotiationResult(true, failoverTransport, retainsRelay = true)
            } else {
                P2PNegotiationResult(true, upgraded.transport)
            }
        } else {
            val fallback: Transport = ReplayTransport(relay, fallbackFrames)
            P2PNegotiationResult(false, fallback)
        }
    }

    private data class NegotiatedUdp(
        val transport: UdpTransport,
        val failover: Boolean,
    )

    private class CandidateSocket(
        val id: Int,
        val socket: DatagramSocket,
        val family: Int,
        val reflector: InetSocketAddress,
    ) {
        var publicEndpoint: InetSocketAddress? = null
    }

    private suspend fun negotiateCore(
        relay: Transport,
        isHost: Boolean,
        relayHost: String,
        udpReflectorPort: Int,
        totalMs: Int,
        messages: Channel<P2PMessage>,
        relayClosed: AtomicBoolean,
    ): NegotiatedUdp? {
        val deadline = System.currentTimeMillis() + totalMs
        val reflectors = resolveReflectors(relayHost)
        if (reflectors.isEmpty()) return null
        val ownedSockets = ArrayList<CandidateSocket>()
        try {
            var nextId = 0
            for (family in listOf(4, 6)) {
                val reflector = reflectors.firstOrNull { familyOf(it) == family } ?: continue
                repeat(SOCKETS_PER_FAMILY) {
                    val socket = try {
                        openSocket(family)
                    } catch (_: Exception) {
                        null
                    }
                    if (socket != null) {
                        ownedSockets.add(
                            CandidateSocket(
                                id = nextId++,
                                socket = socket,
                                family = family,
                                reflector = InetSocketAddress(reflector, udpReflectorPort),
                            ),
                        )
                    }
                }
            }
            if (ownedSockets.isEmpty()) return null

            val reflectBudget = (totalMs * 0.25).toInt().coerceIn(80, 800)
            coroutineScope {
                ownedSockets.map { candidate ->
                    async {
                        candidate.publicEndpoint = reflect(
                            candidate.socket,
                            candidate.reflector.address,
                            candidate.reflector.port,
                            reflectBudget,
                        )
                    }
                }.awaitAll()
            }

            val ownNonce = ByteArray(16).also { secureRandom.nextBytes(it) }
            val ownCandidates = buildCandidates(ownedSockets)
            val ownOffer = P2PMessage(
                type = "offer",
                version = PROTOCOL_VERSION,
                failover = true,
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

            val offer = peerOffer ?: return null
            val useV2 = (offer.version ?: LEGACY_PROTOCOL_VERSION) >= 2
            val useFailover = offer.failover == true
            val activeSockets: List<CandidateSocket>
            if (useV2) {
                activeSockets = ownedSockets.toList()
            } else {
                // Older peers use DRP1 probes and one socket. Prefer IPv4 for legacy interop.
                val primary = ownedSockets.firstOrNull { it.family == 4 } ?: ownedSockets.first()
                ownedSockets.filter { it !== primary }.forEach { closeQuietly(it.socket) }
                ownedSockets.removeAll { it !== primary }
                activeSockets = listOf(primary)
            }
            val socketById = activeSockets.associateBy { it.id }

            val hostNonce = if (isHost) ownNonce else peerNonce
            val controllerNonce = if (isHost) peerNonce else ownNonce
            val sessionToken = deriveToken(hostNonce, controllerNonce)
            val legacyProbePacket = buildLegacyProbePacket(PROBE_OPCODE, sessionToken)
            val legacyAckPacket = buildLegacyProbePacket(ACK_OPCODE, sessionToken)
            val v2ProbePackets = activeSockets.associate { it.id to buildProbePacket(PROBE_OPCODE, sessionToken, it.id) }
            val v2AckPackets = activeSockets.associate { it.id to buildProbePacket(ACK_OPCODE, sessionToken, it.id) }
            val receiveBuffer = ByteArray(512)

            var localReady = false
            var legacySentCommit = false
            var peerCommitted = false
            var selectedOwn: Int? = null
            var selectedPeer: Int? = null
            var selectedEndpoint: InetSocketAddress? = null
            var committedAt = 0L
            var lastProbeAt = 0L
            var sentCommitOwn: Int? = null
            var sentCommitPeer: Int? = null
            var peerCommitOwn: Int? = null
            var peerCommitPeer: Int? = null
            val paths = HashMap<Pair<Int, Int>, InetSocketAddress>()
            var success = false

            fun trySelectPair(ownId: Int, peerId: Int, endpoint: InetSocketAddress): Boolean {
                if (!socketById.containsKey(ownId) || peerId !in 0..MAX_PEER_SOCKET_ID) {
                    return false
                }
                if (selectedOwn != ownId || selectedPeer != peerId) {
                    selectedOwn = ownId
                    selectedPeer = peerId
                    selectedEndpoint = endpoint
                    localReady = true
                    sentCommitOwn = null
                    sentCommitPeer = null
                    committedAt = 0L
                } else {
                    selectedEndpoint = endpoint
                }
                return true
            }

            while (System.currentTimeMillis() < deadline && !relayClosed.get()) {
                currentCoroutineContext().ensureActive()
                var aborted = false
                while (true) {
                    val result = messages.tryReceive()
                    if (!result.isSuccess) break
                    val message = result.getOrThrow()
                    when (message.type) {
                        "abort" -> aborted = true
                        "commit" -> {
                            if (!useV2) {
                                peerCommitted = true
                            } else {
                                val ps = message.socket
                                val pp = message.peerSocket
                                if (ps != null && pp != null && ps in 0..MAX_PEER_SOCKET_ID && pp in 0..MAX_PEER_SOCKET_ID) {
                                    peerCommitPeer = ps
                                    peerCommitOwn = pp
                                    peerCommitted = false
                                }
                            }
                        }
                    }
                }
                if (aborted) {
                    sendRelayText(relay, PREFIX + "{\"type\":\"abort\"}")
                    return null
                }

                if (useV2) {
                    val currentOwn = selectedOwn
                    val currentPeer = selectedPeer
                    if (currentOwn != null && currentPeer != null) {
                        if (peerCommitOwn == currentOwn && peerCommitPeer == currentPeer) {
                            peerCommitted = true
                        } else {
                            val targetOwn = peerCommitOwn
                            val targetPeer = peerCommitPeer
                            if (!isHost && targetOwn != null && targetPeer != null) {
                                val adopted = paths[targetOwn to targetPeer]
                                if (adopted != null &&
                                    (targetOwn != currentOwn || targetPeer != currentPeer) &&
                                    trySelectPair(targetOwn, targetPeer, adopted)
                                ) {
                                    // Both sides picked a different first-ack path simultaneously. The host's
                                    // committed pair wins; the controller adopts it AFTER confirming it saw
                                    // the host's probe/ack on that socket and re-commits to converge.
                                    peerCommitted = true
                                }
                            }
                        }
                    }
                }

                if (localReady) {
                    if (useV2) {
                        val commitOwn = selectedOwn
                        val commitPeer = selectedPeer
                        if (commitOwn != null && commitPeer != null &&
                            (sentCommitOwn != commitOwn || sentCommitPeer != commitPeer)
                        ) {
                            val commit = P2PMessage(type = "commit", socket = commitOwn, peerSocket = commitPeer)
                            if (!sendRelayText(relay, PREFIX + json.encodeToString(P2PMessage.serializer(), commit))) {
                                break
                            }
                            sentCommitOwn = commitOwn
                            sentCommitPeer = commitPeer
                        }
                    } else if (!legacySentCommit) {
                        if (!sendRelayText(relay, PREFIX + "{\"type\":\"commit\"}")) {
                            break
                        }
                        legacySentCommit = true
                    }
                }

                val sentMatches = if (useV2) {
                    selectedOwn != null && sentCommitOwn == selectedOwn && sentCommitPeer == selectedPeer
                } else {
                    legacySentCommit
                }
                if (localReady && sentMatches && peerCommitted) {
                    if (committedAt == 0L) {
                        committedAt = System.currentTimeMillis()
                    } else if (System.currentTimeMillis() - committedAt >= SUCCESS_GRACE_MS) {
                        success = true
                        break
                    }
                } else {
                    committedAt = 0L
                }

                val now = System.currentTimeMillis()
                if (now - lastProbeAt >= PROBE_INTERVAL_MS) {
                    lastProbeAt = now
                    for (candidate in activeSockets) {
                        val packet = if (useV2) v2ProbePackets.getValue(candidate.id) else legacyProbePacket
                        for ((endpointAddress, endpointPort) in peerEndpoints) {
                            if (familyOf(endpointAddress) != candidate.family) continue
                            try {
                                candidate.socket.send(DatagramPacket(packet, packet.size, endpointAddress, endpointPort))
                            } catch (_: IOException) {
                                // Retry on the next interval.
                            }
                        }
                    }
                }

                for (candidate in activeSockets) {
                    try {
                        candidate.socket.soTimeout = 10
                        while (true) {
                            val packet = DatagramPacket(receiveBuffer, receiveBuffer.size)
                            try {
                                candidate.socket.receive(packet)
                            } catch (_: SocketTimeoutException) {
                                break
                            } catch (_: PortUnreachableException) {
                                continue
                            } catch (_: SocketException) {
                                break
                            }
                            val source = InetSocketAddress(packet.address, packet.port)
                            if (useV2) {
                                val parsed = parseProbePacketV2(packet.data, packet.length, sessionToken) ?: continue
                                val opcode = parsed.first
                                val peerSocketId = parsed.second
                                paths[candidate.id to peerSocketId] = source
                                if (opcode == PROBE_OPCODE) {
                                    val ack = v2AckPackets.getValue(candidate.id)
                                    try {
                                        candidate.socket.send(
                                            DatagramPacket(ack, ack.size, packet.address, packet.port),
                                        )
                                    } catch (_: IOException) {
                                        // Peer will keep probing.
                                    }
                                } else if (selectedOwn == null) {
                                    trySelectPair(candidate.id, peerSocketId, source)
                                } else if (selectedOwn == candidate.id && selectedPeer == peerSocketId) {
                                    selectedEndpoint = source
                                }
                            } else {
                                val opcode = parseLegacyProbePacket(packet.data, packet.length, sessionToken) ?: continue
                                if (opcode == PROBE_OPCODE) {
                                    try {
                                        candidate.socket.send(
                                            DatagramPacket(
                                                legacyAckPacket,
                                                legacyAckPacket.size,
                                                packet.address,
                                                packet.port,
                                            ),
                                        )
                                    } catch (_: IOException) {
                                        // Peer will keep probing.
                                    }
                                } else {
                                    localReady = true
                                    selectedOwn = candidate.id
                                    selectedEndpoint = source
                                }
                            }
                        }
                    } catch (_: IOException) {
                        // Transient ICMP errors are ignored.
                    }
                }
                delay(10L)
            }

            val winningOwn = selectedOwn
            val winningEndpoint = selectedEndpoint
            val winner = if (winningOwn != null) socketById[winningOwn] else null
            if (success && winner != null && winningEndpoint != null) {
                ownedSockets.remove(winner)
                ownedSockets.forEach { closeQuietly(it.socket) }
                ownedSockets.clear()
                val transport = UdpTransport(
                    socket = JavaUdpDatagramSocket(winner.socket),
                    remoteAddress = winningEndpoint.address,
                    remotePort = winningEndpoint.port,
                    sessionToken = sessionToken,
                )
                return NegotiatedUdp(transport, useFailover)
            }

            abortAndConfirm(relay, messages, relayClosed)
            return null
        } finally {
            ownedSockets.forEach { closeQuietly(it.socket) }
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

    private fun openSocket(family: Int): DatagramSocket {
        if (family == 6) {
            val channel = DatagramChannel.open(StandardProtocolFamily.INET6)
            try {
                channel.bind(InetSocketAddress(InetAddress.getByName("::"), 0))
                return channel.socket()
            } catch (e: Exception) {
                try {
                    channel.close()
                } catch (_: Exception) {
                    // ignored
                }
                throw e
            }
        }
        val socket = DatagramSocket(null)
        socket.reuseAddress = false
        socket.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0))
        return socket
    }

    private fun resolveReflectors(relayHost: String): List<InetAddress> {
        return try {
            var host = relayHost.trim()
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length - 1)
            }
            InetAddress.getAllByName(host)
                .mapNotNull { UdpReflection.normalizeAddress(it) }
                .distinct()
                .sortedWith(
                    compareBy<InetAddress>(
                        { if (it is Inet4Address) 0 else 1 },
                        { it.hostAddress.orEmpty() },
                    ),
                )
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun familyOf(address: InetAddress): Int = if (address is Inet4Address) 4 else 6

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
                } catch (_: PortUnreachableException) {
                    // Transient ICMP errors from a previous send are ignored.
                } catch (_: SocketException) {
                    // Transient ICMP errors from a previous send are ignored.
                }
            }
        } catch (_: IOException) {
            // Reflection failure simply means no public candidate.
        }
        return null
    }

    private fun buildCandidates(sockets: List<CandidateSocket>): List<String> {
        val result = ArrayList<String>()
        val seen = HashSet<String>()
        fun add(address: InetAddress?, port: Int) {
            val normalized = address?.let { UdpReflection.normalizeAddress(it) } ?: return
            if (port !in 1..65535) return
            if (normalized.isAnyLocalAddress ||
                normalized.isMulticastAddress ||
                (normalized is Inet6Address && (normalized.isLinkLocalAddress || normalized.hostAddress?.contains('%') == true))
            ) {
                return
            }
            val host = normalized.hostAddress ?: return
            val text = if (normalized is Inet6Address) "[$host]:$port" else "$host:$port"
            if (seen.add(text) && result.size < MAX_CANDIDATES) {
                result.add(text)
            }
        }

        // Public (reflected) endpoints for every candidate socket come first so multiple ports are
        // preserved even when a host has several local interfaces. Older peers consume the first 8.
        for (candidate in sockets) {
            val publicEndpoint = candidate.publicEndpoint ?: continue
            add(publicEndpoint.address, publicEndpoint.port)
        }

        val localV4 = localAddresses(ipv4 = true)
        val localV6 = localAddresses(ipv4 = false)
        for (candidate in sockets) {
            val localAddresses = if (candidate.family == 4) localV4 else localV6
            val port = candidate.socket.localPort
            for (address in localAddresses) {
                add(address, port)
            }
        }
        return result
    }

    private fun localAddresses(ipv4: Boolean): List<InetAddress> {
        val result = ArrayList<InetAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback || networkInterface.isVirtual) continue
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val raw = addresses.nextElement()
                    val address = UdpReflection.normalizeAddress(raw) ?: continue
                    if ((address is Inet4Address) != ipv4) continue
                    if (address.isLoopbackAddress ||
                        address.isLinkLocalAddress ||
                        address.isAnyLocalAddress ||
                        address.isMulticastAddress ||
                        address.hostAddress?.contains('%') == true
                    ) {
                        continue
                    }
                    if (address !in result) {
                        result.add(address)
                    }
                }
            }
        } catch (_: Exception) {
            // Local candidates are best effort.
        }
        return result
    }

    private fun parseCandidates(candidates: List<String>?): List<Pair<InetAddress, Int>> {
        if (candidates == null) return emptyList()
        val result = ArrayList<Pair<InetAddress, Int>>()
        val seen = HashSet<String>()
        for (candidate in candidates) {
            if (result.size >= MAX_CANDIDATES) break
            val parsed = parseEndpointLiteral(candidate) ?: continue
            val key = "${parsed.address.hostAddress}:${parsed.port}"
            if (seen.add(key)) {
                result.add(parsed.address to parsed.port)
            }
        }
        return result
    }

    private fun parseEndpointLiteral(text: String): InetSocketAddress? {
        val value = text.trim()
        if (value.isEmpty() || value.length > 64) return null
        val host: String
        val portText: String
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            if (close <= 1 || close + 2 > value.length || value[close + 1] != ':') return null
            host = value.substring(1, close)
            portText = value.substring(close + 2)
        } else {
            val colon = value.lastIndexOf(':')
            if (colon <= 0 || colon == value.lastIndex) return null
            host = value.substring(0, colon)
            portText = value.substring(colon + 1)
            if (host.contains(':')) return null
        }
        if (portText.isEmpty() || portText.length > 5 || portText.any { !it.isDigit() }) return null
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        val address = parseAddressLiteral(host) ?: return null
        if (address.isAnyLocalAddress ||
            address.isMulticastAddress ||
            (address is Inet6Address && (address.isLinkLocalAddress || address.hostAddress?.contains('%') == true))
        ) {
            return null
        }
        return InetSocketAddress(address, port)
    }

    private fun parseAddressLiteral(host: String): InetAddress? {
        if (!host.contains(':')) {
            return parseIPv4Literal(host)
        }
        if (host.isEmpty() || host.length > 45) return null
        if (host.any { ch ->
                !(ch.isDigit() || ch in 'a'..'f' || ch in 'A'..'F' || ch == ':' || ch == '.')
            }
        ) {
            return null
        }
        return try {
            val address = InetAddress.getByName(host)
            if (address is Inet6Address) UdpReflection.normalizeAddress(address) else null
        } catch (_: Exception) {
            null
        }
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

    private fun buildLegacyProbePacket(opcode: Byte, token: Long): ByteArray {
        val packet = ByteArray(LEGACY_PROBE_PACKET_SIZE)
        legacyProbeMagic.copyInto(packet, 0)
        packet[4] = opcode
        ByteBuffer.wrap(packet).putLong(5, token)
        return packet
    }

    private fun buildProbePacket(opcode: Byte, token: Long, socketId: Int): ByteArray {
        val packet = ByteArray(PROBE_PACKET_SIZE)
        probeMagic.copyInto(packet, 0)
        packet[4] = opcode
        ByteBuffer.wrap(packet).putLong(5, token)
        packet[13] = ((socketId ushr 8) and 0xFF).toByte()
        packet[14] = (socketId and 0xFF).toByte()
        return packet
    }

    private fun parseLegacyProbePacket(data: ByteArray, length: Int, token: Long): Byte? {
        if (length != LEGACY_PROBE_PACKET_SIZE) return null
        for (i in legacyProbeMagic.indices) {
            if (data[i] != legacyProbeMagic[i]) return null
        }
        if (ByteBuffer.wrap(data).getLong(5) != token) return null
        val opcode = data[4]
        return if (opcode == PROBE_OPCODE || opcode == ACK_OPCODE) opcode else null
    }

    private fun parseProbePacketV2(data: ByteArray, length: Int, token: Long): Pair<Byte, Int>? {
        if (length != PROBE_PACKET_SIZE) return null
        for (i in probeMagic.indices) {
            if (data[i] != probeMagic[i]) return null
        }
        if (ByteBuffer.wrap(data).getLong(5) != token) return null
        val opcode = data[4]
        if (opcode != PROBE_OPCODE && opcode != ACK_OPCODE) return null
        val socketId = ((data[13].toInt() and 0xFF) shl 8) or (data[14].toInt() and 0xFF)
        if (socketId !in 0..MAX_PEER_SOCKET_ID) return null
        return opcode to socketId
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

    private fun closeQuietly(socket: DatagramSocket) {
        try {
            socket.close()
        } catch (_: Exception) {
            // ignored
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
        val failover: Boolean? = null,
        val nonce: String? = null,
        val candidates: List<String>? = null,
        val socket: Int? = null,
        val peerSocket: Int? = null,
    )
}

/** Replays frames consumed during P2P negotiation back to the session before delegating. */
internal class ReplayTransport(
    private val inner: Transport,
    private val pending: ReceiveChannel<TransportFrame>,
) : Transport {
    override val kind: TransportKind
        get() = inner.kind

    override suspend fun sendText(text: String) = inner.sendText(text)

    override suspend fun sendBinary(data: ByteArray) = inner.sendBinary(data)

    override suspend fun receive(): TransportFrame? =
        pending.receiveCatching().getOrNull() ?: inner.receive()

    override fun close() {
        inner.close()
    }
}

/** Relay transport kept alive after P2P upgrade; receives frames pumped by the negotiation reader. */
internal class PumpedRelayTransport(
    private val inner: Transport,
    private val frames: ReceiveChannel<TransportFrame>,
    private val readerScope: CoroutineScope,
) : Transport {
    override val kind: TransportKind
        get() = inner.kind

    override suspend fun sendText(text: String) = inner.sendText(text)

    override suspend fun sendBinary(data: ByteArray) = inner.sendBinary(data)

    override suspend fun receive(): TransportFrame? = frames.receiveCatching().getOrNull()

    override fun close() {
        readerScope.cancel()
        try {
            inner.close()
        } catch (_: Exception) {
            // ignored
        }
    }
}
