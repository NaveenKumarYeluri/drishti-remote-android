package dev.drishti.core.transport

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull

data class UdpTransportOptions(
    val initialRetransmitMs: Int = 180,
    val maxRetransmitMs: Int = 1000,
    val keepAliveIntervalMs: Int = 5000,
    val idleTimeoutMs: Int = 30000,
    val sendQueueCapacity: Int = 8,
)

internal data class UdpDatagram(
    val data: ByteArray,
    val address: InetAddress,
    val port: Int,
)

internal interface UdpDatagramSocket : AutoCloseable {
    fun send(data: ByteArray, address: InetAddress, port: Int)

    /** Blocks for up to [timeoutMs]; returns null on timeout or when closed. */
    fun receive(bufferSize: Int, timeoutMs: Int): UdpDatagram?

    override fun close()
}

internal class JavaUdpDatagramSocket(private val socket: DatagramSocket) : UdpDatagramSocket {
    override fun send(data: ByteArray, address: InetAddress, port: Int) {
        socket.send(DatagramPacket(data, data.size, address, port))
    }

    override fun receive(bufferSize: Int, timeoutMs: Int): UdpDatagram? {
        val buffer = ByteArray(bufferSize)
        val packet = DatagramPacket(buffer, buffer.size)
        val deadline = System.nanoTime() + timeoutMs.coerceAtLeast(1).toLong() * 1_000_000L
        while (true) {
            val remainingMs = (deadline - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0) {
                return null
            }
            packet.setLength(buffer.size)
            try {
                socket.soTimeout = remainingMs.toInt().coerceAtLeast(1)
                socket.receive(packet)
                return UdpDatagram(
                    data = buffer.copyOf(packet.length),
                    address = packet.address,
                    port = packet.port,
                )
            } catch (_: PortUnreachableException) {
                // A stale ICMP port-unreachable from an earlier probe on Windows/Android must not
                // tear down a live UDP socket; keep waiting until the receive deadline.
                if (socket.isClosed) return null
            } catch (_: SocketTimeoutException) {
                return null
            } catch (_: SocketException) {
                return null
            } catch (_: IOException) {
                return null
            }
        }
    }

    override fun close() {
        try {
            socket.close()
        } catch (_: Exception) {
            // ignored
        }
    }
}

/**
 * Reliable, ordered, payload-agnostic frame transport over one UDP socket (IPv4 or IPv6). Matches
 * the Windows `UdpTransport` wire format (`DRU1`): fragmentation, 128-fragment sliding window with
 * cumulative + 128-bit SACK ACKs, retransmission with backoff, strict messageId delivery,
 * keepalives and idle timeout. Session packets are already end-to-end encrypted by SecureSession.
 */
