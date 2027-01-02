package dev.drishti.core.net

import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingAndQrTests {
    private data class VersionSpec(
        val version: Int,
        val ecPerBlock: Int,
        val group1Blocks: Int,
        val group1Data: Int,
        val group2Blocks: Int,
        val group2Data: Int,
        val alignmentCenters: IntArray,
    )

    private val specs = arrayOf(
        VersionSpec(1, 10, 1, 16, 0, 0, intArrayOf()),
        VersionSpec(2, 16, 1, 28, 0, 0, intArrayOf(6, 18)),
        VersionSpec(3, 26, 1, 44, 0, 0, intArrayOf(6, 22)),
        VersionSpec(4, 18, 2, 32, 0, 0, intArrayOf(6, 26)),
        VersionSpec(5, 24, 2, 43, 0, 0, intArrayOf(6, 30)),
        VersionSpec(6, 16, 4, 27, 0, 0, intArrayOf(6, 34)),
        VersionSpec(7, 18, 4, 31, 0, 0, intArrayOf(6, 22, 38)),
        VersionSpec(8, 22, 2, 38, 2, 39, intArrayOf(6, 24, 42)),
        VersionSpec(9, 22, 3, 36, 2, 37, intArrayOf(6, 26, 46)),
        VersionSpec(10, 26, 4, 43, 1, 44, intArrayOf(6, 28, 50)),
    )

    @Test
    fun pairingLinkRoundTripsWithAndWithoutCode() {
        val info = PairingInfo(
            deviceId = "123456789",
            name = "Office PC",
            relayUrl = "wss://relay.example.com/",
            directAddress = "192.168.1.20:47821",
            code = "abcd-2345",
        )

        val withoutCode = PairingLink.build(info, includeCode = false)
        assertFalse(withoutCode.contains("code=", ignoreCase = true))
        val parsedNoCode = PairingLink.tryParse(withoutCode)
        assertNotNull(parsedNoCode)
        assertEquals("123456789", parsedNoCode!!.deviceId)
        assertEquals("Office PC", parsedNoCode.name)
        assertEquals("wss://relay.example.com", parsedNoCode.relayUrl)
        assertEquals("192.168.1.20:47821", parsedNoCode.directAddress)
        assertNull(parsedNoCode.code)

        val withCode = PairingLink.build(info, includeCode = true)
        assertTrue(withCode.contains("code=ABCD2345"))
        val parsedWithCode = PairingLink.tryParse(withCode)
        assertNotNull(parsedWithCode)
        assertEquals("ABCD2345", parsedWithCode!!.code)
    }

    @Test
    fun pairingLinkDirectOnlyIpv6RoundTrips() {
        val link = PairingLink.build(PairingInfo(directAddress = "[fe80::1]:47821", name = "Home"))
        val parsed = PairingLink.tryParse(link)
        assertNotNull(parsed)
        assertNull(parsed!!.deviceId)
        assertEquals("[fe80::1]:47821", parsed.directAddress)
        assertEquals("Home", parsed.name)
    }

    @Test
    fun pairingLinkSanitizesControlAndBidiChars() {
        val dirty = "PC\u202E\u0007\u2066-" + "X".repeat(100)
        val link = PairingLink.build(PairingInfo(deviceId = "123456789", name = dirty))
        val parsed = PairingLink.tryParse(link)
        assertNotNull(parsed?.name)
        val name = parsed!!.name!!
        assertFalse(name.contains('\u202E'))
        assertFalse(name.contains('\u0007'))
        assertFalse(name.contains('\u2066'))
        assertTrue(name.length <= 64)
    }

    @Test
    fun pairingLinkRejectsInvalidAndOversizedUris() {
        val invalid = listOf(
            "",
            "http://example.com",
            "drishti-pair://v2?id=123456789",
            "drishti-pair://v1?name=OnlyName",
            "drishti-pair://v1?id=12345",
            "drishti-pair://v1?id=123456789&password=secret",
            "drishti-pair://v1?id=123456789&pass=secret",
            "drishti-pair://v1?id=123456789&secret=secret",
            "drishti-pair://v1?id=123456789&relay=ftp://relay.example.com",
            "drishti-pair://v1?id=123456789&code=BAD",
            "drishti-pair://v1?direct=not%20valid",
            "drishti-pair://v1?id=123456789&name=" + "a".repeat(PairingLink.MAX_URI_LENGTH),
        )
        for (uri in invalid) {
            assertNull("Expected invalid URI: $uri", PairingLink.tryParse(uri))
        }
    }

    @Test
    fun qrCodeEncoderVersions1Through10PassStructureFormatReedSolomonAndDecode() {
        val lengths = intArrayOf(14, 26, 42, 62, 84, 106, 122, 152, 180, 213)
        for (i in lengths.indices) {
            val expectedVersion = i + 1
            val payload = ByteArray(lengths[i]) { idx -> ('!'.code + (idx * 7 + 13) % 90).toByte() }
            val matrix = QrCodeEncoder.encode(payload)

            assertEquals(expectedVersion, matrix.version)
            assertEquals(expectedVersion * 4 + 17, matrix.size)
            verifyStructuralPatterns(matrix, specs[i])
            val decoded = decodeAndVerifyReedSolomon(matrix, specs[i])
            assertArrayEquals(payload, decoded)
        }
    }

    @Test
    fun qrCodeEncoderTypicalPairingLinkRoundTrips() {
        val link = PairingLink.build(
            PairingInfo(
                deviceId = "482910375",
                name = "Workstation",
                relayUrl = "wss://relay.example.com",
                directAddress = "192.168.1.20:47821",
                code = "ABCD-2345",
            ),
            includeCode = true,
        )
        val matrix = QrCodeEncoder.encode(link)
        val decoded = decodeAndVerifyReedSolomon(matrix, specs[matrix.version - 1])
        assertEquals(link, String(decoded, StandardCharsets.UTF_8))
    }

    @Test(expected = IllegalArgumentException::class)
    fun qrCodeEncoderRejectsPayloadAboveMaxCapacity() {
        QrCodeEncoder.encode(ByteArray(214))
    }

    private fun verifyStructuralPatterns(m: QrCodeMatrix, spec: VersionSpec) {
        val size = m.size
        fun checkFinder(ox: Int, oy: Int) {
            for (dy in -1..7) {
                for (dx in -1..7) {
                    val x = ox + dx
                    val y = oy + dy
                    if (x !in 0 until size || y !in 0 until size) continue
                    val expected = dx in 0..6 && dy in 0..6 &&
                        (dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4))
                    assertEquals(expected, m[x, y])
                }
            }
        }
        checkFinder(0, 0)
        checkFinder(size - 7, 0)
        checkFinder(0, size - 7)

        for (i in 8 until size - 8) {
            assertEquals(i % 2 == 0, m[6, i])
            assertEquals(i % 2 == 0, m[i, 6])
        }

        val centers = spec.alignmentCenters
        for (i in centers.indices) {
            for (j in centers.indices) {
                if ((i == 0 && j == 0) || (i == 0 && j == centers.lastIndex) || (i == centers.lastIndex && j == 0)) {
                    continue
                }
                val cx = centers[i]
                val cy = centers[j]
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val expected = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1
                        assertEquals(expected, m[cx + dx, cy + dy])
                    }
                }
            }
        }

        assertTrue(m[8, size - 8])

        val expectedFormatData = (0b00 shl 3) or m.mask
        var rem = expectedFormatData
        repeat(10) { rem = (rem shl 1) xor ((rem shr 9) * 0x537) }
        val expectedBits = ((expectedFormatData shl 10) or rem) xor 0x5412

        var copy1 = 0
        for (i in 0..5) copy1 = copy1 or ((if (m[8, i]) 1 else 0) shl i)
        copy1 = copy1 or ((if (m[8, 7]) 1 else 0) shl 6)
        copy1 = copy1 or ((if (m[8, 8]) 1 else 0) shl 7)
        copy1 = copy1 or ((if (m[7, 8]) 1 else 0) shl 8)
        for (i in 9 until 15) copy1 = copy1 or ((if (m[14 - i, 8]) 1 else 0) shl i)

        var copy2 = 0
        for (i in 0 until 8) copy2 = copy2 or ((if (m[size - 1 - i, 8]) 1 else 0) shl i)
        for (i in 8 until 15) copy2 = copy2 or ((if (m[8, size - 15 + i]) 1 else 0) shl i)

        assertEquals(expectedBits, copy1)
        assertEquals(expectedBits, copy2)

        if (spec.version >= 7) {
            var vRem = spec.version
            repeat(12) { vRem = (vRem shl 1) xor ((vRem shr 11) * 0x1F25) }
            val expectedVersion = (spec.version shl 12) or vRem
            for (i in 0 until 18) {
                val dark = ((expectedVersion shr i) and 1) != 0
                val a = size - 11 + i % 3
                val b = i / 3
                assertEquals(dark, m[a, b])
                assertEquals(dark, m[b, a])
            }
        }
    }

    private fun decodeAndVerifyReedSolomon(m: QrCodeMatrix, spec: VersionSpec): ByteArray {
        val size = m.size
        val isFunction = buildFunctionMask(size, spec)
        val totalData = spec.group1Blocks * spec.group1Data + spec.group2Blocks * spec.group2Data
        val totalBlocks = spec.group1Blocks + spec.group2Blocks
        val totalCodewords = totalData + totalBlocks * spec.ecPerBlock
        val rawCodewords = ByteArray(totalCodewords)

        var bitIndex = 0
        val totalBits = totalCodewords * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (isFunction[y * size + x] || bitIndex >= totalBits) continue
                    var dark = m[x, y]
                    if (isMasked(m.mask, x, y)) dark = !dark
                    if (dark) {
                        val idx = bitIndex shr 3
                        rawCodewords[idx] = (rawCodewords[idx].toInt() or (1 shl (7 - (bitIndex and 7)))).toByte()
                    }
                    bitIndex++
                }
            }
            right -= 2
        }

        val dataBlocks = Array(totalBlocks) { i ->
            ByteArray(if (i < spec.group1Blocks) spec.group1Data else spec.group2Data)
        }
        val ecBlocks = Array(totalBlocks) { ByteArray(spec.ecPerBlock) }
        val maxDataLen = dataBlocks.maxOf { it.size }
        var cursor = 0
        for (i in 0 until maxDataLen) {
            for (b in 0 until totalBlocks) {
                if (i < dataBlocks[b].size) {
                    dataBlocks[b][i] = rawCodewords[cursor++]
                }
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (b in 0 until totalBlocks) {
                ecBlocks[b][i] = rawCodewords[cursor++]
            }
        }

        for (b in 0 until totalBlocks) {
            val full = dataBlocks[b] + ecBlocks[b]
            for (root in 0 until spec.ecPerBlock) {
                assertEquals(0, evaluateGfPoly(full, gfExp(root)))
            }
        }

        val data = ByteArray(totalData)
        var offset = 0
        for (b in 0 until totalBlocks) {
            System.arraycopy(dataBlocks[b], 0, data, offset, dataBlocks[b].size)
            offset += dataBlocks[b].size
        }

        var readBit = 0
        fun readBits(count: Int): Int {
            var value = 0
            repeat(count) {
                value = (value shl 1) or (((data[readBit shr 3].toInt() and 0xFF) shr (7 - (readBit and 7))) and 1)
                readBit++
            }
            return value
        }

        assertEquals(0b0100, readBits(4))
        val payloadLen = readBits(if (spec.version <= 9) 8 else 16)
        return ByteArray(payloadLen) { readBits(8).toByte() }
    }

    private fun buildFunctionMask(size: Int, spec: VersionSpec): BooleanArray {
        val mask = BooleanArray(size * size)
        fun mark(x: Int, y: Int) {
            if (x in 0 until size && y in 0 until size) mask[y * size + x] = true
        }
        for (i in 0 until size) {
            mark(6, i)
            mark(i, 6)
        }
        fun markFinder(ox: Int, oy: Int) {
            for (dy in -1..7) {
                for (dx in -1..7) mark(ox + dx, oy + dy)
            }
        }
        markFinder(0, 0)
        markFinder(size - 7, 0)
        markFinder(0, size - 7)

        val centers = spec.alignmentCenters
        for (i in centers.indices) {
            for (j in centers.indices) {
                if ((i == 0 && j == 0) || (i == 0 && j == centers.lastIndex) || (i == centers.lastIndex && j == 0)) {
                    continue
                }
                for (dy in -2..2) {
                    for (dx in -2..2) mark(centers[i] + dx, centers[j] + dy)
                }
            }
        }
        for (i in 0..8) {
            mark(8, i)
            mark(i, 8)
        }
        for (i in 0 until 8) mark(size - 1 - i, 8)
        for (i in 0 until 8) mark(8, size - 8 + i)
        if (spec.version >= 7) {
            for (i in 0 until 18) {
                val a = size - 11 + i % 3
                val b = i / 3
                mark(a, b)
                mark(b, a)
            }
        }
        return mask
    }

    private fun isMasked(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> (x / 3 + y / 2) % 2 == 0
        5 -> x * y % 2 + x * y % 3 == 0
        6 -> (x * y % 2 + x * y % 3) % 2 == 0
        7 -> ((x + y) % 2 + x * y % 3) % 2 == 0
        else -> false
    }

    private fun gfExp(power: Int): Int {
        var value = 1
        repeat(power) {
            value = value shl 1
            if ((value and 0x100) != 0) value = value xor 0x11D
        }
        return value
    }

    private fun gfMul(a: Int, b: Int): Int {
        var result = 0
        var x = a
        var y = b
        repeat(8) {
            if ((y and 1) != 0) result = result xor x
            val high = (x and 0x80) != 0
            x = (x shl 1) and 0xFF
            if (high) x = x xor 0x1D
            y = y shr 1
        }
        return result
    }

    private fun evaluateGfPoly(poly: ByteArray, x: Int): Int {
        var acc = 0
        for (coeff in poly) {
            acc = gfMul(acc, x) xor (coeff.toInt() and 0xFF)
        }
        return acc
    }
}
