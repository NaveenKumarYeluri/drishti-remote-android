package dev.drishti.core.net

import java.nio.charset.StandardCharsets

/** Rendered QR code module grid (true = dark module, false = light module). */
class QrCodeMatrix internal constructor(
    val version: Int,
    val size: Int,
    val mask: Int,
    private val modules: BooleanArray,
) {
    operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

/**
 * Dependency-free ISO/IEC 18004 QR Code encoder (byte mode, error correction level M,
 * versions 1–10, up to 213 UTF-8 bytes) used to render pairing QR codes on desktop and mobile.
 */
object QrCodeEncoder {
    private data class VersionSpec(
        val version: Int,
        val ecPerBlock: Int,
        val group1Blocks: Int,
        val group1Data: Int,
        val group2Blocks: Int,
        val group2Data: Int,
        val alignmentCenters: IntArray,
    ) {
        val totalDataCodewords: Int get() = group1Blocks * group1Data + group2Blocks * group2Data
        val size: Int get() = version * 4 + 17
        val lengthBits: Int get() = if (version <= 9) 8 else 16
        val maxByteLength: Int get() = (totalDataCodewords * 8 - 4 - lengthBits) / 8
    }

    // ISO/IEC 18004 Table 9 & Annex E — Error Correction Level M (15% recovery), versions 1–10.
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

    private val gfExp = IntArray(512)
    private val gfLog = IntArray(256)

    init {
        var value = 1
        for (i in 0 until 255) {
            gfExp[i] = value
            gfLog[value] = i
            value = value shl 1
            if ((value and 0x100) != 0) {
                value = value xor 0x11D
            }
        }
        for (i in 255 until 512) {
            gfExp[i] = gfExp[i - 255]
        }
    }

    fun encode(text: String): QrCodeMatrix = encode(text.toByteArray(StandardCharsets.UTF_8))

    fun encode(payload: ByteArray): QrCodeMatrix {
        val spec = specs.firstOrNull { payload.size <= it.maxByteLength }
            ?: throw IllegalArgumentException(
                "QR payload of ${payload.size} bytes exceeds the maximum supported size (213 bytes).",
            )

        val dataCodewords = buildDataCodewords(payload, spec)
        val interleaved = interleaveWithEcc(dataCodewords, spec)

        val size = spec.size
        val baseModules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)
        drawFunctionPatterns(spec, baseModules, isFunction)
        drawCodewords(interleaved, size, baseModules, isFunction)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestModules: BooleanArray? = null

        for (mask in 0 until 8) {
            val candidate = baseModules.clone()
            applyMask(mask, size, candidate, isFunction)
            drawFormatBits(mask, size, candidate)
            val penalty = computePenalty(size, candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestModules = candidate
            }
        }

        return QrCodeMatrix(spec.version, size, bestMask, bestModules!!)
    }

    private fun buildDataCodewords(payload: ByteArray, spec: VersionSpec): ByteArray {
        val bitCount = spec.totalDataCodewords * 8
        val bits = BooleanArray(bitCount)
        var pos = 0

        fun appendBits(value: Int, length: Int) {
            for (i in length - 1 downTo 0) {
                bits[pos++] = ((value shr i) and 1) != 0
            }
        }

        // Byte mode indicator = 0100.
        appendBits(0b0100, 4)
        appendBits(payload.size, spec.lengthBits)
        for (b in payload) {
            appendBits(b.toInt() and 0xFF, 8)
        }

        // Up to 4 terminator zero bits.
        pos += minOf(4, bitCount - pos)

        // Pad to byte boundary.
        while (pos % 8 != 0) {
            pos++
        }

        val codewords = ByteArray(spec.totalDataCodewords)
        var byteIndex = 0
        var i = 0
        while (i < pos) {
            var value = 0
            for (j in 0 until 8) {
                value = (value shl 1) or (if (bits[i + j]) 1 else 0)
            }
            codewords[byteIndex++] = value.toByte()
            i += 8
        }

        // Alternating pad codewords 0xEC, 0x11.
        var padToggle = false
        while (byteIndex < codewords.size) {
            codewords[byteIndex++] = if (padToggle) 0x11.toByte() else 0xEC.toByte()
            padToggle = !padToggle
        }

        return codewords
    }

    private fun interleaveWithEcc(dataCodewords: ByteArray, spec: VersionSpec): ByteArray {
        val totalBlocks = spec.group1Blocks + spec.group2Blocks
        val dataBlocks = Array(totalBlocks) { ByteArray(0) }
        val ecBlocks = Array(totalBlocks) { ByteArray(0) }
        val generator = buildReedSolomonGenerator(spec.ecPerBlock)

        var offset = 0
        var maxDataLen = 0
        for (i in 0 until totalBlocks) {
            val dataLen = if (i < spec.group1Blocks) spec.group1Data else spec.group2Data
            val block = dataCodewords.copyOfRange(offset, offset + dataLen)
            offset += dataLen
            dataBlocks[i] = block
            ecBlocks[i] = computeReedSolomonRemainder(block, generator)
            if (dataLen > maxDataLen) {
                maxDataLen = dataLen
            }
        }

        val output = ByteArray(dataCodewords.size + totalBlocks * spec.ecPerBlock)
        var outIndex = 0
        for (i in 0 until maxDataLen) {
            for (b in 0 until totalBlocks) {
                if (i < dataBlocks[b].size) {
                    output[outIndex++] = dataBlocks[b][i]
                }
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (b in 0 until totalBlocks) {
                output[outIndex++] = ecBlocks[b][i]
            }
        }
        return output
    }

    private fun buildReedSolomonGenerator(degree: Int): IntArray {
        val poly = IntArray(degree)
        poly[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                poly[j] = gfMultiply(poly[j], root)
                if (j + 1 < degree) {
                    poly[j] = poly[j] xor poly[j + 1]
                }
            }
            root = gfMultiply(root, 2)
        }
        return poly
    }

    private fun computeReedSolomonRemainder(data: ByteArray, generator: IntArray): ByteArray {
        val result = IntArray(generator.size)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor result[0]
            System.arraycopy(result, 1, result, 0, result.size - 1)
            result[result.lastIndex] = 0
            for (i in generator.indices) {
                result[i] = result[i] xor gfMultiply(generator[i], factor)
            }
        }
        return ByteArray(result.size) { result[it].toByte() }
    }

    private fun gfMultiply(x: Int, y: Int): Int =
        if (x == 0 || y == 0) 0 else gfExp[gfLog[x] + gfLog[y]]

    private fun drawFunctionPatterns(spec: VersionSpec, modules: BooleanArray, isFunction: BooleanArray) {
        val size = spec.size

        fun setFunc(x: Int, y: Int, dark: Boolean) {
            val idx = y * size + x
            modules[idx] = dark
            isFunction[idx] = true
        }

        // Timing patterns.
        for (i in 0 until size) {
            setFunc(6, i, i % 2 == 0)
            setFunc(i, 6, i % 2 == 0)
        }

        // Finder patterns + separators.
        fun drawFinder(originX: Int, originY: Int) {
            for (dy in -1..7) {
                for (dx in -1..7) {
                    val x = originX + dx
                    val y = originY + dy
                    if (x !in 0 until size || y !in 0 until size) continue
                    val dark = dx in 0..6 && dy in 0..6 &&
                        (dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4))
                    setFunc(x, y, dark)
                }
            }
        }

        drawFinder(0, 0)
        drawFinder(size - 7, 0)
        drawFinder(0, size - 7)

        // Alignment patterns.
        val centers = spec.alignmentCenters
        val count = centers.size
        for (i in 0 until count) {
            for (j in 0 until count) {
                if ((i == 0 && j == 0) || (i == 0 && j == count - 1) || (i == count - 1 && j == 0)) {
                    continue
                }
                val cx = centers[i]
                val cy = centers[j]
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                        setFunc(cx + dx, cy + dy, dist != 1)
                    }
                }
            }
        }

        // Reserve format information areas (filled per mask later).
        for (i in 0..5) setFunc(8, i, false)
        setFunc(8, 7, false)
        setFunc(8, 8, false)
        setFunc(7, 8, false)
        for (i in 9 until 15) setFunc(14 - i, 8, false)
        for (i in 0 until 8) setFunc(size - 1 - i, 8, false)
        for (i in 8 until 15) setFunc(8, size - 15 + i, false)
        setFunc(8, size - 8, true) // Dark module.

        // Version information for versions 7+.
        if (spec.version >= 7) {
            var rem = spec.version
            repeat(12) {
                rem = (rem shl 1) xor ((rem shr 11) * 0x1F25)
            }
            val bits = (spec.version shl 12) or rem
            for (i in 0 until 18) {
                val dark = ((bits shr i) and 1) != 0
                val a = size - 11 + i % 3
                val b = i / 3
                setFunc(a, b, dark)
                setFunc(b, a, dark)
            }
        }
    }

    private fun drawCodewords(data: ByteArray, size: Int, modules: BooleanArray, isFunction: BooleanArray) {
        var bitIndex = 0
        val totalBits = data.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) {
                right = 5
            }
            for (vert in 0 until size) {
                for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    val idx = y * size + x
                    if (!isFunction[idx] && bitIndex < totalBits) {
                        modules[idx] = (((data[bitIndex shr 3].toInt() and 0xFF) shr (7 - (bitIndex and 7))) and 1) != 0
                        bitIndex++
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(mask: Int, size: Int, modules: BooleanArray, isFunction: BooleanArray) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                if (isFunction[idx]) continue
                val invert = when (mask) {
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
                if (invert) {
                    modules[idx] = !modules[idx]
                }
            }
        }
    }

    private fun drawFormatBits(mask: Int, size: Int, modules: BooleanArray) {
        // ECC Level M format indicator bits = 00.
        val data = (0b00 shl 3) or mask
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor ((rem shr 9) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        // First copy (around top-left finder).
        for (i in 0..5) modules[i * size + 8] = getBit(bits, i)
        modules[7 * size + 8] = getBit(bits, 6)
        modules[8 * size + 8] = getBit(bits, 7)
        modules[8 * size + 7] = getBit(bits, 8)
        for (i in 9 until 15) modules[8 * size + (14 - i)] = getBit(bits, i)

        // Second copy (top-right and bottom-left).
        for (i in 0 until 8) modules[8 * size + (size - 1 - i)] = getBit(bits, i)
        for (i in 8 until 15) modules[(size - 15 + i) * size + 8] = getBit(bits, i)
        modules[(size - 8) * size + 8] = true
    }

    private fun getBit(value: Int, bitIndex: Int): Boolean = ((value shr bitIndex) and 1) != 0

    private fun computePenalty(size: Int, modules: BooleanArray): Int {
        var penalty = 0

        // Rule 1 & 3: rows.
        for (y in 0 until size) {
            var runColor = modules[y * size]
            var runLen = 1
            val history = IntArray(7)
            for (x in 1 until size) {
                val dark = modules[y * size + x]
                if (dark == runColor) {
                    runLen++
                    if (runLen == 5) penalty += 3 else if (runLen > 5) penalty++
                } else {
                    pushRun(history, runLen)
                    if (!runColor) penalty += checkFinderRatio(history)
                    runColor = dark
                    runLen = 1
                }
            }
            pushRun(history, runLen)
            if (!runColor) penalty += checkFinderRatio(history)
        }

        // Rule 1 & 3: columns.
        for (x in 0 until size) {
            var runColor = modules[x]
            var runLen = 1
            val history = IntArray(7)
            for (y in 1 until size) {
                val dark = modules[y * size + x]
                if (dark == runColor) {
                    runLen++
                    if (runLen == 5) penalty += 3 else if (runLen > 5) penalty++
                } else {
                    pushRun(history, runLen)
                    if (!runColor) penalty += checkFinderRatio(history)
                    runColor = dark
                    runLen = 1
                }
            }
            pushRun(history, runLen)
            if (!runColor) penalty += checkFinderRatio(history)
        }

        // Rule 2: 2x2 solid blocks.
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = modules[y * size + x]
                if (c == modules[y * size + x + 1] &&
                    c == modules[(y + 1) * size + x] &&
                    c == modules[(y + 1) * size + x + 1]
                ) {
                    penalty += 3
                }
            }
        }

        // Rule 4: balance of dark modules.
        var darkCount = 0
        for (module in modules) {
            if (module) darkCount++
        }
        val total = modules.size
        val k = kotlin.math.abs(darkCount * 20 - total * 10) / total
        penalty += k * 10
        return penalty
    }

    private fun pushRun(history: IntArray, runLength: Int) {
        for (i in history.lastIndex downTo 1) {
            history[i] = history[i - 1]
        }
        history[0] = runLength
    }

    private fun checkFinderRatio(h: IntArray): Int {
        val n = h[1]
        if (n <= 0 || h[2] != n || h[3] != n * 3 || h[4] != n || h[5] != n) return 0
        var count = 0
        if (h[0] >= 4 * n && h[6] >= n) count++
        if (h[6] >= 4 * n && h[0] >= n) count++
        return count * 40
    }
}
