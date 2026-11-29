package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.server.domain.LibraryService
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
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

/** What a photo library shows: its photos, and the videos among them. */
internal val SHOWN = setOf(ItemKind.PHOTO, ItemKind.VIDEO)

/**
 * Keeps the `photo` table in step with the photo libraries, in the background and one library at a
 * time. Only new and changed files are read.
 */
internal class PhotoIndex(private val libraries: LibraryService, private val store: PhotoStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** Files whose headers were read (for tests: unchanged files are not read again). */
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
        if (library.kind != LibraryKind.PHOTOS) return
        val items = libraries.items(library.id).filter { it.kind in SHOWN }
        val known = store.run { inLibrary(library.id).executeAsList() }.associateBy { it.item_id }
        val present = items.mapTo(HashSet()) { it.id }
        forget(known.keys.filter { it !in present })
        // In batches, so a large first scan fills the timeline as it goes.
        for (batch in items.filter { it.available }.chunked(100)) {
            val read = mutableListOf<Photo>()
            val moved = mutableListOf<Photo>()
            for (item in batch) {
                currentCoroutineContext().ensureActive()
                val old = known[item.id]
                val now = look(item, library, old) ?: continue
                if (old == null || old.size != now.size || old.modified != now.modified) read += now
                else if (old.path != now.path || old.root != now.root) moved += now
            }
            if (read.isEmpty() && moved.isEmpty()) continue
            store.run {
                transaction {
                    read.forEach { save(it) }
                    moved.forEach { setPath(it.path, it.folder, it.root, it.item_id) }
                }
            }
        }
    }

    /** [item]'s row as its file is now (reading the file only when it is new or changed), or null when it cannot be opened. */
    private suspend fun look(item: Item, library: Library, old: Photo?): Photo? = runCatching {
        val file = libraries.fileOf(item.id)
        withContext(Dispatchers.IO) {
            val attributes = Files.readAttributes(file, BasicFileAttributes::class.java)
            val modified = attributes.lastModifiedTime().toMillis()
            val (root, path, folder) = relative(file, library)
            if (old != null && old.size == attributes.size() && old.modified == modified) {
                old.copy(path = path, folder = folder, root = root)
            } else {
                val facts = if (item.kind == ItemKind.VIDEO) Mp4.facts(file) else PhotoFacts.read(file)
                filesRead++
                val taken = facts.taken ?: LocalDateTime.ofInstant(attributes.lastModifiedTime().toInstant(), ZoneId.systemDefault())
                val (width, height) = facts.shown
                Photo(item.id, library.id, attributes.size(), modified, path, folder, DATE.format(taken), width?.toLong(), height?.toLong(), root)
            }
        }
    }.getOrNull()

    /** The library folder [file] lies in, its path there, and its folder there. */
    private fun relative(file: Path, library: Library): Triple<String, String, String> {
        val root = library.folders.firstOrNull { file.startsWith(Paths.get(it)) }
        val segments = (root?.let { Paths.get(it) } ?: file.parent).relativize(file).map { it.toString() }
        return Triple(root.orEmpty(), segments.joinToString("/"), segments.dropLast(1).joinToString("/"))
    }

    /** Brings [item]'s row up to date now (a photo added to an album before the index reached it); false when there is none. */
    suspend fun ensure(item: Item): Boolean {
        val old = store.run { forItem(item.id).executeAsOneOrNull() }?.takeIf { it.library_id == item.libraryId }
        val row = look(item, libraries.library(item.libraryId), old) ?: return old != null
        store.run { transaction { save(row) } }
        return true
    }

    /**
     * Stores [row]. The core may give a removed item's id to a new file; that file does not inherit
     * the albums. (A moved or renamed file keeps its size, so it keeps them.)
     */
    private fun PhotosQueries.save(row: Photo) {
        val old = forItem(row.item_id).executeAsOneOrNull()
        if (old == null || old.library_id != row.library_id || (old.size != row.size && old.path != row.path)) deleteMemberships(row.item_id)
        upsert(row)
    }

    private suspend fun forgetRemovedLibraries() {
        val existing = libraries.libraries().mapTo(HashSet()) { it.id }
        val gone = store.run { libraryIds().executeAsList().filter { it !in existing }.flatMap { id -> inLibrary(id).executeAsList() } }
        forget(gone.map { it.item_id })
    }

    private suspend fun forget(itemIds: List<Long>) {
        if (itemIds.isEmpty()) return
        store.run { transaction { itemIds.forEach { deletePhoto(it); deleteMemberships(it) } } }
    }

    private companion object {
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss")
    }
}
