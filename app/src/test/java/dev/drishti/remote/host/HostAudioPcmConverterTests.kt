package dev.drishti.remote.host

import dev.drishti.core.protocol.AudioRules
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostAudioPcmConverterTests {
    private fun pcm(vararg frames: Pair<Int, Int>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((left, right) in frames) {
            out.write(left and 0xFF)
            out.write((left shr 8) and 0xFF)
            out.write(right and 0xFF)
            out.write((right shr 8) and 0xFF)
        }
        return out.toByteArray()
    }

    private fun pcmMono(vararg samples: Int): ByteArray {
        val out = ByteArrayOutputStream()
        for (sample in samples) {
            out.write(sample and 0xFF)
            out.write((sample shr 8) and 0xFF)
        }
        return out.toByteArray()
    }

    private fun sample(bytes: ByteArray, frame: Int, channel: Int): Int {
        val offset = frame * 4 + channel * 2
        val low = bytes[offset].toInt() and 0xFF
        val high = bytes[offset + 1].toInt()
        return ((high shl 8) or low).toShort().toInt()
    }

    @Test
    fun stereo48kPassesThroughIn20msChunks() {
        val converter = HostAudioPcmConverter(48_000, 2)
        val frames = 2_000
        val input = pcm(*Array(frames) { index -> (index % 1000) to (-(index % 1000)) })
        val chunks = converter.convert(input, input.size)
        assertEquals(2, chunks.size)
        assertTrue(chunks.all { it.size == AudioRules.CHUNK_BYTES })
        for (frame in 0 until 960) {
            assertEquals(frame, sample(chunks[0], frame, 0))
            assertEquals(-frame, sample(chunks[0], frame, 1))
        }
        for (frame in 0 until 960) {
            val source = frame + 960
            val expected = source % 1000
            assertEquals(expected, sample(chunks[1], frame, 0))
            assertEquals(-expected, sample(chunks[1], frame, 1))
        }
    }

    @Test
    fun monoIsDuplicatedToStereo() {
        val converter = HostAudioPcmConverter(48_000, 1)
        val input = pcmMono(*IntArray(960) { index -> (index % 500) })
        val chunks = converter.convert(input, input.size)
        assertEquals(1, chunks.size)
        assertEquals(AudioRules.CHUNK_BYTES, chunks[0].size)
        for (frame in 0 until 960) {
            assertEquals(frame % 500, sample(chunks[0], frame, 0))
            assertEquals(frame % 500, sample(chunks[0], frame, 1))
        }
    }

    @Test
    fun higherAndLowerSampleRatesResampleTo48k() {
        val high = HostAudioPcmConverter(96_000, 2)
        val highInput = pcm(*Array(1_920) { 1200 to -1200 })
        val highChunks = high.convert(highInput, highInput.size)
        assertEquals(1, highChunks.size)
        assertEquals(AudioRules.CHUNK_BYTES, highChunks[0].size)
        for (frame in 0 until 960) {
            assertEquals(1200, sample(highChunks[0], frame, 0))
            assertEquals(-1200, sample(highChunks[0], frame, 1))
        }

        val low = HostAudioPcmConverter(24_000, 2)
        val lowInput = pcm(*Array(481) { 800 to -800 })
        val lowChunks = low.convert(lowInput, lowInput.size)
        assertEquals(1, lowChunks.size)
        assertEquals(AudioRules.CHUNK_BYTES, lowChunks[0].size)
        for (frame in 0 until 960) {
            assertEquals(800, sample(lowChunks[0], frame, 0))
            assertEquals(-800, sample(lowChunks[0], frame, 1))
        }
    }

    @Test
    fun partialFramesAreCarriedAcrossReads() {
        val converter = HostAudioPcmConverter(48_000, 2)
        val source = pcm(*Array(960) { index -> index to -index })
        val first = converter.convert(source.copyOfRange(0, 3), 3)
        assertTrue(first.isEmpty())
        val second = converter.convert(source.copyOfRange(3, source.size), source.size - 3)
        assertEquals(1, second.size)
        for (frame in 0 until 960) {
            assertEquals(frame, sample(second[0], frame, 0))
            assertEquals(-frame, sample(second[0], frame, 1))
        }
    }
}
