package com.ks.streamflix.plugins.qrpairing

import kotlin.math.abs

/**
 * A QR code (ISO/IEC 18004), as small as the pairing link needs: byte mode, error correction level M,
 * versions 1 to 15 (up to 412 bytes). [dark] is indexed `[row][column]`, without the quiet zone.
 */
class QrCode private constructor(val version: Int, val mask: Int, private val dark: Array<BooleanArray>) {
    val size: Int get() = dark.size

    operator fun get(row: Int, column: Int): Boolean = dark[row][column]

    /** The code as black on white with the 4-module quiet zone, [pixels] wide, for a page. */
    fun svg(pixels: Int, label: String): String {
        val path = StringBuilder()
        for (y in 0 until size) for (x in 0 until size) if (dark[y][x]) path.append("M${x + QUIET} ${y + QUIET}h1v1h-1z")
        val box = size + 2 * QUIET
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $box $box\" width=\"$pixels\" height=\"$pixels\" shape-rendering=\"crispEdges\" role=\"img\" aria-label=\"$label\">" +
            "<rect width=\"$box\" height=\"$box\" fill=\"#fff\"/><path fill=\"#000\" d=\"$path\"/></svg>"
    }

    companion object {
        const val MAX_VERSION = 15
        private const val QUIET = 4

        // Level M, by version (index 0 unused): error correction codewords per block, and blocks.
        private val ECC_PER_BLOCK = intArrayOf(0, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24)
        private val BLOCKS = intArrayOf(0, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10)

        /** Codewords of all kinds a version holds. */
        private fun rawCodewords(version: Int): Int {
            var bits = (16 * version + 128) * version + 64
            if (version >= 2) {
                val aligns = version / 7 + 2
                bits -= (25 * aligns - 10) * aligns - 55
                if (version >= 7) bits -= 36
            }
            return bits / 8
        }

        private fun dataCodewords(version: Int) = rawCodewords(version) - ECC_PER_BLOCK[version] * BLOCKS[version]

        /** The bytes of text a version holds. */
        fun capacity(version: Int): Int = (dataCodewords(version) * 8 - 4 - countBits(version)) / 8

        private fun countBits(version: Int) = if (version < 10) 8 else 16

        /** The smallest code holding [data]; [mask] 0 to 7 forces that mask (tests), else the best one. */
        fun encode(data: ByteArray, mask: Int? = null): QrCode {
            val version = (1..MAX_VERSION).firstOrNull { data.size <= capacity(it) }
                ?: throw IllegalArgumentException("${data.size} bytes do not fit a version $MAX_VERSION code")
            val codewords = interleave(version, dataBytes(version, data))
            val matrix = Matrix(version)
            matrix.place(codewords)
            val chosen = mask ?: (0..7).minBy { matrix.penalty(it) }
            require(chosen in 0..7)
            matrix.apply(chosen)
            return QrCode(version, chosen, matrix.dark)
        }

        /** Mode, length, the bytes, terminator and padding, filling the version's data codewords. */
        private fun dataBytes(version: Int, data: ByteArray): ByteArray {
            val out = ByteArray(dataCodewords(version))
            var used = 0
            fun put(value: Int, length: Int) {
                for (i in length - 1 downTo 0) {
                    if ((value ushr i) and 1 != 0) out[used / 8] = (out[used / 8].toInt() or (0x80 ushr (used % 8))).toByte()
                    used++
                }
            }
            put(0b0100, 4)
            put(data.size, countBits(version))
            data.forEach { put(it.toInt() and 0xFF, 8) }
            put(0, minOf(4, out.size * 8 - used))
            used = (used + 7) / 8 * 8
            var pad = 0xEC
            while (used < out.size * 8) {
                put(pad, 8)
                pad = pad xor 0xEC xor 0x11
            }
            return out
        }

        /** Splits into blocks, adds each block's error correction and interleaves them. */
        private fun interleave(version: Int, data: ByteArray): ByteArray {
            val blocks = BLOCKS[version]
            val ecc = ECC_PER_BLOCK[version]
            val short = blocks - rawCodewords(version) % blocks
            val shortData = rawCodewords(version) / blocks - ecc
            var start = 0
            val parts = (0 until blocks).map { i ->
                val length = shortData + if (i < short) 0 else 1
                val part = data.copyOfRange(start, start + length)
                start += length
                part to errorCorrection(part, ecc)
            }
            val out = java.io.ByteArrayOutputStream()
            for (i in 0..shortData) parts.forEach { (d, _) -> if (i < d.size) out.write(d[i].toInt()) }
            for (i in 0 until ecc) parts.forEach { (_, e) -> out.write(e[i].toInt()) }
            return out.toByteArray()
        }

        /** Multiplication in GF(256) modulo x^8 + x^4 + x^3 + x^2 + 1. */
        private fun multiply(a: Int, b: Int): Int {
            var product = 0
            for (i in 7 downTo 0) {
                product = (product shl 1) xor ((product ushr 7) * 0x11D)
                product = product xor (((b ushr i) and 1) * a)
            }
            return product
        }

        /** The Reed-Solomon codewords of [data]: the remainder by the generator of [degree]. */
        fun errorCorrection(data: ByteArray, degree: Int): ByteArray {
            // The generator (x - 2^0)(x - 2^1)…, highest power first, its leading 1 left out.
            val generator = IntArray(degree)
            generator[degree - 1] = 1
            var root = 1
            repeat(degree) {
                for (i in 0 until degree) {
                    generator[i] = multiply(generator[i], root)
                    if (i + 1 < degree) generator[i] = generator[i] xor generator[i + 1]
                }
                root = multiply(root, 2)
            }
            val remainder = IntArray(degree)
            data.forEach { byte ->
                val factor = (byte.toInt() and 0xFF) xor remainder[0]
                remainder.copyInto(remainder, 0, 1)
                remainder[degree - 1] = 0
                for (i in 0 until degree) remainder[i] = remainder[i] xor multiply(generator[i], factor)
            }
            return ByteArray(degree) { remainder[it].toByte() }
        }

        /** The 15 format bits of level M with [mask]: BCH(15,5), masked. */
        fun formatBits(mask: Int): Int {
            val data = mask // Level M's two bits are 00.
            var remainder = data
            repeat(10) { remainder = (remainder shl 1) xor ((remainder ushr 9) * 0x537) }
            return ((data shl 10) or remainder) xor 0x5412
        }

        /** The 18 version bits (versions 7 and up): BCH(18,6). */
        fun versionBits(version: Int): Int {
            var remainder = version
            repeat(12) { remainder = (remainder shl 1) xor ((remainder ushr 11) * 0x1F25) }
            return (version shl 12) or remainder
        }

        private fun masked(mask: Int, x: Int, y: Int): Boolean = when (mask) {
            0 -> (x + y) % 2 == 0
            1 -> y % 2 == 0
            2 -> x % 3 == 0
            3 -> (x + y) % 3 == 0
            4 -> (x / 3 + y / 2) % 2 == 0
            5 -> x * y % 2 + x * y % 3 == 0
            6 -> (x * y % 2 + x * y % 3) % 2 == 0
            else -> ((x + y) % 2 + x * y % 3) % 2 == 0
        }

        private val FINDER_LIKE = listOf("10111010000", "00001011101")
    }

