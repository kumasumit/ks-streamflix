package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.AlbumName
import com.ks.streamflix.api.AlbumPhotos
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.PhotoAlbumList
import com.ks.streamflix.api.PhotoDetails
import com.ks.streamflix.api.PhotoFolderList
import com.ks.streamflix.api.PhotoMonths
import com.ks.streamflix.api.PhotoPage
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.api.User
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.http.contentTypeOf
import com.ks.streamflix.server.http.requireAdmin
import com.ks.streamflix.server.http.visibleItem
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.SESSION_AUTH
import io.ktor.http.ContentDisposition
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The plugin's API. */
internal fun Route.photoRoutes(core: Core, photos: PhotoService) {
    fun ApplicationCall.user(): User = principal<SessionPrincipal>()!!.user
    fun ApplicationCall.number(name: String, code: String): Long = parameters[name]?.toLongOrNull() ?: throw photos.notFound(code)
    fun ApplicationCall.albumId() = number("album", PhotoService.ALBUM_NOT_FOUND)
    fun ApplicationCall.limit() = request.queryParameters["limit"]
    fun ApplicationCall.cursor() = request.queryParameters["cursor"]

    /** The photo library `?library=` names, if the user may see it. */
    suspend fun ApplicationCall.library(required: Boolean): Library? {
        val text = request.queryParameters["library"]
            ?: if (required) throw photos.notFound("library.error.notFound") else return null
        return photos.libraries(user()).firstOrNull { it.id == text.toLongOrNull() } ?: throw photos.notFound("library.error.notFound")
    }

    suspend fun ApplicationCall.chosen(): List<Library> = library(required = false)?.let(::listOf) ?: photos.libraries(user())

    /** Whether this request's paired device may download originals. */
    suspend fun ApplicationCall.mayDownload(): Boolean =
        principal<SessionPrincipal>()?.deviceId?.let { it in photos.originalDevices() } == true

    authenticate(SESSION_AUTH) {
        route(PhotosApi.BASE) {
            get("timeline") {
                val ids = call.chosen().map { it.id }
                call.respond(photos.page(call.user(), call.limit(), call.cursor()) { takenAt, itemId, count -> timelinePage(ids, takenAt, itemId, count).executeAsList() })
            }
            get("months") { call.respond(PhotoMonths(photos.months(call.user(), call.chosen().map { it.id }))) }
            get("folders") { call.respond(PhotoFolderList(photos.folders(call.user(), call.chosen()))) }
            get("folders/photos") {
                val library = call.library(required = true)!!
                val folder = call.request.queryParameters["folder"] ?: throw photos.badRequest()
                call.respond<PhotoPage>(photos.folderPage(call.user(), library, folder, call.limit(), call.cursor()))
            }
            get("items/{item}") {
                val item = call.visibleItem(core, call.number("item", "item.error.notFound"))
                val entry = photos.entry(item)
                // Read from the file only while the owner shows locations; never stored (SP6).
                val location = if (item.kind != ItemKind.PHOTO || !photos.showLocation()) null else {
                    val file = core.libraries.fileOf(item.id)
                    withContext(Dispatchers.IO) { PhotoFacts.read(file, withLocation = true).location }
                }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                // A video's own file is never handed out, only played.
                call.respond(PhotoDetails(entry, location, item.kind == ItemKind.PHOTO && call.mayDownload()))
            }
            // The one way a photo's own file leaves the server: to a paired device the owner allowed (SP9).
            get("items/{item}/original") {
                val item = call.visibleItem(core, call.number("item", "item.error.notFound"))
                if (item.kind != ItemKind.PHOTO) throw photos.notFound("item.error.notFound")
                if (!call.mayDownload()) throw DomainException("photos.error.downloadNotAllowed", DomainException.Kind.FORBIDDEN)
                val file = core.libraries.fileOf(item.id)
                // While locations are hidden, a JPEG goes without its own and other files that hold one stay (SP6a).
                val hidden = if (photos.showLocation()) OriginalLocation.Hidden.AsItIs
                    else withContext(Dispatchers.IO) { OriginalLocation.hidden(file) }
                if (hidden == OriginalLocation.Hidden.Refused) {
                    throw DomainException("photos.error.originalHasLocation", DomainException.Kind.FORBIDDEN)
                }
                val name = file.fileName.toString()
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, name).toString(),
                )
                // Revoking the device closes the download.
                core.openStreams.track(call.principal<SessionPrincipal>()!!.deviceId) {
                    if (hidden is OriginalLocation.Hidden.Cleaned) call.respondBytes(hidden.bytes, contentTypeOf(name))
                    else call.respond(LocalPathContent(file, contentTypeOf(name)))
                }
            }
            get("albums") { call.respond(PhotoAlbumList(photos.albums(call.user()))) }
            get("albums/{album}/photos") { call.respond(photos.albumPage(call.user(), call.albumId(), call.limit(), call.cursor())) }
            post("albums") {
                call.requireAdmin()
                call.respond(HttpStatusCode.Created, photos.createAlbum(call.receive<AlbumName>().name))
            }
            put("albums/{album}") {
                call.requireAdmin()
                val id = call.albumId()
                photos.renameAlbum(id, call.receive<AlbumName>().name)
                call.respond(photos.album(call.user(), id))
            }
            delete("albums/{album}") {
                call.requireAdmin()
                photos.deleteAlbum(call.albumId())
                call.respond(HttpStatusCode.NoContent)
            }
            post("albums/{album}/photos") {
                call.requireAdmin()
                val id = call.albumId()
                photos.requireAlbum(id)
                photos.addToAlbum(call.user(), id, call.receive<AlbumPhotos>().itemIds)
                call.respond(photos.album(call.user(), id))
            }
            delete("albums/{album}/photos/{item}") {
                call.requireAdmin()
                photos.removeFromAlbum(call.albumId(), listOf(call.number("item", "item.error.notFound")))
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}
