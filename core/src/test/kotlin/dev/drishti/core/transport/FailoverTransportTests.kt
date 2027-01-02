package dev.drishti.core.transport

import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class FailoverTransportTests {
    private class TestTransport(override val kind: TransportKind) : Transport {
        val inbox = Channel<TransportFrame>(Channel.UNLIMITED)
        private var peer: TestTransport? = null

        @Volatile
        var blackholed: Boolean = false

        @Volatile
        private var closed: Boolean = false

        fun link(other: TestTransport) {
            peer = other
            other.peer = this
        }

        private suspend fun send(frame: TransportFrame) {
            if (closed) {
                throw IOException("Transport is closed.")
            }
            if (blackholed) {
                return
            }
            val target = peer ?: throw IOException("Transport is not linked.")
            target.inbox.trySend(frame)
        }

        override suspend fun sendText(text: String) = send(TransportFrame.Text(text))

        override suspend fun sendBinary(data: ByteArray) = send(TransportFrame.Binary(data))

        override suspend fun receive(): TransportFrame? = inbox.receiveCatching().getOrNull()

        override fun close() {
            if (!closed) {
                closed = true
                inbox.close()
                peer?.completeFromPeer()
            }
        }

        fun completeFromPeer() {
            if (!closed) {
                closed = true
                inbox.close()
            }
        }
    }

    private data class Pairing(
        val a: FailoverTransport,
        val b: FailoverTransport,
        val primaryA: TestTransport,
        val primaryB: TestTransport,
    )

    private fun createPair(timeoutMs: Long = 300L): Pairing {
        val primaryA = TestTransport(TransportKind.DirectUdp)
        val primaryB = TestTransport(TransportKind.DirectUdp)
        primaryA.link(primaryB)
        val fallbackA = TestTransport(TransportKind.Relay)
        val fallbackB = TestTransport(TransportKind.Relay)
        fallbackA.link(fallbackB)
        val a = FailoverTransport(primaryA, fallbackA, timeoutMs)
        val b = FailoverTransport(primaryB, fallbackB, timeoutMs)
        return Pairing(a, b, primaryA, primaryB)
    }

    @Test
    fun framesRoundTripOverPrimaryWithoutFallback(): Unit = runBlocking {
        val pair = createPair()
        try {
            assertEquals(TransportKind.DirectUdp, pair.a.kind)
            pair.a.sendText("hello")
            val text = withTimeout(2_000) { pair.b.receive() }
            assertEquals("hello", assertIs<TransportFrame.Text>(text).value)

            val payload = byteArrayOf(1, 2, 3, 4)
            pair.a.sendBinary(payload)
            val binary = withTimeout(2_000) { pair.b.receive() }
            assertEquals(payload.toList(), assertIs<TransportFrame.Binary>(binary).data.toList())

            pair.b.sendBinary(byteArrayOf(5, 6))
            val reply = withTimeout(2_000) { pair.a.receive() }
            assertEquals(listOf<Byte>(5, 6), assertIs<TransportFrame.Binary>(reply).data.toList())

            assertTrue(!pair.a.isUsingFallback)
            assertTrue(!pair.b.isUsingFallback)
        } finally {
            pair.a.close()
            pair.b.close()
        }
    }

    @Test
    fun primaryBlackholeReplaysUnackedFramesOnceAndFailsOverBothWays(): Unit = runBlocking {
        val pair = createPair(timeoutMs = 300L)
        try {
            pair.a.sendText("first")
            val first = withTimeout(2_000) { pair.b.receive() }
            assertEquals("first", assertIs<TransportFrame.Text>(first).value)

            pair.primaryA.blackholed = true
            pair.primaryB.blackholed = true

            pair.a.sendText("second")
            pair.a.sendText("third")

            val second = withTimeout(4_000) { pair.b.receive() }
            val third = withTimeout(4_000) { pair.b.receive() }
            assertEquals("second", assertIs<TransportFrame.Text>(second).value)
            assertEquals("third", assertIs<TransportFrame.Text>(third).value)
            assertTrue(pair.a.isUsingFallback)
            assertEquals(TransportKind.Relay, pair.a.kind)

            // Already-delivered "first" must not be delivered again after replay.
            pair.a.sendText("fourth")
            val fourth = withTimeout(4_000) { pair.b.receive() }
            assertEquals("fourth", assertIs<TransportFrame.Text>(fourth).value)

            pair.b.sendText("reply")
            val reply = withTimeout(4_000) { pair.a.receive() }
            assertEquals("reply", assertIs<TransportFrame.Text>(reply).value)
            assertTrue(pair.b.isUsingFallback)
        } finally {
            pair.a.close()
            pair.b.close()
        }
    }

    @Test
    fun primaryDisconnectSwitchesToFallbackImmediately(): Unit = runBlocking {
        val pair = createPair(timeoutMs = 10_000L)
        try {
            pair.a.sendText("before")
            val before = withTimeout(2_000) { pair.b.receive() }
            assertEquals("before", assertIs<TransportFrame.Text>(before).value)

            pair.primaryA.close()

            pair.a.sendText("after")
            val after = withTimeout(3_000) { pair.b.receive() }
            assertEquals("after", assertIs<TransportFrame.Text>(after).value)
            assertTrue(pair.a.isUsingFallback)
        } finally {
            pair.a.close()
            pair.b.close()
        }
    }

    @Test
    fun gracefulUdpCloseSwitchesBothSidesToFallbackInsteadOfEndingSession(): Unit = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val socketA = DatagramSocket(InetSocketAddress(loopback, 0))
        val socketB = DatagramSocket(InetSocketAddress(loopback, 0))
        val options = UdpTransportOptions(
            initialRetransmitMs = 40,
            maxRetransmitMs = 200,
            keepAliveIntervalMs = 200,
            idleTimeoutMs = 5000,
        )
        val udpA = UdpTransport.create(socketA, InetSocketAddress(loopback, socketB.localPort), 0x1122334455667788L, options)
        val udpB = UdpTransport.create(socketB, InetSocketAddress(loopback, socketA.localPort), 0x1122334455667788L, options)
        val fallbackA = TestTransport(TransportKind.Relay)
        val fallbackB = TestTransport(TransportKind.Relay)
        fallbackA.link(fallbackB)
        val a = FailoverTransport(udpA, fallbackA, 2_000L)
        val b = FailoverTransport(udpB, fallbackB, 2_000L)
        try {
            a.sendText("before")
            val before = withTimeout(2_000) { b.receive() }
            assertEquals("before", assertIs<TransportFrame.Text>(before).value)

            // Simulates the peer's UDP path closing with a graceful bye during failover.
            udpA.close()

            a.sendText("after")
            val after = withTimeout(4_000) { b.receive() }
            assertEquals("after", assertIs<TransportFrame.Text>(after).value)
            assertTrue(a.isUsingFallback)
            withTimeout(2_000) {
                while (!b.isUsingFallback) {
                    delay(10)
                }
            }
            assertTrue(b.isUsingFallback)
            assertEquals(TransportKind.Relay, b.kind)
        } finally {
            a.close()
            b.close()
        }
    }

    @Test
    fun closeCompletesReceiveAndRejectsSends(): Unit = runBlocking {
        val pair = createPair()
        try {
            pair.a.sendText("last")
            val last = withTimeout(2_000) { pair.b.receive() }
            assertEquals("last", assertIs<TransportFrame.Text>(last).value)

            pair.a.close()
            var failed = false
            try {
                pair.a.sendText("nope")
            } catch (_: IOException) {
                failed = true
            }
            assertTrue(failed)
            assertNull(withTimeout(2_000) { pair.b.receive() })
        } finally {
            pair.a.close()
            pair.b.close()
        }
    }
}
