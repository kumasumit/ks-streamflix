package com.ks.streamflix.plugins.photos

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Small pictures made for the tests. */
object TestPictures {
    private fun picture(format: String, width: Int, height: Int) =
        ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, it) }.toByteArray()

    fun png(width: Int, height: Int) = picture("png", width, height)

    fun bytes(size: Int, value: Int) = ByteArray(size) { (value ushr (8 * (size - 1 - it))).toByte() }

    /** A big-endian TIFF block saying [orientation] and, in its EXIF directory, the date taken. */
    fun tiff(orientation: Int = 1, date: String): ByteArray {
        fun entry(tag: Int, type: Int, count: Int, value: ByteArray) = bytes(2, tag) + bytes(2, type) + bytes(4, count) + value
        // Header (8), the first directory (2 + 2×12 + 4), the EXIF directory (2 + 12 + 4), the date.
        return "MM".toByteArray() + bytes(2, 42) + bytes(4, 8) +
            bytes(2, 2) + entry(0x0112, 3, 1, bytes(2, orientation) + bytes(2, 0)) + entry(0x8769, 4, 1, bytes(4, 38)) + bytes(4, 0) +
            bytes(2, 1) + entry(0x9003, 2, 20, bytes(4, 56)) + bytes(4, 0) +
            date.toByteArray() + byteArrayOf(0)
    }

    /** A 40×20 JPEG whose EXIF block says [orientation] and [date]. */
    fun jpeg(orientation: Int = 1, date: String): ByteArray {
        val plain = picture("jpg", 40, 20)
        val body = "Exif".toByteArray() + byteArrayOf(0, 0) + tiff(orientation, date)
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte()) + bytes(2, body.size + 2) + body
        return plain.copyOfRange(0, 2) + app1 + plain.copyOfRange(2, plain.size)
    }

    /** A big-endian TIFF block saying the picture was taken at 15°30'00" S, 73°45'00" E. */
    fun tiffWithLocation(): ByteArray {
        fun entry(tag: Int, type: Int, count: Int, value: ByteArray) = bytes(2, tag) + bytes(2, type) + bytes(4, count) + value
        fun angle(d: Int, m: Int) = listOf(d, 1, m, 1, 0, 1).fold(ByteArray(0)) { all, n -> all + bytes(4, n) }
        fun letter(c: Char) = byteArrayOf(c.code.toByte(), 0, 0, 0)
        // Header (8), the first directory (2 + 12 + 4), the GPS directory (2 + 4×12 + 4), the angles.
        return "MM".toByteArray() + bytes(2, 42) + bytes(4, 8) +
            bytes(2, 1) + entry(0x8825, 4, 1, bytes(4, 26)) + bytes(4, 0) +
            bytes(2, 4) + entry(1, 2, 2, letter('S')) + entry(2, 5, 3, bytes(4, 80)) + entry(3, 2, 2, letter('E')) + entry(4, 5, 3, bytes(4, 104)) + bytes(4, 0) +
            angle(15, 30) + angle(73, 45)
    }

    /** A JPEG of [width] × [height], with [exif] as its EXIF block when given. */
    fun withExif(exif: ByteArray?, width: Int = 40, height: Int = 20): ByteArray {
        val plain = picture("jpg", width, height)
        if (exif == null) return plain
        val body = "Exif".toByteArray() + byteArrayOf(0, 0) + exif
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte()) + bytes(2, body.size + 2) + body
        return plain.copyOfRange(0, 2) + app1 + plain.copyOfRange(2, plain.size)
    }

    /** A RAW file as cameras build them: a TIFF block, a small thumbnail, the preview, and other data. */
    fun raw(orientation: Int): ByteArray =
        tiff(orientation, "2024:05:06 07:08:09") + ByteArray(100) { 7 } + picture("jpg", 8, 4) + ByteArray(50) +
            picture("jpg", 80, 40) + ByteArray(200) { 0xFF.toByte() }
}
