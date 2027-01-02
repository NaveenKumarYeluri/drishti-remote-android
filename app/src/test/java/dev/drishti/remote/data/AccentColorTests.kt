package dev.drishti.remote.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AccentColorTests {
    @Test
    fun fromNameHandlesKnownCaseInsensitiveAndFallback() {
        assertEquals(AccentColor.Indigo, AccentColor.fromName("indigo"))
        assertEquals(AccentColor.Blue, AccentColor.fromName("BLUE"))
        assertEquals(AccentColor.Teal, AccentColor.fromName("Teal"))
        assertEquals(AccentColor.Emerald, AccentColor.fromName("emerald"))
        assertEquals(AccentColor.Rose, AccentColor.fromName("rose"))
        assertEquals(AccentColor.Amber, AccentColor.fromName("amber"))
        assertEquals(AccentColor.Indigo, AccentColor.fromName("unknown"))
        assertEquals(AccentColor.Indigo, AccentColor.fromName(""))
        assertEquals(AccentColor.Indigo, AccentColor.fromName(null))
    }

    @Test
    fun defaultAppSettingsUsesIndigoAccent() {
        assertEquals(AccentColor.Indigo, AppSettings().accentColor)
    }
}
