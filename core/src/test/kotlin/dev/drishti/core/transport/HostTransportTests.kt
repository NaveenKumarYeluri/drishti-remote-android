package dev.drishti.core.transport

import dev.drishti.core.transport.RelayHostConnection.Companion.buildHostUrl
import dev.drishti.core.transport.RelayHostConnection.Companion.normalizeSessionHex
import java.net.DatagramSocket
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class HostTransportTests {
    @Test
    fun relayHostUrlNormalizationMirrorsControllerRules() {
        assertEquals("ws://relay.example.com:47800/ws/host", buildHostUrl("ws://relay.example.com:47800"))
        assertEquals("wss://relay.example.com/ws/host", buildHostUrl("https://relay.example.com/ws/control"))
        assertEquals("ws://host:47800/ws/host", buildHostUrl("http://host:47800/ws/host"))
        assertEquals("wss://relay.example.com:47800/ws/host", buildHostUrl("relay.example.com:47800"))
        assertEquals("ws://192.168.1.5:47800/ws/host", buildHostUrl("192.168.1.5:47800"))
        assertEquals("ws://127.0.0.1:47800/ws/host", buildHostUrl("127.0.0.1:47800"))
        assertEquals("ws://[::1]:47800/ws/host", buildHostUrl("[::1]:47800"))
        assertEquals("ws://relay.example.com/ws/host?x=1", buildHostUrl("ws://relay.example.com?x=1"))
        assertFailsWith<IllegalArgumentException> { buildHostUrl("ftp://host") }
        assertFailsWith<IllegalArgumentException> { buildHostUrl("   ") }
        assertFailsWith<IllegalArgumentException> { buildHostUrl("ws://") }
    }

    @Test
    fun relayWebSocketUrlsMapToHttpForOkHttp() {
        assertEquals(
            "http://relay.example.com:47800/ws/host",
            webSocketHttpUrl("ws://relay.example.com:47800/ws/host").toString(),
        )
        assertEquals(
            "https://relay.example.com/ws/control",
            webSocketHttpUrl("wss://relay.example.com/ws/control").toString(),
        )
        assertEquals(
            "http://relay.example.com/ws/host",
            webSocketHttpUrl("http://relay.example.com/ws/host").toString(),
        )
    }

    @Test
    fun relaySessionIdNormalizesHexAndGuids() {
        val uuid = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        val hex = uuid.toString().replace("-", "")
        assertEquals(hex, normalizeSessionHex(hex))
        assertEquals(hex, normalizeSessionHex(uuid.toString()))
        assertNull(normalizeSessionHex(null))
        assertNull(normalizeSessionHex("not-a-session"))
    }

    @Test
    fun lanDiscoveryAnnouncerProducesValidHostPacket() {
        val announcer = LanDiscoveryAnnouncer(
            deviceId = "123456789",
            name = "Android Phone",
            directPort = 47821,
            platform = "android",
            version = "0.2.0",
        )
        val packet = assertNotNull(DiscoveryPacketCodec.decode(announcer.announcementBytes()))
        assertEquals("123456789", packet.deviceId)
        assertEquals("Android Phone", packet.name)
        assertEquals("android", packet.platform)
        assertEquals(47821, packet.directPort)
        assertEquals("0.2.0", packet.version)
    }

    @Test
    fun lanDiscoveryAnnouncerReachesListenerOnLoopback() = runBlocking {
        val probe = DatagramSocket(0)
        val udpPort = probe.localPort
        probe.close()
        val listener = LanDiscoveryListener(udpPort = udpPort)
        val announcer = LanDiscoveryAnnouncer(
            deviceId = "987654321",
            name = "Android Host",
            directPort = 47821,
            udpPort = udpPort,
            intervalMs = 100L,
        )
        try {
            listener.start()
            announcer.start()
            val devices = withTimeout(5_000) {
                var found = listener.getDevices()
                while (found.none { it.deviceId == "987654321" }) {
                    delay(50)
                    found = listener.getDevices()
                }
                found
            }
            val device = devices.first { it.deviceId == "987654321" }
            assertEquals("Android Host", device.name)
            assertEquals("android", device.platform)
            assertEquals(47821, device.directPort)
        } finally {
            announcer.close()
            listener.close()
        }
    }
}
