package dev.drishti.remote.data

import dev.drishti.core.crypto.OneTimeCode
import dev.drishti.core.protocol.ControlTypes
import dev.drishti.core.session.HandshakeErrors
import dev.drishti.core.transport.RelayException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectRulesTests {
    @Test
    fun directAddressSupportsHostPortSchemesAndIpv6(): Unit {
        assertEquals(DirectAddress("192.168.1.20", 47821), ConnectRules.parseDirectAddress("192.168.1.20"))
        assertEquals(DirectAddress("192.168.1.20", 5000), ConnectRules.parseDirectAddress("192.168.1.20:5000"))
        assertEquals(DirectAddress("pc.lan", 47821), ConnectRules.parseDirectAddress("tcp://pc.lan"))
        assertEquals(DirectAddress("pc.lan", 47822), ConnectRules.parseDirectAddress("drishti://pc.lan:47822"))
        assertEquals(DirectAddress("::1", 47821), ConnectRules.parseDirectAddress("::1"))
        assertEquals(DirectAddress("fe80::1", 47900), ConnectRules.parseDirectAddress("[fe80::1]:47900"))
        assertEquals(DirectAddress("::1", 47821), ConnectRules.parseDirectAddress("[::1]"))
        assertEquals("direct:pc.lan:47821", ConnectRules.savedDeviceId(
            ConnectionRoute.Direct,
            DirectAddress("PC.LAN", 47821),
            "",
            "",
        ))
    }

    @Test
    fun invalidDirectAddressesAreRejected(): Unit {
        val invalid = listOf(
            null,
            "",
            "   ",
            "host name",
            "host:",
            "host:0",
            "host:65536",
            "host:abc",
            "http://host",
            "[::1",
            "[]",
            "[::1]x",
            ":47821",
        )
        invalid.forEach { input ->
            assertNull("Expected invalid direct address: $input", ConnectRules.parseDirectAddress(input))
        }
    }

    @Test
    fun deviceIdRequiresExactlyNineDigits(): Unit {
        assertTrue(ConnectRules.isValidDeviceId("123456789"))
        assertTrue(ConnectRules.isValidDeviceId(" 123456789 "))
        assertFalse(ConnectRules.isValidDeviceId("12345678"))
        assertFalse(ConnectRules.isValidDeviceId("1234567890"))
        assertFalse(ConnectRules.isValidDeviceId("12345abcd"))
        assertFalse(ConnectRules.isValidDeviceId(null))
    }

    @Test
    fun relayUrlValidationAcceptsWsAndRejectsOtherSchemes(): Unit {
        assertNotNull(ConnectRules.normalizeRelayUrl("wss://relay.example.com"))
        assertNotNull(ConnectRules.normalizeRelayUrl("relay.example.com:47800"))
        assertNotNull(ConnectRules.normalizeRelayUrl("https://relay.example.com/ws/control"))
        assertNull(ConnectRules.normalizeRelayUrl(""))
        assertNull(ConnectRules.normalizeRelayUrl("ftp://relay.example.com"))
        assertNull(ConnectRules.normalizeRelayUrl("ws://"))
        assertNotNull(ConnectRules.relayUrlError("not a url with spaces"))
        assertNull(ConnectRules.relayUrlError("ws://127.0.0.1:47800"))
    }

    @Test
    fun savedDeviceIdsAreStableAndRouteSpecific(): Unit {
        val relayId = ConnectRules.savedDeviceId(
            ConnectionRoute.Relay,
            null,
            "123456789",
            "WSS://Relay.Example.com",
        )
        assertEquals("relay:123456789", relayId)
        assertEquals(
            relayId,
            ConnectRules.savedDeviceId(
                ConnectionRoute.Relay,
                null,
                "123456789",
                "ws://other-relay.example.com",
            ),
        )
        assertEquals(
            ConnectRules.savedDeviceId(ConnectionRoute.Direct, DirectAddress("pc", 47821), "", ""),
            ConnectRules.savedDeviceId(ConnectionRoute.Lan, DirectAddress("pc", 47821), "", ""),
        )
    }

    @Test
    fun secretValidationMatchesAuthMode(): Unit {
        assertNull(ConnectRules.validateSecret(ControlTypes.AUTH_CODE, "abcd-2345"))
        assertNull(ConnectRules.validateSecret(ControlTypes.AUTH_CODE, OneTimeCode.formatInput("abcd2345")))
        assertNull(ConnectRules.validateSecret(ControlTypes.AUTH_CODE, "ABCD2345"))
        assertNotNull(ConnectRules.validateSecret(ControlTypes.AUTH_CODE, "abcd-234"))
        assertNotNull(ConnectRules.validateSecret(ControlTypes.AUTH_CODE, "   "))
        assertNull(ConnectRules.validateSecret(ControlTypes.AUTH_PASSWORD, "correct horse"))
        assertNotNull(ConnectRules.validateSecret(ControlTypes.AUTH_PASSWORD, "   "))
    }

    @Test
    fun relayCodesMapToFriendlyMessages(): Unit {
        assertTrue(ConnectErrors.toUserMessage(ConnectErrors.OFFLINE).contains("offline"))
        assertTrue(ConnectErrors.toUserMessage(ConnectErrors.HOST_BUSY).contains("maximum number"))
        assertTrue(ConnectErrors.toUserMessage(ConnectErrors.RATE_LIMITED).contains("Too many"))
        assertTrue(ConnectErrors.toUserMessage(ConnectErrors.SERVER_BUSY).contains("busy"))
        assertTrue(ConnectErrors.toUserMessage(ConnectErrors.RELAY_PAUSED).contains("paused"))
        assertEquals(
            "The security code or password is incorrect.",
            ConnectErrors.toUserMessage(HandshakeErrors.AUTH_FAILED),
        )
        assertEquals(
            "custom detail",
            ConnectErrors.toUserMessage(ConnectErrors.CONNECT_FAILED, "custom detail"),
        )
        assertTrue(ConnectErrors.toUserMessage(ConnectErrors.RELAY_UNREACHABLE).contains("relay server"))
    }

    @Test
    fun throwablesMapToCodesAndMessages(): Unit {
        val relay = ConnectErrors.fromThrowable(RelayException("host_busy", "server detail"), "123456789")
        assertEquals("host_busy", relay.code)
        assertTrue(relay.message.contains("maximum number"))

        val timeout = ConnectErrors.fromThrowable(SocketTimeoutException("timed out"), "pc:47821")
        assertEquals(ConnectErrors.TIMEOUT, timeout.code)
        assertTrue(timeout.message.contains("Timed out connecting to pc:47821"))

        val unreachable = ConnectErrors.fromThrowable(ConnectException("refused"), "pc:47821")
        assertEquals(ConnectErrors.CONNECT_FAILED, unreachable.code)
        assertTrue(unreachable.message.contains("Could not reach pc:47821"))

        val unknownHost = ConnectErrors.fromThrowable(UnknownHostException("nope"), "missing.lan")
        assertEquals(ConnectErrors.CONNECT_FAILED, unknownHost.code)
        assertTrue(unknownHost.message.contains("Could not find missing.lan"))

        val invalid = ConnectErrors.fromThrowable(IllegalArgumentException("bad address"))
        assertEquals(ConnectErrors.INVALID_REQUEST, invalid.code)
        assertEquals("bad address", invalid.message)
    }
}
