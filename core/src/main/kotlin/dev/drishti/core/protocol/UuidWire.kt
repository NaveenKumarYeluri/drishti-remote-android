package dev.drishti.core.protocol

import java.util.UUID

/**
 * .NET Guid byte-order helpers.
 *
 * `Guid.TryWriteBytes` / `new Guid(byte[])` use mixed endianness: Data1 (4 bytes), Data2 (2
 * bytes) and Data3 (2 bytes) are little-endian, while Data4 (last 8 bytes) is copied as-is.
 * For UUID `00112233-4455-6677-8899-aabbccddeeff` the wire bytes are:
 * `33 22 11 00 55 44 77 66 88 99 aa bb cc dd ee ff`.
 *
 * Use this for relay session IDs and file-chunk transfer IDs. Never write raw UUID longs.
 */
object UuidWire {
    fun toDotNetBytes(uuid: UUID): ByteArray {
        val out = ByteArray(16)
        val msb = uuid.mostSignificantBits
        val lsb = uuid.leastSignificantBits
        val data1 = (msb ushr 32).toInt()
        val data2 = ((msb ushr 16) and 0xFFFFL).toInt()
        val data3 = (msb and 0xFFFFL).toInt()

        out[0] = (data1 and 0xFF).toByte()
        out[1] = ((data1 ushr 8) and 0xFF).toByte()
        out[2] = ((data1 ushr 16) and 0xFF).toByte()
        out[3] = ((data1 ushr 24) and 0xFF).toByte()
        out[4] = (data2 and 0xFF).toByte()
        out[5] = ((data2 ushr 8) and 0xFF).toByte()
        out[6] = (data3 and 0xFF).toByte()
        out[7] = ((data3 ushr 8) and 0xFF).toByte()
        for (i in 0 until 8) {
            out[8 + i] = (lsb ushr (56 - 8 * i)).toByte()
        }
        return out
    }

    fun fromDotNetBytes(bytes: ByteArray, offset: Int = 0): UUID {
        require(offset >= 0 && offset + 16 <= bytes.size) { "Need 16 bytes for a GUID." }
        val data1 = (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
        val data2 = (bytes[offset + 4].toInt() and 0xFF) or
            ((bytes[offset + 5].toInt() and 0xFF) shl 8)
        val data3 = (bytes[offset + 6].toInt() and 0xFF) or
            ((bytes[offset + 7].toInt() and 0xFF) shl 8)
        val msb = (data1.toLong() shl 32) or
            ((data2.toLong() and 0xFFFFL) shl 16) or
            (data3.toLong() and 0xFFFFL)
        var lsb = 0L
        for (i in 0 until 8) {
            lsb = (lsb shl 8) or (bytes[offset + 8 + i].toLong() and 0xFFL)
        }
        return UUID(msb, lsb)
    }

    /** Parses a 32-hex-character GUID (the relay's `N` format; dashes are tolerated). */
    fun fromHex32(hex: String): UUID {
        val clean = hex.trim().replace("-", "")
        require(clean.length == 32) { "GUID must be 32 hex characters." }
        val bytes = ByteArray(16)
        for (i in 0 until 16) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "GUID must be hex." }
            bytes[i] = ((hi shl 4) or lo).toByte()
        }
        var msb = 0L
        var lsb = 0L
        for (i in 0 until 8) {
            msb = (msb shl 8) or (bytes[i].toLong() and 0xFFL)
        }
        for (i in 8 until 16) {
            lsb = (lsb shl 8) or (bytes[i].toLong() and 0xFFL)
        }
        return UUID(msb, lsb)
    }

    /** Formats a UUID as 32 lowercase hex characters (the relay's `N` format). */
    fun toHex32(uuid: UUID): String = uuid.toString().replace("-", "")
}
