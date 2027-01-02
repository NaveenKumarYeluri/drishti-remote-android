package dev.drishti.core.transport

import dev.drishti.core.protocol.RelayFraming
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class TcpTransportTests {
    @Test
    fun framesRoundTripBetweenTransports(): Unit = runBlocking {
        withTimeout(10_000) {
            val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            val serverJob = launch(Dispatchers.IO) {
                val accepted = server.accept()
                val transport = TcpTransport.fromConnectedSocket(accepted)
                try {
                    val receivedText = transport.receive()
                    assertIs<TransportFrame.Text>(receivedText)
                    assertEquals("hello host", receivedText.value)

                    transport.sendText("welcome")
                    val receivedBinary = transport.receive()
                    assertIs<TransportFrame.Binary>(receivedBinary)
                    assertContentEquals(byteArrayOf(1, 2, 3), receivedBinary.data)

                    transport.sendBinary(byteArrayOf(4, 5, 6))
                    // Wait for the client to close.
                    assertNull(transport.receive())
                } finally {
                    transport.close()
                    server.close()
                }
            }

            val client = TcpTransport.connect("127.0.0.1", server.localPort)
            try {
                client.sendText("hello host")
                val welcome = client.receive()
                assertIs<TransportFrame.Text>(welcome)
                assertEquals("welcome", welcome.value)

                client.sendBinary(byteArrayOf(1, 2, 3))
                val binary = client.receive()
                assertIs<TransportFrame.Binary>(binary)
                assertContentEquals(byteArrayOf(4, 5, 6), binary.data)
            } finally {
                client.close()
            }
            assertNull(client.receive())
            serverJob.join()
        }
    }

    @Test
    fun wireFormatIsLengthPrefixedBigEndian(): Unit = runBlocking {
        withTimeout(10_000) {
            val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            val serverJob = launch(Dispatchers.IO) {
                server.accept().use { socket ->
                    val input = DataInputStream(socket.getInputStream())
                    val output = DataOutputStream(socket.getOutputStream())
                    val header = ByteArray(5)
                    input.readFully(header)
                    assertEquals(1, header[0].toInt())
                    val length = ((header[1].toInt() and 0xFF) shl 24) or
                        ((header[2].toInt() and 0xFF) shl 16) or
                        ((header[3].toInt() and 0xFF) shl 8) or
                        (header[4].toInt() and 0xFF)
                    assertEquals(5, length)
                    val payload = ByteArray(length)
                    input.readFully(payload)
                    assertEquals("hello", String(payload, Charsets.UTF_8))

                    // Reply with binary frame [kind=2][length=3 big-endian][9, 8, 7].
                    output.write(byteArrayOf(2, 0, 0, 0, 3, 9, 8, 7))
                    output.flush()
                    try {
                        input.read()
                    } catch (_: IOException) {
                        // Client closed.
                    }
                }
                server.close()
            }

            val client = TcpTransport.connect("127.0.0.1", server.localPort)
            try {
                client.sendText("hello")
                val frame = client.receive()
                assertIs<TransportFrame.Binary>(frame)
                assertContentEquals(byteArrayOf(9, 8, 7), frame.data)
            } finally {
                client.close()
            }
            serverJob.join()
        }
    }

    @Test
    fun oversizedOutgoingFramesAreRejected(): Unit = runBlocking {
        withTimeout(10_000) {
            val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            val acceptJob = launch(Dispatchers.IO) { server.accept().close() }
            val client = TcpTransport.connect("127.0.0.1", server.localPort)
            try {
                assertFailsWith<IOException> {
                    client.sendBinary(ByteArray(TcpTransport.MAX_FRAME_BYTES + 1))
                }
            } finally {
                client.close()
                acceptJob.join()
                server.close()
            }
        }
    }

    @Test
    fun connectingToClosedPortFails(): Unit = runBlocking {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        assertFailsWith<IOException> {
            TcpTransport.connect("127.0.0.1", port)
        }
    }

    @Test
    fun connectTimeoutMustBePositive(): Unit = runBlocking {
        assertFailsWith<IllegalArgumentException> {
            TcpTransport.connect("127.0.0.1", 47821, connectTimeoutMs = 0)
        }
    }

    @Test
    fun connectAddressesFallsBackToReachableAddressWhenFirstFails(): Unit = runBlocking {
        withTimeout(10_000) {
            val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            val acceptJob = launch(Dispatchers.IO) { server.accept().close() }
            try {
                val client = TcpTransport.connectAddresses(
                    addresses = listOf(
                        InetAddress.getByName("203.0.113.1"),
                        InetAddress.getByName("127.0.0.1"),
                    ),
                    port = server.localPort,
                    connectTimeoutMs = 5_000,
                    staggerMs = 100L,
                )
                client.close()
            } finally {
                acceptJob.join()
                server.close()
            }
        }
    }

    @Test
    fun connectHostnameLocalhostResolvesAndConnects(): Unit = runBlocking {
        withTimeout(10_000) {
            val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            val acceptJob = launch(Dispatchers.IO) { server.accept().close() }
            try {
                val client = TcpTransport.connect("localhost", server.localPort)
                client.close()
            } finally {
                acceptJob.join()
                server.close()
            }
        }
    }
}

