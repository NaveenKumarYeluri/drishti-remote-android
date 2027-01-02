package dev.drishti.remote.recording

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import dev.drishti.core.recording.SessionRecordingFile
import java.io.File
import java.io.IOException

/** Raised when MP4 export cannot encode/mux a recording. */
class RecordingMp4ExportException(message: String) : Exception(message)

/** Raised when the user cancels an in-progress MP4 export. */
class RecordingMp4ExportCancelledException : Exception("Export canceled.")

/** Testable seam around the Android MediaCodec/MediaMuxer exporter. */
fun interface RecordingMp4ExportRunner {
    fun export(
        recordingPath: String,
        outputFile: File,
        options: RecordingMp4ExportOptions,
        onProgress: (Int) -> Unit,
        isCancelled: () -> Boolean,
    )
}

/** Default runner that opens the `.drishtirec` file and invokes the Android exporter. */
object AndroidRecordingMp4ExportRunner : RecordingMp4ExportRunner {
    override fun export(
        recordingPath: String,
        outputFile: File,
        options: RecordingMp4ExportOptions,
        onProgress: (Int) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        val recording = SessionRecordingFile.open(recordingPath)
        AndroidRecordingMp4Exporter.export(recording, outputFile, options, onProgress, isCancelled)
    }
}

/**
 * Exports a `.drishtirec` recording to an H.264/AAC-free MP4 using Android's MediaCodec H.264
 * encoder and MediaMuxer. JPEG frames are decoded with BitmapFactory, scaled to even dimensions
 * (longest side capped by the export options, default 1920), converted to YUV420 on the fly and
 * encoded at the recording's average frame rate. Frame timestamps preserve the original variable
 * spacing by default (or use a constant rate when chosen). Output is written to a `.part` file and
 * moved on success; audio is not included because recordings are video-only.
 */
object AndroidRecordingMp4Exporter {
    fun export(
        recording: SessionRecordingFile,
        outputFile: File,
        options: RecordingMp4ExportOptions = RecordingMp4ExportOptions(),
        onProgress: (Int) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ) {
        val frames = recording.frames
        if (frames.isEmpty()) {
            throw RecordingMp4ExportException("This recording has no frames to export.")
        }
        val first = frames.first()
        val (width, height) = RecordingMp4Rules.targetDimensions(
            first.width,
            first.height,
            options.normalizedMaxDimension,
        )
        val fps = RecordingMp4Rules.frameRate(recording.durationMs, frames.size)
        val timestampsUs = RecordingMp4Rules.presentationTimestampsUs(
            frames.map { it.timestampMs },
            fps,
            options.variableFrameRate,
        )
        val endTimestampUs = RecordingMp4Rules.endTimestampUs(timestampsUs.last(), fps)
        val bytesPerFrame = width * height * 3 / 2
        val bitRate = (width.toLong() * height * 4).coerceIn(1_000_000L, 8_000_000L).toInt()

        val destination = outputFile.absoluteFile
        val parent = destination.parentFile
            ?: throw RecordingMp4ExportException("The output folder is not valid.")
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw RecordingMp4ExportException("Could not create the output folder.")
        }
        val tempFile = File(parent, destination.name + ".part")
        if (tempFile.exists()) {
            tempFile.delete()
        }

        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var codecStarted = false
        var muxerStarted = false
        var success = false
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec = encoder
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            codecStarted = true

