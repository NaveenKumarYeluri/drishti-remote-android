package dev.drishti.remote.viewer

/** Snapshot of the decoded stream used by the viewer's stats overlay. */
data class ViewerStatsSnapshot(
    val width: Int = 0,
    val height: Int = 0,
    val fps: Double = 0.0,
    val kbps: Double = 0.0,
    val frames: Long = 0L,
    val bytes: Long = 0L,
)

/**
 * Thread-safe rolling-window statistics for incoming video frames. FPS and kbps are measured
 * over the last [windowMs] so they decay back to zero when the host stops sending.
 */
class StreamStats(private val windowMs: Long = DEFAULT_WINDOW_MS) {
    private data class Sample(val atMs: Long, val bytes: Long)

    private val samples = ArrayDeque<Sample>()
    private var frames = 0L
    private var bytes = 0L
    private var width = 0
    private var height = 0

    init {
        require(windowMs > 0L) { "windowMs must be positive." }
    }

    @Synchronized
    fun onFrame(receivedAtMs: Long, width: Int, height: Int, byteCount: Int): ViewerStatsSnapshot {
        frames += 1L
        bytes += byteCount.toLong()
        if (width > 0 && height > 0) {
            this.width = width
            this.height = height
        }
        samples.addLast(Sample(receivedAtMs, byteCount.toLong().coerceAtLeast(0L)))
        prune(receivedAtMs)
        return snapshotLocked(receivedAtMs)
    }

    @Synchronized
    fun snapshot(nowMs: Long): ViewerStatsSnapshot {
        prune(nowMs)
        return snapshotLocked(nowMs)
    }

    private fun prune(nowMs: Long) {
        val cutoff = nowMs - windowMs
        while (samples.isNotEmpty() && samples.first().atMs <= cutoff) {
            samples.removeFirst()
        }
    }

    private fun snapshotLocked(nowMs: Long): ViewerStatsSnapshot {
        var windowBytes = 0L
        for (sample in samples) {
            windowBytes += sample.bytes
        }
        // Sampling over a fixed window makes the numbers stable and lets idle streams drop to 0.
        val fps = samples.size.toDouble() * 1_000.0 / windowMs.toDouble()
        val kbps = windowBytes.toDouble() * 8.0 / windowMs.toDouble()
        return ViewerStatsSnapshot(
            width = width,
            height = height,
            fps = fps,
            kbps = kbps,
            frames = frames,
            bytes = bytes,
        )
    }

    companion object {
        const val DEFAULT_WINDOW_MS: Long = 1_000L
    }
}
