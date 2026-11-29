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
}
