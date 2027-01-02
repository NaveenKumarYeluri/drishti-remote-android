package dev.drishti.remote.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AccentColorTests {
    @Test
    fun fromNameHandlesBharatiyaPresetsLegacyAliasesAndFallback() {
        assertEquals(AccentColor.Neel, AccentColor.fromName("neel"))
        assertEquals(AccentColor.Aasmani, AccentColor.fromName("AASMANI"))
        assertEquals(AccentColor.Firozi, AccentColor.fromName("Firozi"))
        assertEquals(AccentColor.Panna, AccentColor.fromName("panna"))
        assertEquals(AccentColor.Gulab, AccentColor.fromName("gulab"))
        assertEquals(AccentColor.Kesari, AccentColor.fromName("kesari"))
        assertEquals(AccentColor.Neel, AccentColor.fromName("indigo"))
        assertEquals(AccentColor.Aasmani, AccentColor.fromName("BLUE"))
        assertEquals(AccentColor.Firozi, AccentColor.fromName("Teal"))
        assertEquals(AccentColor.Panna, AccentColor.fromName("emerald"))
        assertEquals(AccentColor.Gulab, AccentColor.fromName("rose"))
        assertEquals(AccentColor.Kesari, AccentColor.fromName("amber"))
        assertEquals(AccentColor.Neel, AccentColor.fromName("unknown"))
        assertEquals(AccentColor.Neel, AccentColor.fromName(""))
        assertEquals(AccentColor.Neel, AccentColor.fromName(null))
    }

    @Test
    fun defaultAppSettingsUsesNeelAccent() {
        assertEquals(AccentColor.Neel, AppSettings().accentColor)
    }
}