class LanDiscoveryTests {
    private fun packet(
        deviceId: String = "123456789",
        name: String = "Office PC",
        platform: String = "windows",
        directPort: Int = 47821,
        version: String = "0.1.0",
        magic: String = LanDiscoveryProtocol.MAGIC,
    ) = DiscoveryPacket(magic, deviceId, name, platform, directPort, version)

    @Test
    fun packetRoundTrips() {
        val encoded = DiscoveryPacketCodec.encode(packet())
        val decoded = DiscoveryPacketCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals("DRISHTI_DISCOVERY_V1", decoded.magic)
        assertEquals("123456789", decoded.deviceId)
        assertEquals("Office PC", decoded.name)
        assertEquals("windows", decoded.platform)
        assertEquals(47821, decoded.directPort)
        assertEquals("0.1.0", decoded.version)
        assertEquals("239.255.47.82", LanDiscoveryProtocol.MULTICAST_GROUP.hostAddress)
    }

    @Test
    fun decodesCaseInsensitiveKeysAndDefaultsMissingFields() {
        val json = """{"Magic":"DRISHTI_DISCOVERY_V1","DEVICEID":"  abc123  ","NAME":"  ","DirectPort":50000}"""
        val decoded = DiscoveryPacketCodec.decode(json.toByteArray(Charsets.UTF_8))
        assertNotNull(decoded)
        assertEquals("abc123", decoded.deviceId)
        assertEquals("Windows PC", decoded.name)
        assertEquals("windows", decoded.platform)
        assertEquals("0.1.0", decoded.version)
        assertEquals(50000, decoded.directPort)
    }

    @Test
    fun invalidPacketsAreRejected() {
        assertNull(DiscoveryPacketCodec.decode(ByteArray(0)))
        assertNull(DiscoveryPacketCodec.decode("not json".toByteArray(Charsets.UTF_8)))
        assertNull(DiscoveryPacketCodec.decode(DiscoveryPacketCodec.encode(packet(magic = "WRONG"))))
        assertNull(DiscoveryPacketCodec.decode(DiscoveryPacketCodec.encode(packet(deviceId = "ab"))))
        assertNull(DiscoveryPacketCodec.decode(DiscoveryPacketCodec.encode(packet(deviceId = "x".repeat(33)))))
        assertNull(DiscoveryPacketCodec.decode(DiscoveryPacketCodec.encode(packet(directPort = 0))))
        assertNull(DiscoveryPacketCodec.decode(DiscoveryPacketCodec.encode(packet(directPort = 65536))))
        assertNull(DiscoveryPacketCodec.decode(ByteArray(4097) { ' '.code.toByte() }))
    }

    @Test
    fun longNamesAreTruncated() {
        val decoded = DiscoveryPacketCodec.decode(DiscoveryPacketCodec.encode(packet(name = "n".repeat(100))))
        assertNotNull(decoded)
        assertEquals(64, decoded.name.length)
    }

    @Test
    fun listenerTracksLoopbackPreferenceAndExpiry() {
        val listener = LanDiscoveryListener()
        try {
            val lan = InetAddress.getByName("192.168.1.20")
            val loopback = InetAddress.getByName("127.0.0.1")
            val datagram = DiscoveryPacketCodec.encode(packet())
            listener.handleDatagram(datagram, lan, nowMs = 1_000L)
            val first = listener.getDevices(nowMs = 1_000L)
            assertEquals(1, first.size)
            assertEquals("192.168.1.20", first[0].address.hostAddress)
            assertEquals("192.168.1.20:47821", first[0].endpointText)

            // A loopback announcement within 4 s keeps the LAN address but refreshes last-seen.
            listener.handleDatagram(datagram, loopback, nowMs = 2_000L)
            val second = listener.getDevices(nowMs = 2_000L)
            assertEquals(1, second.size)
            assertEquals("192.168.1.20", second[0].address.hostAddress)
            assertEquals(2_000L, second[0].lastSeenUtcMs)

            // Just inside the 12 s window the device is still present.
            assertEquals(1, listener.getDevices(nowMs = 2_000L + LanDiscoveryProtocol.DEFAULT_MAX_AGE_MS - 1).size)
            // After 12 s without an announcement the device expires and is removed.
            assertTrue(
                listener.getDevices(nowMs = 2_000L + LanDiscoveryProtocol.DEFAULT_MAX_AGE_MS + 1).isEmpty(),
            )
        } finally {
            listener.close()
        }
    }

