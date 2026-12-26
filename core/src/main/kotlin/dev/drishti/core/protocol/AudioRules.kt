package dev.drishti.core.protocol

/** Wire format and limits for host-to-controller audio streaming (PCM 48 kHz, 16-bit stereo). */
object AudioRules {
    const val SAMPLE_RATE = 48000
    const val CHANNELS = 2
    const val BITS_PER_SAMPLE = 16
    const val FRAME_BYTES = CHANNELS * (BITS_PER_SAMPLE / 8)
    const val BYTES_PER_SECOND = SAMPLE_RATE * FRAME_BYTES
    const val CHUNK_MILLISECONDS = 20
    const val CHUNK_BYTES = BYTES_PER_SECOND * CHUNK_MILLISECONDS / 1000
    const val MAX_CHUNK_BYTES = 16 * 1024
    const val MIN_VOLUME = 0
    const val MAX_VOLUME = 100
    const val DEFAULT_VOLUME = 80

    fun isValidChunk(pcm: ByteArray): Boolean =
        pcm.isNotEmpty() && pcm.size <= MAX_CHUNK_BYTES && pcm.size % FRAME_BYTES == 0
}
