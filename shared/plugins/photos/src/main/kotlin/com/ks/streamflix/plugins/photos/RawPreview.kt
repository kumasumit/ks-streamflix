package com.ks.streamflix.plugins.photos

import java.io.RandomAccessFile
import java.nio.file.Path

/**
 * The preview a camera puts inside its RAW file (specs/plan-songs-photos.md, SP8): the largest
 * ordinary JPEG in it. Found by looking for JPEG pictures, so it serves every RAW format alike; the
 * lossless JPEG some formats keep the sensor data in is not a picture to show and is passed over.
 */
internal object RawPreview {
    data class Found(val offset: Long, val length: Long, val width: Int, val height: Int)

    fun find(file: Path): Found? = runCatching {
        RandomAccessFile(file.toFile(), "r").use { f ->
            val bytes = FileBytes(f)
            var best: Found? = null
            var at = 0L
            while (at + 4 < bytes.length) {
                if (bytes[at] != 0xFF || bytes[at + 1] != 0xD8 || bytes[at + 2] != 0xFF) {
                    at++
                    continue
                }
                val found = jpeg(bytes, at)
                if (found == null) {
                    at += 2
                    continue
                }
                if (best == null || found.width.toLong() * found.height > best.width.toLong() * best.height) best = found
                at += found.length
            }
            best
        }
    }.getOrNull()

    /** The whole, ordinary (baseline or progressive) JPEG at [start], or null. */
    private fun jpeg(b: FileBytes, start: Long): Found? {
        var at = start + 2
        var width = 0
        var height = 0
        var scanned = false
        while (at - start < MAX_LENGTH) {
            if (b[at] != 0xFF) return null
            val marker = b[at + 1]
            when {
                marker == 0xFF -> { at++; continue } // fill bytes
                marker == 0xD9 -> return if (scanned && width > 0 && height > 0) Found(start, at + 2 - start, width, height) else null
                marker == 0x01 || marker in 0xD0..0xD7 -> { at += 2; continue }
                marker < 0xC0 || marker == 0xD8 -> return null
            }
            val length = b.number(at + 2, 2)
            if (length < 2) return null
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                if (marker > 0xC2) return null // lossless and other kinds that are not shown
                height = b.number(at + 5, 2).toInt()
                width = b.number(at + 7, 2).toInt()
            }
            at += 2 + length
            if (marker == 0xDA) {
                if (width == 0) return null
                scanned = true
                // The compressed data runs to the next real marker.
                while (true) {
                    val byte = b[at]
                    if (byte < 0 || at - start >= MAX_LENGTH) return null
                    if (byte == 0xFF) {
                        val next = b[at + 1]
                        if (next != 0 && next != 0xFF && next !in 0xD0..0xD7) break
                    }
                    at++
                }
            }
        }
        return null
    }

    private const val MAX_LENGTH = 64L shl 20
}
