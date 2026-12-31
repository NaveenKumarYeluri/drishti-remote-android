package dev.drishti.remote.host

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostRuntimeRelayTests {
    @Test
    fun relayCheckFlagDefaultsOffAndResetsWhenStopped() {
        HostRuntime.markStarting("123456789", "Test phone", 47821, "ws://127.0.0.1:47800")
        assertFalse(HostRuntime.state.value.relayCanCheck)
        HostRuntime.update {
            it.copy(
                isRunning = true,
                isStarting = false,
                relayStatus = "Relay unavailable",
                relayCanCheck = true,
            )
        }
        assertTrue(HostRuntime.state.value.relayCanCheck)
        HostRuntime.resetStopped("123456789", "Test phone")
        assertFalse(HostRuntime.state.value.relayCanCheck)
    }
}
