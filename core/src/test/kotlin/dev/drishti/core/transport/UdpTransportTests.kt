package dev.drishti.core.transport

import java.io.IOException
import java.net.InetAddress
import java.util.Random
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class UdpTransportTests {
    private class MemoryUdpNetwork {
        private val sockets = java.util.concurrent.ConcurrentHashMap<Int, MemoryUdpSocket>()
        private var nextPort = 31_000

        fun createSocket(): MemoryUdpSocket {
            val port = synchronized(this) { nextPort++ }
            return MemoryUdpSocket(this, port).also { sockets[port] = it }
        }

        fun deliver(port: Int, datagram: UdpDatagram) {
            sockets[port]?.deliver(datagram)
        }
    }

    private class MemoryUdpSocket(
        private val network: MemoryUdpNetwork,
        val localPort: Int,
    ) : UdpDatagramSocket {
        val localAddress: InetAddress = InetAddress.getByName("127.0.0.1")
        private val queue = LinkedBlockingQueue<UdpDatagram>()
        private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        private val dataSent = AtomicInteger(0)
        private val ackSent = AtomicInteger(0)
        val datagramsSent = AtomicInteger(0)
        val dataPacketsSent = AtomicInteger(0)
        val ackPacketsSent = AtomicInteger(0)
        val droppedCount = AtomicInteger(0)

        var shouldDrop: ((Int, ByteArray) -> Boolean)? = null
        var delayMs: ((Int, ByteArray) -> Int)? = null
        var duplicateAll: Boolean = false

        override fun send(data: ByteArray, address: InetAddress, port: Int) {
            if (closed.get()) throw IOException("Socket closed.")
            val type = if (data.size >= 6) data[4].toInt() and 0xFF else 0
            val ordinal = when (type) {
                1 -> {
                    dataPacketsSent.incrementAndGet()
                    dataSent.incrementAndGet()
                }
                2 -> {
                    ackPacketsSent.incrementAndGet()
                    ackSent.incrementAndGet()
                }
                else -> 0
            }
            datagramsSent.incrementAndGet()
            if (shouldDrop?.invoke(ordinal, data) == true) {
                droppedCount.incrementAndGet()
                return
            }
            val delay = delayMs?.invoke(ordinal, data) ?: 0
            val datagram = UdpDatagram(data.copyOf(), localAddress, localPort)
            if (delay > 0) {
                thread(isDaemon = true) {
                    Thread.sleep(delay.toLong())
                    network.deliver(port, datagram)
                }
            } else {
                network.deliver(port, datagram)
                if (duplicateAll) {
                    network.deliver(port, datagram)
                }
            }
        }

        override fun receive(bufferSize: Int, timeoutMs: Int): UdpDatagram? {
            val datagram = queue.poll(timeoutMs.toLong().coerceAtLeast(1L), TimeUnit.MILLISECONDS) ?: return null
            if (datagram.data.isEmpty() && closed.get()) {
                return null
            }
            return datagram
        }

        fun deliver(datagram: UdpDatagram) {
            if (!closed.get()) {
                queue.offer(datagram)
            }
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                queue.offer(UdpDatagram(ByteArray(0), localAddress, localPort))
            }
        }
    }

    private class PairHolder(
        val a: UdpTransport,
        val b: UdpTransport,
        val socketA: MemoryUdpSocket,
        val socketB: MemoryUdpSocket,
    ) : AutoCloseable {
        override fun close() {
            a.close()
            b.close()
        }
    }

    private fun fastOptions(idleTimeoutMs: Int = 5000): UdpTransportOptions = UdpTransportOptions(
        initialRetransmitMs = 40,
        maxRetransmitMs = 200,
        keepAliveIntervalMs = 500,
        idleTimeoutMs = idleTimeoutMs,
    )

    private fun createPair(
        options: UdpTransportOptions = fastOptions(),
        token: Long = 0x1122334455667788L,
    ): PairHolder {
        val network = MemoryUdpNetwork()
        val socketA = network.createSocket()
        val socketB = network.createSocket()
        val transportA = UdpTransport(
            socket = socketA,
            remoteAddress = socketB.localAddress,
            remotePort = socketB.localPort,
            sessionToken = token,
            options = options,
        )
        val transportB = UdpTransport(
            socket = socketB,
            remoteAddress = socketA.localAddress,
            remotePort = socketA.localPort,
            sessionToken = token,
            options = options,
        )
        return PairHolder(transportA, transportB, socketA, socketB)
    }

    @Test
    fun smallTextAndBinaryRoundTrip(): Unit = runBlocking {
        withTimeout(5_000) {
            val pair = createPair()
            try {
                pair.a.sendText("hello udp")
                val text = pair.b.receive()
                assertEquals(TransportFrame.Text("hello udp"), text)

                val binary = byteArrayOf(1, 2, 3, 4, 5)
                pair.b.sendBinary(binary)
                val received = assertIs<TransportFrame.Binary>(pair.a.receive())
                assertContentEquals(binary, received.data)
            } finally {
                pair.close()
            }
        }
    }

    @Test
    fun emptyFramesRoundTrip(): Unit = runBlocking {
        withTimeout(5_000) {
            val pair = createPair()
            try {
                pair.a.sendText("")
                pair.a.sendBinary(ByteArray(0))
                assertEquals(TransportFrame.Text(""), pair.b.receive())
                assertContentEquals(ByteArray(0), assertIs<TransportFrame.Binary>(pair.b.receive()).data)
            } finally {
                pair.close()
            }
        }
    }

    @Test
    fun largeFragmentedFrameRoundTripsExactlyAcrossMultipleWindows(): Unit = runBlocking {
        withTimeout(15_000) {
            val pair = createPair()
            try {
                val payload = ByteArray(300_000).also { Random(1234).nextBytes(it) }
                pair.a.sendBinary(payload)
                val received = assertIs<TransportFrame.Binary>(pair.b.receive())
                assertContentEquals(payload, received.data)
            } finally {
                pair.close()
            }
        }
    }

    @Test
    fun multipleMessagesPreserveOrderAndTypes(): Unit = runBlocking {
        withTimeout(10_000) {
            val pair = createPair()
            try {
                for (i in 0 until 20) {
                    if (i % 2 == 0) {
                        pair.a.sendText("message-$i")
                    } else {
                        pair.a.sendBinary(byteArrayOf(i.toByte(), (i + 1).toByte(), (i + 2).toByte()))
                    }
                }
                for (i in 0 until 20) {
                    val frame = pair.b.receive()
                    if (i % 2 == 0) {
                        assertEquals(TransportFrame.Text("message-$i"), frame)
                    } else {
                        assertContentEquals(
                            byteArrayOf(i.toByte(), (i + 1).toByte(), (i + 2).toByte()),
                            assertIs<TransportFrame.Binary>(frame).data,
                        )
                    }
                }
            } finally {
                pair.close()
            }
        }
    }

    @Test
    fun oversizedFrameIsRejected(): Unit = runBlocking {
        withTimeout(5_000) {
            val pair = createPair()
            try {
                assertFailsWith<IOException> {
                    pair.a.sendBinary(ByteArray(UdpTransport.MAX_FRAME_BYTES + 1))
                }
            } finally {
                pair.close()
            }
        }
    }

    @Test
    fun packetLossRetransmitsAndDeliversInOrder(): Unit = runBlocking {
        withTimeout(15_000) {
            val pair = createPair()
            try {
                pair.socketA.shouldDrop = { ordinal, data ->
                    val type = data[4].toInt() and 0xFF
                    if (type == 1) {
                        ordinal % 5 == 0 || ordinal == 1 || ordinal == 2
                    } else if (type == 2) {
                        ordinal <= 2
                    } else {
                        false
                    }
                }
                val payload = ByteArray(120_000).also { Random(99).nextBytes(it) }
                pair.a.sendBinary(payload)
                val received = assertIs<TransportFrame.Binary>(pair.b.receive())
                assertContentEquals(payload, received.data)
                assertTrue(pair.socketA.droppedCount.get() > 0)
                assertTrue(pair.socketA.dataPacketsSent.get() > payload.size / UdpTransport.MAX_DATAGRAM_BYTES + 1)
            } finally {
                pair.close()
            }
        }
    }

    @Test
    fun reorderedAndDuplicatePacketsAreReassembledOnce(): Unit = runBlocking {
        withTimeout(10_000) {
            val pair = createPair()
            try {
                pair.socketA.duplicateAll = true
                val firstData = AtomicInteger(1)
                pair.socketA.delayMs = { _, data ->
                    if ((data[4].toInt() and 0xFF) == 1 && firstData.getAndSet(0) == 1) 60 else 0
                }
                pair.socketB.duplicateAll = true
                val payload = ByteArray(25_000).also { Random(7).nextBytes(it) }
                pair.a.sendText("first")
                pair.a.sendBinary(payload)
                assertEquals(TransportFrame.Text("first"), pair.b.receive())
                val binary = assertIs<TransportFrame.Binary>(pair.b.receive())
                assertContentEquals(payload, binary.data)
            } finally {
                pair.close()
            }
        }
    }

    @Test
    fun simultaneousBidirectionalTransferDeliversBothWays(): Unit = runBlocking {
        withTimeout(15_000) {
            val pair = createPair()
            try {
                val payloadA = ByteArray(80_000).also { Random(1).nextBytes(it) }
                val payloadB = ByteArray(60_000).also { Random(2).nextBytes(it) }
                launch(Dispatchers.IO) {
                    pair.a.sendBinary(payloadA)
                    pair.a.sendText("done-a")
                }
                launch(Dispatchers.IO) {
                    pair.b.sendBinary(payloadB)
                    pair.b.sendText("done-b")
                }
                delay(50)
                val bFrames = listOf(pair.b.receive(), pair.b.receive())
                val aFrames = listOf(pair.a.receive(), pair.a.receive())
                assertContentEquals(payloadA, assertIs<TransportFrame.Binary>(bFrames[0]).data)
                assertEquals(TransportFrame.Text("done-a"), bFrames[1])
                assertContentEquals(payloadB, assertIs<TransportFrame.Binary>(aFrames[0]).data)
                assertEquals(TransportFrame.Text("done-b"), aFrames[1])
            } finally {
                pair.close()
            }
        }
    }

    @Test
    fun closeNotifiesPeerAndRejectsFurtherSends(): Unit = runBlocking {
        withTimeout(5_000) {
            val pair = createPair()
            try {
                pair.a.close()
                assertNull(pair.b.receive())
                assertFailsWith<IOException> { pair.a.sendText("nope") }
                pair.a.close()
            } finally {
                pair.b.close()
            }
        }
    }

    @Test
    fun idleTimeoutEndsReceiveWithNull(): Unit = runBlocking {
        withTimeout(5_000) {
            val options = UdpTransportOptions(
                initialRetransmitMs = 50,
                keepAliveIntervalMs = 5000,
                idleTimeoutMs = 120,
            )
            val pair = createPair(options)
            try {
                assertNull(pair.b.receive())
            } finally {
                pair.close()
            }
        }
    }

    @Test
    fun wrongTokenOrForeignEndpointIsIgnored(): Unit = runBlocking {
        withTimeout(5_000) {
            val network = MemoryUdpNetwork()
            val socketA = network.createSocket()
            val socketB = network.createSocket()
            val socketC = network.createSocket()
            val a = UdpTransport(socketA, socketB.localAddress, socketB.localPort, 0x1111L, fastOptions())
            val b = UdpTransport(socketB, socketA.localAddress, socketA.localPort, 0x1111L, fastOptions())
            val c = UdpTransport(socketC, socketB.localAddress, socketB.localPort, 0x2222L, fastOptions())
            try {
                c.sendText("wrong token")
                a.sendText("right token")
                assertEquals(TransportFrame.Text("right token"), b.receive())
            } finally {
                a.close()
                b.close()
                c.close()
            }
        }
    }
}
