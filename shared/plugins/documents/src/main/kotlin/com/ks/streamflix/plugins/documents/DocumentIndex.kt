package com.ks.streamflix.plugins.documents

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.server.details.PictureWork
import com.ks.streamflix.server.domain.LibraryService
import com.ks.utility.file.FileType
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
 * Keeps the `document` table, the text index and the thumbnails in step with the Documents
 * libraries, in the background and one library at a time. Only new and changed files are read (a
 * file is the same when its size and time are the same and the extraction is of the same
 * version). A file that cannot be read stays listed: it is found by its name, and the scan goes on.
 */
internal class DocumentIndex(
    private val libraries: LibraryService,
    private val store: DocumentStore,
    private val extraction: Extraction,
    private val thumbs: ThumbnailService,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** Files whose text was read (for tests: unchanged files are not read again). */
    @Volatile var filesRead = 0
        private set

    /** Brings [libraryId] up to date soon; returns at once. */
    fun request(libraryId: Long) {
        scope.launch {
            lock.withLock {
                runCatching { update(libraries.library(libraryId)) }.onFailure { ensureActive() }
            }
        }
    }

    /** Waits for everything requested so far. */
    suspend fun await() = scope.coroutineContext.job.children.toList().joinAll()

    /** Stops the scan first, then the reader, so a read cut short by the stop is never saved (SF-102). */
    fun close() = runBlocking {
        val scanning = scope.coroutineContext.job
        scanning.cancel()
        extraction.close()
        scanning.join()
    }

    private suspend fun update(library: Library) {
        forgetRemovedLibraries()
        if (library.kind != LibraryKind.DOCUMENTS) return
        val items = libraries.items(library.id)
        val known = store.run { it.inLibrary(library.id).executeAsList() }.associateBy { it.item_id }
        val present = items.mapTo(HashSet()) { it.id }
        forget(known.keys.filter { it !in present })
        // One at a time, so a large first scan fills the index as it goes.
        for (item in items.filter { it.available }) {
            currentCoroutineContext().ensureActive()
            val old = known[item.id]
            val now = look(item, library, old) ?: continue
            if (now.first == old) continue
            currentCoroutineContext().ensureActive()
            store.run { q ->
                q.transaction {
                    q.upsert(now.first)
                    // The name is always searchable; the text only of a file that was read.
                    putText(item.id, now.first.name, now.second.orEmpty())
                }
            }
        }
        // The thumbnails after all the text, so search is ready sooner.
        for (row in store.run { it.inLibrary(library.id).executeAsList() }.filter { it.thumb_state == 0L && it.item_id in present }) {
            currentCoroutineContext().ensureActive()
            runCatching { thumbs.of(row.item_id, libraries.fileOf(row.item_id)) }.onFailure { currentCoroutineContext().ensureActive() }
        }
    }

    /** [item]'s row as its file is now, with its text when the file was read; null when it cannot be opened. */
    private suspend fun look(item: Item, library: Library, old: Document?): Pair<Document, String?>? = runCatching {
        val file = libraries.fileOf(item.id)
        withContext(Dispatchers.IO) {
            val attributes = Files.readAttributes(file, BasicFileAttributes::class.java)
            val modified = attributes.lastModifiedTime().toMillis()
            val name = file.fileName.toString()
            if (old != null && old.size == attributes.size() && old.modified == modified && old.extract_version == VERSION && old.name == name &&
                old.text_state != TextState.TIMED_OUT) {
                return@withContext old to null
            }
            val found = read(file, attributes.size())
            filesRead++
            Document(
                item.id, library.id, attributes.size(), modified, name, found.type.name, VERSION, found.state, found.head, 0,
            ) to found.body.takeIf { found.state == TextState.INDEXED }
        }
    }.getOrNull()

    /** The file's text; an unexpected failure of the engine is a file that cannot be read. */
    private fun read(file: Path, size: Long): Extracted =
        runCatching { extraction.read(file, size) }.getOrElse { Extracted(FileType.UNKNOWN, TextState.FAILED) }

    private suspend fun forgetRemovedLibraries() {
        val existing = libraries.libraries().mapTo(HashSet()) { it.id }
        val gone = store.run { q -> q.libraryIds().executeAsList().filter { it !in existing }.flatMap { id -> q.inLibrary(id).executeAsList() } }
        forget(gone.map { it.item_id })
    }

    private suspend fun forget(itemIds: List<Long>) {
        if (itemIds.isEmpty()) return
        store.run { q -> q.transaction { itemIds.forEach { q.deleteDocument(it); deleteText(it) } } }
    }

    companion object {
        /**
         * The version of what is kept per document. Raise it when the extraction changes (a new
         * format, a better flattening): every document is then read again, nothing else is lost.
         */
        const val VERSION = 2L
    }
}

/** The thumbnails of documents, made one at a time (each may start a renderer) and kept in step with the table. */
internal class ThumbnailService(
    private val store: DocumentStore,
    private val thumbnails: Thumbnails,
    private val pictures: PictureWork,
) {
    private val lock = Mutex()

    /** The thumbnail of document [itemId] whose file is [file]: from the cache, else made now; null when it has none. */
    suspend fun of(itemId: Long, file: Path): Path? {
        val row = store.run { it.forItem(itemId).executeAsOneOrNull() } ?: return null
        val target = thumbnails.path(itemId, row.size, row.modified)
        thumbnails.existing(target)?.let { return it }
        if (row.thumb_state == 2L) return null
        return lock.withLock {
            thumbnails.existing(target)?.let { return@withLock it }
            val made = pictures.make { thumbnails.make(file, runCatching { FileType.valueOf(row.type) }.getOrDefault(FileType.UNKNOWN), row.head, target) }
            store.run { it.setThumb(if (made) 1 else 2, itemId) }
            target.takeIf { made }
        }
    }
}
