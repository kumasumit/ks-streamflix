package com.ks.streamflix.plugins.photos

import java.io.IOException

/**
 * Takes the location out of a JPEG without re-encoding it (specs/plan-songs-photos.md, SP6a): the
 * EXIF location directory of every picture in the file, the location properties of its XMP packets
 * and the place names of its IPTC block are cleared in place. Nothing moves, so the picture, its date,
 * its orientation and every offset stay as they were.
 */
internal object JpegLocation {
    /** Clears the location in [jpeg] itself; true when a byte changed. Throws when that cannot be done safely. */
    fun remove(jpeg: ByteArray): Boolean {
        val before = jpeg.copyOf()
        var at = jpeg.find("Exif", 0)
        while (at >= 0) {
            exif(jpeg, at + 6)
            at = jpeg.find("Exif", at + 4)
        }
        segments(jpeg, 0xE1, XMP) { from, to -> xmp(jpeg, from, to) }
        // A long packet is cut into pieces, which cannot be edited one by one.
        val extended = StringBuilder()
        segments(jpeg, 0xE1, EXTENDED_XMP) { from, to -> if (to - from > 40) extended.append(jpeg.text(from + 40, to)) }
        if (LOCATION_NAME.containsMatchIn(extended)) throw IOException("location in extended XMP")
        segments(jpeg, 0xED, PHOTOSHOP) { from, to -> iptc(jpeg, from, to) }
        return !before.contentEquals(jpeg)
    }

    /** Calls [use] with the content after [header] of every segment of kind [marker] that starts with it. */
    private fun segments(b: ByteArray, marker: Int, header: String, use: (Int, Int) -> Unit) {
        var at = b.find(header, 0)
        while (at >= 0) {
            if (at >= 4 && b.u(at - 4) == 0xFF && b.u(at - 3) == marker) {
                val to = at - 2 + (b.u(at - 2) shl 8 or b.u(at - 1))
                if (to > b.size || to < at + header.length) throw IOException("broken segment")
                use(at + header.length, to)
            }
            at = b.find(header, at + header.length)
        }
    }

    /** Clears every location directory of the TIFF block at [start], and the entries that point to one. */
    private fun exif(b: ByteArray, start: Int) {
        if (start + 8 > b.size) return
        val little = when (b.text(start, start + 2)) {
            "II" -> true
            "MM" -> false
            else -> return
        }
        // An EXIF block is one segment, so nothing in it lies further away.
        val end = minOf(b.size, start + 0x10000)
        fun number(at: Int, size: Int): Long =
            (0 until size).fold(0L) { v, i -> (v shl 8) or b.u(at + if (little) size - 1 - i else i).toLong() }
        fun inside(from: Long, length: Long): IntRange {
            if (from < start || length < 0 || from + length > end) throw IOException("outside the EXIF block")
            return from.toInt() until (from + length).toInt()
        }
        /** The bytes a directory takes: its table, then the values too long to lie in it. */
        fun ranges(directory: Long): List<IntRange> {
            inside(directory, 2)
            val count = number(directory.toInt(), 2).toInt()
            val table = inside(directory, 2L + count * 12 + 4)
            return listOf(table) + (0 until count).mapNotNull { i ->
                val entry = table.first + 2 + i * 12
                val type = number(entry + 2, 2).toInt()
                val length = number(entry + 4, 4) * (TYPE_SIZES.getOrNull(type) ?: 0)
                if (type !in 1 until TYPE_SIZES.size) throw IOException("unknown value type")
                if (length > 4) inside(start + number(entry + 8, 4), length) else null
            }
        }

        val waiting = ArrayDeque(listOf(start + number(start + 4, 4)))
        val directories = LinkedHashSet<Long>()
        val pointers = mutableListOf<Long>()
        while (waiting.isNotEmpty() && directories.size < 16) {
            val directory = waiting.removeFirst()
            if (directory <= start || directory + 2 > end || !directories.add(directory)) continue
            val count = number(directory.toInt(), 2).toInt()
            val after = directory + 2 + count * 12
            if (after > end) continue
            for (i in 0 until count) {
                val entry = directory.toInt() + 2 + i * 12
                when (number(entry, 2)) {
                    0x8769L -> waiting += start + number(entry + 8, 4)
                    0x8825L -> pointers += start + number(entry + 8, 4)
                }
            }
            if (after + 4 <= end) number(after.toInt(), 4).let { if (it != 0L) waiting += start + it }
        }
        if (pointers.isEmpty()) return
        val location = pointers.distinct().flatMap(::ranges)
        // Clearing must not take the date or anything else with it.
        val kept = directories.filter { it !in pointers }.flatMap { runCatching { ranges(it) }.getOrDefault(emptyList()) }
        if (location.any { a -> kept.any { k -> a.first <= k.last && k.first <= a.last } }) throw IOException("location shares bytes")
        for (directory in directories) {
            val table = ranges(directory).first()
            var count = number(table.first, 2).toInt()
            var i = 0
            while (i < count) {
                val entry = table.first + 2 + i * 12
                if (number(entry, 2) != 0x8825L) {
                    i++
                    continue
                }
                // The later entries and the next directory's offset move up over the pointer.
                val last = table.first + 2 + count * 12 + 4
                b.copyInto(b, entry, entry + 12, last)
                b.fill(0, last - 12, last)
                count--
                b[table.first + if (little) 0 else 1] = count.toByte()
                b[table.first + if (little) 1 else 0] = (count shr 8).toByte()
            }
        }
        location.forEach { b.fill(0, it.first, it.last + 1) }
    }