class UdpTransport internal constructor(
    private val socket: UdpDatagramSocket,
    private val remoteAddress: InetAddress,
    private val remotePort: Int,
    @Volatile private var sessionToken: Long,
    private val options: UdpTransportOptions = UdpTransportOptions(),
) : Transport, RekeyableUdpTransport {
    companion object {
        const val MAX_DATAGRAM_BYTES = 1200
        const val MAX_FRAME_BYTES = TcpTransport.MAX_FRAME_BYTES
        const val MAX_IN_FLIGHT_FRAGMENTS = 128
        const val MAX_AHEAD_MESSAGES = 64
        const val MAX_BUFFERED_BYTES = 32 * 1024 * 1024
        private const val MAX_INBOUND_FRAMES = 256

        private const val HEADER_SIZE = 16
        private const val DATA_HEADER_SIZE = 28
        private const val ACK_SIZE = 36
        private const val MAX_FRAGMENT_PAYLOAD = MAX_DATAGRAM_BYTES - DATA_HEADER_SIZE
        private const val MAX_FRAGMENTS_PER_MESSAGE = (MAX_FRAME_BYTES + MAX_FRAGMENT_PAYLOAD - 1) / MAX_FRAGMENT_PAYLOAD
        private const val RECEIVE_BUFFER_BYTES = 2048
        private const val PACKET_DATA = 1
        private const val PACKET_ACK = 2
        private const val PACKET_BYE = 3
        private const val PACKET_KEEP_ALIVE = 4
        private const val FLAG_BINARY = 1
        private const val MASK32 = 0xFFFFFFFFL
        private val magic = "DRU1".toByteArray(Charsets.US_ASCII)

        fun create(
            socket: DatagramSocket,
            remoteEndPoint: InetSocketAddress,
            sessionToken: Long,
            options: UdpTransportOptions = UdpTransportOptions(),
        ): UdpTransport = UdpTransport(
            socket = JavaUdpDatagramSocket(socket),
            remoteAddress = remoteEndPoint.address,
            remotePort = remoteEndPoint.port,
            sessionToken = sessionToken,
            options = options,
        )
    }

    override val kind: TransportKind = TransportKind.DirectUdp

    val remoteEndPoint: InetSocketAddress
        get() = InetSocketAddress(remoteAddress, remotePort)

    val isClosed: Boolean
        get() = closed.get()

    @Volatile
    private var previousSessionToken: Long? = null

    /** True when the peer sent the graceful UDP `bye` control packet. */
    @Volatile
    var peerClosedGracefully: Boolean = false
        private set

    override fun rekeySessionToken(srpSessionKey: ByteArray) {
        synchronized(lock) {
            val oldToken = sessionToken
            previousSessionToken = oldToken
            sessionToken = dev.drishti.core.crypto.Srp.deriveP2PToken(srpSessionKey, oldToken)
        }
    }

    private val closed = AtomicBoolean(false)
    private val inboundCompleted = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inbound = Channel<TransportFrame>(MAX_INBOUND_FRAMES)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lock = Any()
    private val sendLock = Any()
    private val outgoingSlots = Semaphore(options.sendQueueCapacity.coerceAtLeast(1))
    private val outgoing = ArrayDeque<OutgoingMessage>()
    private val inFlight = ArrayList<InFlightFragment>()
    private val receivedOutOfOrder = HashSet<Long>()
    private val assemblies = HashMap<Long, MessageAssembly>()
    private val completed = TreeMap<Long, CompletedMessage>()

    private var currentMessage: OutgoingMessage? = null
    private var currentFragmentIndex = 0
    private var currentFragCount = 0
    private var currentMessageId = 0L
    private var nextMessageId = 0L
    private var nextSeq = 0L
    private var receiveNextSeq = 0L
    private var nextDeliverMessageId = 0L
    private var bufferedBytes = 0L

    init {
        scope.launch { receiveLoop() }
        scope.launch { sendLoop() }
    }

    override suspend fun sendText(text: String) {
        sendFrame(binary = false, payload = text.toByteArray(Charsets.UTF_8))
    }

    override suspend fun sendBinary(data: ByteArray) {
        sendFrame(binary = true, payload = data)
    }

    private suspend fun sendFrame(binary: Boolean, payload: ByteArray) {
        if (payload.size > MAX_FRAME_BYTES) {
            throw IOException("Frame of ${payload.size} bytes exceeds the $MAX_FRAME_BYTES byte limit.")
        }
        if (closed.get()) {
            throw IOException("UDP transport is closed.")
        }
        outgoingSlots.acquire()
        if (closed.get()) {
            outgoingSlots.release()
            throw IOException("UDP transport is closed.")
        }
        synchronized(lock) {
            outgoing.addLast(OutgoingMessage(binary, payload, sessionToken))
        }
        wake.trySend(Unit)
    }

    override suspend fun receive(): TransportFrame? = inbound.receiveCatching().getOrNull()

    /** Closes the UDP path without sending a graceful bye (used when switching to relay failover). */
    fun abort() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        completeInbound()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        try {
            sendRaw(buildControlPacket(PACKET_BYE))
        } catch (_: Exception) {
            // Best effort notification; the peer also has an idle timeout.
        }
        completeInbound()
    }

    private fun completeInbound() {
        if (!inboundCompleted.compareAndSet(false, true)) {
            return
        }
        closed.set(true)
        inbound.close()
        wake.trySend(Unit)
        repeat(options.sendQueueCapacity.coerceAtLeast(1) + MAX_IN_FLIGHT_FRAGMENTS) {
            try {
                outgoingSlots.release()
            } catch (_: Exception) {
                // ignored
            }
        }
        try {
            socket.close()
        } catch (_: Exception) {
            // ignored
        }
        scope.cancel()
    }

    private suspend fun receiveLoop() {
        try {
            while (!closed.get() && scope.isActive) {
                val datagram = socket.receive(RECEIVE_BUFFER_BYTES, options.idleTimeoutMs.coerceAtLeast(50)) ?: break
                if (closed.get()) {
                    break
                }
                if (datagram.address != remoteAddress || datagram.port != remotePort) {
                    continue
                }
                try {
                    handleDatagram(datagram.data)
                } catch (_: Exception) {
                    // Malformed datagrams and best-effort send failures must not kill the loop.
                }
            }
        } finally {
            completeInbound()
        }
    }

    private suspend fun sendLoop() {
        try {
            val nowStart = nowMs()
            var keepAliveDue = nowStart + options.keepAliveIntervalMs.coerceAtLeast(100)
            val initialRto = options.initialRetransmitMs.coerceAtLeast(20).toLong()
            val maxRto = maxOf(initialRto, options.maxRetransmitMs.toLong())
            while (!closed.get() && scope.isActive) {
                val now = nowMs()
                val packets = ArrayList<ByteArray>()
                var releaseSlots = 0
                var nextDue = Long.MAX_VALUE

                synchronized(lock) {
                    for (fragment in inFlight) {
                        if (fragment.nextRetryAt <= now) {
                            val shift = fragment.retries.coerceAtMost(4)
                            val retryDelay = minOf(maxRto, initialRto shl shift).coerceAtLeast(1L)
                            fragment.retries += 1
                            fragment.nextRetryAt = now + retryDelay
                            packets.add(fragment.datagram)
                        }
                        if (fragment.nextRetryAt < nextDue) {
                            nextDue = fragment.nextRetryAt
                        }
                    }

                    while (inFlight.size < MAX_IN_FLIGHT_FRAGMENTS) {
                        var message = currentMessage
                        if (message == null) {
                            if (outgoing.isEmpty()) {
                                break
                            }
                            message = outgoing.removeFirst()
                            currentMessage = message
                            currentFragmentIndex = 0
                            currentFragCount = if (message.payload.isEmpty()) {
                                1
                            } else {
                                (message.payload.size + MAX_FRAGMENT_PAYLOAD - 1) / MAX_FRAGMENT_PAYLOAD
                            }
                            currentMessageId = nextMessageId
                            nextMessageId = (nextMessageId + 1) and MASK32
                        }
                        val offset = currentFragmentIndex * MAX_FRAGMENT_PAYLOAD
                        val remaining = message.payload.size - offset
                        val length = if (message.payload.isEmpty()) 0 else minOf(MAX_FRAGMENT_PAYLOAD, maxOf(0, remaining))
                        val seq = nextSeq
                        nextSeq = (nextSeq + 1) and MASK32
                        val retryAt = now + initialRto
                        val datagram = buildDataPacket(
                            seq = seq,
                            messageId = currentMessageId,
                            fragmentIndex = currentFragmentIndex,
                            fragmentCount = currentFragCount,
                            binary = message.binary,
                            token = message.token,
                            payload = message.payload,
                            offset = offset,
                            length = length,
                        )
                        inFlight.add(InFlightFragment(seq, datagram, retryAt))
                        packets.add(datagram)
                        currentFragmentIndex += 1
                        if (currentFragmentIndex >= currentFragCount) {
                            currentMessage = null
                            releaseSlots += 1
                        }
                        if (retryAt < nextDue) {
                            nextDue = retryAt
                        }
                    }

                    if (now >= keepAliveDue) {
                        packets.add(buildControlPacket(PACKET_KEEP_ALIVE))
                        keepAliveDue = now + options.keepAliveIntervalMs.coerceAtLeast(100)
                    }
                    if (keepAliveDue < nextDue) {
                        nextDue = keepAliveDue
                    }
                }

                if (releaseSlots > 0) {
                    repeat(releaseSlots) { outgoingSlots.release() }
                }
                for (packet in packets) {
                    sendRaw(packet)
                }
                val due = if (nextDue == Long.MAX_VALUE) now + 1000L else nextDue
                val waitMs = (due - nowMs()).coerceIn(1L, 1000L)
                withTimeoutOrNull(waitMs) { wake.receive() }
            }
        } catch (_: CancellationException) {
            // Closing.
        } catch (_: Exception) {
            // Socket/transport failure: mark closed and complete the inbound channel.
        } finally {
            completeInbound()
        }
    }

    private fun handleDatagram(data: ByteArray): Boolean {
        if (data.size < HEADER_SIZE || !startsWith(data, magic)) {
            return false
        }
        val buffer = ByteBuffer.wrap(data)
        val packetToken = buffer.getLong(8)
        val type = data[4].toInt() and 0xFF
        val tokenAccepted = synchronized(lock) {
            val currentToken = sessionToken
            val previousToken = previousSessionToken
            if (packetToken == currentToken) {
                if (previousToken != null) {
                    previousSessionToken = null
                }
                true
            } else {
                previousToken != null && packetToken == previousToken && type != PACKET_BYE
            }
        }
        if (!tokenAccepted) {
            return false
        }
        val flags = data[5].toInt() and 0xFF
        return when (type) {
            PACKET_DATA -> {
                if (data.size < DATA_HEADER_SIZE) {
                    return false
                }
                val seq = buffer.getInt(16).toLong() and MASK32
                val messageId = buffer.getInt(20).toLong() and MASK32
                val fragmentIndex = buffer.getShort(24).toInt() and 0xFFFF
                val fragmentCount = buffer.getShort(26).toInt() and 0xFFFF
                val payloadSize = data.size - DATA_HEADER_SIZE
                if (payloadSize > MAX_FRAGMENT_PAYLOAD ||
                    fragmentCount == 0 ||
                    fragmentCount > MAX_FRAGMENTS_PER_MESSAGE ||
                    fragmentIndex >= fragmentCount
                ) {
                    return false
                }
                val binary = (flags and FLAG_BINARY) != 0
                val payload = data.copyOfRange(DATA_HEADER_SIZE, data.size)
                var shouldAck = false
                var ackSeq = 0L
                var sackLow = 0L
                var sackHigh = 0L
                synchronized(lock) {
                    shouldAck = processDataLocked(seq, messageId, fragmentIndex, fragmentCount, binary, payload)
                    val ack = computeAckLocked()
                    ackSeq = ack.first
                    sackLow = ack.second
                    sackHigh = ack.third
                }
                if (shouldAck) {
                    val ackPacket = buildAckPacket(ackSeq, sackLow, sackHigh)
                    try {
                        sendRaw(ackPacket)
                    } catch (_: Exception) {
                        // ACK loss is recovered by retransmission.
                    }
                }
                true
            }

            PACKET_ACK -> {
                if (data.size != ACK_SIZE) {
                    return false
                }
                val ackSeq = buffer.getInt(16).toLong() and MASK32
                val sackLow = buffer.getLong(20)
                val sackHigh = buffer.getLong(28)
                if (handleAck(ackSeq, sackLow, sackHigh)) {
                    wake.trySend(Unit)
                }
                true
            }

            PACKET_KEEP_ALIVE -> data.size == HEADER_SIZE

            PACKET_BYE -> {
                if (data.size != HEADER_SIZE) {
                    return false
                }
                peerClosedGracefully = true
                completeInbound()
                true
            }

            else -> false
        }
    }

    private fun processDataLocked(
        seq: Long,
        messageId: Long,
        fragmentIndex: Int,
        fragmentCount: Int,
        binary: Boolean,
        payload: ByteArray,
    ): Boolean {
        if (isBefore32(messageId, nextDeliverMessageId)) {
            return true
        }
        val messageAhead = (messageId - nextDeliverMessageId) and MASK32
        if (messageAhead >= MAX_AHEAD_MESSAGES) {
            return false
        }
        val existing = assemblies[messageId]
        if (existing != null && (existing.fragmentCount != fragmentCount || existing.binary != binary)) {
            return false
        }
        if (bufferedBytes + payload.size > MAX_BUFFERED_BYTES) {
            return false
        }

        var duplicateSeq = false
        if (isBefore32(seq, receiveNextSeq)) {
            duplicateSeq = true
        } else {
            val ahead = (seq - receiveNextSeq) and MASK32
            if (ahead > 512L) {
                return false
            }
            if (!receivedOutOfOrder.add(seq)) {
                duplicateSeq = true
            } else {
                while (receivedOutOfOrder.remove(receiveNextSeq)) {
                    receiveNextSeq = (receiveNextSeq + 1) and MASK32
                }
            }
        }

        if (!duplicateSeq) {
            storeFragmentLocked(messageId, fragmentIndex, fragmentCount, binary, payload)
        }
        return true
    }

    private fun storeFragmentLocked(
        messageId: Long,
        fragmentIndex: Int,
        fragmentCount: Int,
        binary: Boolean,
        payload: ByteArray,
    ) {
        val assembly = assemblies.getOrPut(messageId) { MessageAssembly(fragmentCount, binary) }
        if (assembly.parts[fragmentIndex] != null) {
            return
        }
        assembly.parts[fragmentIndex] = payload
        assembly.received += 1
        assembly.totalBytes += payload.size
        bufferedBytes += payload.size
        if (assembly.received < assembly.fragmentCount) {
            return
        }
        val assembled = ByteArray(assembly.totalBytes)
        var offset = 0
        for (part in assembly.parts) {
            val bytes = part ?: continue
            bytes.copyInto(assembled, offset)
            offset += bytes.size
        }
        assemblies.remove(messageId)
        completed[messageId] = CompletedMessage(binary, assembled)
        while (true) {
            val done = completed[nextDeliverMessageId] ?: break
            val frame = if (done.binary) {
                TransportFrame.Binary(done.data)
            } else {
                TransportFrame.Text(String(done.data, Charsets.UTF_8))
            }
            if (!inbound.trySend(frame).isSuccess) {
                break
            }
            completed.remove(nextDeliverMessageId)
            bufferedBytes = (bufferedBytes - done.data.size).coerceAtLeast(0L)
            nextDeliverMessageId = (nextDeliverMessageId + 1) and MASK32
        }
    }

    private fun computeAckLocked(): Triple<Long, Long, Long> =
        Triple(receiveNextSeq, sackLowLocked(), sackHighLocked())

    private fun sackLowLocked(): Long {
        var bits = 0L
        for (seq in receivedOutOfOrder) {
            val delta = (seq - receiveNextSeq) and MASK32
            if (delta < 64) {
                bits = bits or (1L shl delta.toInt())
            }
        }
        return bits
    }

    private fun sackHighLocked(): Long {
        var bits = 0L
        for (seq in receivedOutOfOrder) {
            val delta = (seq - receiveNextSeq) and MASK32
            if (delta in 64L..127L) {
                bits = bits or (1L shl (delta - 64).toInt())
            }
        }
        return bits
    }

    private fun handleAck(ackSeq: Long, sackLow: Long, sackHigh: Long): Boolean {
        synchronized(lock) {
            var removed = false
            for (i in inFlight.indices.reversed()) {
                val seq = inFlight[i].seq
                var acked = isBefore32(seq, ackSeq)
                if (!acked) {
                    val delta = (seq - ackSeq) and MASK32
                    if (delta < 64) {
                        acked = ((sackLow ushr delta.toInt()) and 1L) != 0L
                    } else if (delta < 128) {
                        acked = ((sackHigh ushr (delta - 64).toInt()) and 1L) != 0L
                    }
                }
                if (acked) {
                    inFlight.removeAt(i)
                    removed = true
                }
            }
            return removed
        }
    }

    private fun buildDataPacket(
        seq: Long,
        messageId: Long,
        fragmentIndex: Int,
        fragmentCount: Int,
        binary: Boolean,
        token: Long,
        payload: ByteArray,
        offset: Int,
        length: Int,
    ): ByteArray {
        val packet = ByteArray(DATA_HEADER_SIZE + length)
        writeHeader(packet, PACKET_DATA, if (binary) FLAG_BINARY else 0, token)
        val buffer = ByteBuffer.wrap(packet)
        buffer.putInt(16, (seq and MASK32).toInt())
        buffer.putInt(20, (messageId and MASK32).toInt())
        buffer.putShort(24, (fragmentIndex and 0xFFFF).toShort())
        buffer.putShort(26, (fragmentCount and 0xFFFF).toShort())
        if (length > 0) {
            payload.copyInto(packet, DATA_HEADER_SIZE, offset, offset + length)
        }
        return packet
    }

    private fun buildAckPacket(ackSeq: Long, sackLow: Long, sackHigh: Long): ByteArray {
        val packet = ByteArray(ACK_SIZE)
        writeHeader(packet, PACKET_ACK, 0)
        val buffer = ByteBuffer.wrap(packet)
        buffer.putInt(16, (ackSeq and MASK32).toInt())
        buffer.putLong(20, sackLow)
        buffer.putLong(28, sackHigh)
        return packet
    }

    private fun buildControlPacket(type: Int): ByteArray {
        val packet = ByteArray(HEADER_SIZE)
        writeHeader(packet, type, 0)
        return packet
    }

    private fun writeHeader(packet: ByteArray, type: Int, flags: Int, token: Long = sessionToken) {
        magic.copyInto(packet, 0)
        packet[4] = type.toByte()
        packet[5] = flags.toByte()
        packet[6] = 0
        packet[7] = 0
        ByteBuffer.wrap(packet).putLong(8, token)
    }

    private fun isBefore32(a: Long, b: Long): Boolean = ((a - b).toInt()) < 0

    private fun sendRaw(packet: ByteArray) {
        synchronized(sendLock) {
            socket.send(packet, remoteAddress, remotePort)
        }
    }

    private fun startsWith(data: ByteArray, prefix: ByteArray): Boolean {
        if (data.size < prefix.size) return false
        for (i in prefix.indices) {
            if (data[i] != prefix[i]) return false
        }
        return true
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    private data class OutgoingMessage(val binary: Boolean, val payload: ByteArray, val token: Long)

    private class InFlightFragment(
        val seq: Long,
        val datagram: ByteArray,
        var nextRetryAt: Long,
    ) {
        var retries: Int = 0
    }

    private class MessageAssembly(
        val fragmentCount: Int,
        val binary: Boolean,
    ) {
        val parts: Array<ByteArray?> = arrayOfNulls(fragmentCount)
        var received: Int = 0
        var totalBytes: Int = 0
    }

    private data class CompletedMessage(val binary: Boolean, val data: ByteArray)
}
