package com.ks.streamflix.plugins.photos

import com.ks.streamflix.plugins.photos.TestPictures.bytes
import java.nio.file.Files
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PhotoFactsTest {
    private val date = "2021:07:08 09:10:11"
    private val taken = LocalDateTime.of(2021, 7, 8, 9, 10, 11)

    private fun read(content: ByteArray) = PhotoFacts.read(Files.write(Files.createTempFile("sf-facts", ".bin"), content))

    private fun little(size: Int, value: Int) = bytes(size, value).reversedArray()

    @Test fun jpegDateSizeAndOrientation() {
        val facts = read(TestPictures.jpeg(6, date))
        assertEquals(taken, facts.taken)
        assertEquals(6, facts.orientation)
        assertEquals(20 to 40, facts.shown)
        assertNull(read(TestPictures.jpeg(1, "0000:00:00 00:00:00")).taken)
    }

    @Test fun pngWithAndWithoutExif() {
        val plain = TestPictures.png(12, 7)
        assertEquals(PhotoFacts(null, 12, 7), read(plain))
        val tiff = TestPictures.tiff(1, date)
        // After the signature and IHDR (8 + 25 bytes); the checksum is not read.
        val dated = plain.copyOfRange(0, 33) + bytes(4, tiff.size) + "eXIf".toByteArray() + tiff + bytes(4, 0) + plain.copyOfRange(33, plain.size)
        assertEquals(PhotoFacts(taken, 12, 7), read(dated))
    }

    @Test fun webp() {
        fun chunk(type: String, data: ByteArray) = type.toByteArray() + little(4, data.size) + data + ByteArray(data.size and 1)
        val body = "WEBP".toByteArray() + chunk("VP8X", ByteArray(4) + little(3, 639) + little(3, 479)) + chunk("EXIF", TestPictures.tiff(1, date))
        assertEquals(PhotoFacts(taken, 640, 480), read("RIFF".toByteArray() + little(4, body.size) + body))
    }

    @Test fun heic() {
        fun box(type: String, content: ByteArray) = bytes(4, content.size + 8) + type.toByteArray() + content
        val exif = bytes(4, 6) + "Exif".toByteArray() + ByteArray(2) + TestPictures.tiff(6, date)
        val ftyp = box("ftyp", "heic".toByteArray() + ByteArray(4))
        fun meta(offset: Int): ByteArray {
            val infe = box("infe", byteArrayOf(2, 0, 0, 0) + bytes(2, 7) + bytes(2, 0) + "Exif".toByteArray() + byteArrayOf(0))
            val iinf = box("iinf", ByteArray(4) + bytes(2, 1) + infe)
            // Version 0: 4-byte offsets and lengths, no base offset; item 7 with one extent.
            val iloc = box("iloc", ByteArray(4) + byteArrayOf(0x44, 0) + bytes(2, 1) + bytes(2, 7) + bytes(2, 0) + bytes(2, 1) + bytes(4, offset) + bytes(4, exif.size))
            fun ispe(w: Int, h: Int) = box("ispe", ByteArray(4) + bytes(4, w) + bytes(4, h))
            val iprp = box("iprp", box("ipco", ispe(512, 512) + ispe(4032, 3024) + box("irot", byteArrayOf(3))))
            return box("meta", ByteArray(4) + iinf + iloc + iprp)
        }
        val offset = ftyp.size + meta(0).size + 8
        val facts = read(ftyp + meta(offset) + box("mdat", exif))
        assertEquals(taken, facts.taken)
        assertEquals(3024 to 4032, facts.shown)
    }

    @Test fun damagedFilesSayNothingWrong() {
        assertEquals(PhotoFacts(), read(ByteArray(0)))
        assertEquals(PhotoFacts(), read(kotlin.random.Random(1).nextBytes(5000)))
        val cut = TestPictures.jpeg(1, date)
        assertNull(read(cut.copyOfRange(0, 30)).taken)
    }
}
