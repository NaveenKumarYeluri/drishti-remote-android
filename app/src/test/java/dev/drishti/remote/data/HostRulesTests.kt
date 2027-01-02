package dev.drishti.remote.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostRulesTests {
    @Test
    fun deviceIdsAreNineDigitsAndFormatInGroups() {
        val generated = HostRules.generateDeviceId()
        assertTrue(HostRules.isValidDeviceId(generated))
        assertEquals(9, generated.length)
        assertEquals("123 456 789", HostRules.formatDeviceId("123456789"))
        assertEquals("123456789", HostRules.normalizeDeviceId("123 456-789"))
        assertFalse(HostRules.isValidDeviceId("12345678"))
        assertFalse(HostRules.isValidDeviceId("12345678a"))
        assertNull(HostRules.parsePort("80"))
    }

    @Test
    fun hostNamePortAndRelayRulesValidateAndNormalize() {
        assertEquals("Android device", HostRules.normalizeHostName("  ", ""))
        assertEquals("Pixel Host", HostRules.normalizeHostName("  Pixel Host  ", "fallback"))
        assertEquals(HostRules.DEFAULT_PORT, HostRules.normalizePort(null))
        assertEquals(HostRules.DEFAULT_PORT, HostRules.normalizePort(80))
        assertEquals(50000, HostRules.normalizePort(50000))
        assertEquals(47821, HostRules.parsePort("47821"))
        assertNotNull(HostRules.portError("47821x"))
        assertNull(HostRules.portError("47821"))

        assertEquals("", HostRules.normalizeRelayUrl(" "))
        assertEquals("wss://relay.example.com", HostRules.normalizeRelayUrl("https://relay.example.com/ws/host"))
        assertEquals("wss://relay.example.com:47800", HostRules.normalizeRelayUrl("relay.example.com:47800"))
        assertEquals("ws://192.168.1.5:47800", HostRules.normalizeRelayUrl("192.168.1.5:47800"))
        assertEquals("ws://192.168.1.5:47800", HostRules.normalizeRelayUrl("ws://192.168.1.5:47800/ws/control"))
        assertNull(HostRules.normalizeRelayUrl("ftp://relay.example.com"))
        assertNotNull(HostRules.relayUrlError("not a url"))
        assertEquals(1920, HostRules.DEFAULT_CAPTURE_MAX_DIMENSION)
        assertEquals(1920, HostRules.normalizeCaptureMaxDimension(null))
        assertEquals(1280, HostRules.normalizeCaptureMaxDimension(1024))
        assertEquals(1920, HostRules.normalizeCaptureMaxDimension(1800))
        assertEquals(2560, HostRules.normalizeCaptureMaxDimension(3000))
    }

    @Test
    fun localAddressesUseRequestedPort() {
        val addresses = HostRules.localAddresses(51234)
        addresses.forEach { address ->
            assertTrue(address.endsWith(":51234"))
        }
    }
}
