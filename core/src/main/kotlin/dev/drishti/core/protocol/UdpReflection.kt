package dev.drishti.core.protocol

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer

/**
 * Tiny STUN-like UDP reflection protocol used for NAT endpoint discovery during P2P hole punching.
 * Wire format matches the Windows implementation:
 * - request (20 bytes): magic "DRR1" + 16-byte nonce
 * - IPv4 response (26 bytes): magic "DRA1" + 16-byte nonce + observed IPv4 (4 bytes) + port (uint16 BE)
 * - IPv6 response (38 bytes): magic "DRA6" + 16-byte nonce + observed IPv6 (16 bytes) + port (uint16 BE)
 */
object UdpReflection {
    const val NONCE_SIZE = 16
    const val REQUEST_SIZE = 4 + NONCE_SIZE
    const val RESPONSE_SIZE = 4 + NONCE_SIZE + 4 + 2
    const val IPV6_RESPONSE_SIZE = 4 + NONCE_SIZE + 16 + 2

    private val requestMagic = "DRR1".toByteArray(Charsets.US_ASCII)
    private val responseMagic = "DRA1".toByteArray(Charsets.US_ASCII)
    private val ipv6ResponseMagic = "DRA6".toByteArray(Charsets.US_ASCII)

    fun buildRequest(nonce: ByteArray): ByteArray {
        require(nonce.size == NONCE_SIZE) { "Reflection nonce must be 16 bytes." }
        return ByteArray(REQUEST_SIZE).also { packet ->
            requestMagic.copyInto(packet, 0)
            nonce.copyInto(packet, 4)
        }
    }

    fun tryParseRequest(data: ByteArray): ByteArray? {
        if (data.size != REQUEST_SIZE || !startsWith(data, requestMagic)) {
            return null
        }
        return data.copyOfRange(4, 4 + NONCE_SIZE)
    }

    fun buildResponse(nonce: ByteArray, address: InetAddress, port: Int): ByteArray {
        require(nonce.size == NONCE_SIZE) { "Reflection nonce must be 16 bytes." }
        require(port in 1..65535) { "Port must be between 1 and 65535." }
        val normalized = normalizeAddress(address)
            ?: throw IllegalArgumentException("UDP reflection supports IPv4 and IPv6 endpoints only.")
        return when (normalized) {
            is Inet4Address -> ByteArray(RESPONSE_SIZE).also { packet ->
                responseMagic.copyInto(packet, 0)
                nonce.copyInto(packet, 4)
                normalized.address.copyInto(packet, 20)
                packet[24] = ((port ushr 8) and 0xFF).toByte()
                packet[25] = (port and 0xFF).toByte()
            }

            is Inet6Address -> {
                if (normalized.isAnyLocalAddress || normalized.isMulticastAddress) {
                    throw IllegalArgumentException("UDP reflection cannot report an unspecified or multicast IPv6 endpoint.")
                }
                ByteArray(IPV6_RESPONSE_SIZE).also { packet ->
                    ipv6ResponseMagic.copyInto(packet, 0)
                    nonce.copyInto(packet, 4)
                    normalized.address.copyInto(packet, 20)
                    packet[36] = ((port ushr 8) and 0xFF).toByte()
                    packet[37] = (port and 0xFF).toByte()
                }
            }

            else -> throw IllegalArgumentException("UDP reflection supports IPv4 and IPv6 endpoints only.")
        }
    }

    fun tryParseResponse(data: ByteArray, expectedNonce: ByteArray): InetSocketAddress? {
        if (expectedNonce.size != NONCE_SIZE || data.size < 4 + NONCE_SIZE) {
            return null
        }
        val (portOffset, addressSize, addressOffset) = when {
            data.size == RESPONSE_SIZE && startsWith(data, responseMagic) -> Triple(24, 4, 20)
            data.size == IPV6_RESPONSE_SIZE && startsWith(data, ipv6ResponseMagic) -> Triple(36, 16, 20)
            else -> return null
        }
        for (i in 0 until NONCE_SIZE) {
            if (data[4 + i] != expectedNonce[i]) {
                return null
            }
        }
        val port = ((data[portOffset].toInt() and 0xFF) shl 8) or (data[portOffset + 1].toInt() and 0xFF)
        if (port == 0) {
            return null
        }
        val raw = InetAddress.getByAddress(data.copyOfRange(addressOffset, addressOffset + addressSize))
        val address = normalizeAddress(raw) ?: raw
        return InetSocketAddress(address, port)
    }

    /** Converts IPv4 or IPv4-mapped IPv6 to an [Inet4Address], returning null for other families. */
    fun normalizeIPv4(address: InetAddress): Inet4Address? {
        val bytes = address.address
        if (address is Inet4Address) {
            return address
        }
        if (address is Inet6Address && isIPv4Mapped(bytes)) {
            return InetAddress.getByAddress(bytes.copyOfRange(12, 16)) as? Inet4Address
        }
        return null
    }

    /** Normalizes IPv4-mapped IPv6 to IPv4; returns IPv4/IPv6 addresses unchanged, null otherwise. */
    fun normalizeAddress(address: InetAddress): InetAddress? {
        return when (address) {
            is Inet4Address -> address
            is Inet6Address -> normalizeIPv4(address) ?: address
            else -> null
        }
    }

    internal fun isIPv4Mapped(bytes: ByteArray): Boolean {
        if (bytes.size != 16) {
            return false
        }
        for (i in 0 until 10) {
            if (bytes[i].toInt() != 0) {
                return false
            }
        }
        return bytes[10].toInt() == 0xFF.toByte().toInt() && bytes[11].toInt() == 0xFF.toByte().toInt()
    }

    internal fun writeUInt16BE(value: Int): ByteArray =
        byteArrayOf(((value ushr 8) and 0xFF).toByte(), (value and 0xFF).toByte())

    internal fun readUInt16BE(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun startsWith(data: ByteArray, prefix: ByteArray): Boolean {
        if (data.size < prefix.size) return false
        for (i in prefix.indices) {
            if (data[i] != prefix[i]) return false
        }
        return true
    }
}

/** Utility to support both ByteBuffer and plain byte-array codecs consistently. */
internal fun ByteBuffer.putUInt32BE(offset: Int, value: Long) {
    putInt(offset, (value and 0xFFFFFFFFL).toInt())
}

internal fun ByteBuffer.getUInt32BE(offset: Int): Long = getInt(offset).toLong() and 0xFFFFFFFFL
