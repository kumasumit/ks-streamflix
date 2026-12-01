package com.ks.streamflix.plugins.songs

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.server.domain.LibraryService
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps the `song` table in step with the songs libraries, in the background and one library at a
 * time. Only new and changed files are read; [probe] gives ffprobe's JSON (null without FFmpeg:
 * songs are then named by their files).
 */
internal class SongIndex(
    private val libraries: LibraryService,
    private val store: SongStore,
    private val probe: suspend (Path) -> String?,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** Files whose tags were read (for tests: unchanged files are not read again). */
    @Volatile var filesRead = 0
        private set

    /** Brings [libraryId] up to date soon; returns at once. */
    fun request(libraryId: Long) {
        scope.launch {
            lock.withLock {
                runCatching { update(libraries.library(libraryId)) }
                    .onFailure { ensureActive() }
            }
        }
    }

    /** Waits for everything requested so far. */
    suspend fun await() = scope.coroutineContext.job.children.toList().joinAll()

    fun close() = runBlocking { scope.coroutineContext.job.cancelAndJoin() }

    private suspend fun update(library: Library) {
        forgetRemovedLibraries()
        if (library.kind != LibraryKind.SONGS) return
        val items = libraries.items(library.id)
        val known = store.run { inLibrary(library.id).executeAsList() }.associateBy { it.item_id }
        val present = items.mapTo(HashSet()) { it.id }
        forget(known.keys.filter { it !in present })
        // One at a time, so a large first scan fills the library as it goes.
        for (item in items.filter { it.available }) {
            currentCoroutineContext().ensureActive()
            val old = known[item.id]
            val now = look(item, library, old) ?: continue
            if (now == old) continue
            store.run {
                transaction {
                    // The core may give a removed item's id to a new file; that file is in no playlist.
                    if (old != null && old.size != now.size && old.path != now.path) forgetInPlaylists(item.id)
                    upsert(now)
                }
            }
        }
    }

    /** [item]'s row as its file is now (reading the file only when it is new or changed), or null when it cannot be opened. */
    private suspend fun look(item: Item, library: Library, old: Song?): Song? = runCatching {
        val file = libraries.fileOf(item.id)
        withContext(Dispatchers.IO) {
            val attributes = Files.readAttributes(file, BasicFileAttributes::class.java)
            val modified = attributes.lastModifiedTime().toMillis()
            // The library folder the file lies in, its path there, and its folder there.
            val root = library.folders.firstOrNull { file.startsWith(Paths.get(it)) }
            val segments = (root?.let { Paths.get(it) } ?: file.parent).relativize(file).map { it.toString() }
            val path = segments.joinToString("/")
            val folder = segments.dropLast(1).joinToString("/")
            if (old != null && old.size == attributes.size() && old.modified == modified) {
                old.copy(root = root.orEmpty(), path = path, folder = folder)
            } else {
                val facts = songFacts(file, probe(file))
                filesRead++
                Song(
                    item.id, library.id, attributes.size(), modified, root.orEmpty(), path, folder,
                    facts.title, facts.artist, facts.albumArtist, facts.album,
                    facts.disc?.toLong(), facts.track?.toLong(), facts.year?.toLong(), facts.durationMs, if (facts.hasCover) 1 else 0,
                )
            }
        }
    }.getOrNull()

    private suspend fun forgetRemovedLibraries() {
        val existing = libraries.libraries().mapTo(HashSet()) { it.id }
        val gone = store.run { libraryIds().executeAsList().filter { it !in existing }.flatMap { id -> inLibrary(id).executeAsList() } }
        forget(gone.map { it.item_id })
    }

    private suspend fun forget(itemIds: List<Long>) {
        if (itemIds.isEmpty()) return
        store.run { transaction { itemIds.forEach { deleteSong(it); forgetInPlaylists(it) } } }
    }
}
