package com.ks.streamflix.plugins.songs

import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.SongsApi
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.server.details.MetadataProvider
import com.ks.streamflix.server.details.PartialDetails
import com.ks.streamflix.server.details.PictureCache
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import com.ks.streamflix.server.plugin.StoredData
import com.ks.streamflix.server.plugin.StoredDatabase
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Plugin `songs` (specs/plan-songs-photos.md): what the files of a songs library say about
 * themselves, kept in its own database, served as artists, albums, songs and folders, with each
 * user's playlists. A song's picture is the cover inside it, else the one in its folder. Nothing
 * is looked up online (SP7).
 */
class SongsPlugin(
    private val ffmpeg: Ffmpeg = Ffmpeg.locate(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val cacheBytes: Long = PictureCache.DEFAULT_BYTES,
) : ServerPlugin {
    override val id = "songs"

    override fun storedData(dir: Path, secrets: com.ks.streamflix.secrets.ProtectedSecrets?) =
        StoredData(databases = listOf(StoredDatabase("songs.db", SongsDb.Schema)), replaced = listOf("cache"))

    private val lock = Mutex()

    internal lateinit var index: SongIndex
        private set

    override fun install(context: PluginContext) {
        val dir = context.dataDir
        val core = context.core
        val cacheDir = dir.resolve("cache")
        val cache = PictureCache(cacheDir, cacheBytes, clock)
        val store = SongStore(dir)
        index = SongIndex(core.libraries, store, ffmpeg::probeJson)
        val songs = SongService(core, store, clock)
        core.auth.onUserRemoved { songs.forgetUser(it) }
        core.libraries.onScanned { library, _ -> index.request(library.id) }
        // Libraries scanned before are caught up without waiting for a scan.
        context.onStarted {
            runBlocking { core.libraries.libraries() }.filter { it.kind == LibraryKind.SONGS }.forEach { index.request(it.id) }
        }
        context.onStopped {
            index.close()
            store.close()
        }
        // Also away from home (phase 2, train D): listening, never changing.
        context.openToRemote(
            "GET ${SongsApi.BASE}/albums", "GET ${SongsApi.BASE}/albums/{id}", "GET ${SongsApi.BASE}/artists",
            "GET ${SongsApi.BASE}/songs", "GET ${SongsApi.BASE}/songs/{item}", "GET ${SongsApi.BASE}/folders", "GET ${SongsApi.BASE}/playlists",
            "GET ${SongsApi.BASE}/playlists/{id}/songs",
        )
        context.routes { songRoutes(songs) }
        context.addMetadataProvider(object : MetadataProvider {
            override val id = "songs"
            // Before the others: a song's own cover wins.
            override val priority = -10
            /** A song's title is the one its tags say, not its file's name. */
            override suspend fun details(item: Item, file: Path): PartialDetails? {
                if (item.kind != ItemKind.SONG && item.kind != ItemKind.MUSIC_VIDEO) return null
                val title = store.run { forItem(item.id).executeAsOneOrNull() }?.title?.takeIf { it.isNotBlank() } ?: return null
                return PartialDetails(title = title)
            }
            override suspend fun image(item: Item, file: Path, kind: ImageKind): Path? {
                if (kind != ImageKind.POSTER || item.kind != ItemKind.SONG) return null
                val embedded = store.run { forItem(item.id).executeAsOneOrNull() }?.has_cover == 1L
                return (if (embedded) embeddedCover(file, cacheDir, cache) else null) ?: folderCover(file)
            }
        })
    }

    /** The picture inside [file] as a JPEG, kept until the file changes. */
    private suspend fun embeddedCover(file: Path, dir: Path, cache: PictureCache): Path? = withContext(Dispatchers.IO) {
        if (ffmpeg.ffmpeg == null || !file.isRegularFile()) return@withContext null
        val key = sha("${file.toAbsolutePath()}|${file.fileSize()}|${file.getLastModifiedTime().toMillis()}")
        val target = dir.resolve("$key.jpg")
        if (target.isRegularFile()) return@withContext target.also(cache::used)
        lock.withLock {
            if (target.isRegularFile()) return@withLock target
            Files.createDirectories(dir)
            val temp = dir.resolve("$key.tmp.jpg")
            try {
                ffmpeg.ffmpegOutput(
                    listOf(
                        "-i", Ffmpeg.path(file.toString()), "-an", "-sn", "-dn", "-frames:v", "1", "-vf", "format=yuvj420p",
                        "-map_metadata", "-1", "-c:v", "mjpeg", "-q:v", "3", "-f", "image2", "-update", "1", "-y", Ffmpeg.path(temp.toString()),
                    ),
                    timeoutSeconds = 60,
                    lowPriority = true,
                )
                if (!temp.isRegularFile() || temp.fileSize() == 0L) return@withLock null
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                cache.added(target)
                target
            } finally {
                Files.deleteIfExists(temp)
            }
        }
    }

    /** `cover`, `folder` or `front` (JPEG or PNG, any letter case) beside [file]. */
    private suspend fun folderCover(file: Path): Path? = withContext(Dispatchers.IO) {
        val folder = file.parent ?: return@withContext null
        val pictures = runCatching { Files.newDirectoryStream(folder).use { it.toList() } }.getOrDefault(emptyList())
            .associateBy { it.fileName.toString().lowercase() }
        COVERS.firstNotNullOfOrNull { name -> pictures[name]?.takeIf { it.isRegularFile() } }
    }

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        val COVERS = listOf("cover", "folder", "front").flatMap { name -> listOf("jpg", "jpeg", "png").map { "$name.$it" } }
    }
}
