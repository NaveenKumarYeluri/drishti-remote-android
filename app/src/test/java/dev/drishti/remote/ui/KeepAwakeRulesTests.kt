package dev.drishti.remote.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeepAwakeRulesTests {
    @Test
    fun connectedSessionKeepsScreenOn(): Unit {
        assertTrue(KeepAwakeRules.shouldKeepScreenOn(sessionConnected = true, hosting = false))
    }

    @Test
    fun hostingKeepsScreenOn(): Unit {
        assertTrue(KeepAwakeRules.shouldKeepScreenOn(sessionConnected = false, hosting = true))
    }

    @Test
    fun idleAndClosedSessionsAllowSleep(): Unit {
        assertFalse(KeepAwakeRules.shouldKeepScreenOn(sessionConnected = false, hosting = false))
    }
}
