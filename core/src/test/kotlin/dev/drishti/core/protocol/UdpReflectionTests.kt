package dev.drishti.core.protocol

import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UdpReflectionTests {
    @Test
    fun requestRoundTrips() {
        val nonce = ByteArray(UdpReflection.NONCE_SIZE) { it.toByte() }
        val request = UdpReflection.buildRequest(nonce)
        assertEquals(UdpReflection.REQUEST_SIZE, request.size)
        val parsed = UdpReflection.tryParseRequest(request)
        assertNotNull(parsed)
        assertEquals(nonce.toList(), parsed.toList())
    }

    @Test
    fun responseRoundTripsObservedEndpoint() {
        val nonce = ByteArray(UdpReflection.NONCE_SIZE).also { java.util.Random(5).nextBytes(it) }
        val response = UdpReflection.buildResponse(nonce, InetAddress.getByName("203.0.113.9"), 51234)
        assertEquals(UdpReflection.RESPONSE_SIZE, response.size)
        val endpoint = UdpReflection.tryParseResponse(response, nonce)
        assertEquals(InetSocketAddress(InetAddress.getByName("203.0.113.9"), 51234), endpoint)
    }

    @Test
    fun responseAcceptsIPv4MappedAddress() {
        val nonce = ByteArray(UdpReflection.NONCE_SIZE)
        val response = UdpReflection.buildResponse(nonce, InetAddress.getByName("::ffff:192.0.2.10"), 4000)
        val endpoint = UdpReflection.tryParseResponse(response, nonce)
        assertEquals(InetSocketAddress(InetAddress.getByName("192.0.2.10"), 4000), endpoint)
    }

    @Test
    fun responseRoundTripsIPv6ObservedEndpoint() {
        val nonce = ByteArray(UdpReflection.NONCE_SIZE).also { java.util.Random(7).nextBytes(it) }
        val address = InetAddress.getByName("2001:db8::9")
        val response = UdpReflection.buildResponse(nonce, address, 51234)
        assertEquals(UdpReflection.IPV6_RESPONSE_SIZE, response.size)
        val endpoint = UdpReflection.tryParseResponse(response, nonce)
        assertEquals(InetSocketAddress(address, 51234), endpoint)
    }

    @Test
    fun malformedOrWrongNonceIsRejected() {
        val nonce = ByteArray(UdpReflection.NONCE_SIZE)
        val request = UdpReflection.buildRequest(nonce)
        assertNull(UdpReflection.tryParseRequest(request.copyOf(request.size - 1)))
        assertNull(UdpReflection.tryParseRequest(ByteArray(UdpReflection.REQUEST_SIZE)))

        val response = UdpReflection.buildResponse(nonce, InetAddress.getByName("127.0.0.1"), 1234)
        val wrongNonce = nonce.copyOf().also { it[0] = 1 }
        assertNull(UdpReflection.tryParseResponse(response, wrongNonce))
        assertNull(UdpReflection.tryParseResponse(response.copyOf(response.size - 1), nonce))

        val ipv6 = UdpReflection.buildResponse(nonce, InetAddress.getByName("::1"), 4321)
        assertNull(UdpReflection.tryParseResponse(ipv6, wrongNonce))
        assertNull(UdpReflection.tryParseResponse(ipv6.copyOf(ipv6.size - 1), nonce))
    }

    @Test
    fun buildMethodsValidateInputs() {
        assertFailsWith<IllegalArgumentException> { UdpReflection.buildRequest(ByteArray(15)) }
        assertFailsWith<IllegalArgumentException> {
            UdpReflection.buildResponse(ByteArray(15), InetAddress.getByName("127.0.0.1"), 1000)
        }
        assertFailsWith<IllegalArgumentException> {
            UdpReflection.buildResponse(ByteArray(16), InetAddress.getByName("127.0.0.1"), 0)
        }
        assertFailsWith<IllegalArgumentException> {
            UdpReflection.buildResponse(ByteArray(16), InetAddress.getByName("::"), 1000)
        }
    }

    @Test
    fun signalMessageCarriesP2pCapabilitiesAndUsesCamelCase() {
        val message = SignalMessage(
            type = SignalTypes.SESSION_CREATED,
            sessionId = "abc",
            p2p = true,
            udpPort = 47800,
        )
        val json = SignalMessageCodec.serialize(message)
        assertTrue(json.contains("\"p2p\":true"))
        assertTrue(json.contains("\"udpPort\":47800"))
        assertTrue(SignalMessageCodec.serialize(SignalMessage(type = SignalTypes.CONNECT, supportsP2P = true))
            .contains("\"supportsP2P\":true"))

        val decoded = SignalMessageCodec.deserialize(
            """{"Type":"session_created","SessionId":"abc","P2P":true,"UDPPORT":47800}""",
        )
        assertNotNull(decoded)
        assertEquals(true, decoded?.p2p)
        assertEquals(47800, decoded?.udpPort)

        val legacy = SignalMessageCodec.deserialize("""{"type":"connect"}""")
        assertNotNull(legacy)
        assertNull(legacy?.supportsP2P)
        assertNull(legacy?.p2p)
        assertNull(legacy?.udpPort)
    }
}
