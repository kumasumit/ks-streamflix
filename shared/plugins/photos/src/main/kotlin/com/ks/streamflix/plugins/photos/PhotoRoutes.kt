package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.AlbumName
import com.ks.streamflix.api.AlbumPhotos
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.PhotoAlbum
import com.ks.streamflix.api.PhotoAlbumList
import com.ks.streamflix.api.PhotoEntry
import com.ks.streamflix.api.PhotoFolder
import com.ks.streamflix.api.PhotoFolderList
import com.ks.streamflix.api.PhotoMonth
import com.ks.streamflix.api.PhotoMonths
import com.ks.streamflix.api.PhotoPage
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.api.User
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.http.requireAdmin
import com.ks.streamflix.server.http.visibleItem
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.SESSION_AUTH
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/** The plugin's API. Every answer holds only what the signed-in user may see and what is available. */
internal fun Route.photoRoutes(core: Core, store: PhotoStore, index: PhotoIndex, clock: () -> Long) {
    fun notFound(code: String) = DomainException(code, DomainException.Kind.NOT_FOUND)
    fun badRequest(code: String = "api.error.badRequest") = DomainException(code, DomainException.Kind.BAD_REQUEST)
    fun ApplicationCall.user(): User = principal<SessionPrincipal>()!!.user
    fun ApplicationCall.number(name: String, code: String): Long = parameters[name]?.toLongOrNull() ?: throw notFound(code)

    suspend fun photoLibraries(user: User) = core.access.visibleLibraries(user).filter { it.kind == LibraryKind.PHOTOS }

    /** The photo library `?library=` names, if the user may see it. */
    suspend fun ApplicationCall.library(required: Boolean): Library? {
        val text = request.queryParameters["library"] ?: if (required) throw notFound("library.error.notFound") else return null
        return photoLibraries(user()).firstOrNull { it.id == text.toLongOrNull() } ?: throw notFound("library.error.notFound")
    }

    /** One request's view: the items of the libraries it touches, each library read once. */
    class View(val user: User) {
        private val items = HashMap<Long, Map<Long, Item>>()

        suspend fun item(itemId: Long, libraryId: Long): Item? {
            val library = items[libraryId] ?: run {
                val listed = runCatching { core.libraries.library(libraryId) }.getOrNull()
                    ?.takeIf { it.kind == LibraryKind.PHOTOS && core.access.allows(user, it) }
                val found = if (listed == null) emptyMap()
                else core.libraries.items(libraryId).filter { it.kind == ItemKind.PHOTO && it.available }.associateBy { it.id }
                found.also { items[libraryId] = it }
            }
            return library[itemId]?.takeIf { core.access.allows(user, it) }
        }
    }

    /**
     * One page: [query] gives the rows after a (date, id), newest first; rows the user may not see are
     * passed over until the page is full.
     */
    suspend fun ApplicationCall.page(query: PhotosQueries.(takenAt: String, itemId: Long, count: Long) -> List<Photo>): PhotoPage {
        val limit = request.queryParameters["limit"]?.let { it.toIntOrNull()?.takeIf { n -> n > 0 } ?: throw badRequest() }
            ?.coerceAtMost(PhotosApi.MAX_LIMIT) ?: PhotosApi.DEFAULT_LIMIT
        // The cursor is the last photo given: its date and id. "~" sorts after every date.
        var after = request.queryParameters["cursor"]?.let { cursor ->
            val id = cursor.substringAfterLast('_').toLongOrNull() ?: throw badRequest()
            cursor.substringBeforeLast('_') to id
        } ?: ("~" to Long.MAX_VALUE)
        val view = View(user())
        val found = mutableListOf<PhotoEntry>()
        while (found.size <= limit) {
            val rows = store.run { query(after.first, after.second, CHUNK) }
            for (row in rows) {
                val item = view.item(row.item_id, row.library_id) ?: continue
                found += PhotoEntry(item, row.taken_at, row.width?.toInt(), row.height?.toInt())
                if (found.size > limit) break
            }
            if (rows.size < CHUNK) break
            after = rows.last().let { it.taken_at to it.item_id }
        }
        val shown = found.take(limit)
        return PhotoPage(shown, shown.lastOrNull()?.takeIf { found.size > limit }?.let { "${it.takenAt}_${it.item.id}" })
    }

    /** The made albums, as [user] sees them; others than the owner never see an album with nothing in it for them. */
    suspend fun albums(view: View): List<PhotoAlbum> {
        val (albums, members) = store.run { albums().executeAsList() to memberships().executeAsList() }
        val byAlbum = members.groupBy { it.album_id }
        return albums.mapNotNull { album ->
            val visible = byAlbum[album.id].orEmpty().filter { view.item(it.item_id, it.library_id) != null }
            if (visible.isEmpty() && !view.user.owner) null
            else PhotoAlbum(album.id, album.name, visible.size, visible.firstOrNull()?.item_id)
        }
    }

    suspend fun ApplicationCall.albumId(): Long {
        val id = number("album", ALBUM_NOT_FOUND)
        store.run { albumById(id).executeAsOneOrNull() } ?: throw notFound(ALBUM_NOT_FOUND)
        return id
    }

    suspend fun ApplicationCall.albumName(): String =
        receive<AlbumName>().name.trim().takeIf { it.isNotEmpty() && it.length <= 100 } ?: throw badRequest("photos.error.albumName")

    suspend fun album(user: User, id: Long) = albums(View(user)).first { it.id == id }

    authenticate(SESSION_AUTH) {
        route(PhotosApi.BASE) {
            get("timeline") {
                val ids = call.library(required = false)?.let { listOf(it.id) } ?: photoLibraries(call.user()).map { it.id }
                call.respond(call.page { takenAt, itemId, count -> timelinePage(ids, takenAt, itemId, count).executeAsList() })
            }
            get("months") {
                val ids = call.library(required = false)?.let { listOf(it.id) } ?: photoLibraries(call.user()).map { it.id }
                val view = View(call.user())
                val months = LinkedHashMap<String, Int>()
                for (row in store.run { inLibraries(ids).executeAsList() }) {
                    if (view.item(row.item_id, row.library_id) == null) continue
                    months.merge(row.taken_at.take(7), 1, Int::plus)
                }
                call.respond(PhotoMonths(months.map { PhotoMonth(it.key, it.value) }))
            }
            get("folders") {
                val chosen = call.library(required = false)?.let { listOf(it) } ?: photoLibraries(call.user())
                val view = View(call.user())
                val names = chosen.associate { it.id to it.name }
                // Newest first, so each folder's first photo is its cover.
                val rows = store.run { inLibraries(names.keys).executeAsList() }.filter { view.item(it.item_id, it.library_id) != null }
                val folders = rows.groupBy { it.library_id to it.folder }.map { (key, photos) ->
                    val (library, folder) = key
                    val name = folder.substringAfterLast('/').ifEmpty { names.getValue(library) }
                    PhotoFolder(library, folder, name, photos.size, photos.first().item_id)
                }
                call.respond(PhotoFolderList(folders.sortedWith(compareBy({ it.libraryId }, { it.folder.lowercase() }))))
            }
            get("folders/photos") {
                val library = call.library(required = true)!!
                // Only compared with stored folder names, never used as a file path.
                val folder = call.request.queryParameters["folder"] ?: throw badRequest()
                val page = call.page { takenAt, itemId, count -> folderPage(library.id, folder, takenAt, itemId, count).executeAsList() }
                if (page.photos.isEmpty() && call.request.queryParameters["cursor"] == null) throw notFound(ALBUM_NOT_FOUND)
                call.respond(page)
            }
            get("albums") { call.respond(PhotoAlbumList(albums(View(call.user())))) }
            get("albums/{album}/photos") {
                val id = call.albumId()
                if (albums(View(call.user())).none { it.id == id }) throw notFound(ALBUM_NOT_FOUND)
                call.respond(call.page { takenAt, itemId, count -> albumPage(id, takenAt, itemId, count).executeAsList() })
            }
            post("albums") {
                call.requireAdmin()
                val name = call.albumName()
                val id = store.run { transactionWithResult { insertAlbum(name, clock()); lastId().executeAsOne() } }
                call.respond(HttpStatusCode.Created, PhotoAlbum(id, name, 0))
            }
            put("albums/{album}") {
                call.requireAdmin()
                val id = call.albumId()
                val name = call.albumName()
                store.run { renameAlbum(name, id) }
                call.respond(album(call.user(), id))
            }
            delete("albums/{album}") {
                call.requireAdmin()
                val id = call.albumId()
                store.run { deleteAlbum(id) }
                call.respond(HttpStatusCode.NoContent)
            }
            post("albums/{album}/photos") {
                call.requireAdmin()
                val id = call.albumId()
                val ids = call.receive<AlbumPhotos>().itemIds
                if (ids.size > PhotosApi.MAX_ADD) throw badRequest()
                // All are checked before any is added.
                val items = ids.map { call.visibleItem(core, it) }
                for (item in items) {
                    if (item.kind != ItemKind.PHOTO) throw notFound("item.error.notFound")
                    if (!index.ensure(item)) throw notFound("item.error.missing")
                }
                store.run { transaction { items.forEach { addToAlbum(id, it.id) } } }
                call.respond(album(call.user(), id))
            }
            delete("albums/{album}/photos/{item}") {
                call.requireAdmin()
                val id = call.albumId()
                val item = call.number("item", "item.error.notFound")
                store.run { removeFromAlbum(id, item) }
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

private const val CHUNK = 500L
private const val ALBUM_NOT_FOUND = "photos.error.albumNotFound"
