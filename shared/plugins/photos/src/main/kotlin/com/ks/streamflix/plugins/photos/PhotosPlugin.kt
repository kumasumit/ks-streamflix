package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.server.details.MetadataProvider
import com.ks.streamflix.server.details.PartialDetails
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Plugin `photos`: a photo's own file is its picture. A JPEG that a camera or phone saved on its side
 * (EXIF orientation) is turned upright once, at most [MAX_SIDE] pixels; HEIC and WebP, which Java
 * cannot read, are made into JPEG by FFmpeg. Both are kept until the file changes.
 */
class PhotosPlugin(private val ffmpeg: Ffmpeg = Ffmpeg.locate()) : ServerPlugin {
    override val id = "photos"

    private val lock = Mutex()

    override fun install(context: PluginContext) {
        val dir = context.dataDir
        context.addMetadataProvider(object : MetadataProvider {
            override val id = "photos"
            // Before the others: a poster file beside a photo is another photo, not its picture.
            override val priority = -10
            override suspend fun details(item: Item, file: Path): PartialDetails? = null
            override suspend fun image(item: Item, file: Path, kind: ImageKind): Path? =
                if (item.kind == ItemKind.PHOTO && kind == ImageKind.POSTER) upright(file, dir) else null
        })
    }

    internal suspend fun upright(file: Path, dir: Path): Path? = withContext(Dispatchers.IO) {
        if (!file.isRegularFile()) return@withContext null
        if (file.toString().substringAfterLast('.').lowercase() in CONVERTED) return@withContext converted(file, dir)
        val turn = orientation(file)
        if (turn !in setOf(3, 6, 8)) return@withContext file
        val key = sha("${file.toAbsolutePath()}|${file.fileSize()}|${file.getLastModifiedTime().toMillis()}")
        val target = dir.resolve("$key.jpg")
        if (target.isRegularFile()) return@withContext target
        // One at a time: a large photo takes much memory while it is turned.
        lock.withLock {
            if (target.isRegularFile()) return@withLock target
            val source = ImageIO.read(file.toFile()) ?: return@withLock file
            Files.createDirectories(dir)
            val temp = dir.resolve("$key.tmp")
            ImageIO.write(turned(source, turn), "jpg", temp.toFile())
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            target
        }
    }

    private suspend fun converted(file: Path, dir: Path): Path? {
        if (ffmpeg.ffmpeg == null) return null
        val key = sha("${file.toAbsolutePath()}|${file.fileSize()}|${file.getLastModifiedTime().toMillis()}")
        val target = dir.resolve("$key.jpg")
        if (target.isRegularFile()) return target
        return lock.withLock {
            if (target.isRegularFile()) return@withLock target
            Files.createDirectories(dir)
            val temp = dir.resolve("$key.tmp.jpg")
            // No -vf: FFmpeg itself puts a HEIC photo's tiles together and turns it upright.
            ffmpeg.ffmpegOutput(
                listOf("-i", Ffmpeg.path(file.toString()), "-frames:v", "1", "-c:v", "mjpeg", "-q:v", "3", "-f", "image2", "-update", "1", "-y", Ffmpeg.path(temp.toString())),
                timeoutSeconds = 60,
            )
            if (!temp.isRegularFile()) return@withLock null
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            target
        }
    }

    private fun turned(source: BufferedImage, orientation: Int): BufferedImage {
        val scale = minOf(1.0, MAX_SIDE.toDouble() / maxOf(source.width, source.height))
        val w = (source.width * scale).toInt().coerceAtLeast(1)
        val h = (source.height * scale).toInt().coerceAtLeast(1)
        val sideways = orientation != 3
        val out = BufferedImage(if (sideways) h else w, if (sideways) w else h, BufferedImage.TYPE_INT_RGB)
        val place = AffineTransform()
        when (orientation) {
            3 -> { place.translate(w.toDouble(), h.toDouble()); place.rotate(Math.PI) }
            6 -> { place.translate(h.toDouble(), 0.0); place.rotate(Math.PI / 2) }
            8 -> { place.translate(0.0, w.toDouble()); place.rotate(-Math.PI / 2) }
        }
        place.scale(scale, scale)
        out.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(source, place, null)
            dispose()
        }
        return out
    }

    /** The EXIF orientation of a JPEG (1 to 8), or 1 when it says nothing. */
    internal fun orientation(file: Path): Int = runCatching {
        DataInputStream(file.inputStream().buffered()).use { input ->
            if (input.readUnsignedShort() != 0xFFD8) return 1
            while (true) {
                val marker = input.readUnsignedShort()
                if (marker and 0xFF00 != 0xFF00 || marker == 0xFFDA) return 1
                val length = input.readUnsignedShort() - 2
                val segment = ByteArray(length).also(input::readFully)
                if (marker == 0xFFE1 && segment.size > 14 && String(segment, 0, 4) == "Exif") return tiffOrientation(segment, 6)
            }
            @Suppress("UNREACHABLE_CODE") 1
        }
    }.getOrDefault(1)

    private fun tiffOrientation(b: ByteArray, start: Int): Int {
        val little = b[start] == 'I'.code.toByte()
        fun number(at: Int, size: Int) = (0 until size).fold(0) { v, i -> (v shl 8) or (b[at + if (little) size - 1 - i else i].toInt() and 255) }
        val directory = start + number(start + 4, 4)
        for (i in 0 until number(directory, 2)) {
            val entry = directory + 2 + i * 12
            if (number(entry, 2) == 0x0112) return number(entry + 8, 2)
        }
        return 1
    }

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_SIDE = 3840
        val CONVERTED = setOf("heic", "heif", "webp")
    }
}
