package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.PhotoAlbum
import com.ks.streamflix.api.PhotoEntry
import com.ks.streamflix.api.PhotoFolder
import com.ks.streamflix.api.PhotoMonth
import com.ks.streamflix.api.PhotoPage
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.api.User
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.plugin.Core
import java.nio.file.Paths

/**
 * What the API and the dashboard pages both do. Every answer holds only what the user may see and
 * what is available.
 */
internal class PhotoService(
    private val core: Core,
    private val store: PhotoStore,
    private val index: PhotoIndex,
    private val clock: () -> Long,
) {
    suspend fun libraries(user: User): List<Library> = core.access.visibleLibraries(user).filter { it.kind == LibraryKind.PHOTOS }

    /** One request's view: the items of the libraries it touches, each library read once. */
    inner class View(val user: User) {
        private val items = HashMap<Long, Map<Long, Item>>()

        suspend fun item(itemId: Long, libraryId: Long): Item? {
            val library = items[libraryId] ?: run {
                val listed = runCatching { core.libraries.library(libraryId) }.getOrNull()
                    ?.takeIf { it.kind == LibraryKind.PHOTOS && core.access.allows(user, it) }
                val found = if (listed == null) emptyMap()
                else core.libraries.items(libraryId).filter { it.kind in SHOWN && it.available }.associateBy { it.id }
                found.also { items[libraryId] = it }
            }
            return library[itemId]?.takeIf { core.access.allows(user, it) }
        }
    }

    /**
     * One page: [query] gives the rows after a (date, id), newest first; rows the user may not see are
     * passed over until the page is full.
     */
    suspend fun page(
        user: User,
        limitText: String?,
        cursorText: String?,
        query: PhotosQueries.(takenAt: String, itemId: Long, count: Long) -> List<Photo>,
    ): PhotoPage {
        val limit = limitText?.let { it.toIntOrNull()?.takeIf { n -> n > 0 } ?: throw badRequest() }
            ?.coerceAtMost(PhotosApi.MAX_LIMIT) ?: PhotosApi.DEFAULT_LIMIT
        // The cursor is the last photo given: its date and id. "~" sorts after every date.
        var after = cursorText?.let { cursor ->
            val id = cursor.substringAfterLast('_').toLongOrNull() ?: throw badRequest()
            cursor.substringBeforeLast('_') to id
        } ?: ("~" to Long.MAX_VALUE)
        val view = View(user)
        val found = mutableListOf<PhotoEntry>()
        while (found.size <= limit) {
            val rows = store.run { query(after.first, after.second, CHUNK) }
            for (row in rows) {
                val item = view.item(row.item_id, row.library_id) ?: continue
                found += entry(item, row)
                if (found.size > limit) break
            }
            if (rows.size < CHUNK) break
            after = rows.last().let { it.taken_at to it.item_id }
        }
        val shown = found.take(limit)
        return PhotoPage(shown, shown.lastOrNull()?.takeIf { found.size > limit }?.let { "${it.takenAt}_${it.item.id}" })
    }

    private fun entry(item: Item, row: Photo) = PhotoEntry(item, row.taken_at, row.width?.toInt(), row.height?.toInt())

    /** [item] with what the index knows about it, reading the file when the index has not reached it. */
    suspend fun entry(item: Item): PhotoEntry {
        if (item.kind !in SHOWN || !index.ensure(item)) throw notFound("item.error.notFound")
        return entry(item, store.run { forItem(item.id).executeAsOne() })
    }

    suspend fun months(user: User, libraryIds: Collection<Long>): List<PhotoMonth> {
        val view = View(user)
        val months = LinkedHashMap<String, Int>()
        for (row in store.run { inLibraries(libraryIds).executeAsList() }) {
            if (view.item(row.item_id, row.library_id) == null) continue
            months.merge(row.taken_at.take(7), 1, Int::plus)
        }
        return months.map { PhotoMonth(it.key, it.value) }
    }

    /**
     * Folder albums: one per folder of each library folder (specs/plan-songs-photos.md, SP9b). Two
     * library folders with the same relative path make two albums, each named with its top folder for
     * the owner and with its number for everyone else (a server path is the owner's alone).
     */
    suspend fun folders(user: User, chosen: List<Library>): List<PhotoFolder> {
        val view = View(user)
        val libraries = chosen.associateBy { it.id }
        // Newest first, so each folder's first photo is its cover.
        val rows = store.run { inLibraries(libraries.keys).executeAsList() }.filter { view.item(it.item_id, it.library_id) != null }
        val groups = rows.groupBy { Triple(it.library_id, it.folder, it.root) }
        val shared = groups.keys.groupingBy { it.first to it.second }.eachCount().filterValues { it > 1 }.keys
        return groups.map { (key, photos) ->
            val (libraryId, folder, root) = key
            val library = libraries.getValue(libraryId)
            val clash = (libraryId to folder) in shared
            val own = folder.substringAfterLast('/').ifEmpty { library.name }
            val number = library.folders.indexOf(root) + 1
            // The owner's names tell the clashing albums apart by the end of the server folder's path; any
            // other user gets the album folder's own name and the folder's number, never a part of a path (SF-094).
            val name = when {
                !clash -> own
                user.owner -> "${folder.ifEmpty { library.name }} · ${topName(library.folders, root)}"
                number > 0 -> "$own ($number)"
                else -> own
            }
            // A relative path never holds "//", so it marks the library folder's number.
            val id = if (library.folders.size > 1) "$folder//${library.folders.indexOf(root) + 1}" else folder
            PhotoFolder(libraryId, id, name, photos.size, photos.first().item_id)
        }.sortedWith(compareBy({ it.libraryId }, { it.folder.substringBefore("//").lowercase() }, { it.folder }))
    }

    /** The shortest end of [root]'s path that no other of [roots] ends with. */
    private fun topName(roots: List<String>, root: String): String {
        fun parts(path: String) = Paths.get(path).map { it.toString() }
        val own = parts(root)
        val others = roots.filter { it != root }.map(::parts)
        val length = (1..own.size).firstOrNull { n -> others.none { it.takeLast(n) == own.takeLast(n) } } ?: own.size
        return own.takeLast(length).joinToString("/").ifEmpty { root }
    }

    /** One page of the folder album [id] (as [folders] names it) of [library]. */
    suspend fun folderPage(user: User, library: Library, id: String, limit: String?, cursor: String?): PhotoPage {
        // Only compared with stored folder names, never used as a file path.
        val folder = id.substringBefore("//")
        val number = if ("//" in id) id.substringAfter("//").toIntOrNull() ?: throw notFound(ALBUM_NOT_FOUND) else null
        val several = library.folders.size > 1
        if (several != (number != null)) throw notFound(ALBUM_NOT_FOUND)
        // 0: photos whose library folder is not known.
        val root = number?.let { if (it == 0) "" else library.folders.getOrNull(it - 1) ?: throw notFound(ALBUM_NOT_FOUND) }
        val page = page(user, limit, cursor) { takenAt, itemId, count ->
            if (root == null) folderPage(library.id, folder, takenAt, itemId, count).executeAsList()
            else rootFolderPage(library.id, folder, root, takenAt, itemId, count).executeAsList()
        }
        if (page.photos.isEmpty() && cursor == null) throw notFound(ALBUM_NOT_FOUND)
        return page
    }

    // ---- Albums made on the server ----------------------------------------------------------------

    /** The made albums, as [user] sees them; others than the owner never see an album with nothing in it for them. */
    suspend fun albums(user: User): List<PhotoAlbum> {
        val view = View(user)
        val (albums, members) = store.run { albums().executeAsList() to memberships().executeAsList() }
        val byAlbum = members.groupBy { it.album_id }
        return albums.mapNotNull { album ->
            val visible = byAlbum[album.id].orEmpty().filter { view.item(it.item_id, it.library_id) != null }
            // A limited device is told of no album it sees nothing of, not even for the owner.
            if (visible.isEmpty() && (!user.owner || user.onlyLibraries != null)) null
            else PhotoAlbum(album.id, album.name, visible.size, visible.firstOrNull()?.item_id)
        }
    }

    /** The album [id], if [user] sees it. */
    suspend fun album(user: User, id: Long): PhotoAlbum = albums(user).firstOrNull { it.id == id } ?: throw notFound(ALBUM_NOT_FOUND)

    suspend fun albumPage(user: User, id: Long, limit: String?, cursor: String?): PhotoPage {
        album(user, id)
        return page(user, limit, cursor) { takenAt, itemId, count -> albumPage(id, takenAt, itemId, count).executeAsList() }
    }

    suspend fun createAlbum(name: String): PhotoAlbum {
        val clean = albumName(name)
        val id = store.run { transactionWithResult { insertAlbum(clean, clock()); lastId().executeAsOne() } }
        return PhotoAlbum(id, clean, 0)
    }

    suspend fun renameAlbum(id: Long, name: String) {
        requireAlbum(id)
        val clean = albumName(name)
        store.run { renameAlbum(clean, id) }
    }

    /** Removes the album, never a file. */
    suspend fun deleteAlbum(id: Long) {
        requireAlbum(id)
        store.run { deleteAlbum(id) }
    }

    suspend fun addToAlbum(user: User, id: Long, itemIds: List<Long>) {
        requireAlbum(id)
        if (itemIds.size > PhotosApi.MAX_ADD) throw badRequest()
        // All are checked before any is added.
        val items = itemIds.map { core.access.item(user, it) }
        for (item in items) {
            if (item.kind !in SHOWN) throw notFound("item.error.notFound")
            if (!index.ensure(item)) throw notFound("item.error.missing")
        }
        store.run { transaction { items.forEach { addToAlbum(id, it.id) } } }
    }

    suspend fun removeFromAlbum(id: Long, itemIds: List<Long>) {
        requireAlbum(id)
        store.run { transaction { itemIds.forEach { removeFromAlbum(id, it) } } }
    }

    suspend fun requireAlbum(id: Long) {
        store.run { albumById(id).executeAsOneOrNull() } ?: throw notFound(ALBUM_NOT_FOUND)
    }

    private fun albumName(name: String) = name.trim().takeIf { it.isNotEmpty() && it.length <= 100 } ?: throw badRequest("photos.error.albumName")

    // ---- The owner's settings ---------------------------------------------------------------------

    /** "Show where photos were taken" (SP6): off until the owner turns it on. */
    suspend fun showLocation(): Boolean = store.run { setting(SHOW_LOCATION).executeAsOneOrNull() } == "true"

    suspend fun setShowLocation(on: Boolean) = store.run { putSetting(SHOW_LOCATION, on.toString()); Unit }

    /** The paired devices that may download originals (SP9). */
    suspend fun originalDevices(): Set<Long> {
        val paired = core.auth.devices().associate { it.id to it.createdAt }
        return store.run { originalDevices().executeAsList() }.filter { paired[it.device_id] == it.paired_at }.mapTo(HashSet()) { it.device_id }
    }

    suspend fun setOriginals(deviceId: Long, allowed: Boolean) {
        val device = core.auth.devices().firstOrNull { it.id == deviceId } ?: throw notFound("devices.error.notFound")
        store.run { if (allowed) allowOriginals(deviceId, device.createdAt) else refuseOriginals(deviceId) }
    }

    suspend fun forgetDevices(ids: Set<Long>) = store.run { transaction { ids.forEach { refuseOriginals(it) } } }

    fun notFound(code: String) = DomainException(code, DomainException.Kind.NOT_FOUND)
    fun badRequest(code: String = "api.error.badRequest") = DomainException(code, DomainException.Kind.BAD_REQUEST)

    companion object {
        private const val CHUNK = 500L
        private const val SHOW_LOCATION = "showLocation"
        const val ALBUM_NOT_FOUND = "photos.error.albumNotFound"
    }
}
