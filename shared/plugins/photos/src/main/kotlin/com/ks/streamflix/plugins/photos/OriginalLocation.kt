package com.ks.streamflix.plugins.photos

import java.io.RandomAccessFile
import java.nio.file.Path

/**
 * Whether a picture's own file says where it was taken, anywhere in it: the picture's EXIF, that of
 * a preview or second picture inside it, a Canon CR3's location block, a video inside it, or XMP
 * text. While the owner keeps locations hidden, such a file is never sent as it is
 * (specs/plan-songs-photos.md, SP6 and SP6a): a JPEG is sent without it, the rest are refused. A
 * file that cannot be read counts as saying so.
 */
internal object OriginalLocation {
    /** What may be sent of a file while locations are hidden. */
    sealed interface Hidden {
        /** The file records no location. */
        data object AsItIs : Hidden
        /** A JPEG, with its location cleared. */
        class Cleaned(val bytes: ByteArray) : Hidden
        data object Refused : Hidden
    }

    fun hidden(file: Path): Hidden = runCatching {
        val jpeg = RandomAccessFile(file.toFile(), "r").use { f ->
            val b = FileBytes(f)
            if (b[0] != 0xFF || b[1] != 0xD8 || b[2] != 0xFF) null
            else if (b.length > MAX_JPEG) return Hidden.Refused
            else ByteArray(b.length.toInt()).also { f.seek(0); f.readFully(it) }
        } ?: return if (saidBy(file)) Hidden.Refused else Hidden.AsItIs
        val changed = JpegLocation.remove(jpeg)
        // What the cleaning does not reach (a video's location, say) keeps the file here.
        when {
            saidBy(FileBytes(jpeg)) -> Hidden.Refused
            changed -> Hidden.Cleaned(jpeg)
            else -> Hidden.AsItIs
        }
    }.getOrDefault(Hidden.Refused)

    fun saidBy(file: Path): Boolean = runCatching {
        if (PhotoFacts.read(file, withLocation = true).location != null) return true
        RandomAccessFile(file.toFile(), "r").use { saidBy(FileBytes(it)) }
    }.getOrDefault(true)

    private fun saidBy(b: FileBytes): Boolean {
        if (tiffHasGps(b, 0)) return true
        var video = false
        var videoPlace = false
        var at = 0L
        while (at < b.length) {
            when (b[at]) {
                'E'.code -> if (b.matches(at, "Exif") && tiffHasGps(b, at + 6)) return true
                'C'.code -> if (b.matches(at, "CMT4") && hasCoordinates(b, at + 4, null)) return true
                'G'.code -> if (b.matches(at, "GPSLatitude")) return true
                'I'.code, 'p'.code -> {
                    if (XMP_PLACES.any { b.matches(at, it) }) return true
                    if (b.matches(at, "ISO6709")) videoPlace = true
                }
                'f'.code -> if (b.matches(at, "ftyp")) video = true
                0xA9, 'l'.code, 'c'.code, 'g'.code -> if (VIDEO_PLACES.any { b.matches(at, it) }) videoPlace = true
            }
            at++
        }
        // These short names mean something only where there is a video (or a HEIC's boxes).
        return video && videoPlace
    }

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

    /** A larger JPEG is not taken into memory to be cleaned. */
    private const val MAX_JPEG = 256L shl 20

    private val XMP_PLACES = listOf(
        "photoshop:City", "photoshop:State", "photoshop:Country", "Iptc4xmpCore:Location", "Iptc4xmpCore:CountryCode",
        "Iptc4xmpExt:Location",
    )

    /** Where videos keep a location: QuickTime and 3GPP boxes and keys, and location tracks. */
    private val VIDEO_PLACES = listOf("\u00a9xyz", "loci", "camm", "gpmd")
}