            val mediaMuxer = MediaMuxer(tempFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mediaMuxer

            val bufferInfo = MediaCodec.BufferInfo()
            var frameIndex = 0
            var inputDone = false
            var outputDone = false
            var trackIndex = -1
            var idlePolls = 0

            recording.openFrameReader().use { reader ->
                while (!outputDone) {
                    if (isCancelled()) {
                        throw RecordingMp4ExportCancelledException()
                    }

                    if (!inputDone) {
                        val inputIndex = encoder.dequeueInputBuffer(10_000L)
                        if (inputIndex >= 0) {
                            if (frameIndex < frames.size) {
                                val argb = decodeFrame(reader, frameIndex, width, height)
                                val inputImage = encoder.getInputImage(inputIndex)
                                    ?: throw RecordingMp4ExportException("The H.264 encoder did not provide an input image.")
                                fillYuvImage(inputImage, argb, width, height)
                                val presentationTimeUs = timestampsUs[frameIndex]
                                encoder.queueInputBuffer(inputIndex, 0, bytesPerFrame, presentationTimeUs, 0)
                                frameIndex++
                                onProgress((frameIndex * 100 / frames.size).coerceIn(0, 100))
                                idlePolls = 0
                            } else {
                                encoder.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    0,
                                    endTimestampUs,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            }
                        }
                    }

                    val outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (muxerStarted) {
                                throw RecordingMp4ExportException("The H.264 encoder changed format unexpectedly.")
                            }
                            trackIndex = mediaMuxer.addTrack(encoder.outputFormat)
                            mediaMuxer.start()
                            muxerStarted = true
                            idlePolls = 0
                        }

                        outputIndex >= 0 -> {
                            val outputBuffer = encoder.getOutputBuffer(outputIndex)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                bufferInfo.size = 0
                            }
                            if (bufferInfo.size > 0) {
                                if (!muxerStarted || outputBuffer == null) {
                                    throw RecordingMp4ExportException("The MP4 muxer is not ready.")
                                }
                                outputBuffer.position(bufferInfo.offset)
                                outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                mediaMuxer.writeSampleData(trackIndex, outputBuffer, bufferInfo)
                            }
                            encoder.releaseOutputBuffer(outputIndex, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                            idlePolls = 0
                        }

                        else -> {
                            if (inputDone) {
                                idlePolls++
                                if (idlePolls > 1000) {
                                    throw RecordingMp4ExportException("The video encoder did not finish in time.")
                                }
                            }
                        }
                    }
                }
            }

            if (!muxerStarted) {
                throw RecordingMp4ExportException("The video encoder produced no output.")
            }
            mediaMuxer.stop()
            muxerStarted = false
            encoder.stop()
            codecStarted = false
            success = true
        } finally {
            muxer?.let { activeMuxer ->
                if (muxerStarted) {
                    runCatching { activeMuxer.stop() }
                }
                runCatching { activeMuxer.release() }
            }
            codec?.let { activeCodec ->
                if (codecStarted) {
                    runCatching { activeCodec.stop() }
                }
                runCatching { activeCodec.release() }
            }
            if (!success) {
                runCatching { tempFile.delete() }
            }
        }

        if (!success) {
            throw RecordingMp4ExportException("MP4 export failed.")
        }
        if (destination.exists()) {
            destination.delete()
        }
        if (!tempFile.renameTo(destination)) {
            try {
                tempFile.copyTo(destination, overwrite = true)
            } finally {
                tempFile.delete()
            }
        }
    }

    private fun decodeFrame(
        reader: SessionRecordingFile.FrameReader,
        index: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): IntArray {
        val data = reader.readFrameData(index)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
            bounds.outWidth > MAX_DECODE_DIMENSION || bounds.outHeight > MAX_DECODE_DIMENSION
        ) {
            throw RecordingMp4ExportException("A video frame has unsupported dimensions.")
        }
        var sample = 1
        val maxSide = maxOf(targetWidth, targetHeight) * 2
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / sample > maxSide) {
            sample *= 2
        }
        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(data, 0, data.size, decodeOptions)
            ?: throw RecordingMp4ExportException("Could not decode a video frame.")

        var source = decoded
        if (decoded.config != Bitmap.Config.ARGB_8888) {
            val copy = Bitmap.createBitmap(decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
            Canvas(copy).drawBitmap(decoded, 0f, 0f, null)
            decoded.recycle()
            source = copy
        }

        var scaled: Bitmap? = null
        try {
            val working = if (source.width == targetWidth && source.height == targetHeight) {
                source
            } else {
                val output = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                scaled = output
                val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG or Paint.ANTI_ALIAS_FLAG)
                Canvas(output).drawBitmap(source, null, Rect(0, 0, targetWidth, targetHeight), paint)
                output
            }

            val argb = IntArray(targetWidth * targetHeight)
            working.getPixels(argb, 0, targetWidth, 0, 0, targetWidth, targetHeight)
            return argb
        } finally {
            if (scaled != null) {
                scaled.recycle()
            }
            if (!source.isRecycled) {
                source.recycle()
            }
        }
    }

    private fun fillYuvImage(image: Image, argb: IntArray, width: Int, height: Int) {
        val yuv = RecordingMp4Rules.argbToYuv420(argb, width, height)
        val ySize = width * height
        val chromaWidth = width / 2
        val chromaHeight = height / 2
        val chromaSize = chromaWidth * chromaHeight
        val planes = image.planes
        if (planes.size < 3) {
            throw RecordingMp4ExportException("The H.264 encoder returned an unexpected image layout.")
        }
        writePlane(planes[0], yuv, 0, width, height)
        writePlane(planes[1], yuv, ySize, chromaWidth, chromaHeight)
        writePlane(planes[2], yuv, ySize + chromaSize, chromaWidth, chromaHeight)
    }

    private const val MAX_DECODE_DIMENSION = 16_384

    private fun writePlane(plane: Image.Plane, data: ByteArray, offset: Int, columns: Int, rows: Int) {
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val limit = buffer.limit()
        if (pixelStride == 1) {
            for (row in 0 until rows) {
                val sourceRow = offset + row * columns
                val bufferRow = row * rowStride
                if (bufferRow >= limit) break
                val count = minOf(columns, limit - bufferRow)
                buffer.position(bufferRow)
                buffer.put(data, sourceRow, count)
            }
            return
        }
        for (row in 0 until rows) {
            val sourceRow = offset + row * columns
            val bufferRow = row * rowStride
            for (column in 0 until columns) {
                val index = bufferRow + column * pixelStride
                if (index < limit) {
                    buffer.put(index, data[sourceRow + column])
                }
            }
        }
    }
}
