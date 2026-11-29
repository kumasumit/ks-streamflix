package com.ks.streamflix.plugins.photos

import java.io.RandomAccessFile
import java.nio.file.Path

/**
 * Whether a picture's own file says where it was taken, anywhere in it: the picture's EXIF, that of
 * a preview or second picture inside it, a Canon CR3's location block, or XMP text. While the owner
 * keeps locations hidden, such a file is never sent (specs/plan-songs-photos.md, SP6). A file that
 * cannot be read counts as saying so.
 */
internal object OriginalLocation {
    fun saidBy(file: Path): Boolean = runCatching {
        if (PhotoFacts.read(file, withLocation = true).location != null) return true
        RandomAccessFile(file.toFile(), "r").use { f ->
            val b = FileBytes(f)
            if (tiffHasGps(b, 0)) return true
            var at = 0L
            while (at < b.length) {
                when (b[at]) {
                    'E'.code -> if (b.matches(at, "Exif\u0000\u0000") && tiffHasGps(b, at + 6)) return true
                    'C'.code -> if (b.matches(at, "CMT4") && hasCoordinates(b, at + 4, null)) return true
                    'G'.code -> if (b.matches(at, "GPSLatitude")) return true
                }
                at++
            }
            false
        }
    }.getOrDefault(true)

    /** Whether the TIFF block at [start] points to a location directory with coordinates in it. */
    private fun tiffHasGps(b: FileBytes, start: Long): Boolean {
        val little = little(b, start) ?: return false
        val first = start + b.number(start + 4, 4, little)
        val gps = entries(b, first, little).firstOrNull { b.number(it, 2, little) == 0x8825L } ?: return false
        return hasCoordinates(b, start, start + b.number(gps + 8, 4, little))
    }

    /** Whether the location directory at [directory] (else the first of the block) names a latitude or longitude. */
    private fun hasCoordinates(b: FileBytes, start: Long, directory: Long?): Boolean {
        val little = little(b, start) ?: return false
        val at = directory ?: (start + b.number(start + 4, 4, little))
        return entries(b, at, little).any { b.number(it, 2, little).let { tag -> tag == 2L || tag == 4L } }
    }

    private fun little(b: FileBytes, start: Long): Boolean? = when {
        b.matches(start, "II") -> true
        b.matches(start, "MM") -> false
        else -> null
    }

    private fun entries(b: FileBytes, directory: Long, little: Boolean): List<Long> {
        val count = b.number(directory, 2, little)
        return if (count !in 1..1000) emptyList() else (0 until count).map { directory + 2 + it * 12 }
    }
}
