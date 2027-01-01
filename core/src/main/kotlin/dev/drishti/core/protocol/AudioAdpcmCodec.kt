package dev.drishti.core.protocol

/**
 * IMA ADPCM compression for host-to-controller audio chunks (4:1 vs 16-bit PCM). Each packet is
 * an independently decodable block of 48 kHz stereo frames. Negotiated through the controller
 * hello (`supportsAdpcmAudio`) and `session_info.audioCodec`; peers that do not advertise support
 * keep receiving legacy PCM packets.
 */
object AudioAdpcmCodec {
    const val CODEC_PCM = "pcm"
    const val CODEC_ADPCM = "adpcm"
    const val HEADER_BYTES = 12
    const val MIN_FRAMES = 1
    const val MAX_FRAMES = AudioRules.MAX_CHUNK_BYTES / AudioRules.FRAME_BYTES
    const val MAX_ENCODED_BYTES = HEADER_BYTES + 2 * (MAX_FRAMES / 2)

    private val STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31,
        34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143,
        157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658,
        724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024,
        3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
    )

    private val INDEX_TABLE = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8,
    )

    fun isValidEncodedChunk(adpcm: ByteArray): Boolean {
        if (adpcm.size < HEADER_BYTES) return false
        val frames = readUInt16Le(adpcm, 0)
        if (frames < MIN_FRAMES || frames > MAX_FRAMES) return false
        if (adpcm.size != HEADER_BYTES + 2 * (frames / 2)) return false
        for (channel in 0 until AudioRules.CHANNELS) {
            val header = 4 + channel * 4
            val stepIndex = adpcm[header + 2].toInt() and 0xFF
            if (stepIndex >= STEP_TABLE.size) return false
        }
        return true
    }

    fun encodeChunk(pcm: ByteArray): ByteArray {
        require(AudioRules.isValidChunk(pcm)) {
            "Audio chunk is empty, oversized, or not aligned to 16-bit stereo frames."
        }
        val frames = pcm.size / AudioRules.FRAME_BYTES
        require(frames in MIN_FRAMES..MAX_FRAMES) { "Audio chunk is outside the supported frame range." }
        val nibbleBytes = frames / 2
        val output = ByteArray(HEADER_BYTES + 2 * nibbleBytes)
        writeUInt16Le(output, 0, frames)
        writeUInt16Le(output, 2, 0)

        for (channel in 0 until AudioRules.CHANNELS) {
            val header = 4 + channel * 4
            val outNibbles = HEADER_BYTES + channel * nibbleBytes
            var predictor = readInt16Le(pcm, channel * 2)
            var stepIndex = 0
            writeInt16Le(output, header, predictor)
            output[header + 2] = stepIndex.toByte()
            output[header + 3] = 0

            for (frame in 1 until frames) {
                val sample = readInt16Le(pcm, frame * AudioRules.FRAME_BYTES + channel * 2)
                val encoded = encodeSample(sample, predictor, stepIndex)
                predictor = encoded.predictor
                stepIndex = encoded.stepIndex
                writeNibble(output, outNibbles, frame - 1, encoded.code)
            }
        }
        return output
    }

    fun decodeChunk(adpcm: ByteArray): ByteArray? {
        if (!isValidEncodedChunk(adpcm)) return null
        val frames = readUInt16Le(adpcm, 0)
        val nibbleBytes = frames / 2
        val pcm = ByteArray(frames * AudioRules.FRAME_BYTES)
        for (channel in 0 until AudioRules.CHANNELS) {
            val header = 4 + channel * 4
            val inNibbles = HEADER_BYTES + channel * nibbleBytes
            var predictor = readInt16Le(adpcm, header)
            var stepIndex = adpcm[header + 2].toInt() and 0xFF
            writeInt16Le(pcm, channel * 2, predictor)

            for (frame in 1 until frames) {
                val code = readNibble(adpcm, inNibbles, frame - 1)
                val decoded = decodeSample(code, predictor, stepIndex)
                predictor = decoded.predictor
                stepIndex = decoded.stepIndex
                writeInt16Le(pcm, frame * AudioRules.FRAME_BYTES + channel * 2, predictor)
            }
        }
        return pcm
    }

    private data class EncodedSample(val code: Int, val predictor: Int, val stepIndex: Int)
    private data class DecodedSample(val predictor: Int, val stepIndex: Int)

    private fun encodeSample(sample: Int, predictor: Int, stepIndex: Int): EncodedSample {
        var step = STEP_TABLE[stepIndex]
        var diff = sample - predictor
        var code = 0
        if (diff < 0) {
            code = 8
            diff = -diff
        }
        var delta = step shr 3
        if (diff >= step) {
            code = code or 4
            diff -= step
            delta += step
        }
        step = step shr 1
        if (diff >= step) {
            code = code or 2
            diff -= step
            delta += step
        }
        step = step shr 1
        if (diff >= step) {
            code = code or 1
            delta += step
        }
        if ((code and 8) != 0) delta = -delta
        val nextPredictor = (predictor + delta).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        val nextIndex = (stepIndex + INDEX_TABLE[code]).coerceIn(0, STEP_TABLE.size - 1)
        return EncodedSample(code, nextPredictor, nextIndex)
    }

    private fun decodeSample(code: Int, predictor: Int, stepIndex: Int): DecodedSample {
        val step = STEP_TABLE[stepIndex]
        var delta = step shr 3
        if ((code and 4) != 0) delta += step
        if ((code and 2) != 0) delta += step shr 1
        if ((code and 1) != 0) delta += step shr 2
        if ((code and 8) != 0) delta = -delta
        val nextPredictor = (predictor + delta).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        val nextIndex = (stepIndex + INDEX_TABLE[code and 0x0F]).coerceIn(0, STEP_TABLE.size - 1)
        return DecodedSample(nextPredictor, nextIndex)
    }

    private fun writeNibble(output: ByteArray, start: Int, sampleIndex: Int, code: Int) {
        val offset = start + (sampleIndex shr 1)
        val existing = output[offset].toInt() and 0xFF
        output[offset] = if ((sampleIndex and 1) == 0) {
            ((existing and 0xF0) or (code and 0x0F)).toByte()
        } else {
            ((existing and 0x0F) or ((code and 0x0F) shl 4)).toByte()
        }
    }

    private fun readNibble(input: ByteArray, start: Int, sampleIndex: Int): Int {
        val value = input[start + (sampleIndex shr 1)].toInt() and 0xFF
        return if ((sampleIndex and 1) == 0) value and 0x0F else (value shr 4) and 0x0F
    }

    private fun readUInt16Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readInt16Le(bytes: ByteArray, offset: Int): Int =
        readUInt16Le(bytes, offset).toShort().toInt()

    private fun writeUInt16Le(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun writeInt16Le(bytes: ByteArray, offset: Int, value: Int) {
        writeUInt16Le(bytes, offset, value and 0xFFFF)
    }
}