    /** The modules while they are laid out. [fixed] marks the patterns data and masks leave alone. */
    private class Matrix(private val version: Int) {
        private val size = version * 4 + 17
        val dark = Array(size) { BooleanArray(size) }
        private val fixed = Array(size) { BooleanArray(size) }

        init {
            for (i in 0 until size) {
                set(6, i, i % 2 == 0)
                set(i, 6, i % 2 == 0)
            }
            finder(3, 3)
            finder(size - 4, 3)
            finder(3, size - 4)
            val centres = alignmentCentres()
            val last = centres.size - 1
            for (i in centres.indices) for (j in centres.indices) {
                // Three corners have finder patterns instead.
                if ((i == 0 && j == 0) || (i == 0 && j == last) || (i == last && j == 0)) continue
                for (dy in -2..2) for (dx in -2..2) set(centres[i] + dx, centres[j] + dy, maxOf(abs(dx), abs(dy)) != 1)
            }
            format(0) // Reserves the places; the real mask is written later.
            if (version >= 7) {
                val bits = versionBits(version)
                for (i in 0 until 18) {
                    val on = (bits ushr i) and 1 != 0
                    set(size - 11 + i % 3, i / 3, on)
                    set(i / 3, size - 11 + i % 3, on)
                }
            }
        }

