package com.ks.streamflix.plugins.photos

import com.ks.streamflix.server.plugin.StoredDatabase
import com.ks.streamflix.server.plugin.StoredData
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.server.details.MetadataProvider
import com.ks.streamflix.server.details.PartialDetails
import com.ks.streamflix.server.details.PictureCache
import com.ks.streamflix.server.details.PictureWork
import com.ks.streamflix.server.domain.NameParser
import com.ks.streamflix.server.plugin.PhotoVideoContent
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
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
 * Plugin `photos`: a photo's own file is its picture, a frame is a phone video's. Videos are played
 * without what their files say about themselves ([CleanVideos]).
 *
 * A photo's own file is its picture. A JPEG that a camera or phone saved on its side
 * (EXIF orientation) is turned upright once, at most [MAX_SIDE] pixels; HEIC and WebP, which Java
 * cannot read, are made into JPEG by FFmpeg. Both are kept until the file changes.
 *
 * A RAW camera file is shown by the preview inside it. What it makes is cached (at most
 * [cacheBytes]), at low priority and held back while someone streams.
 *
 * It also keeps, in its own database, each photo's date taken and size and the albums made on the
 * server, and serves the timeline, the month index, folders and albums, to the apps and as browser
 * pages. The owner's two choices (show locations; which devices may download originals) are here too.
 */
