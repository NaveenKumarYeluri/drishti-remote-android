package dev.drishti.remote.ui.screens

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsScreenFormatTests {
    @Test
    fun suggestsTimestampedLogExportName() {
        val name = suggestedLogExportName(LocalDateTime.of(2026, 12, 25, 9, 7, 5))
        assertEquals("drishti-logs-20261225-090705.txt", name)
    }
}
