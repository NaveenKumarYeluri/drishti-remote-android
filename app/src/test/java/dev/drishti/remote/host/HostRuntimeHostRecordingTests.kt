package dev.drishti.remote.host

import dev.drishti.remote.recording.RecordingUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostRuntimeHostRecordingTests {
    @Test
    fun hostRecordingStateDefaultsAndResetsWhenHostStops() {
        HostRuntime.markStarting("123456789", "Test phone", 47821, "ws://127.0.0.1:47800")
        assertFalse(HostRuntime.state.value.hostRecording.isRecording)
        assertNull(HostRuntime.state.value.hostRecordingNotice)

        HostRuntime.update {
            it.copy(
                isRunning = true,
                isStarting = false,
                hostRecording = RecordingUiState(
                    isRecording = true,
                    canRecord = true,
                    buttonText = "Stop recording",
                    indicatorText = "REC 00:01",
                    path = "/tmp/host-session.drishtirec",
                ),
                hostRecordingNotice = "Recording started: /tmp/host-session.drishtirec",
            )
        }
        val active = HostRuntime.state.value
        assertTrue(active.hostRecording.isRecording)
        assertEquals("REC 00:01", active.hostRecording.indicatorText)
        assertEquals("Recording started: /tmp/host-session.drishtirec", active.hostRecordingNotice)

        HostRuntime.resetStopped("123456789", "Test phone")
        val stopped = HostRuntime.state.value
        assertFalse(stopped.hostRecording.isRecording)
        assertFalse(stopped.hostRecording.canRecord)
        assertNull(stopped.hostRecordingNotice)
    }
}
