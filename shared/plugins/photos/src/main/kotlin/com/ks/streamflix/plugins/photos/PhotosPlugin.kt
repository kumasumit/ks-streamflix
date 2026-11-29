package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.server.details.MetadataProvider
import com.ks.streamflix.server.details.PartialDetails
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Plugin `photos`: a photo's own file is its picture. A JPEG that a camera or phone saved on its side
 * (EXIF orientation) is turned upright once, at most [MAX_SIDE] pixels; HEIC and WebP, which Java
 * cannot read, are made into JPEG by FFmpeg. Both are kept until the file changes.
 *
 * It also keeps, in its own database, each photo's date taken and size and the albums made on the
 * server, and serves the timeline, the month index, folders and albums.
 */
class PhotosPlugin(
    private val ffmpeg: Ffmpeg = Ffmpeg.locate(),
    private val clock: () -> Long = System::currentTimeMillis,
) : ServerPlugin {
    override val id = "photos"

    private val lock = Mutex()

    internal lateinit var index: PhotoIndex
        private set

    override fun install(context: PluginContext) {
        val dir = context.dataDir
        val core = context.core
        val store = PhotoStore(dir)
        index = PhotoIndex(core.libraries, store)
        core.libraries.onScanned { library, _ -> index.request(library.id) }
        // Libraries scanned before (by an earlier version, say) are caught up without waiting for a scan.
        context.onStarted {
            runBlocking { core.libraries.libraries() }.filter { it.kind == LibraryKind.PHOTOS }.forEach { index.request(it.id) }
        }
        context.onStopped {
            index.close()
            store.close()
        }
        context.routes { photoRoutes(core, store, index, clock) }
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
    internal fun orientation(file: Path): Int = PhotoFacts.read(file).orientation

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_SIDE = 3840
        val CONVERTED = setOf("heic", "heif", "webp")
    }
}
