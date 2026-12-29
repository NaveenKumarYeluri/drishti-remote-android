package dev.drishti.remote.host

import dev.drishti.core.protocol.AudioRules

/**
 * Streaming converter from captured 16-bit PCM (mono or stereo) at [inputSampleRate] to the
 * session wire format: 48 kHz, 16-bit signed little-endian stereo chunks of
 * [AudioRules.CHUNK_BYTES] bytes (20 ms). Pure Kotlin so it can be unit-tested on the JVM.
 */
class HostAudioPcmConverter(
    inputSampleRate: Int,
    inputChannels: Int,
) {
    private val rate = inputSampleRate.coerceAtLeast(1)
    private val channels = inputChannels.coerceIn(1, 2)
    private val bytesPerFrame = channels * 2
    private val step = rate.toDouble() / AudioRules.SAMPLE_RATE.toDouble()
    private val pending = ByteArray(4)
    private var pendingCount = 0
    private val output = ByteArray(AudioRules.CHUNK_BYTES)
    private var outputPos = 0
    private var havePrevious = false
    private var previousLeft = 0.0
    private var previousRight = 0.0
    private var nextOutputAt = 0.0

    /** Converts [length] bytes from [input] and returns any completed 3840-byte chunks. */
    fun convert(input: ByteArray, length: Int): List<ByteArray> {
        val max = minOf(length, input.size)
        if (max <= 0) {
            return emptyList()
        }
        val chunks = ArrayList<ByteArray>(2)
        var index = 0
        while (index < max) {
            if (pendingCount == 0 && max - index >= bytesPerFrame) {
                processFrame(input, index, chunks)
                index += bytesPerFrame
                continue
            }
            pending[pendingCount++] = input[index++]
            if (pendingCount == bytesPerFrame) {
                processFrame(pending, 0, chunks)
                pendingCount = 0
            }
        }
        return chunks
    }

    private fun processFrame(source: ByteArray, offset: Int, chunks: MutableList<ByteArray>) {
        val left = readSample(source, offset).toDouble()
        val right = if (channels == 2) {
            readSample(source, offset + 2).toDouble()
        } else {
            left
        }
        if (!havePrevious) {
            havePrevious = true
            previousLeft = left
            previousRight = right
            nextOutputAt = 0.0
            emit(previousLeft, previousRight, chunks)
            nextOutputAt += step
            return
        }
        while (nextOutputAt <= 1.0) {
            val position = nextOutputAt.coerceIn(0.0, 1.0)
            val outLeft = previousLeft + (left - previousLeft) * position
            val outRight = previousRight + (right - previousRight) * position
            emit(outLeft, outRight, chunks)
            nextOutputAt += step
        }
        nextOutputAt -= 1.0
        previousLeft = left
        previousRight = right
    }

    private fun emit(left: Double, right: Double, chunks: MutableList<ByteArray>) {
        writeSample(left, output, outputPos)
        writeSample(right, output, outputPos + 2)
        outputPos += 4
        if (outputPos >= output.size) {
            chunks.add(output.copyOf())
            outputPos = 0
        }
    }

    private fun readSample(source: ByteArray, offset: Int): Int {
        val low = source[offset].toInt() and 0xFF
        val high = source[offset + 1].toInt()
        return ((high shl 8) or low).toShort().toInt()
    }

    private fun writeSample(value: Double, target: ByteArray, offset: Int) {
        val sample = value.coerceIn(-32768.0, 32767.0).toInt().toShort().toInt()
        target[offset] = (sample and 0xFF).toByte()
        target[offset + 1] = ((sample shr 8) and 0xFF).toByte()
    }
}
