package dev.drishti.core.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SecureChannelTests {
    private val keyOne = ByteArray(32) { 1 }
    private val keyTwo = ByteArray(32) { 2 }

    @Test
    fun roundTripAndDirectionalCounters() {
        val (controller, host) = SecureChannel.createPair(keyOne, keyTwo)
        val plaintext = "hello drishti".toByteArray(Charsets.UTF_8)

        val sealed = controller.seal(plaintext)
        assertEquals(plaintext.size + SecureChannel.TAG_SIZE, sealed.size)
        assertEquals(1L, controller.sendCounter.toLong())
        assertEquals(0L, host.receiveCounter.toLong())

        assertContentEquals(plaintext, host.open(sealed))
        assertEquals(1L, host.receiveCounter.toLong())

        val reply = host.seal("ok".toByteArray(Charsets.UTF_8))
        assertEquals(1L, host.sendCounter.toLong())
        assertContentEquals("ok".toByteArray(Charsets.UTF_8), controller.open(reply))
        assertEquals(1L, controller.receiveCounter.toLong())
    }

    @Test
    fun replayAndOutOfOrderFramesFail() {
        val (controller, host) = SecureChannel.createPair(keyOne, keyTwo)
        val first = controller.seal("one".toByteArray(Charsets.UTF_8))
        val second = controller.seal("two".toByteArray(Charsets.UTF_8))

        assertContentEquals("one".toByteArray(Charsets.UTF_8), host.open(first))
        // Replaying the first frame uses the wrong nonce (receive counter is now 1).
        assertFailsWith<SecureChannelException> { host.open(first) }
        // A failed open does not advance the counter, so the in-order frame still opens.
        assertContentEquals("two".toByteArray(Charsets.UTF_8), host.open(second))
        assertEquals(2L, host.receiveCounter.toLong())
    }

    @Test
    fun outOfOrderFrameFails() {
        val (controller, host) = SecureChannel.createPair(keyOne, keyTwo)
        val first = controller.seal("one".toByteArray(Charsets.UTF_8))
        val second = controller.seal("two".toByteArray(Charsets.UTF_8))

        assertFailsWith<SecureChannelException> { host.open(second) }
        assertContentEquals("one".toByteArray(Charsets.UTF_8), host.open(first))
    }

    @Test
    fun tamperedCiphertextFailsAuthentication() {
        val (controller, host) = SecureChannel.createPair(keyOne, keyTwo)
        val sealed = controller.seal("secret".toByteArray(Charsets.UTF_8))
        sealed[0] = (sealed[0].toInt() xor 0x01).toByte()
        assertFailsWith<SecureChannelException> { host.open(sealed) }
    }

    @Test
    fun wrongKeyFailsAuthentication() {
        val sender = SecureChannel(keyOne, keyTwo)
        val stranger = SecureChannel(ByteArray(32) { 9 }, ByteArray(32) { 8 })
        val sealed = sender.seal("x".toByteArray(Charsets.UTF_8))
        assertFailsWith<SecureChannelException> { stranger.open(sealed) }
    }

    @Test
    fun shortFrameIsRejected() {
        val channel = SecureChannel(keyOne, keyTwo)
        assertFailsWith<SecureChannelException> { channel.open(ByteArray(SecureChannel.TAG_SIZE - 1)) }
    }

    @Test
    fun wrongKeySizesAreRejected() {
        assertFailsWith<IllegalArgumentException> { SecureChannel(ByteArray(16), keyTwo) }
        assertFailsWith<IllegalArgumentException> { SecureChannel(keyOne, ByteArray(31)) }
    }

    @Test
    fun closedChannelRefusesOperations() {
        val channel = SecureChannel(keyOne, keyTwo)
        channel.close()
        assertFailsWith<IllegalStateException> { channel.seal(byteArrayOf(1)) }
        assertFailsWith<IllegalStateException> { channel.open(ByteArray(32)) }
    }
}
