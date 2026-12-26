package dev.drishti.remote.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionFormatTests {
    @Test
    fun durationsUseSecondsMinutesAndHours(): Unit {
        assertEquals("0s", SessionFormat.duration(0L))
        assertEquals("0s", SessionFormat.duration(-5_000L))
        assertEquals("45s", SessionFormat.duration(45_999L))
        assertEquals("1m 5s", SessionFormat.duration(65_000L))
        assertEquals("59m 59s", SessionFormat.duration(3_599_000L))
        assertEquals("1h 1m", SessionFormat.duration(3_660_000L))
        assertEquals("2h 30m", SessionFormat.duration(9_000_000L))
    }

    @Test
    fun routeLabelsShowDirectP2PForHolePunchedSessions() {
        assertEquals("Relay", SessionFormat.routeLabel(ConnectionRoute.Relay))
        assertEquals("Direct TCP", SessionFormat.routeLabel(ConnectionRoute.Direct))
        assertEquals("LAN", SessionFormat.routeLabel(ConnectionRoute.Lan))
        assertEquals("Direct P2P", SessionFormat.routeLabel(ConnectionRoute.Relay, p2p = true))
    }

    @Test
    fun byteCountsScaleFromBytesToGigabytes(): Unit {
        assertEquals("0 B", SessionFormat.bytes(0L))
        assertEquals("0 B", SessionFormat.bytes(-10L))
        assertEquals("1023 B", SessionFormat.bytes(1_023L))
        assertEquals("1.0 KB", SessionFormat.bytes(1_024L))
        assertEquals("1.5 KB", SessionFormat.bytes(1_536L))
        assertEquals("1.0 MB", SessionFormat.bytes(1_048_576L))
        assertEquals("250 MB", SessionFormat.bytes(262_144_000L))
        assertEquals("1.5 GB", SessionFormat.bytes(1_610_612_736L))
    }
}
