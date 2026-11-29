package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.PhotoLocation
import com.ks.streamflix.server.domain.NameParser
import java.io.RandomAccessFile
import java.nio.file.Path
import java.time.LocalDateTime

/**
 * What a picture file says about itself, read from its headers: the date it was taken, its pixel size
 * as stored, and its EXIF orientation. Where it was taken is returned only when asked for
 * (specs/plan-songs-photos.md, SP6); it is never stored.
 */
internal data class PhotoFacts(
    val taken: LocalDateTime? = null,
    val width: Int? = null,
    val height: Int? = null,
    /** 1 to 8; 5 to 8 lie on their side. */
    val orientation: Int = 1,
    val location: PhotoLocation? = null,
) {
    /** Width and height as the picture is shown. */
    val shown: Pair<Int?, Int?> get() = if (orientation in 5..8) height to width else width to height

    companion object {
        /** The facts of [file] (JPEG, PNG, GIF, BMP, WebP, HEIC, RAW); empty when it cannot be read. */
        fun read(file: Path, withLocation: Boolean = false): PhotoFacts {
            val facts = if (file.toString().substringAfterLast('.').lowercase() in NameParser.rawExtensions) raw(file) else parse(file, 0)
            return if (withLocation) facts else facts.copy(location = null)
        }

        /**
         * A RAW file's facts: those of its own TIFF block (most formats are TIFF files), then those of
         * the JPEG preview inside it, whose size is the size shown.
         */
        private fun raw(file: Path): PhotoFacts {
            val own = parse(file, 0)
            val preview = RawPreview.find(file) ?: return own.copy(width = null, height = null)
            val inner = parse(file, preview.offset)
            return PhotoFacts(
                taken = own.taken ?: inner.taken,
                width = preview.width,
                height = preview.height,
                orientation = if (inner.orientation != 1) inner.orientation else own.orientation,
                location = own.location ?: inner.location,
            )
        }

        /** The facts of the picture that starts at [from], by its content. */
        private fun parse(file: Path, from: Long): PhotoFacts {
            var facts = PhotoFacts()
            // A damaged file keeps what was read before the damage.
            runCatching {
                RandomAccessFile(file.toFile(), "r").use { f ->
                    val head = f.bytes(from, minOf(32L, f.length() - from).toInt())
                    fun at(start: Int, text: String) = head.size >= start + text.length && String(head, start, text.length, Charsets.ISO_8859_1) == text
                    when {
                        at(0, "ÿØ") -> jpeg(f, from) { facts = it(facts) }
                        at(0, "\u0089PNG") -> png(f) { facts = it(facts) }
                        at(0, "GIF8") -> facts = PhotoFacts(width = number(head, 6, 2, true), height = number(head, 8, 2, true))
                        at(0, "BM") -> facts = PhotoFacts(width = number(head, 18, 4, true), height = Math.abs(number(head, 22, 4, true)))
                        at(0, "RIFF") && at(8, "WEBP") -> webp(f) { facts = it(facts) }
                        at(4, "ftyp") -> heif(f) { facts = it(facts) }
                        // TIFF and the RAW formats built on it (Olympus and Panasonic use their own magic).
                        TIFF_MAGIC.any { at(0, it) } -> exif(f.bytes(from, minOf(MAX_BLOCK.toLong(), f.length() - from).toInt()), 0) { facts = it(facts) }
                    }
                }
            }
            return facts
        }

        private fun interface Update { operator fun invoke(change: (PhotoFacts) -> PhotoFacts) }

        private fun RandomAccessFile.bytes(at: Long, size: Int): ByteArray {
            seek(at)
            return ByteArray(size).also(::readFully)
        }

        private fun number(b: ByteArray, at: Int, size: Int, little: Boolean = false): Int =
            (0 until size).fold(0) { v, i -> (v shl 8) or (b[at + if (little) size - 1 - i else i].toInt() and 255) }

        private fun jpeg(f: RandomAccessFile, from: Long, update: Update) {
            var at = from + 2
            while (at + 4 <= f.length()) {
                val header = f.bytes(at, 4)
                val marker = number(header, 0, 2)
                if (marker and 0xFF00 != 0xFF00 || marker == 0xFFDA) return
                val length = number(header, 2, 2) - 2
                if (marker == 0xFFE1 && length > 14) {
                    val segment = f.bytes(at + 4, length)
                    if (String(segment, 0, 4) == "Exif") runCatching { exif(segment, 6, update) }
                }
                // A start-of-frame marker (not the Huffman, arithmetic or extension tables).
                if (marker in 0xFFC0..0xFFCF && marker !in setOf(0xFFC4, 0xFFC8, 0xFFCC)) {
                    val frame = f.bytes(at + 4, 5)
                    update { it.copy(height = number(frame, 1, 2), width = number(frame, 3, 2)) }
                    return
                }
                at += 4 + length
            }
        }

        /** The TIFF block of an EXIF segment, starting at [start] in [b]. */
        private fun exif(b: ByteArray, start: Int, update: Update) {
            val little = b[start] == 'I'.code.toByte()
            fun n(at: Int, size: Int) = number(b, at, size, little)
            fun entries(directory: Int) = (0 until n(directory, 2)).asSequence().map { directory + 2 + it * 12 }
            var exifDirectory: Int? = null
            var gpsDirectory: Int? = null
            for (entry in entries(start + n(start + 4, 4))) {
                when (n(entry, 2)) {
                    0x0112 -> n(entry + 8, 2).let { turn -> update { it.copy(orientation = turn) } }
                    0x8769 -> exifDirectory = start + n(entry + 8, 4)
                    0x8825 -> gpsDirectory = start + n(entry + 8, 4)
                }
            }
            // A damaged location must not lose the date.
            gpsDirectory?.let { gps ->
                runCatching {
                    val values = entries(gps).associateBy { n(it, 2) }
                    /** Degrees, minutes and seconds as three fractions, signed by the reference letter. */
                    fun angle(refTag: Int, tag: Int, negative: Char, limit: Double): Double? {
                        val at = start + n(values.getValue(tag) + 8, 4)
                        val parts = (0..2).map { i ->
                            val top = n(at + i * 8, 4).toLong() and 0xFFFFFFFFL
                            val bottom = n(at + i * 8 + 4, 4).toLong() and 0xFFFFFFFFL
                            if (bottom == 0L) return null else top.toDouble() / bottom
                        }
                        val degrees = parts[0] + parts[1] / 60 + parts[2] / 3600
                        val reference = values[refTag]?.let { b[it + 8].toInt().toChar() }
                        return (if (reference == negative) -degrees else degrees).takeIf { degrees <= limit }
                    }
                    val latitude = angle(1, 2, 'S', 90.0)
                    val longitude = angle(3, 4, 'W', 180.0)
                    if (latitude != null && longitude != null) update { it.copy(location = PhotoLocation(latitude, longitude)) }
                }
            }
            val directory = exifDirectory ?: return
            val original = entries(directory).firstOrNull { n(it, 2) == 0x9003 } ?: return
            val date = parseDate(String(b, start + n(original + 8, 4), 19, Charsets.US_ASCII)) ?: return
            update { it.copy(taken = date) }
        }

        /** EXIF's `YYYY:MM:DD HH:MM:SS`; null for the zeros some cameras write and other nonsense. */
        private fun parseDate(text: String): LocalDateTime? = runCatching {
            val p = text.split(':', ' ', '-', 'T').map { it.toInt() }
            LocalDateTime.of(p[0], p[1], p[2], p[3], p[4], p[5]).takeIf { it.year >= 1800 }
        }.getOrNull()

        private fun png(f: RandomAccessFile, update: Update) {
            var at = 8L
            while (at + 8 <= f.length()) {
                val header = f.bytes(at, 8)
                val length = number(header, 0, 4)
                if (length < 0) return
                when (String(header, 4, 4)) {
                    "IHDR" -> f.bytes(at + 8, 8).let { d -> update { it.copy(width = number(d, 0, 4), height = number(d, 4, 4)) } }
                    // Its orientation is not used: PNG pictures are shown as stored.
                    "eXIf" -> if (length in 8..MAX_BLOCK) exif(f.bytes(at + 8, length), 0) { change -> update { change(it).copy(orientation = 1) } }
                    "IEND" -> return
                }
                at += 12L + length
            }
        }

        private fun webp(f: RandomAccessFile, update: Update) {
            var at = 12L
            while (at + 8 <= f.length()) {
                val header = f.bytes(at, 8)
                val length = number(header, 4, 4, true)
                if (length < 0) return
                fun size(w: Int, h: Int) = update { if (it.width == null) it.copy(width = w, height = h) else it }
                when (String(header, 0, 4)) {
                    "VP8X" -> f.bytes(at + 8, 10).let { size(number(it, 4, 3, true) + 1, number(it, 7, 3, true) + 1) }
                    "VP8 " -> f.bytes(at + 8, 10).let { size(number(it, 6, 2, true) and 0x3FFF, number(it, 8, 2, true) and 0x3FFF) }
                    "VP8L" -> number(f.bytes(at + 8, 5), 1, 4, true).let { size((it and 0x3FFF) + 1, ((it ushr 14) and 0x3FFF) + 1) }
                    "EXIF" -> if (length in 14..MAX_BLOCK) {
                        val block = f.bytes(at + 8, length)
                        exif(block, if (String(block, 0, 4) == "Exif") 6 else 0) { change -> update { change(it).copy(orientation = 1) } }
                    }
                }
                at += 8L + length + (length and 1)
            }
        }

        /** A box of an ISO media file: its type and where its content lies. */
        private data class Box(val type: String, val from: Int, val to: Int)

        private fun boxes(b: ByteArray, from: Int, to: Int): List<Box> = buildList {
            var at = from
            while (at + 8 <= to) {
                val size = number(b, at, 4)
                if (size < 8 || size > to - at) break
                add(Box(String(b, at + 4, 4), at + 8, at + size))
                at += size
            }
        }

        /** HEIC: the `meta` box names an `Exif` item, says where it lies, and holds the picture's size. */
        private fun heif(f: RandomAccessFile, update: Update) {
            var at = 0L
            while (at + 8 <= f.length()) {
                val header = f.bytes(at, 8)
                var size = number(header, 0, 4).toLong() and 0xFFFFFFFFL
                var skip = 8
                if (size == 1L) {
                    size = f.bytes(at + 8, 8).fold(0L) { v, byte -> (v shl 8) or (byte.toLong() and 255) }
                    skip = 16
                }
                if (size < skip) return
                if (String(header, 4, 4) == "meta") {
                    if (size - skip <= MAX_META) meta(f, f.bytes(at + skip, (size - skip).toInt()), update)
                    return
                }
                at += size
            }
        }

        private fun meta(f: RandomAccessFile, b: ByteArray, update: Update) {
            val children = boxes(b, 4, b.size).associateBy { it.type }
            // The size: the largest picture listed (the others are tiles and thumbnails).
            children["iprp"]?.let { iprp ->
                val properties = boxes(b, iprp.from, iprp.to).filter { it.type == "ipco" }.flatMap { boxes(b, it.from, it.to) }
                val largest = properties.filter { it.type == "ispe" }.map { number(b, it.from + 4, 4) to number(b, it.from + 8, 4) }
                    .maxByOrNull { it.first.toLong() * it.second }
                val sideways = properties.any { it.type == "irot" && b[it.from].toInt() and 1 == 1 }
                largest?.let { (w, h) -> update { it.copy(width = if (sideways) h else w, height = if (sideways) w else h) } }
            }
            val info = children["iinf"] ?: return
            val first = info.from + 4 + if (b[info.from].toInt() == 0) 2 else 4
            val exifId = boxes(b, first, info.to).firstNotNullOfOrNull { entry ->
                val version = b[entry.from].toInt()
                if (version < 2) return@firstNotNullOfOrNull null
                val idSize = if (version == 2) 2 else 4
                number(b, entry.from + 4, idSize).takeIf { String(b, entry.from + 4 + idSize + 2, 4) == "Exif" }
            } ?: return
            val places = children["iloc"] ?: return
            val version = b[places.from].toInt()
            var at = places.from + 4
            fun next(size: Int): Int = number(b, at, size).also { at += size }
            val sizes = next(1)
            val more = next(1)
            val offsetSize = sizes ushr 4
            val lengthSize = sizes and 15
            val baseSize = more ushr 4
            val indexSize = if (version > 0) more and 15 else 0
            repeat(next(if (version < 2) 2 else 4)) {
                val id = next(if (version < 2) 2 else 4)
                val method = if (version > 0) next(2) and 15 else 0
                next(2)
                val base = next(baseSize).toLong()
                repeat(next(2)) { extent ->
                    next(indexSize)
                    val offset = base + next(offsetSize)
                    val length = next(lengthSize)
                    if (id == exifId && extent == 0 && method == 0 && length in 12..MAX_BLOCK) {
                        val block = f.bytes(offset, length)
                        // Four bytes say where the TIFF header starts after them. HEIC turns by `irot`, not EXIF.
                        exif(block, 4 + number(block, 0, 4)) { change -> update { change(it).copy(orientation = 1) } }
                        return
                    }
                }
            }
        }

        val TIFF_MAGIC = listOf("II*\u0000", "MM\u0000*", "IIRO", "IIRS", "MMOR", "IIU\u0000")
        private const val MAX_BLOCK = 1 shl 20
        private const val MAX_META = 4L shl 20
    }
}
