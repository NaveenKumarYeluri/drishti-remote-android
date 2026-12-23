package dev.drishti.remote.viewer

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamStatsTests {
    @Test
    fun emptyStatsReportZeroes(): Unit {
        val stats = StreamStats()
        val snapshot = stats.snapshot(10_000L)
        assertEquals(0, snapshot.width)
        assertEquals(0, snapshot.height)
        assertEquals(0.0, snapshot.fps, 0.0)
        assertEquals(0.0, snapshot.kbps, 0.0)
        assertEquals(0L, snapshot.frames)
        assertEquals(0L, snapshot.bytes)
    }

    @Test
    fun framesWithinWindowReportFpsKbpsAndResolution(): Unit {
        val stats = StreamStats(windowMs = 1_000L)
        stats.onFrame(1_000L, 1280, 720, 50_000)
        stats.onFrame(1_033L, 1280, 720, 50_000)
        val snapshot = stats.onFrame(1_066L, 1920, 1080, 100_000)

        assertEquals(1920, snapshot.width)
        assertEquals(1080, snapshot.height)
        assertEquals(3.0, snapshot.fps, 0.0001)
        // 200,000 bytes * 8 bits / 1000 ms = 1600 kbit/s.
        assertEquals(1_600.0, snapshot.kbps, 0.0001)
        assertEquals(3L, snapshot.frames)
        assertEquals(200_000L, snapshot.bytes)
    }

    @Test
    fun oldSamplesExpireWhenStreamGoesIdle(): Unit {
        val stats = StreamStats(windowMs = 1_000L)
        stats.onFrame(1_000L, 800, 600, 10_000)
        stats.onFrame(1_500L, 800, 600, 10_000)

        // A sample exactly windowMs old has expired.
        val oneExpired = stats.snapshot(2_000L)
        assertEquals(1.0, oneExpired.fps, 0.0001)
        assertEquals(80.0, oneExpired.kbps, 0.0001)

        val stillOne = stats.snapshot(2_499L)
        assertEquals(1.0, stillOne.fps, 0.0001)
        assertEquals(80.0, stillOne.kbps, 0.0001)

        val idle = stats.snapshot(2_500L)
        assertEquals(0.0, idle.fps, 0.0)
        assertEquals(0.0, idle.kbps, 0.0)
        // Totals and resolution are kept after the window empties.
        assertEquals(2L, idle.frames)
        assertEquals(20_000L, idle.bytes)
        assertEquals(800, idle.width)
        assertEquals(600, idle.height)
    }

    @Test
    fun invalidFrameDimensionsDoNotOverwriteResolution(): Unit {
        val stats = StreamStats()
        stats.onFrame(1_000L, 640, 480, 100)
        val snapshot = stats.onFrame(1_100L, 0, 0, 100)
        assertEquals(640, snapshot.width)
        assertEquals(480, snapshot.height)
        assertEquals(2L, snapshot.frames)
    }
}
