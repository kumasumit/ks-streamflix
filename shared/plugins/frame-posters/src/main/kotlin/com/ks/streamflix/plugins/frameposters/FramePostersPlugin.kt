package com.ks.streamflix.plugins.frameposters

import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.server.details.MetadataProvider
import com.ks.streamflix.server.details.PartialDetails
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Plugin `frame-posters`: when neither a file beside the video nor TMDB has a poster, one is made
 * from the frame two minutes into the video, the shape of a poster (2:3, from the middle of the
 * picture). A dark frame (a fade, a black leader) is passed over for an earlier one. Made
 * the first time it is asked for, one at a time, and kept until the file changes.
 */
class FramePostersPlugin(private val ffmpeg: Ffmpeg = Ffmpeg.locate()) : ServerPlugin {
    override val id = "frame-posters"

    private val lock = Mutex()

    override fun install(context: PluginContext) {
        val dir = context.dataDir
        context.addMetadataProvider(object : MetadataProvider {
            override val id = "frame-posters"
            // After local files (0) and TMDB (10): theirs win.
            override val priority = 20
            override suspend fun details(item: Item, file: Path): PartialDetails? = null
            override suspend fun image(item: Item, file: Path, kind: ImageKind): Path? = when {
                kind == ImageKind.POSTER && item.kind in FRAMED -> poster(file, dir)
                kind == ImageKind.BACKDROP && item.kind == ItemKind.EPISODE -> still(file, dir)
                else -> null
            }
        })
    }

    /** The kinds of video a frame stands for. */
    private val FRAMED = setOf(ItemKind.MOVIE, ItemKind.EPISODE, ItemKind.MUSIC_VIDEO)

    internal suspend fun poster(file: Path, dir: Path): Path? =
        extract(file, dir, prefix = "2m", crop = "crop=w='min(iw,ih*2/3)':h='min(ih,iw*3/2)'")

    /** A 16:9 episode still from a bright frame of the video, when neither a local thumb nor TMDB has one. */
    internal suspend fun still(file: Path, dir: Path): Path? =
        extract(file, dir, prefix = "2m-still", crop = "crop=w='min(iw,ih*16/9)':h='min(ih,iw*9/16)'")

    private suspend fun extract(file: Path, dir: Path, prefix: String, crop: String): Path? {
        if (ffmpeg.ffmpeg == null || !file.isRegularFile()) return null
        // The first part changes with [SECONDS], so pictures from other moments are made again.
        val key = sha("$prefix|${file.toAbsolutePath()}|${file.fileSize()}|${file.getLastModifiedTime().toMillis()}")
        val poster = dir.resolve("$key.jpg")
        val none = dir.resolve("$key.none")
        if (poster.isRegularFile()) return poster
        if (none.isRegularFile()) return null
        return lock.withLock {
            if (poster.isRegularFile()) return@withLock poster
            Files.createDirectories(dir)
            val temp = dir.resolve("$key.tmp.jpg")
            var kept = false
            // The first frame bright enough; a very dark video keeps the brightest one seen.
            var best = -1.0
            for (second in SECONDS) {
                val shot = dir.resolve("$key.try.jpg")
                Files.deleteIfExists(shot)
                ffmpeg.ffmpegOutput(frameArgs(file, second, shot, crop), timeoutSeconds = 30)
                val light = brightness(shot) ?: continue
                if (light > best) {
                    best = light
                    Files.move(shot, temp, StandardCopyOption.REPLACE_EXISTING)
                    kept = true
                }
                if (light >= BRIGHT_ENOUGH) break
            }
            Files.deleteIfExists(dir.resolve("$key.try.jpg"))
            if (kept) {
                Files.move(temp, poster, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                poster
            } else {
                Files.write(none, ByteArray(0))
                null
            }
        }
    }

    private fun frameArgs(file: Path, second: Int, to: Path, crop: String) = listOf(
        "-ss", second.toString(), "-i", Ffmpeg.path(file.toString()), "-an", "-sn", "-frames:v", "1",
        // The middle of the picture in the requested aspect ratio, at most 780 wide; JPEG wants the full colour range.
        "-vf", "$crop,scale=w='min(780,iw)':h=-2:out_range=pc,format=yuvj420p",
        "-c:v", "mjpeg", "-q:v", "3", "-f", "image2", "-update", "1", "-y", Ffmpeg.path(to.toString()),
    )

    /** The average brightness of the picture (0 black to 255 white), or null when there is none. */
    private fun brightness(file: Path): Double? {
        if (!file.isRegularFile()) return null
        val image = runCatching { ImageIO.read(file.toFile()) }.getOrNull() ?: return null
        var sum = 0L
        var count = 0
        for (y in 0 until image.height step 8) for (x in 0 until image.width step 8) {
            val c = image.getRGB(x, y)
            sum += (((c shr 16) and 255) * 3 + ((c shr 8) and 255) * 6 + (c and 255)) / 10
            count++
        }
        return if (count == 0) null else sum.toDouble() / count
    }

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        /** Seconds tried, in order: two minutes in (owner), else earlier; short videos reach the last ones. */
        val SECONDS = listOf(120, 105, 75, 45, 20, 8, 1, 0)
        const val BRIGHT_ENOUGH = 40.0
    }
}
