package dev.drishti.remote.recording

import dev.drishti.remote.data.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingExportQualityTests {
    @Test
    fun exportQualityPresetsScaleBitRateWithinBounds() {
        val compact = RecordingMp4ExportOptions(quality = RecordingExportQuality.Compact)
        val balanced = RecordingMp4ExportOptions(quality = RecordingExportQuality.Balanced)
        val high = RecordingMp4ExportOptions(quality = RecordingExportQuality.High)

        val compactRate = compact.targetBitRate(1280, 720)
        val balancedRate = balanced.targetBitRate(1280, 720)
        val highRate = high.targetBitRate(1280, 720)

        assertTrue(compactRate < balancedRate)
        assertTrue(balancedRate < highRate)
        assertEquals(4_000_000, compact.targetBitRate(3840, 2160))
        assertEquals(8_000_000, balanced.targetBitRate(3840, 2160))
        assertEquals(16_000_000, high.targetBitRate(3840, 2160))
        assertEquals(500_000, compact.targetBitRate(100, 100))
    }

    @Test
    fun appLanguageFromNameHandlesKnownAndFallback() {
        assertEquals(AppLanguage.Hindi, AppLanguage.fromName("hindi"))
        assertEquals(AppLanguage.English, AppLanguage.fromName("ENGLISH"))
        assertEquals(AppLanguage.System, AppLanguage.fromName("unknown"))
        assertEquals(AppLanguage.System, AppLanguage.fromName(null))
    }
}