        private fun set(x: Int, y: Int, on: Boolean) {
            dark[y][x] = on
            fixed[y][x] = true
        }

        /** A finder pattern with its light separator, centred on ([x], [y]). */
        private fun finder(x: Int, y: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val ring = maxOf(abs(dx), abs(dy))
                if (x + dx in 0 until size && y + dy in 0 until size) set(x + dx, y + dy, ring != 2 && ring != 4)
            }
        }

        private fun alignmentCentres(): List<Int> {
            if (version == 1) return emptyList()
            val count = version / 7 + 2
            val step = (version * 4 + count * 2 + 1) / (count * 2 - 2) * 2
            return listOf(6) + (0 until count - 1).map { size - 7 - it * step }.reversed()
        }

        private fun format(mask: Int) {
            val bits = formatBits(mask)
            fun bit(i: Int) = (bits ushr i) and 1 != 0
            for (i in 0..5) set(8, i, bit(i))
            set(8, 7, bit(6))
            set(8, 8, bit(7))
            set(7, 8, bit(8))
            for (i in 9..14) set(14 - i, 8, bit(i))
            for (i in 0..7) set(size - 1 - i, 8, bit(i))
            for (i in 8..14) set(8, size - 15 + i, bit(i))
            set(8, size - 8, true)
        }

        /** The codewords' bits, in two-module columns from the right, up and down in turn. */
        fun place(codewords: ByteArray) {
            var i = 0
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5 // The vertical timing pattern.
                for (step in 0 until size) {
                    for (j in 0..1) {
                        val x = right - j
                        val y = if (((right + 1) and 2) == 0) size - 1 - step else step
                        if (!fixed[y][x] && i < codewords.size * 8) {
                            dark[y][x] = (codewords[i / 8].toInt() ushr (7 - i % 8)) and 1 != 0
                            i++
                        }
                    }
                }
                right -= 2
            }
            check(i == codewords.size * 8) { "codewords left over" }
        }

        /** Flips the data modules of [mask] (twice undoes it) and writes its format bits. */
        fun apply(mask: Int) {
            flip(mask)
            format(mask)
        }

        private fun flip(mask: Int) {
            for (y in 0 until size) for (x in 0 until size) if (!fixed[y][x] && masked(mask, x, y)) dark[y][x] = !dark[y][x]
        }

        /** The standard's four penalty scores for [mask]; the matrix is left as it was. */
        fun penalty(mask: Int): Int {
            apply(mask)
            var score = 0
            val lines = (0 until size).map { y -> String(CharArray(size) { x -> if (dark[y][x]) '1' else '0' }) } +
                (0 until size).map { x -> String(CharArray(size) { y -> if (dark[y][x]) '1' else '0' }) }
            for (line in lines) {
                var run = 1
                for (i in 1..line.length) {
                    if (i < line.length && line[i] == line[i - 1]) run++
                    else {
                        if (run >= 5) score += run - 2
                        run = 1
                    }
                }
                // Patterns that look like a finder, the quiet zone counting as light.
                val padded = "0000${line}0000"
                for (i in 0..padded.length - 11) if (FINDER_LIKE.any { padded.startsWith(it, i) }) score += 40
            }
            for (y in 0 until size - 1) for (x in 0 until size - 1) {
                val c = dark[y][x]
                if (dark[y][x + 1] == c && dark[y + 1][x] == c && dark[y + 1][x + 1] == c) score += 3
            }
            val on = dark.sumOf { row -> row.count { it } }
            score += abs(on * 20 - size * size * 10) / (size * size) * 10
            flip(mask)
            return score
        }
    }
}
