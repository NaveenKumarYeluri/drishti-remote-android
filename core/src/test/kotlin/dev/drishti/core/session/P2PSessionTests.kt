package dev.drishti.core.session

import dev.drishti.core.protocol.ControlMessage
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.protocol.DisplayInfo
import dev.drishti.core.protocol.UdpReflection
import dev.drishti.core.transport.P2PNegotiator
import dev.drishti.core.transport.P2PRelayEndpoint
import dev.drishti.core.transport.Transport
import dev.drishti.core.transport.TransportKind
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class P2PSessionTests {
    private fun sessionInfo() = ControlMessage(
        type = ControlTypes.SESSION_INFO,
        hostName = "Office PC",
        platform = "windows",
        version = "0.1.0",
        protocolVersion = 1,
        displays = listOf(
            DisplayInfo(index = 0, name = "DISPLAY1", x = 0, y = 0, width = 1920, height = 1080, primary = true),
        ),
        viewOnly = false,
        supportsClipboard = true,
        supportsFileTransfer = true,
        supportsAudio = false,
    )

    private class FakeRelayEndpoint(
        private val inner: MemoryTransport,
        override val relayHost: String,
        override val udpReflectorPort: Int?,
        override val supportsP2P: Boolean,
    ) : Transport by inner, P2PRelayEndpoint {
        override val kind: TransportKind = TransportKind.Relay
    }

    @Test
    fun controllerSessionUpgradesRelayToDirectUdpBeforeHandshake(): Unit = runBlocking {
        withTimeout(20_000) {
            val reflector = TestUdpReflector()
            val controllerRelay = MemoryTransport()
            val hostRelay = MemoryTransport()
            controllerRelay.link(hostRelay)
            val endpoint = FakeRelayEndpoint(
                inner = controllerRelay,
                relayHost = "127.0.0.1",
                udpReflectorPort = reflector.port,
                supportsP2P = true,
            )
            val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val controllerDeferred = async(Dispatchers.IO) {
                    ControllerSession.connect(
                        transport = endpoint,
                        secret = "ABCD2345",
                        authMode = ControlTypes.AUTH_CODE,
                        controllerName = "Pixel",
                        scope = sessionScope,
                        enableP2P = true,
                        p2pTimeoutMs = 4_000L,
                    )
                }
                val hostResult = async(Dispatchers.IO) {
                    P2PNegotiator.tryUpgradeAsync(
                        relay = hostRelay,
                        isHost = true,
                        relayHost = "127.0.0.1",
                        udpReflectorPort = reflector.port,
                        timeoutMs = 4_000L,
                    )
                }.await()
                assertTrue(hostResult.upgraded, "Host should upgrade to direct UDP")
                assertEquals(TransportKind.DirectUdp, hostResult.transport.kind)

                val host = FakeHost(hostResult.transport, code = "ABCD2345")
                val hostJob = host.startSessionHost(this, sessionInfo())
                try {
                    val result = controllerDeferred.await()
                    assertTrue(
                        result.success,
                        "Expected success but got ${result.errorCode}: ${result.errorMessage}",
                    )
                    val session = assertNotNull(result.session)
                    assertEquals(TransportKind.DirectUdp, session.transportKind)
                    assertEquals("Office PC", session.info.hostName)
                    assertFalse(controllerRelay.closed, "Relay transport stays open for mid-session failover")

                    session.ping()
                    withTimeout(3_000) {
                        while (host.pingCount == 0) {
                            delay(10)
                        }
                    }
                    assertTrue(host.pingCount > 0)
                    session.disconnect()
                    hostJob.join()
                    assertTrue(controllerRelay.closed, "Retained relay transport should close when the session ends")
                } finally {
                    hostResult.transport.close()
                }
            } finally {
                sessionScope.cancel()
                controllerRelay.close()
                hostRelay.close()
                reflector.close()
            }
        }
    }

    @Test
    fun sessionStaysOnRelayWhenServerDoesNotAdvertiseP2P(): Unit = runBlocking {
        withTimeout(10_000) {
            val controllerRelay = MemoryTransport()
            val hostRelay = MemoryTransport()
            controllerRelay.link(hostRelay)
            val endpoint = FakeRelayEndpoint(
                inner = controllerRelay,
                relayHost = "127.0.0.1",
                udpReflectorPort = 47800,
                supportsP2P = false,
            )
            val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val host = FakeHost(hostRelay, code = "ABCD2345")
                val hostJob = host.startSessionHost(this, sessionInfo())
                val result = ControllerSession.connect(
                    transport = endpoint,
                    secret = "ABCD2345",
                    authMode = ControlTypes.AUTH_CODE,
                    controllerName = "Pixel",
                    scope = sessionScope,
                    enableP2P = true,
                    p2pTimeoutMs = 1_000L,
                )
                assertTrue(
                    result.success,
                    "Expected success but got ${result.errorCode}: ${result.errorMessage}",
                )
                val session = assertNotNull(result.session)
                assertEquals(TransportKind.Relay, session.transportKind)
                assertEquals("Office PC", session.info.hostName)
                session.disconnect()
                hostJob.join()
            } finally {
                sessionScope.cancel()
                controllerRelay.close()
                hostRelay.close()
            }
        }
    }

    @Test
    fun sessionStaysOnRelayWhenP2PDisabledOnController(): Unit = runBlocking {
        withTimeout(10_000) {
            val controllerRelay = MemoryTransport()
            val hostRelay = MemoryTransport()
            controllerRelay.link(hostRelay)
            val endpoint = FakeRelayEndpoint(
                inner = controllerRelay,
                relayHost = "127.0.0.1",
                udpReflectorPort = 47800,
                supportsP2P = true,
            )
            val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val host = FakeHost(hostRelay, code = "ABCD2345")
                val hostJob = host.startSessionHost(this, sessionInfo())
                val result = ControllerSession.connect(
                    transport = endpoint,
                    secret = "ABCD2345",
                    authMode = ControlTypes.AUTH_CODE,
                    controllerName = "Pixel",
                    scope = sessionScope,
                    enableP2P = false,
                    p2pTimeoutMs = 1_000L,
                )
                assertTrue(
                    result.success,
                    "Expected success but got ${result.errorCode}: ${result.errorMessage}",
                )
                val session = assertNotNull(result.session)
                assertEquals(TransportKind.Relay, session.transportKind)
                assertEquals("Office PC", session.info.hostName)
                session.disconnect()
                hostJob.join()
            } finally {
                sessionScope.cancel()
                controllerRelay.close()
                hostRelay.close()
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
