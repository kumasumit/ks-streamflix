package com.ks.streamflix.plugins.photos

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

class PhotosPluginTest {
    /** A 40×20 JPEG whose EXIF block says [orientation]. */
    private fun jpeg(orientation: Int): ByteArray {
        val plain = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()
        val tiff = byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, 0, 0, 0, 0)
        val body = "Exif".toByteArray() + byteArrayOf(0, 0) + tiff
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, (body.size + 2).toByte()) + body
        return plain.copyOfRange(0, 2) + app1 + plain.copyOfRange(2, plain.size)
    }

    /** The bundled FFmpeg's HEIC reading is checked by the desktop modules; here, only with one installed. */
    @Test fun aWebpPictureBecomesJpeg() = runBlocking {
        val ff = com.ks.streamflix.ffmpeg.Ffmpeg.locate()
        if (ff.ffmpeg == null) return@runBlocking
        val dir = Files.createTempDirectory("sf-webp")
        val webp = dir.resolve("a.webp")
        ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "testsrc2=size=64x48", "-frames:v", "1", "-y", webp.toString()))
        if (!Files.isRegularFile(webp)) return@runBlocking // an FFmpeg that cannot write WebP
        val jpeg = PhotosPlugin(ff).upright(webp, dir.resolve("data"))!!
        assertEquals(64 to 48, ImageIO.read(jpeg.toFile()).let { it.width to it.height })
    }

    @Test fun aPhotoSavedOnItsSideIsTurnedUpright() = runBlocking {
        val dir = Files.createTempDirectory("sf-photos")
        val plugin = PhotosPlugin()
        val straight = Files.write(dir.resolve("a.jpg"), jpeg(1))
        assertEquals(straight, plugin.upright(straight, dir.resolve("data")), "the file itself")
        val sideways = Files.write(dir.resolve("b.jpg"), jpeg(6))
        assertEquals(6, plugin.orientation(sideways))
        val turned = ImageIO.read(plugin.upright(sideways, dir.resolve("data"))!!.toFile())
        assertEquals(20 to 40, turned.width to turned.height)
    }

    // issue: SF-029
    @Test fun aRealPhoneStylePhotoSavedOnItsSideIsServedUprightAtGridAndViewerSizes() = runBlocking {
        val dir = Files.createTempDirectory("sf-photos")
        val file = dir.resolve("test-11-exif-rotated.jpg")
        Files.write(file, PhotosPluginTest::class.java.getResourceAsStream("/exif-rotated-6.jpg")!!.readBytes())
        val plugin = PhotosPlugin()
        assertEquals(6, plugin.orientation(file))
        val upright = plugin.upright(file, dir.resolve("data"))!!
        ImageIO.read(upright.toFile()).let { assertEquals(1200 to 1600, it.width to it.height, "stored 1600x1200, shown upright 1200x1600") }
    }
}
