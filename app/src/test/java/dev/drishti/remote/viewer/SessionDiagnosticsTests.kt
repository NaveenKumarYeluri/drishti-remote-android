package dev.drishti.remote.viewer

import dev.drishti.core.session.ConnectionQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionDiagnosticsTests {
    @Test
    fun formatsFullDiagnosticsReportLikeWindows() {
        val diagnostics = SessionDiagnostics(
            appVersion = "0.1.0",
            hostName = "Office PC",
            transport = "Relay connection",
            authentication = "One-time code",
            connected = true,
            roundTripMs = 40,
            frameWidth = 1920,
            frameHeight = 1080,
            fps = 30,
            framesReceived = 1_234L,
            bytesReceived = 2_048L,
            durationMs = 3_723_000L,
            generatedAtMs = 0L,
        )
        assertEquals(ConnectionQuality.Excellent, diagnostics.quality)
        val text = diagnostics.toText()
        assertTrue(text.contains("Generated: 1970-01-01 00:00:00 UTC"))
        assertTrue(text.contains("App version: 0.1.0"))
        assertTrue(text.contains("Status: Connected"))
        assertTrue(text.contains("Host: Office PC"))
        assertTrue(text.contains("Transport: Relay connection"))
        assertTrue(text.contains("Authentication: One-time code"))
        assertTrue(text.contains("Quality: Excellent (RTT 40 ms)"))
        assertTrue(text.contains("Stream: 1920x1080 at 30 fps"))
        assertTrue(text.contains("Received: 1234 frames, 2.0 KB"))
        assertTrue(text.contains("Duration: 01:02:03"))
        assertFalse(text.contains("password", ignoreCase = true))
    }

    @Test
    fun reportsUnknownQualityAndWaitingWhenNoMediaOrPing() {
        val diagnostics = SessionDiagnostics(
            hostName = "PC",
            transport = "Direct connection",
            authentication = "Unattended password",
            connected = false,
            roundTripMs = 0,
            durationMs = -50L,
        )
        assertEquals(ConnectionQuality.Unknown, diagnostics.quality)
        val text = diagnostics.toText()
        assertTrue(text.contains("Status: Disconnected"))
        assertTrue(text.contains("Quality: Unknown (no ping response yet)"))
        assertTrue(text.contains("Stream: waiting for video"))
        assertTrue(text.contains("Received: 0 frames, 0 B"))
        assertTrue(text.contains("Duration: 00:00:00"))
        assertEquals("05:00", SessionDiagnostics.formatDuration(300_000L).substring(3))
    }
}