class PhotosPlugin(
    private val ffmpeg: Ffmpeg = Ffmpeg.locate(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val cacheBytes: Long = PictureCache.DEFAULT_BYTES,
) : ServerPlugin {
    override val id = "photos"

    // The pictures it made are kept under their photo's file, but cost nothing to make again.
    override fun storedData(dir: java.nio.file.Path, secrets: com.ks.streamflix.secrets.ProtectedSecrets?) =
        StoredData(databases = listOf(StoredDatabase("photos.db", PhotosDb.Schema)), replaced = listOf("cache"))

    private val lock = Mutex()
    private var pictures = PictureWork()
    private val caches = ConcurrentHashMap<Path, PictureCache>()

    internal lateinit var index: PhotoIndex
        private set

    override fun install(context: PluginContext) {
        val dir = context.dataDir
        val core = context.core
        val cacheDir = dir.resolve("cache")
        val store = PhotoStore(dir)
        pictures = core.pictures
        // Pictures an earlier version made beside the database are made again, in the cache.
        runCatching { Files.newDirectoryStream(dir, "*.{jpg,tmp}").use { old -> old.forEach(Files::delete) } }
        index = PhotoIndex(core.libraries, store)
        val photos = PhotoService(core, store, index, clock)
        core.auth.onDevicesRevoked { ids -> runBlocking { photos.forgetDevices(ids) } }
        val videos = CleanVideos()
        core.photoVideos = PhotoVideoContent(videos::content)
        context.addAdminPage("photos.page.title", "/plugins/photos")
        context.addPage("photos.page.timeline", "/plugins/photos/timeline") { libs -> libs.any { it.kind == LibraryKind.PHOTOS } }
        core.libraries.onScanned { library, _ -> index.request(library.id) }
        // Libraries scanned before (by an earlier version, say) are caught up without waiting for a scan.
        context.onStarted {
            runBlocking { core.libraries.libraries() }.filter { it.kind == LibraryKind.PHOTOS }.forEach { index.request(it.id) }
        }
        context.onStopped {
            index.close()
            store.close()
        }
        val pages = DashboardPages(core, context.strings, photos)
        // Also away from home (phase 2, train D): looking, never changing.
        context.openToRemote(
            "GET ${PhotosApi.BASE}/timeline", "GET ${PhotosApi.BASE}/months", "GET ${PhotosApi.BASE}/folders",
            "GET ${PhotosApi.BASE}/folders/photos", "GET ${PhotosApi.BASE}/items/{id}", "GET ${PhotosApi.BASE}/items/{id}/original",
            "GET ${PhotosApi.BASE}/albums", "GET ${PhotosApi.BASE}/albums/{id}/photos",
        )
        context.routes {
            photoRoutes(core, photos)
            pages.routes(this)
        }
        context.addMetadataProvider(object : MetadataProvider {
            override val id = "photos"
            // Before the others: a poster file beside a photo is another photo, not its picture.
            override val priority = -10
            override suspend fun details(item: Item, file: Path): PartialDetails? = null
            override suspend fun image(item: Item, file: Path, kind: ImageKind): Path? =
                when {
                    kind != ImageKind.POSTER -> null
                    item.kind == ItemKind.PHOTO -> upright(file, cacheDir)
                    item.kind == ItemKind.VIDEO -> frame(file, cacheDir)
                    else -> null
                }
        })
    }

    /** [file] as a picture Java can read, upright: the file itself, or one made in the cache folder [dir]. */
    internal suspend fun upright(file: Path, dir: Path): Path? = withContext(Dispatchers.IO) {
        if (!file.isRegularFile()) return@withContext null
        val type = file.toString().substringAfterLast('.').lowercase()
        if (type in CONVERTED) return@withContext made(file, dir) { temp -> converted(file, temp) }
        if (type in NameParser.rawExtensions) return@withContext made(file, dir) { temp -> preview(file, temp) }
        val turn = orientation(file)
        if (turn !in setOf(3, 6, 8)) return@withContext file
        made(file, dir) { temp ->
            val source = ImageIO.read(file.toFile())
            if (source != null) ImageIO.write(turned(source, turn), "jpg", temp.toFile())
        } ?: file
    }

    /** A video's picture: the frame one second in (the first of a shorter one), turned upright by FFmpeg. */
    internal suspend fun frame(file: Path, dir: Path): Path? = withContext(Dispatchers.IO) {
        if (!file.isRegularFile() || ffmpeg.ffmpeg == null) return@withContext null
        made(file, dir) { temp ->
            for (second in listOf("1", "0")) {
                ffmpeg.ffmpegOutput(
                    listOf(
                        "-ss", second, "-i", Ffmpeg.path(file.toString()), "-an", "-sn", "-dn", "-frames:v", "1",
                        "-vf", "scale=w='min($MAX_SIDE,iw)':h=-2:out_range=pc,format=yuvj420p", "-map_metadata", "-1",
                        "-c:v", "mjpeg", "-q:v", "3", "-f", "image2", "-update", "1", "-y", Ffmpeg.path(temp.toString()),
                    ),
                    timeoutSeconds = 60,
                    lowPriority = true,
                )
                if (temp.isRegularFile() && temp.fileSize() > 0) break
            }
        }
    }

    /**
     * The cached picture of [file] in [dir], made by [write] into a temporary file when it is not
     * there; null when [write] leaves nothing.
     */
    private suspend fun made(file: Path, dir: Path, write: suspend (Path) -> Unit): Path? {
        val key = sha("${file.toAbsolutePath()}|${file.fileSize()}|${file.getLastModifiedTime().toMillis()}")
        val target = dir.resolve("$key.jpg")
        val cache = caches.getOrPut(dir) { PictureCache(dir, cacheBytes, clock) }
        if (target.isRegularFile()) return target.also(cache::used)
        return pictures.make {
            // One at a time: a large photo takes much memory while it is turned.
            lock.withLock {
                if (target.isRegularFile()) return@withLock target
                Files.createDirectories(dir)
                val temp = dir.resolve("$key.tmp.jpg")
                try {
                    write(temp)
                    if (!temp.isRegularFile() || temp.fileSize() == 0L) return@withLock null
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    cache.added(target)
                    target
                } finally {
                    Files.deleteIfExists(temp)
                }
            }
        }
    }

    private suspend fun converted(file: Path, temp: Path) {
        if (ffmpeg.ffmpeg == null) return
        // No -vf: FFmpeg itself puts a HEIC photo's tiles together and turns it upright.
        ffmpeg.ffmpegOutput(
            listOf("-i", Ffmpeg.path(file.toString()), "-frames:v", "1", "-c:v", "mjpeg", "-q:v", "3", "-f", "image2", "-update", "1", "-y", Ffmpeg.path(temp.toString())),
            timeoutSeconds = 60,
            lowPriority = true,
        )
    }

    /** The JPEG preview inside a RAW file, turned upright; nothing when the file holds none. */
    private fun preview(file: Path, temp: Path) {
        val found = RawPreview.find(file) ?: return
        val bytes = ByteArray(found.length.toInt())
        RandomAccessFile(file.toFile(), "r").use { it.seek(found.offset); it.readFully(bytes) }
        val turn = orientation(file)
        if (turn !in setOf(3, 6, 8)) {
            Files.write(temp, bytes)
            return
        }
        val source = ImageIO.read(ByteArrayInputStream(bytes)) ?: return
        ImageIO.write(turned(source, turn), "jpg", temp.toFile())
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