    /** Blanks the location properties of the XMP packet in [from] until [to]: elements, then attributes. */
    private fun xmp(b: ByteArray, from: Int, to: Int) {
        var text = b.text(from, to)
        // A packet in two-byte characters is not edited.
        if ('\u0000' in text.trimEnd('\u0000')) {
            if (LOCATION_NAME.containsMatchIn(text.replace("\u0000", ""))) throw IOException("location in an unreadable packet")
            return
        }
        for (pattern in listOf(LOCATION_ELEMENT, LOCATION_ATTRIBUTE)) text = pattern.replace(text) { " ".repeat(it.value.length) }
        if (LOCATION_NAME.containsMatchIn(text)) throw IOException("location left in XMP")
        text.toByteArray(Charsets.ISO_8859_1).copyInto(b, from)
    }

    /** Blanks the place names of the IPTC block among the Photoshop resources in [from] until [to]. */
    private fun iptc(b: ByteArray, from: Int, to: Int) {
        var at = from
        while (at + 12 <= to && b.text(at, at + 4) == "8BIM") {
            val id = b.u(at + 4) shl 8 or b.u(at + 5)
            val name = (b.u(at + 6) + 2) and 1.inv()
            val sizeAt = at + 6 + name
            if (sizeAt + 4 > to) throw IOException("broken resource")
            val size = (0..3).fold(0L) { v, i -> (v shl 8) or b.u(sizeAt + i).toLong() }
            val data = sizeAt + 4
            if (size > to - data) throw IOException("broken resource")
            if (id == 0x0404) {
                var set = data
                while (set + 5 <= data + size.toInt() && b.u(set) == 0x1C) {
                    val length = b.u(set + 3) shl 8 or b.u(set + 4)
                    if (length >= 0x8000 || set + 5 + length > data + size) throw IOException("broken IPTC block")
                    if (b.u(set + 1) == 2 && b.u(set + 2) in IPTC_PLACES) b.fill(' '.code.toByte(), set + 5, set + 5 + length)
                    set += 5 + length
                }
            }
            at = data + ((size.toInt() + 1) and 1.inv())
        }
    }

    private fun ByteArray.u(at: Int) = this[at].toInt() and 255
    private fun ByteArray.text(from: Int, to: Int) = String(this, from, to - from, Charsets.ISO_8859_1)

    private fun ByteArray.find(text: String, from: Int): Int {
        val first = text[0].code.toByte()
        for (at in from..size - text.length) {
            if (this[at] == first && text.indices.all { this[at + it] == text[it].code.toByte() }) return at
        }
        return -1
    }

    private const val XMP = "http://ns.adobe.com/xap/1.0/\u0000"
    private const val EXTENDED_XMP = "http://ns.adobe.com/xmp/extension/\u0000"
    private const val PHOTOSHOP = "Photoshop 3.0\u0000"

    /** Bytes of one value of each TIFF type, by its number. */
    private val TYPE_SIZES = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8, 4)

    /** City, sub-location, province or state, country code and name, and the content location pair. */
    private val IPTC_PLACES = setOf(26, 27, 90, 92, 95, 100, 101)

    private const val NAME = "[\\w.-]+:(?:(?i:gps)[\\w.-]*|(?:City|State|Country|CountryCode|CountryName|ProvinceState|" +
        "Sublocation|WorldRegion|Location|LocationCreated|LocationShown|LocationName|Latitude|Longitude)(?![\\w.-]))"
    private const val ATTRIBUTE_VALUE = "\\s*=\\s*(?:\"[^\"]*\"|'[^']*')"
    private val LOCATION_NAME = Regex("(?<![\\w.-])$NAME")
    private val LOCATION_ELEMENT =
        Regex("<($NAME)(?=[\\s/>])(?:\\s+[^\\s=/>]+$ATTRIBUTE_VALUE)*\\s*(?:/>|>.*?</\\1\\s*>)", RegexOption.DOT_MATCHES_ALL)
    private val LOCATION_ATTRIBUTE = Regex("(?<![\\w.-])$NAME$ATTRIBUTE_VALUE")
}
