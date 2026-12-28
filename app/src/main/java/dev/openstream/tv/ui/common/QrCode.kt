package dev.openstream.tv.ui.common

import android.graphics.Bitmap
import android.graphics.Color
import java.nio.charset.StandardCharsets

/**
 * Minimal pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, Error Correction Level M,
 * Versions 1..6, supporting UTF-8 payloads up to 106 bytes) with zero external dependencies.
 */
object QrCode {

    data class Matrix(val size: Int, val modules: BooleanArray) {
        fun get(x: Int, y: Int): Boolean = modules[y * size + x]
    }

    private data class VersionSpec(
        val version: Int,
        val totalDataCodewords: Int,
        val ecPerBlock: Int,
        val blocks: Int,
        val alignCenters: IntArray
    ) {
        val size: Int get() = 17 + 4 * version
        val maxBytePayload: Int get() = totalDataCodewords - 2
        val dataPerBlock: Int get() = totalDataCodewords / blocks
    }

    // ISO/IEC 18004 Table 9 (EC level M, versions 1..6; all groups have equal block size).
    private val VERSIONS = arrayOf(
        VersionSpec(1, 16, 10, 1, intArrayOf()),
        VersionSpec(2, 28, 16, 1, intArrayOf(6, 18)),
        VersionSpec(3, 44, 26, 1, intArrayOf(6, 22)),
        VersionSpec(4, 64, 18, 2, intArrayOf(6, 26)),
        VersionSpec(5, 86, 24, 2, intArrayOf(6, 30)),
        VersionSpec(6, 108, 16, 4, intArrayOf(6, 34))
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) GF_EXP[i] = GF_EXP[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else GF_EXP[GF_LOG[a] + GF_LOG[b]]

    private fun rsGenerator(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val root = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], root)
            }
            poly = next
        }
        return poly
    }

    private fun rsCompute(data: ByteArray, ecLen: Int): ByteArray {
        val gen = rsGenerator(ecLen)
        val ecc = IntArray(ecLen)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor ecc[0]
            System.arraycopy(ecc, 1, ecc, 0, ecLen - 1)
            ecc[ecLen - 1] = 0
            if (factor != 0) {
                for (j in 0 until ecLen) {
                    ecc[j] = ecc[j] xor gfMul(gen[j + 1], factor)
                }
            }
        }
        return ByteArray(ecLen) { ecc[it].toByte() }
    }

    fun encode(text: String): Matrix {
        val payload = text.toByteArray(StandardCharsets.UTF_8)
        val spec = VERSIONS.firstOrNull { payload.size <= it.maxBytePayload }
            ?: throw IllegalArgumentException("QR payload too long (${payload.size} bytes, max 106)")

        val dataCodewords = buildDataCodewords(payload, spec)
        val finalStream = interleaveWithEcc(dataCodewords, spec)

        val size = spec.size
        val baseModules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)

        fun setFn(x: Int, y: Int, dark: Boolean) {
            baseModules[y * size + x] = dark
            isFunction[y * size + x] = true
        }

        // Finder patterns + separators (top-left, top-right, bottom-left)
        drawFinder(::setFn, 0, 0, size)
        drawFinder(::setFn, size - 7, 0, size)
        drawFinder(::setFn, 0, size - 7, size)

        // Alignment patterns (skip corners overlapping finder patterns)
        val centers = spec.alignCenters
        for (cy in centers) {
            for (cx in centers) {
                val overlapsFinder =
                    (cx < 9 && cy < 9) ||
                        (cx > size - 10 && cy < 9) ||
                        (cx < 9 && cy > size - 10)
                if (overlapsFinder) continue
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                        setFn(cx + dx, cy + dy, dist != 1)
                    }
                }
            }
        }

        // Timing patterns
        for (i in 8 until size - 8) {
            val dark = (i % 2 == 0)
            if (!isFunction[6 * size + i]) setFn(i, 6, dark)
            if (!isFunction[i * size + 6]) setFn(6, i, dark)
        }

        // Dark module
        setFn(8, 4 * spec.version + 9, true)

        // Reserve format info areas so data zigzag skips them.
        for (i in 0..8) {
            if (i != 6) {
                isFunction[8 * size + i] = true
                isFunction[i * size + 8] = true
            }
        }
        for (i in 0..7) {
            isFunction[8 * size + (size - 1 - i)] = true
            if (i < 7) isFunction[(size - 1 - i) * size + 8] = true
        }

        // Place data bits in upward/downward 2-column zig-zag starting at bottom-right.
        var bitIndex = 0
        val totalBits = finalStream.size * 8
        var upward = true
        var rightCol = size - 1
        while (rightCol > 0) {
            if (rightCol == 6) rightCol-- // Skip vertical timing column.
            for (step in 0 until size) {
                val y = if (upward) size - 1 - step else step
                for (offset in 0..1) {
                    val x = rightCol - offset
                    if (isFunction[y * size + x]) continue
                    val dark = if (bitIndex < totalBits) {
                        val byteVal = finalStream[bitIndex ushr 3].toInt() and 0xFF
                        ((byteVal ushr (7 - (bitIndex and 7))) and 1) != 0
                    } else false
                    baseModules[y * size + x] = dark
                    bitIndex++
                }
            }
            upward = !upward
            rightCol -= 2
        }

        // Evaluate all 8 masks and choose the one with the lowest ISO penalty score.
        var bestScore = Int.MAX_VALUE
        var bestModules = baseModules
        for (mask in 0 until 8) {
            val candidate = baseModules.copyOf()
            for (y in 0 until size) {
                for (x in 0 until size) {
                    if (isFunction[y * size + x]) continue
                    if (maskCondition(mask, x, y)) {
                        candidate[y * size + x] = !candidate[y * size + x]
                    }
                }
            }
            writeFormatBits(candidate, size, mask)
            val score = penaltyScore(candidate, size)
            if (score < bestScore) {
                bestScore = score
                bestModules = candidate
            }
        }
        return Matrix(size, bestModules)
    }

    private fun buildDataCodewords(payload: ByteArray, spec: VersionSpec): ByteArray {
        val capacityBits = spec.totalDataCodewords * 8
        val bits = BooleanArray(capacityBits)
        var pos = 0
        fun put(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                if (pos < capacityBits) {
                    bits[pos++] = ((value ushr i) and 1) != 0
                }
            }
        }
        put(0b0100, 4) // Byte mode indicator
        put(payload.size, 8) // 8-bit char count for versions 1..9
        for (b in payload) put(b.toInt() and 0xFF, 8)
        put(0, minOf(4, capacityBits - pos)) // Terminator
        while (pos % 8 != 0) put(0, 1) // Pad to byte boundary

        val out = ByteArray(spec.totalDataCodewords)
        val dataBytes = pos / 8
        for (i in 0 until dataBytes) {
            var v = 0
            for (bit in 0 until 8) {
                v = (v shl 1) or if (bits[i * 8 + bit]) 1 else 0
            }
            out[i] = v.toByte()
        }
        var padToggle = true
        for (i in dataBytes until spec.totalDataCodewords) {
            out[i] = (if (padToggle) 0xEC else 0x11).toByte()
            padToggle = !padToggle
        }
        return out
    }

    private fun interleaveWithEcc(data: ByteArray, spec: VersionSpec): ByteArray {
        val dpb = spec.dataPerBlock
        val ecLen = spec.ecPerBlock
        val blocks = spec.blocks
        val dataBlocks = Array(blocks) { i -> data.copyOfRange(i * dpb, (i + 1) * dpb) }
        val ecBlocks = Array(blocks) { i -> rsCompute(dataBlocks[i], ecLen) }
        val out = ByteArray(spec.totalDataCodewords + blocks * ecLen)
        var idx = 0
        for (col in 0 until dpb) {
            for (b in 0 until blocks) out[idx++] = dataBlocks[b][col]
        }
        for (col in 0 until ecLen) {
            for (b in 0 until blocks) out[idx++] = ecBlocks[b][col]
        }
        return out
    }

    private fun drawFinder(setFn: (Int, Int, Boolean) -> Unit, ox: Int, oy: Int, size: Int) {
        for (dy in -1..7) {
            for (dx in -1..7) {
                val x = ox + dx
                val y = oy + dy
                if (x < 0 || y < 0 || x >= size || y >= size) continue
                val dark = dx in 0..6 && dy in 0..6 && (
                    dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4)
                    )
                setFn(x, y, dark)
            }
        }
    }

    private fun maskCondition(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> ((y / 2) + (x / 3)) % 2 == 0
        5 -> ((x * y) % 2) + ((x * y) % 3) == 0
        6 -> (((x * y) % 2) + ((x * y) % 3)) % 2 == 0
        7 -> (((x + y) % 2) + ((x * y) % 3)) % 2 == 0
        else -> false
    }

    private fun formatBits(mask: Int): Int {
        // EC Level M indicator is 00.
        val data = mask and 0x7
        var rem = data shl 10
        for (i in 14 downTo 10) {
            if ((rem ushr i) and 1 != 0) {
                rem = rem xor (0x537 shl (i - 10))
            }
        }
        return ((data shl 10) or rem) xor 0x5412
    }

    private fun writeFormatBits(modules: BooleanArray, size: Int, mask: Int) {
        val bits = formatBits(mask)
        fun bit(i: Int): Boolean = ((bits ushr i) and 1) != 0

        // Copy 1: around top-left finder
        for (i in 0..5) modules[8 * size + i] = bit(14 - i)
        modules[8 * size + 7] = bit(8)
        modules[8 * size + 8] = bit(7)
        modules[7 * size + 8] = bit(6)
        for (i in 9..14) modules[(14 - i) * size + 8] = bit(14 - i)

        // Copy 2: bottom-left vertical & top-right horizontal
        for (i in 0..6) modules[(size - 1 - i) * size + 8] = bit(14 - i)
        for (i in 7..14) modules[8 * size + (size - 15 + i)] = bit(14 - i)
    }

    private fun penaltyScore(m: BooleanArray, size: Int): Int {
        var score = 0
        // Rule 1: runs of 5+ identical modules in rows and columns
        for (r in 0 until size) {
            var run = 1
            var prev = m[r * size]
            for (c in 1 until size) {
                val cur = m[r * size + c]
                if (cur == prev) run++ else {
                    if (run >= 5) score += 3 + (run - 5)
                    prev = cur; run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        for (c in 0 until size) {
            var run = 1
            var prev = m[c]
            for (r in 1 until size) {
                val cur = m[r * size + c]
                if (cur == prev) run++ else {
                    if (run >= 5) score += 3 + (run - 5)
                    prev = cur; run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        // Rule 2: 2x2 blocks
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val v = m[r * size + c]
                if (v == m[r * size + c + 1] && v == m[(r + 1) * size + c] && v == m[(r + 1) * size + c + 1]) {
                    score += 3
                }
            }
        }
        // Rule 4: dark ratio balance
        var darkCount = 0
        for (b in m) if (b) darkCount++
        val pct = (darkCount * 100) / m.size
        score += (kotlin.math.abs(pct - 50) / 5) * 10
        return score
    }

    fun toBitmap(text: String, modulePx: Int = 10, quietZone: Int = 4): Bitmap {
        val matrix = encode(text)
        val dim = (matrix.size + quietZone * 2) * modulePx
        val pixels = IntArray(dim * dim) { Color.WHITE }
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (!matrix.get(x, y)) continue
                val startX = (x + quietZone) * modulePx
                val startY = (y + quietZone) * modulePx
                for (py in 0 until modulePx) {
                    val rowOffset = (startY + py) * dim + startX
                    for (px in 0 until modulePx) {
                        pixels[rowOffset + px] = Color.BLACK
                    }
                }
            }
        }
        return Bitmap.createBitmap(pixels, dim, dim, Bitmap.Config.ARGB_8888)
    }
}