    @Test
    fun loopbackReplacesLanAddressAfterStalePeriod() {
        val listener = LanDiscoveryListener()
        try {
            val lan = InetAddress.getByName("192.168.1.20")
            val loopback = InetAddress.getByName("127.0.0.1")
            val datagram = DiscoveryPacketCodec.encode(packet())
            listener.handleDatagram(datagram, lan, nowMs = 1_000L)
            listener.handleDatagram(datagram, loopback, nowMs = 6_000L)
            val devices = listener.getDevices(nowMs = 6_000L)
            assertEquals(1, devices.size)
            assertEquals("127.0.0.1", devices[0].address.hostAddress)
        } finally {
            listener.close()
        }
    }

    @Test
    fun listenerExcludesOwnDeviceIdAndSortsByRecency() {
        val listener = LanDiscoveryListener(excludeDeviceId = "123456789")
        try {
            val address = InetAddress.getByName("10.0.0.5")
            listener.handleDatagram(DiscoveryPacketCodec.encode(packet()), address, nowMs = 1_000L)
            listener.handleDatagram("garbage".toByteArray(Charsets.UTF_8), address, nowMs = 1_000L)
            listener.handleDatagram(
                DiscoveryPacketCodec.encode(packet(deviceId = "999999999", name = "Second PC")),
                address,
                nowMs = 1_000L,
            )
            listener.handleDatagram(
                DiscoveryPacketCodec.encode(packet(deviceId = "888888888", name = "Newest PC")),
                address,
                nowMs = 2_000L,
            )
            val devices = listener.getDevices(nowMs = 2_000L)
            assertEquals(2, devices.size)
            assertEquals("888888888", devices[0].deviceId)
            assertEquals("999999999", devices[1].deviceId)
        } finally {
            listener.close()
        }
    }

    @Test
    fun listenerReceivesAnnouncementsOverLoopbackUdp() {
        val port = DatagramSocket(0).use { it.localPort }
        val listener = LanDiscoveryListener(udpPort = port)
        listener.start()
        try {
            val payload = DiscoveryPacketCodec.encode(packet(deviceId = "555555555", name = "Loopback PC"))
            DatagramSocket().use { sender ->
                sender.send(
                    DatagramPacket(payload, payload.size, InetAddress.getByName("127.0.0.1"), port),
                )
            }
            var found: DiscoveredDevice? = null
            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline) {
                found = listener.getDevices().firstOrNull { it.deviceId == "555555555" }
                if (found != null) {
                    break
                }
                Thread.sleep(25)
            }
            assertNotNull(found, "Expected the listener to receive the loopback announcement")
            assertEquals("Loopback PC", found.name)
            assertEquals(47821, found.directPort)
        } finally {
            listener.close()
        }
    }
}

class RelaySessionUrlTests {
    @Test
    fun normalizesRelayUrls() {
        assertEquals(
            "ws://relay.example.com:47800/ws/control",
            RelaySession.buildControlUrl("ws://relay.example.com:47800"),
        )
        assertEquals(
            "wss://relay.example.com/ws/control",
            RelaySession.buildControlUrl("wss://relay.example.com"),
        )
        assertEquals(
            "wss://relay.example.com/base/ws/control",
            RelaySession.buildControlUrl("https://relay.example.com/base/"),
        )
        assertEquals(
            "ws://192.168.1.5:47800/ws/control",
            RelaySession.buildControlUrl("http://192.168.1.5:47800/ws/host"),
        )
        assertEquals(
            "ws://host/ws/control",
            RelaySession.buildControlUrl("ws://host/ws/control/"),
        )
        assertEquals(
            "wss://relay.example.com:47800/ws/control",
            RelaySession.buildControlUrl("relay.example.com:47800"),
        )
        assertEquals(
            "ws://192.168.1.5:47800/ws/control",
            RelaySession.buildControlUrl("192.168.1.5:47800"),
        )
        assertEquals(
            "ws://localhost:47800/ws/control",
            RelaySession.buildControlUrl("localhost:47800"),
        )
        assertEquals(
            "ws://relay.local:47800/ws/control",
            RelaySession.buildControlUrl("relay.local:47800"),
        )
        assertEquals(
            "ws://host/ws/control?x=1",
            RelaySession.buildControlUrl("ws://host?x=1"),
        )
    }

    @Test
    fun rejectsUnsupportedRelayUrls() {
        assertFailsWith<IllegalArgumentException> { RelaySession.buildControlUrl("ftp://host") }
        assertFailsWith<IllegalArgumentException> { RelaySession.buildControlUrl("   ") }
        assertFailsWith<IllegalArgumentException> { RelaySession.buildControlUrl("ws://") }
    }

    @Test
    fun relayFramingRoundTripsThroughRelaySessionShape() {
        val sessionId = java.util.UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val frame = RelayFraming.wrap(sessionId, payload)
        val unwrapped = RelayFraming.tryUnwrap(frame)
        assertNotNull(unwrapped)
        assertEquals(sessionId, unwrapped.sessionId)
        assertContentEquals(payload, unwrapped.payload)
    }
}
