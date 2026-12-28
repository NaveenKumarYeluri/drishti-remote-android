package dev.drishti.core.transport

import dev.drishti.core.protocol.UdpReflection
import dev.drishti.core.session.MemoryTransport
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.StandardProtocolFamily
import java.nio.channels.DatagramChannel
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class P2PNegotiatorTests {
    private fun tcpPair(): Pair<MemoryTransport, MemoryTransport> {
        val client = MemoryTransport()
        val server = MemoryTransport()
        client.link(server)
        return client to server
    }

    @Test
    fun probeTimeoutSendsAbortAndConsumesPeerAbortBeforeFallback(): Unit = runBlocking {
        withTimeout(10_000) {
            val (client, server) = tcpPair()
            val peer = launch(Dispatchers.IO) {
                val offer = assertIs<TransportFrame.Text>(withTimeout(3_000) { server.receive() })
                assertTrue(offer.value.startsWith("drishti-p2p:"))
                assertTrue(offer.value.contains("\"type\":\"offer\""))
                server.sendText(
                    "drishti-p2p:{\"type\":\"offer\",\"version\":1,\"nonce\":\"11111111111111111111111111111111\",\"candidates\":[\"192.0.2.1:9\"]}",
                )
                val abort = assertIs<TransportFrame.Text>(withTimeout(3_000) { server.receive() })
                assertTrue(abort.value.contains("\"type\":\"abort\""))
                server.sendText("drishti-p2p:{\"type\":\"abort\"}")
                server.sendText("after-abort")
            }
            try {
                val result = P2PNegotiator.tryUpgradeAsync(
                    relay = client,
                    isHost = false,
                    relayHost = "127.0.0.1",
                    udpReflectorPort = 1,
                    timeoutMs = 500,
                )
                assertFalse(result.upgraded)
                peer.join()
                val after = assertIs<TransportFrame.Text>(withTimeout(2_000) { result.transport.receive() })
                assertEquals("after-abort", after.value)
                result.transport.close()
            } finally {
                client.close()
                server.close()
            }
        }
    }

    @Test
    fun peerAbortDuringOfferEchoesAbortAndLeavesRelayChannelClean(): Unit = runBlocking {
        withTimeout(10_000) {
            val (client, server) = tcpPair()
            val peer = launch(Dispatchers.IO) {
                val offer = assertIs<TransportFrame.Text>(withTimeout(3_000) { server.receive() })
                assertTrue(offer.value.startsWith("drishti-p2p:"))
                server.sendText("drishti-p2p:{\"type\":\"abort\"}")
                val echo = assertIs<TransportFrame.Text>(withTimeout(3_000) { server.receive() })
                assertTrue(echo.value.contains("\"type\":\"abort\""))
                server.sendText("after-offer-abort")
            }
            try {
                val result = P2PNegotiator.tryUpgradeAsync(
                    relay = client,
                    isHost = true,
                    relayHost = "127.0.0.1",
                    udpReflectorPort = 1,
                    timeoutMs = 500,
                )
                assertFalse(result.upgraded)
                peer.join()
                val after = assertIs<TransportFrame.Text>(withTimeout(2_000) { result.transport.receive() })
                assertEquals("after-offer-abort", after.value)
                result.transport.close()
            } finally {
                client.close()
                server.close()
            }
        }
    }

    @Test
    fun loopbackHolePunchUpgradesBothPeersToDirectUdp(): Unit = runBlocking {
        withTimeout(15_000) {
            val reflector = TestUdpReflector()
            val (clientRelay, hostRelay) = tcpPair()
            try {
                coroutineScope {
                    val clientResult = async(Dispatchers.IO) {
                        P2PNegotiator.tryUpgradeAsync(
                            relay = clientRelay,
                            isHost = false,
                            relayHost = "127.0.0.1",
                            udpReflectorPort = reflector.port,
                            timeoutMs = 2500,
                        )
                    }
                    val hostResult = async(Dispatchers.IO) {
                        P2PNegotiator.tryUpgradeAsync(
                            relay = hostRelay,
                            isHost = true,
                            relayHost = "127.0.0.1",
                            udpReflectorPort = reflector.port,
                            timeoutMs = 2500,
                        )
                    }
                    val client = clientResult.await()
                    val host = hostResult.await()
                    assertTrue(client.upgraded, "Client should upgrade to UDP")
                    assertTrue(host.upgraded, "Host should upgrade to UDP")
                    assertEquals(TransportKind.DirectUdp, client.transport.kind)
                    assertEquals(TransportKind.DirectUdp, host.transport.kind)

                    client.transport.sendText("direct-p2p")
                    val frame = assertIs<TransportFrame.Text>(withTimeout(3_000) { host.transport.receive() })
                    assertEquals("direct-p2p", frame.value)
                    client.transport.close()
                    host.transport.close()
                }
            } finally {
                clientRelay.close()
                hostRelay.close()
                reflector.close()
            }
        }
    }

    @Test
    fun loopbackHolePunchUsesMultipleCandidatePortsAndUpgrades(): Unit = runBlocking {
        withTimeout(15_000) {
            val reflector = createReflector(4) ?: return@withTimeout
            val (clientRelay, hostRelay) = tcpPair()
            try {
                coroutineScope {
                    val clientResult = async(Dispatchers.IO) {
                        P2PNegotiator.tryUpgradeAsync(
                            relay = clientRelay,
                            isHost = false,
                            relayHost = "127.0.0.1",
                            udpReflectorPort = reflector.port,
                            timeoutMs = 2500,
                        )
                    }
                    val hostResult = async(Dispatchers.IO) {
                        P2PNegotiator.tryUpgradeAsync(
                            relay = hostRelay,
                            isHost = true,
                            relayHost = "127.0.0.1",
                            udpReflectorPort = reflector.port,
                            timeoutMs = 2500,
                        )
                    }
                    val client = clientResult.await()
                    val host = hostResult.await()
                    assertTrue(client.upgraded, "Client should upgrade to UDP")
                    assertTrue(host.upgraded, "Host should upgrade to UDP")
                    assertEquals(TransportKind.DirectUdp, client.transport.kind)
                    assertEquals(TransportKind.DirectUdp, host.transport.kind)
                    assertTrue(
                        reflector.clientPorts.size >= 2,
                        "Expected multiple UDP candidate ports, saw ${reflector.clientPorts.size}",
                    )

                    client.transport.sendText("multi-port-p2p")
                    val frame = assertIs<TransportFrame.Text>(withTimeout(3_000) { host.transport.receive() })
                    assertEquals("multi-port-p2p", frame.value)
                    client.transport.close()
                    host.transport.close()
                }
            } finally {
                clientRelay.close()
                hostRelay.close()
                reflector.close()
            }
        }
    }

    @Test
    fun loopbackHolePunchOverIPv6UpgradesToDirectUdp(): Unit = runBlocking {
        withTimeout(15_000) {
            val reflector = createReflector(6) ?: return@withTimeout
            val (clientRelay, hostRelay) = tcpPair()
            try {
                coroutineScope {
                    val clientResult = async(Dispatchers.IO) {
                        P2PNegotiator.tryUpgradeAsync(
                            relay = clientRelay,
                            isHost = false,
                            relayHost = "[::1]",
                            udpReflectorPort = reflector.port,
                            timeoutMs = 2500,
                        )
                    }
                    val hostResult = async(Dispatchers.IO) {
                        P2PNegotiator.tryUpgradeAsync(
                            relay = hostRelay,
                            isHost = true,
                            relayHost = "[::1]",
                            udpReflectorPort = reflector.port,
                            timeoutMs = 2500,
                        )
                    }
                    val client = clientResult.await()
                    val host = hostResult.await()
                    assertTrue(client.upgraded, "Client should upgrade over IPv6")
                    assertTrue(host.upgraded, "Host should upgrade over IPv6")
                    assertEquals(TransportKind.DirectUdp, client.transport.kind)
                    assertEquals(TransportKind.DirectUdp, host.transport.kind)
                    assertTrue(
                        reflector.clientPorts.size >= 2,
                        "Expected multiple IPv6 candidate ports, saw ${reflector.clientPorts.size}",
                    )

                    client.transport.sendText("ipv6-p2p")
                    val frame = assertIs<TransportFrame.Text>(withTimeout(3_000) { host.transport.receive() })
                    assertEquals("ipv6-p2p", frame.value)
                    client.transport.close()
                    host.transport.close()
                }
            } finally {
                clientRelay.close()
                hostRelay.close()
                reflector.close()
            }
        }
    }

    private class FakeP2PEndpoint(
        private val inner: MemoryTransport,
        override val relayHost: String,
        override val udpReflectorPort: Int?,
        override val supportsP2P: Boolean,
    ) : Transport by inner, P2PRelayEndpoint {
        override val kind: TransportKind = TransportKind.Relay
    }

    @Test
    fun hostUpgradeHelperUpgradesLoopbackEndpointToDirectUdp(): Unit = runBlocking {
        withTimeout(15_000) {
            val reflector = TestUdpReflector()
            val (clientRelay, hostRelay) = tcpPair()
            val hostEndpoint = FakeP2PEndpoint(
                inner = hostRelay,
                relayHost = "127.0.0.1",
                udpReflectorPort = reflector.port,
                supportsP2P = true,
            )
            try {
                coroutineScope {
                    val clientResult = async(Dispatchers.IO) {
                        P2PNegotiator.tryUpgradeAsync(
                            relay = clientRelay,
                            isHost = false,
                            relayHost = "127.0.0.1",
                            udpReflectorPort = reflector.port,
                            timeoutMs = 2500,
                        )
                    }
                    val hostResult = async(Dispatchers.IO) {
                        upgradeHostRelayToP2P(hostEndpoint, timeoutMs = 2500)
                    }
                    val client = clientResult.await()
                    val host = hostResult.await()
                    assertTrue(client.upgraded, "Controller should upgrade to UDP")
                    assertTrue(host.upgraded, "Host should upgrade to UDP")
                    assertEquals(TransportKind.DirectUdp, host.transport.kind)
                    client.transport.sendText("host-p2p")
                    val frame = assertIs<TransportFrame.Text>(withTimeout(3_000) { host.transport.receive() })
                    assertEquals("host-p2p", frame.value)
                    client.transport.close()
                    host.transport.close()
                }
            } finally {
                clientRelay.close()
                hostRelay.close()
                reflector.close()
            }
        }
    }

    @Test
    fun hostUpgradeHelperLeavesLegacyRelayTransportUnchanged(): Unit = runBlocking {
        val (client, server) = tcpPair()
        try {
            val endpoint = FakeP2PEndpoint(
                inner = server,
                relayHost = "127.0.0.1",
                udpReflectorPort = null,
                supportsP2P = false,
            )
            val result = upgradeHostRelayToP2P(endpoint)
            assertFalse(result.upgraded)
            assertTrue(result.transport === endpoint)
        } finally {
            client.close()
            server.close()
        }
    }

    private class RecordingReflector(family: Int) : Closeable {
        private val socket: DatagramSocket
        val port: Int
        val clientPorts: MutableSet<Int> = ConcurrentHashMap.newKeySet()

        init {
            socket = if (family == 6) {
                val channel = DatagramChannel.open(StandardProtocolFamily.INET6)
                try {
                    channel.bind(InetSocketAddress(InetAddress.getByName("::1"), 0))
                } catch (e: Exception) {
                    try {
                        channel.close()
                    } catch (_: Exception) {
                        // ignored
                    }
                    throw e
                }
                channel.socket()
            } else {
                DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            }
            port = socket.localPort
            thread(isDaemon = true) {
                val buffer = ByteArray(512)
                try {
                    while (!socket.isClosed) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val request = buffer.copyOf(packet.length)
                        val nonce = UdpReflection.tryParseRequest(request) ?: continue
                        clientPorts.add(packet.port)
                        val response = UdpReflection.buildResponse(nonce, packet.address, packet.port)
                        socket.send(DatagramPacket(response, response.size, packet.address, packet.port))
                    }
                } catch (_: Exception) {
                    // Closed.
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

    companion object {
        private fun createReflector(family: Int): RecordingReflector? {
            return try {
                RecordingReflector(family)
            } catch (_: Exception) {
                null
            }
        }
    }

    private class TestUdpReflector : Closeable {
        private val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort

        init {
            thread(isDaemon = true) {
                val buffer = ByteArray(512)
                try {
                    while (!socket.isClosed) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val request = buffer.copyOf(packet.length)
                        val nonce = UdpReflection.tryParseRequest(request) ?: continue
                        val response = UdpReflection.buildResponse(nonce, packet.address, packet.port)
                        socket.send(DatagramPacket(response, response.size, packet.address, packet.port))
                    }
                } catch (_: Exception) {
                    // Closed.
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
}
