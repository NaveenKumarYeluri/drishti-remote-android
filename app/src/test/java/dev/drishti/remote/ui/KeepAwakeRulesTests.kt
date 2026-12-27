package dev.drishti.remote.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepAwakeRulesTests {
    @Test
    fun connectedSessionKeepsScreenOn() {
        assertTrue(KeepAwakeRules.shouldKeepScreenOn(sessionConnected = true, hosting = false))
    }

    @Test
    fun hostingKeepsScreenOn() {
        assertTrue(KeepAwakeRules.shouldKeepScreenOn(sessionConnected = false, hosting = true))
    }

    @Test
    fun idleAndClosedSessionsAllowSleep() {
        assertFalse(KeepAwakeRules.shouldKeepScreenOn(sessionConnected = false, hosting = false))
    }
}
