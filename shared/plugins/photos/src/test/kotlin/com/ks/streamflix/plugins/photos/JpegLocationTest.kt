package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.PhotoLocation
import com.ks.streamflix.plugins.photos.OriginalLocation.Hidden
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class JpegLocationTest {
    private val root: Path = Files.createTempDirectory("sf-clean")
    private fun file(content: ByteArray, name: String = "a.jpg"): Path = Files.write(root.resolve(name), content)
    private fun hidden(content: ByteArray) = OriginalLocation.hidden(file(content))
    private fun text(bytes: ByteArray) = String(bytes, Charsets.ISO_8859_1)

    private fun segment(marker: Int, body: ByteArray) =
        byteArrayOf(0xFF.toByte(), marker.toByte()) + TestPictures.bytes(2, body.size + 2) + body

    /** [jpeg] with another segment right after its start. */
    private fun with(jpeg: ByteArray, marker: Int, body: ByteArray) =
        jpeg.copyOfRange(0, 2) + segment(marker, body) + jpeg.copyOfRange(2, jpeg.size)

    private fun xmp(packet: String) = "http://ns.adobe.com/xap/1.0/\u0000$packet".toByteArray()

    /** A big-endian EXIF block with orientation 6, a date and a location. */
    private fun everything(): ByteArray {
        val b = TestPictures.bytes(2, 0)
        fun n(size: Int, value: Int) = TestPictures.bytes(size, value)
        fun entry(tag: Int, type: Int, count: Int, value: ByteArray) = n(2, tag) + n(2, type) + n(4, count) + value
        // Header (8), the first directory (2 + 3×12 + 4), the EXIF directory (18), the date (20), the location.
        val head = "MM".toByteArray() + n(2, 42) + n(4, 8) +
            n(2, 3) + entry(0x0112, 3, 1, n(2, 6) + b) + entry(0x8769, 4, 1, n(4, 50)) + entry(0x8825, 4, 1, n(4, 88)) + n(4, 0) +
            n(2, 1) + entry(0x9003, 2, 20, n(4, 68)) + n(4, 0) +
            "2024:05:06 07:08:09".toByteArray() + byteArrayOf(0)
        fun angle(d: Int, m: Int) = listOf(d, 1, m, 1, 0, 1).fold(ByteArray(0)) { all, v -> all + n(4, v) }
        fun letter(c: Char) = byteArrayOf(c.code.toByte(), 0, 0, 0)
        val gps = n(2, 4) + entry(1, 2, 2, letter('S')) + entry(2, 5, 3, n(4, 142)) +
            entry(3, 2, 2, letter('E')) + entry(4, 5, 3, n(4, 166)) + n(4, 0) + angle(15, 30) + angle(73, 45)
        return head + gps
    }

    @Test fun theExifLocationGoesAndTheDateOrientationAndPictureStay() {
        val original = TestPictures.withExif(everything())
        assertEquals(PhotoLocation(-15.5, 73.75), PhotoFacts.read(file(original), withLocation = true).location)
        val cleaned = assertIs<Hidden.Cleaned>(hidden(original)).bytes
        val result = file(cleaned)
        val facts = PhotoFacts.read(result, withLocation = true)
        assertEquals(null, facts.location)
        assertEquals(6, facts.orientation)
        assertEquals(LocalDateTime.of(2024, 5, 6, 7, 8, 9), facts.taken)
        assertFalse(OriginalLocation.saidBy(result))
        // The block starts after the start marker, the segment header and "Exif".
        val block = 12
        assertEquals(2, cleaned[block + 9].toInt(), "two entries are left, none of them the location's")
        assertTrue(cleaned.copyOfRange(block + 88, block + everything().size).all { it == 0.toByte() }, "no location tag or value is left")
        // Only the EXIF block changed.
        val end = block + everything().size
        assertEquals(original.size, cleaned.size)
        assertContentEquals(original.copyOfRange(end, original.size), cleaned.copyOfRange(end, cleaned.size))
        assertEquals(40, ImageIO.read(result.toFile()).width)
    }

    @Test fun aLittleEndianBlockAndASecondPictureAreCleanedToo() {
        val one = TestPictures.withExif(TestPictures.tiffWithLocation())
        val cleaned = assertIs<Hidden.Cleaned>(hidden(one + one)).bytes
        assertFalse(OriginalLocation.saidBy(file(cleaned)))
        fun n(size: Int, v: Int) = ByteArray(size) { (v ushr (8 * it)).toByte() }
        val little = "II".toByteArray() + n(2, 42) + n(4, 8) + n(2, 1) + n(2, 0x8825) + n(2, 4) + n(4, 1) + n(4, 26) + n(4, 0) +
            n(2, 1) + n(2, 2) + n(2, 5) + n(4, 3) + n(4, 44) + n(4, 0) + ByteArray(24) { 9 }
        val result = assertIs<Hidden.Cleaned>(hidden(TestPictures.withExif(little))).bytes
        assertTrue(result.copyOfRange(12 + 10, 12 + little.size).all { it == 0.toByte() })
    }

    @Test fun xmpAndIptcLocationsGoAndTheRestStays() {
        val packet = """<x:xmpmeta><rdf:Description exif:GPSLatitude="15,30S" photoshop:City='Panaji' xmp:Rating="5">""" +
            """<exif:GPSLongitude>73,45E</exif:GPSLongitude><Iptc4xmpExt:LocationCreated><rdf:Bag><rdf:li """ +
            """Iptc4xmpExt:City="Margao"/></rdf:Bag></Iptc4xmpExt:LocationCreated><drone-dji:GpsLongtitude/>""" +
            """<xmp:CreateDate>2024-05-06</xmp:CreateDate></rdf:Description></x:xmpmeta>"""
        // One IPTC block: a city (2:90) and a caption (2:120).
        fun set(number: Int, value: String) = byteArrayOf(0x1C, 2, number.toByte(), 0, value.length.toByte()) + value.toByteArray()
        val sets = set(90, "Calangute") + set(120, "Beach")
        val iptc = "Photoshop 3.0\u00008BIM".toByteArray() + byteArrayOf(4, 4, 0, 0) + TestPictures.bytes(4, sets.size) + sets
        val original = with(with(TestPictures.withExif(null), 0xE1, xmp(packet)), 0xED, iptc)
        val cleaned = assertIs<Hidden.Cleaned>(hidden(original)).bytes
        val result = text(cleaned)
        for (gone in listOf("GPS", "Gps", "15,30S", "73,45E", "Panaji", "Margao", "Calangute")) assertFalse(gone in result, gone)
        for (kept in listOf("xmp:Rating=\"5\"", "<xmp:CreateDate>2024-05-06</xmp:CreateDate>", "</x:xmpmeta>", "Beach")) assertTrue(kept in result, kept)
        assertEquals(original.size, cleaned.size)
    }

    @Test fun aFileWithoutALocationIsSentAsItIs() {
        assertEquals(Hidden.AsItIs, hidden(TestPictures.jpeg(6, "2024:01:01 10:00:00")))
        assertEquals(Hidden.AsItIs, hidden(with(TestPictures.withExif(null), 0xE1, xmp("<x:xmpmeta><dc:title>velocity</dc:title></x:xmpmeta>"))))
        assertEquals(Hidden.AsItIs, OriginalLocation.hidden(file(TestPictures.png(4, 4), "a.png")))
    }

    @Test fun whatCannotBeCleanedSafelyIsRefused() {
        // A value outside its block, one over the date, and a video with a location after the picture.
        val broken = TestPictures.tiffWithLocation().also { TestPictures.bytes(4, 5000).copyInto(it, 26 + 2 + 12 + 8) }
        assertEquals(Hidden.Refused, hidden(TestPictures.withExif(broken)), "a value outside the block")
        val shared = everything().also { TestPictures.bytes(4, 68).copyInto(it, 88 + 2 + 12 + 8) }
        assertEquals(Hidden.Refused, hidden(TestPictures.withExif(shared)), "the location shares the date's bytes")
        val video = TestPictures.bytes(4, 16) + "ftypmp42".toByteArray() + ByteArray(4) + "\u00a9xyz+15.5+073.7/".toByteArray(Charsets.ISO_8859_1)
        assertEquals(Hidden.Refused, hidden(TestPictures.withExif(null) + video))
        val extended = "http://ns.adobe.com/xmp/extension/\u0000${"0".repeat(40)}<exif:GPSLatitude>1</exif:GPSLatitude>".toByteArray()
        assertEquals(Hidden.Refused, hidden(with(TestPictures.withExif(null), 0xE1, extended)))
        assertEquals(Hidden.Refused, hidden(with(TestPictures.withExif(null), 0xE1, xmp("<exif:GPSLatitude>never closed"))))
        assertEquals(Hidden.Refused, OriginalLocation.hidden(root.resolve("missing.jpg")))
    }
}
