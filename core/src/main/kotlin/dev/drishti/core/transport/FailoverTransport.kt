package dev.drishti.core.transport

import java.io.IOException
import java.util.TreeMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Session transport that starts on a direct UDP path and transparently fails over to a still-open
 * relay session if the UDP path stops making progress. Every frame carries a sequence number and
 * is acknowledged cumulatively; on failover unacknowledged frames are resent over the relay and
 * duplicate deliveries are dropped, keeping the encrypted session counters aligned. Only enabled
 * when both peers advertise failover support in P2P negotiation.
 */
internal class FailoverTransport(
    private val primary: Transport,
    private val fallback: Transport,
    failoverTimeoutMs: Long = 4_000L,
) : Transport, FailoverAwareTransport, RekeyableUdpTransport {
    companion object {
        private const val FRAME_TEXT: Byte = 1
        private const val FRAME_BINARY: Byte = 2
        private const val FRAME_ACK: Byte = 3
        private const val HEADER_SIZE = 14
        private const val ACK_TIMEOUT_MS = 750L
        private const val MAX_REORDER_FRAMES = 512
        private const val MAX_UNACKED_FRAMES = 512
        private const val MAX_UNACKED_BYTES = 16L * 1024 * 1024
        private const val MAX_INBOUND_FRAMES = 256
        private val MAGIC = byteArrayOf('D'.code.toByte(), 'R'.code.toByte(), 'F'.code.toByte(), '1'.code.toByte())

        private fun buildFrame(type: Byte, seq: Long, payload: ByteArray): ByteArray {
            val wire = ByteArray(HEADER_SIZE + payload.size)
            MAGIC.copyInto(wire, 0)
            wire[4] = type
            wire[5] = 0
            writeLongBE(wire, 6, seq)
            payload.copyInto(wire, HEADER_SIZE)
            return wire
        }

        private fun writeLongBE(dest: ByteArray, offset: Int, value: Long) {
            for (i in 0 until 8) {
                dest[offset + i] = (value ushr (56 - i * 8)).toByte()
            }
        }

        private fun readLongBE(source: ByteArray, offset: Int): Long {
            var value = 0L
            for (i in 0 until 8) {
                value = (value shl 8) or (source[offset + i].toLong() and 0xFF)
            }
            return value
        }
    }

    private data class OutgoingFrame(
        val seq: Long,
        val wire: ByteArray,
        val written: CompletableDeferred<Unit>,
    ) {
        val payloadLength: Int get() = wire.size - HEADER_SIZE
    }

    private data class IncomingFrame(val type: Byte, val payload: ByteArray)

    private data class ParsedFrame(val type: Byte, val seq: Long, val payload: ByteArray)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inbound = Channel<TransportFrame>(MAX_INBOUND_FRAMES)
    private val sendWake = Channel<Unit>(Channel.CONFLATED)
    private val pendingAck = Channel<Pair<Long, Boolean>>(Channel.CONFLATED)
    private val lock = Any()
    private val unacked = TreeMap<Long, OutgoingFrame>()
    private val reorder = TreeMap<Long, IncomingFrame>()
    private val timeoutMs = failoverTimeoutMs.coerceIn(150L, 60_000L)

    @Volatile
    private var usingFallback = false
    private var fallbackEnded = false
    private var closed = false
    private var closing = false
    private var nextSendSeq = 0L
    private var nextWriteSeq = 0L
    private var lastAckedNext = 0L
    private var nextDeliverSeq = 0L
    private var unackedBytes = 0L
    private var unackedSinceMs = 0L
    private var lastAckProgressMs = System.currentTimeMillis()
    private var reorderBytes = 0L
    private var spaceSignal: CompletableDeferred<Unit>? = null

    /** Invoked once when the direct UDP path is abandoned in favor of the relay. */
    override var onSwitchedToFallback: (() -> Unit)? = null

    override fun rekeySessionToken(srpSessionKey: ByteArray) {
        (primary as? RekeyableUdpTransport)?.rekeySessionToken(srpSessionKey)
    }

    val isUsingFallback: Boolean
        get() = usingFallback

    override val kind: TransportKind
        get() = if (usingFallback) TransportKind.Relay else primary.kind

    init {
        scope.launch { sendLoop() }
        scope.launch { ackLoop() }
        scope.launch { monitorLoop() }
        scope.launch { readLoop(primary, fromFallback = false) }
        scope.launch { readLoop(fallback, fromFallback = true) }
    }

    override suspend fun sendText(text: String) {
        sendFrame(FRAME_TEXT, text.toByteArray(Charsets.UTF_8))
    }

    override suspend fun sendBinary(data: ByteArray) {
        sendFrame(FRAME_BINARY, data)
    }

    private suspend fun sendFrame(type: Byte, payload: ByteArray) {
        if (payload.size > TcpTransport.MAX_FRAME_BYTES - HEADER_SIZE) {
            throw IOException("Frame of ${payload.size} bytes exceeds the failover transport limit.")
        }
        waitForSpace()
        var created: OutgoingFrame? = null
        synchronized(lock) {
            if (closed || closing) {
                throw IOException("Failover transport is closed.")
            }
            val seq = nextSendSeq++
            val outgoing = OutgoingFrame(seq, buildFrame(type, seq, payload), CompletableDeferred())
            unacked[seq] = outgoing
            unackedBytes += payload.size
            if (unacked.size == 1) {
                unackedSinceMs = System.currentTimeMillis()
            }
            created = outgoing
        }
        val frame = created ?: throw IOException("Failover transport could not queue the frame.")
        sendWake.trySend(Unit)
        frame.written.await()
    }

    private suspend fun waitForSpace() {
        while (true) {
            val signal = synchronized(lock) {
                if (closed || closing) {
                    throw IOException("Failover transport is closed.")
                }
                if (unacked.size < MAX_UNACKED_FRAMES && unackedBytes < MAX_UNACKED_BYTES) {
                    return
                }
                spaceSignal ?: CompletableDeferred<Unit>().also { spaceSignal = it }
            }
            signal.await()
        }
    }

    override suspend fun receive(): TransportFrame? = inbound.receiveCatching().getOrNull()

    override fun close() {
        var first = false
        synchronized(lock) {
            if (!closed) {
                closed = true
                first = true
            }
            closing = true
        }
        if (!first) {
            return
        }
        completeSpaceWaiters()
        scope.cancel()
        failPending(IOException("Failover transport is closed."))
        inbound.close()
        sendWake.trySend(Unit)
        try {
            primary.close()
        } catch (_: Exception) {
            // ignored
        }
        try {
            fallback.close()
        } catch (_: Exception) {
            // ignored
        }
    }

    private suspend fun sendLoop() {
        try {
            while (currentCoroutineContext().isActive) {
                var frame: OutgoingFrame? = null
                var fallbackRoute = false
                synchronized(lock) {
                    if (closed) {
                        return
                    }
                    if (nextWriteSeq < lastAckedNext) {
                        nextWriteSeq = lastAckedNext
                    }
                    while (nextWriteSeq < nextSendSeq && !unacked.containsKey(nextWriteSeq)) {
                        nextWriteSeq++
                    }
                    if (nextWriteSeq < nextSendSeq) {
                        frame = unacked[nextWriteSeq]
                        fallbackRoute = usingFallback
                    }
                }
                val current = frame
                if (current == null) {
                    withTimeoutOrNull(100) { sendWake.receive() }
                    continue
                }
                try {
                    if (fallbackRoute) {
                        fallback.sendBinary(current.wire)
                    } else {
                        primary.sendBinary(current.wire)
                    }
                    var accepted = false
                    synchronized(lock) {
                        if (fallbackRoute || !usingFallback) {
                            current.written.complete(Unit)
                            if (nextWriteSeq == current.seq) {
                                nextWriteSeq++
                            }
                            accepted = true
                        }
                    }
                    if (!accepted) {
                        sendWake.trySend(Unit)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val stopping = synchronized(lock) { closed || closing }
                    if (stopping) {
                        return
                    }
                    if (!fallbackRoute) {
                        switchToFallback()
                        continue
                    }
                    failSession(e)
                    return
                }
            }
        } catch (_: CancellationException) {
            // normal shutdown
        } catch (e: Throwable) {
            failSession(e)
        }
    }

    private suspend fun monitorLoop() {
        try {
            while (currentCoroutineContext().isActive) {
                delay(100)
                var switchNow = false
                synchronized(lock) {
                    if (!usingFallback && !closed && !closing && unacked.isNotEmpty()) {
                        val now = System.currentTimeMillis()
                        val lastProgress = maxOf(unackedSinceMs, lastAckProgressMs)
                        switchNow = now - lastProgress >= timeoutMs
                    }
                }
                if (switchNow) {
                    switchToFallback()
                }
            }
        } catch (_: CancellationException) {
            // normal shutdown
        } catch (_: Throwable) {
            // ignored
        }
    }

    private suspend fun readLoop(source: Transport, fromFallback: Boolean) {
        try {
            while (currentCoroutineContext().isActive) {
                val frame = source.receive() ?: break
                handleIncomingFrame(frame, fromFallback)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // treated as path failure below
        }

        var failNow = false
        var switchNow = false
        synchronized(lock) {
            if (fromFallback) {
                fallbackEnded = true
                if (!closed && !closing && usingFallback) {
                    failNow = true
                }
            } else if (!closed && !closing && !usingFallback) {
                if (fallbackEnded) {
                    failNow = true
                } else {
                    // A graceful UDP bye can mean the peer switched to relay, so keep the session
                    // alive via the fallback instead of treating it as a full close.
                    switchNow = true
                }
            }
        }
        if (failNow) {
            failSession(IOException("The session transport was closed by the peer."))
        } else if (switchNow) {
            switchToFallback()
        }
    }

    private fun handleIncomingFrame(frame: TransportFrame, fromFallback: Boolean) {
        val parsed = parseFrame(frame) ?: return
        if (parsed.type == FRAME_ACK) {
            if (parsed.payload.isEmpty()) {
                processAck(parsed.seq)
            }
            return
        }

        var ackSeq: Long? = null
        var overflow = false
        synchronized(lock) {
            if (closed) {
                return
            }
            when {
                parsed.seq < nextDeliverSeq -> ackSeq = nextDeliverSeq
                parsed.seq == nextDeliverSeq -> {
                    if (!deliverLocked(parsed.type, parsed.payload)) {
                        overflow = true
                    } else {
                        nextDeliverSeq++
                        while (true) {
                            val next = reorder.remove(nextDeliverSeq) ?: break
                            reorderBytes -= next.payload.size
                            if (!deliverLocked(next.type, next.payload)) {
                                overflow = true
                                break
                            }
                            nextDeliverSeq++
                        }
                        ackSeq = nextDeliverSeq
                    }
                }
                else -> {
                    val ahead = parsed.seq - nextDeliverSeq
                    if (ahead <= MAX_REORDER_FRAMES &&
                        reorder.size < MAX_REORDER_FRAMES &&
                        reorderBytes + parsed.payload.size <= MAX_UNACKED_BYTES &&
                        !reorder.containsKey(parsed.seq)
                    ) {
                        reorder[parsed.seq] = IncomingFrame(parsed.type, parsed.payload)
                        reorderBytes += parsed.payload.size
                    }
                }
            }
        }
        if (overflow) {
            failSession(IOException("Inbound frame buffer overflow."))
            return
        }
        val ack = ackSeq
        if (ack != null) {
            pendingAck.trySend(ack to fromFallback)
        }
    }

    private fun deliverLocked(type: Byte, payload: ByteArray): Boolean {
        val frame = when (type) {
            FRAME_TEXT -> TransportFrame.Text(String(payload, Charsets.UTF_8))
            FRAME_BINARY -> TransportFrame.Binary(payload)
            else -> return true
        }
        return inbound.trySend(frame).isSuccess
    }

    private suspend fun ackLoop() {
        for ((ack, viaFallback) in pendingAck) {
            sendAckBestEffort(ack, viaFallback)
        }
    }

    private fun parseFrame(frame: TransportFrame): ParsedFrame? {
        val binary = frame as? TransportFrame.Binary ?: return null
        val data = binary.data
        if (data.size < HEADER_SIZE) {
            return null
        }
        for (i in MAGIC.indices) {
            if (data[i] != MAGIC[i]) {
                return null
            }
        }
        val type = data[4]
        if (type != FRAME_TEXT && type != FRAME_BINARY && type != FRAME_ACK) {
            return null
        }
        if (data[5].toInt() != 0) {
            return null
        }
        val seq = readLongBE(data, 6)
        val payload = if (data.size > HEADER_SIZE) data.copyOfRange(HEADER_SIZE, data.size) else ByteArray(0)
        return ParsedFrame(type, seq, payload)
    }

    private fun processAck(rawAckNext: Long) {
        var ackNext = rawAckNext
        var signal: CompletableDeferred<Unit>? = null
        synchronized(lock) {
            if (ackNext > nextSendSeq) {
                ackNext = nextSendSeq
            }
            if (ackNext <= lastAckedNext) {
                return
            }
            lastAckedNext = ackNext
            val remove = ArrayList<Long>()
            for ((seq, frame) in unacked) {
                if (seq >= ackNext) {
                    break
                }
                remove.add(seq)
                unackedBytes -= frame.payloadLength
            }
            remove.forEach { unacked.remove(it) }
            if (unackedBytes < 0) {
                unackedBytes = 0
            }
            lastAckProgressMs = System.currentTimeMillis()
            if (unacked.isEmpty()) {
                unackedSinceMs = 0L
            }
            signal = spaceSignal
            spaceSignal = null
        }
        signal?.complete(Unit)
        sendWake.trySend(Unit)
    }

    private suspend fun sendAckBestEffort(ackNext: Long, viaFallback: Boolean) {
        val isClosed = synchronized(lock) { closed || closing }
        if (isClosed) {
            return
        }
        val wire = buildFrame(FRAME_ACK, ackNext, ByteArray(0))
        try {
            withTimeoutOrNull(ACK_TIMEOUT_MS) {
                if (viaFallback) {
                    fallback.sendBinary(wire)
                } else {
                    primary.sendBinary(wire)
                }
            }
        } catch (_: CancellationException) {
            // shutdown
        } catch (_: Throwable) {
            // ACK loss is recovered by failover replay and cumulative ACKs.
        }
    }

    private fun switchToFallback() {
        var switched = false
        var failNow = false
        synchronized(lock) {
            if (usingFallback || closed || closing) {
                return
            }
            if (fallbackEnded) {
                failNow = true
            } else {
                usingFallback = true
                nextWriteSeq = minOf(lastAckedNext, nextSendSeq)
                switched = true
            }
        }
        if (failNow) {
            failSession(IOException("The relay connection is no longer available."))
            return
        }
        if (!switched) {
            return
        }
        try {
            if (primary is UdpTransport) {
                primary.abort()
            } else {
                primary.close()
            }
        } catch (_: Exception) {
            // ignored
        }
        sendWake.trySend(Unit)
        try {
            onSwitchedToFallback?.invoke()
        } catch (_: Exception) {
            // callback failures must not disrupt the transport
        }
    }

    private fun failSession(error: Throwable?) {
        var first = false
        synchronized(lock) {
            if (!closed) {
                closed = true
                first = true
            }
            closing = true
        }
        if (!first) {
            return
        }
        completeSpaceWaiters()
        scope.cancel()
        failPending(error ?: IOException("The session transport closed."))
        inbound.close()
        sendWake.trySend(Unit)
        try {
            primary.close()
        } catch (_: Exception) {
            // ignored
        }
        try {
            fallback.close()
        } catch (_: Exception) {
            // ignored
        }
    }

    private fun failPending(error: Throwable) {
        val frames = synchronized(lock) { unacked.values.toList() }
        frames.forEach { it.written.completeExceptionally(error) }
    }

    private fun completeSpaceWaiters() {
        val signal = synchronized(lock) {
            val current = spaceSignal
            spaceSignal = null
            current
        }
        signal?.complete(Unit)
    }
}
