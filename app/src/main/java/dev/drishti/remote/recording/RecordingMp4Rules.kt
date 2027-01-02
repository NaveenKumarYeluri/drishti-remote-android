package dev.drishti.remote.recording

import kotlin.math.roundToInt

/**
 * Pure, JVM-testable rules for MP4 export: target dimensions (even and capped), frame timing
 * (constant-rate or original variable-frame-rate timestamps), average frame rate, suggested
 * filename, and ARGB -> YUV420 conversion for the H.264 encoder.
 */
object RecordingMp4Rules {
    const val MAX_DIMENSION = 1920
    const val MIN_FPS = 1
    const val MAX_FPS = 60
    const val DEFAULT_FPS = 24
    val RESOLUTION_OPTIONS = listOf(1920, 1280, 720)

    fun evenDimension(value: Int): Int {
        val floored = value and 1.inv()
        return if (floored < 2) 2 else floored
    }

    /** Scales into [maxDimension] (preserving aspect) and makes both sides even for H.264. */
    fun targetDimensions(width: Int, height: Int, maxDimension: Int = MAX_DIMENSION): Pair<Int, Int> {
        require(width > 0 && height > 0) { "Video dimensions must be positive." }
        val max = maxDimension.coerceAtLeast(2)
        val longest = maxOf(width, height)
        val scale = if (longest > max) max.toDouble() / longest else 1.0
        val scaledWidth = maxOf(1, (width * scale).roundToInt())
        val scaledHeight = maxOf(1, (height * scale).roundToInt())
        return evenDimension(scaledWidth) to evenDimension(scaledHeight)
    }

    /** Average constant frame rate from recording duration/frame count, clamped to 1..60 fps. */
    fun frameRate(durationMs: Long, frameCount: Int): Int {
        if (durationMs <= 0L || frameCount <= 0) return DEFAULT_FPS
        val fps = (frameCount * 1000.0 / durationMs).roundToInt()
        return fps.coerceIn(MIN_FPS, MAX_FPS)
    }

    /**
     * Presentation timestamps in microseconds for MediaCodec/MediaMuxer. Variable timing keeps
     * the recording's original relative frame spacing (starting at 0, strictly increasing with a
     * 1 ms minimum step); constant timing spaces frames evenly at [fps].
     */
    fun presentationTimestampsUs(
        timestampsMs: List<Long>,
        fps: Int,
        variableFrameRate: Boolean,
    ): LongArray {
        val safeFps = fps.coerceIn(MIN_FPS, MAX_FPS)
        if (!variableFrameRate || timestampsMs.isEmpty()) {
            return LongArray(timestampsMs.size) { index -> index.toLong() * 1_000_000L / safeFps }
        }
        val base = timestampsMs.first().coerceAtLeast(0L)
        var previous = 0L
        return LongArray(timestampsMs.size) { index ->
            val relative = (timestampsMs[index] - base).coerceAtLeast(0L) * 1000L
            val adjusted = if (index == 0) 0L else maxOf(relative, previous + 1000L)
            previous = adjusted
            adjusted
        }
    }

    /** End-of-stream timestamp after the last frame (strictly after the final presentation time). */
    fun endTimestampUs(lastPresentationUs: Long, fps: Int): Long {
        val safeFps = fps.coerceIn(MIN_FPS, MAX_FPS)
        return lastPresentationUs + maxOf(1000L, 1_000_000L / safeFps)
    }

    /** Normalizes an export resolution cap to the supported choices (1920, 1280, 720). */
    fun normalizeMaxDimension(value: Int): Int {
        if (value in RESOLUTION_OPTIONS) return value
        return RESOLUTION_OPTIONS.minByOrNull { kotlin.math.abs(it - value) } ?: MAX_DIMENSION
    }

    /** Replaces a `.drishtirec` recording filename with `.mp4`. */
    fun mp4FileName(recordingFileName: String): String {
        val trimmed = recordingFileName.trim()
        val base = if (trimmed.endsWith(".drishtirec", ignoreCase = true)) {
            trimmed.dropLast(".drishtirec".length)
        } else {
            trimmed
        }
        val safe = base.ifBlank { "recording" }
        return "$safe.mp4"
    }

    /**
     * Converts ARGB_8888 pixels to planar I420 (BT.601 limited range) with 2x2 chroma averaging.
     * Requires even dimensions; output length is width*height*3/2 (Y, then U, then V).
     */
    fun argbToYuv420(argb: IntArray, width: Int, height: Int): ByteArray {
        require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0) {
            "YUV420 conversion requires positive even dimensions."
        }
        require(argb.size >= width * height) { "Pixel buffer is too small." }
        val ySize = width * height
        val chromaWidth = width / 2
        val chromaHeight = height / 2
        val output = ByteArray(ySize + chromaWidth * chromaHeight * 2)

        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val pixel = argb[row + x]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                val luma = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                output[row + x] = luma.toByte()
            }
        }

        var uOffset = ySize
        var vOffset = ySize + chromaWidth * chromaHeight
        for (cy in 0 until chromaHeight) {
            val y0 = (cy * 2) * width
            val y1 = (cy * 2 + 1) * width
            for (cx in 0 until chromaWidth) {
                val x0 = cx * 2
                val p00 = argb[y0 + x0]
                val p01 = argb[y0 + x0 + 1]
                val p10 = argb[y1 + x0]
                val p11 = argb[y1 + x0 + 1]
                val r = (((p00 shr 16) and 0xFF) + ((p01 shr 16) and 0xFF) + ((p10 shr 16) and 0xFF) + ((p11 shr 16) and 0xFF) + 2) / 4
                val g = (((p00 shr 8) and 0xFF) + ((p01 shr 8) and 0xFF) + ((p10 shr 8) and 0xFF) + ((p11 shr 8) and 0xFF) + 2) / 4
                val b = ((p00 and 0xFF) + (p01 and 0xFF) + (p10 and 0xFF) + (p11 and 0xFF) + 2) / 4
                val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                output[uOffset++] = u.toByte()
                output[vOffset++] = v.toByte()
            }
        }

        return output
    }
}

/** Options for MP4 export: preserve original frame timing or constant rate, and resolution cap. */
/** Encoding bitrate preset for MP4 export. */
enum class RecordingExportQuality(val label: String, val bitsPerPixel: Long, val minBitRate: Long, val maxBitRate: Long) {
    Compact("Compact", 2L, 500_000L, 4_000_000L),
    Balanced("Balanced", 4L, 1_000_000L, 8_000_000L),
    High("High", 8L, 2_000_000L, 16_000_000L),
}

data class RecordingMp4ExportOptions(
    val variableFrameRate: Boolean = true,
    val maxDimension: Int = RecordingMp4Rules.MAX_DIMENSION,
    val quality: RecordingExportQuality = RecordingExportQuality.Balanced,
) {
    val normalizedMaxDimension: Int
        get() = RecordingMp4Rules.normalizeMaxDimension(maxDimension)

    fun targetBitRate(width: Int, height: Int): Int =
        (width.toLong() * height * quality.bitsPerPixel)
            .coerceIn(quality.minBitRate, quality.maxBitRate)
            .toInt()
}
