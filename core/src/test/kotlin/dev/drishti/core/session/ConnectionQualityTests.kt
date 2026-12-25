package dev.drishti.core.session

import kotlin.test.Test
import kotlin.test.assertEquals

class ConnectionQualityTests {
    @Test
    fun classifiesRoundTripThresholdsLikeWindows() {
        assertEquals(ConnectionQuality.Unknown, ConnectionQualityRules.classify(0))
        assertEquals(ConnectionQuality.Unknown, ConnectionQualityRules.classify(-5))
        assertEquals(ConnectionQuality.Excellent, ConnectionQualityRules.classify(1))
        assertEquals(ConnectionQuality.Excellent, ConnectionQualityRules.classify(40))
        assertEquals(ConnectionQuality.Good, ConnectionQualityRules.classify(41))
        assertEquals(ConnectionQuality.Good, ConnectionQualityRules.classify(100))
        assertEquals(ConnectionQuality.Fair, ConnectionQualityRules.classify(101))
        assertEquals(ConnectionQuality.Fair, ConnectionQualityRules.classify(200))
        assertEquals(ConnectionQuality.Poor, ConnectionQualityRules.classify(201))
    }

    @Test
    fun labelsMatchUserFacingNames() {
        assertEquals("Unknown", ConnectionQualityRules.label(ConnectionQuality.Unknown))
        assertEquals("Excellent", ConnectionQualityRules.label(ConnectionQuality.Excellent))
        assertEquals("Good", ConnectionQualityRules.label(ConnectionQuality.Good))
        assertEquals("Fair", ConnectionQualityRules.label(ConnectionQuality.Fair))
        assertEquals("Poor", ConnectionQualityRules.label(ConnectionQuality.Poor))
    }
}
