package dev.drishti.remote.recording

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Test

class RecordingMp4RulesTests {
    @Test
    fun targetDimensionsScaleIntoEvenCappedDimensions() {
        assertEquals(320 to 180, RecordingMp4Rules.targetDimensions(320, 180))
        assertEquals(320 to 180, RecordingMp4Rules.targetDimensions(321, 181))
        assertEquals(2 to 2, RecordingMp4Rules.targetDimensions(1, 1))
        assertEquals(1920 to 1080, RecordingMp4Rules.targetDimensions(2560, 1440))
        assertEquals(1080 to 1920, RecordingMp4Rules.targetDimensions(1440, 2560))
        val (w, h) = RecordingMp4Rules.targetDimensions(4000, 1000)
        assertEquals(1920, w)
        assertTrue(h > 0 && h % 2 == 0)
        assertEquals(1000 to 500, RecordingMp4Rules.targetDimensions(2001, 1001, maxDimension = 1000))
    }

    @Test
    fun frameRateUsesAverageDurationClampedToRange() {
        assertEquals(24, RecordingMp4Rules.frameRate(0, 10))
        assertEquals(24, RecordingMp4Rules.frameRate(1000, 0))
        assertEquals(1, RecordingMp4Rules.frameRate(2500, 3))
        assertEquals(18, RecordingMp4Rules.frameRate(1000, 18))
        assertEquals(60, RecordingMp4Rules.frameRate(1000, 100))
        assertEquals(1, RecordingMp4Rules.frameRate(100_000, 1))
    }

    @Test
    fun presentationTimestampsSupportVariableTimingAndConstantRate() {
        val timestamps = listOf(1000L, 1200L, 1900L, 1950L, 4000L)
        val vfr = RecordingMp4Rules.presentationTimestampsUs(timestamps, fps = 10, variableFrameRate = true)
        assertEquals(listOf(0L, 200_000L, 900_000L, 950_000L, 3_000_000L), vfr.toList())
        val cfr = RecordingMp4Rules.presentationTimestampsUs(timestamps, fps = 10, variableFrameRate = false)
        assertEquals(listOf(0L, 100_000L, 200_000L, 300_000L, 400_000L), cfr.toList())

        // Duplicate or backwards timestamps are bumped by 1 ms so muxer input stays increasing.
        val duplicate = listOf(250L, 250L, 250L)
        val adjusted = RecordingMp4Rules.presentationTimestampsUs(duplicate, fps = 24, variableFrameRate = true)
        assertEquals(listOf(0L, 1_000L, 2_000L), adjusted.toList())
        assertTrue(RecordingMp4Rules.presentationTimestampsUs(emptyList(), 24, true).isEmpty())
        assertEquals(1_050_000L, RecordingMp4Rules.endTimestampUs(950_000L, fps = 10))
        assertEquals(16_666L, RecordingMp4Rules.endTimestampUs(0L, fps = 60))
        assertEquals(1920, RecordingMp4Rules.normalizeMaxDimension(1900))
        assertEquals(1280, RecordingMp4Rules.normalizeMaxDimension(1280))
        assertEquals(720, RecordingMp4Rules.normalizeMaxDimension(600))
        assertEquals(listOf(1920, 1280, 720), RecordingMp4Rules.RESOLUTION_OPTIONS)
        assertEquals(720, RecordingMp4ExportOptions(maxDimension = 720).normalizedMaxDimension)
        assertEquals(1920, RecordingMp4ExportOptions().normalizedMaxDimension)
    }

    @Test
    fun mp4FileNameReplacesRecordingExtension() {
        assertEquals("session-1.mp4", RecordingMp4Rules.mp4FileName("session-1.drishtirec"))
        assertEquals("session-1.mp4", RecordingMp4Rules.mp4FileName("session-1.DRISHTIREC"))
        assertEquals("clip.mp4", RecordingMp4Rules.mp4FileName("clip"))
        assertEquals("recording.mp4", RecordingMp4Rules.mp4FileName("   "))
    }

    @Test
    fun argbToYuv420ConvertsBlackWhiteAndPrimaryColors() {
        val black = RecordingMp4Rules.argbToYuv420(IntArray(4) { 0xFF000000.toInt() }, 2, 2)
        assertEquals(6, black.size)
        assertTrue(black.take(4).all { (it.toInt() and 0xFF) == 16 })
        assertEquals(128, black[4].toInt() and 0xFF)
        assertEquals(128, black[5].toInt() and 0xFF)

        val white = RecordingMp4Rules.argbToYuv420(IntArray(4) { 0xFFFFFFFF.toInt() }, 2, 2)
        assertTrue(white.take(4).all { (it.toInt() and 0xFF) == 235 })
        assertEquals(128, white[4].toInt() and 0xFF)
        assertEquals(128, white[5].toInt() and 0xFF)

        val red = RecordingMp4Rules.argbToYuv420(IntArray(4) { 0xFFFF0000.toInt() }, 2, 2)
        assertEquals(82, red[0].toInt() and 0xFF)
        assertEquals(90, red[4].toInt() and 0xFF)
        assertEquals(240, red[5].toInt() and 0xFF)
    }

    @Test
    fun argbToYuv420AveragesChromaAndValidatesInput() {
        val pixels = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(),
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(),
        )
        val yuv = RecordingMp4Rules.argbToYuv420(pixels, 2, 2)
        assertEquals(6, yuv.size)
        // Average of white and black luma ~(235+16)/2 = 125.5 -> 126; chroma stays neutral.
        assertEquals(128, yuv[4].toInt() and 0xFF)
        assertEquals(128, yuv[5].toInt() and 0xFF)

        assertFailsWith<IllegalArgumentException> { RecordingMp4Rules.argbToYuv420(IntArray(4), 3, 2) }
        assertFailsWith<IllegalArgumentException> { RecordingMp4Rules.argbToYuv420(IntArray(1), 2, 2) }
        assertFailsWith<IllegalArgumentException> { RecordingMp4Rules.targetDimensions(0, 100) }
    }
}
