package com.ks.streamflix.server.http

import com.ks.streamflix.api.ApiError
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.server.domain.StreamKeys
import com.ks.streamflix.api.Credentials
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.ItemList
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.LibraryList
import com.ks.streamflix.api.NewLibrary
import com.ks.streamflix.api.withoutFolders
import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.Session
import com.ks.streamflix.api.StreamLink
import com.ks.streamflix.api.User
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.DEVICE_AUTH
import com.ks.streamflix.server.plugin.SESSION_AUTH
import com.ks.streamflix.server.plugin.SESSION_COOKIE
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing

/**
 * The signed-in user of a request, the token it used, and its paired device (null: a session on this
 * computer, or a [browser] on the browser listener).
 */
data class SessionPrincipal(val user: User, val token: String, val deviceId: Long? = null, val browser: Boolean = false) {
    /** Administration: the owner, on this computer only, never through a paired device or from outside. */
    val admin: Boolean get() = user.owner && deviceId == null && !browser
}

/** A paired device's request, before who watches on it is known ([DEVICE_AUTH]). */
data class DevicePrincipal(val deviceId: Long)

private val LocalCall = io.ktor.util.AttributeKey<Boolean>("streamflix.local")
private val HomePageCall = io.ktor.util.AttributeKey<Boolean>("streamflix.homePage")
private val RemoteCall = io.ktor.util.AttributeKey<Boolean>("streamflix.remote")

/** True when the request came to the remote listener (phase 2, train D; [RemoteListener]). */
val ApplicationCall.isRemote: Boolean get() = attributes.getOrNull(RemoteCall) == true

/**
 * True when the request came to the loopback listener from this computer (plain HTTP: setup,
 * administration, the app's own window); false for the home-network TLS listener.
 */
val ApplicationCall.isLocal: Boolean get() = attributes.getOrNull(LocalCall) == true

/**
 * True when a page a plugin opened to the home network ([PluginContext.openToHomeNetwork]) is being
 * asked for there: on the home-network TLS listener, from a home address, while its gate is open.
 */
val ApplicationCall.isHomeNetworkPage: Boolean get() = attributes.getOrNull(HomePageCall) == true

/** Loopback, link-local and private addresses (RFC 1918, IPv6 unique local): never one from the internet. */
fun homeAddress(address: java.net.InetAddress): Boolean =
    address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress ||
        address is java.net.Inet6Address && (address.address[0].toInt() and 0xfe) == 0xfc

/** Administration (the owner on this computer); everything else answers "owner only". */
fun ApplicationCall.requireAdmin() {
    if (principal<SessionPrincipal>()?.admin != true) throw DomainException("auth.error.ownerOnly", DomainException.Kind.FORBIDDEN)
}

/** Host names a request on the loopback listener may carry (DNS-rebinding protection). */
private fun loopbackHost(host: String?): Boolean {
    val name = host?.lowercase()?.let { h -> if (h.startsWith("[")) h.substringBefore(']') + "]" else h.substringBefore(':') } ?: return false
    return name == "localhost" || name == "127.0.0.1" || name == "[::1]"
}

private fun loopbackAddress(address: String): Boolean =
    runCatching { java.net.InetAddress.getByName(address).isLoopbackAddress }.getOrDefault(false)

/**
 * The one door from another computer to anything but the API. The home-network listener is named,
 * never "not the loopback one": a later listener (phase 2, train D: remote access) must not pass.
 */
private fun ApplicationCall.opensToHome(core: Core, path: String, networkPort: Int): Boolean =
    request.local.localPort == networkPort &&
        runCatching { homeAddress(java.net.InetAddress.getByName(request.local.remoteAddress)) }.getOrDefault(false) &&
        core.homeNetworkPages.any { path in it.paths && it.open() }

/** The token of a request: `Authorization: Bearer <token>`, or the browser pages' cookie. */
fun ApplicationCall.sessionToken(): String? =
    request.headers[HttpHeaders.Authorization]?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
        ?.substring(7)?.trim()?.ifEmpty { null }
        ?: request.cookies[SESSION_COOKIE]?.ifEmpty { null }

/**
 * Installs the core: JSON, errors, sign-in, byte ranges, and the API; then the plugins' routes. With
 * [remote] or [browser], for that listener's own server: nothing passes but what the listener
 * admits, and there are no pairing routes at all.
 */
fun Application.coreModule(
    core: Core, pluginRoutes: List<Route.() -> Unit>, localPort: () -> Int, networkPort: () -> Int,
    remote: RemoteListener? = null, browser: BrowserListener? = null,
) {
    // Which listener a request came to (specs/plan-phase1-security.md): the loopback one serves this
    // computer only (setup, administration, pages); the TLS one serves paired devices the API only,
    // and the pages a plugin has opened to the home network (specs/network-admin.md).
    intercept(io.ktor.server.application.ApplicationCallPipeline.Setup) {
        val call = context
        if (browser != null) {
            call.markBrowser()
            if (!browser.admit(call, core.browserRoutes)) finish()
            return@intercept
        }
        if (remote != null) {
            call.attributes.put(RemoteCall, true)
            if (!remote.admit(call, core.remoteRoutes)) finish()
            return@intercept
        }
        val local = call.request.local.localPort == localPort() && loopbackAddress(call.request.local.remoteAddress)
        call.attributes.put(LocalCall, local)
        val path = call.request.local.uri.substringBefore('?')
        if (local) {
            if (!loopbackHost(call.request.headers[HttpHeaders.Host])) {
                call.respond(HttpStatusCode.Forbidden, ApiError("auth.error.host"))
                finish()
            }
        } else if (call.opensToHome(core, path, networkPort())) {
            call.attributes.put(HomePageCall, true)
        } else if (!path.startsWith(ApiV1.BASE + "/") || path == ApiV1.SETUP || path == ApiV1.LOGIN) {
            // Setup, password sign-in and the pages exist only on the server computer.
            val code = if (path == ApiV1.LOGIN || path == ApiV1.SETUP) "auth.error.pairDevice" else "auth.error.serverComputer"
            call.respond(if (path.startsWith(ApiV1.BASE)) HttpStatusCode.Forbidden else HttpStatusCode.NotFound, ApiError(code))
            finish()
        }
    }
    install(ContentNegotiation) { json(ApiV1.json) }
    install(PartialContent)
    install(StatusPages) {
        exception<DomainException> { call, e -> call.respond(e.kind.status(), ApiError(e.code)) }
        exception<BadRequestException> { call, _ -> call.respond(HttpStatusCode.BadRequest, ApiError("api.error.badRequest")) }
    }
    install(Authentication) {
        provider(SESSION_AUTH) {
            authenticate { context ->
                // On the browser listener only its own sign-in counts, which its admission checked.
                if (context.call.isBrowser) {
                    val visitor = context.call.browserVisitor
                    if (visitor != null) {
                        context.principal(SessionPrincipal(visitor.user, "", browser = true))
                    } else {
                        context.challenge(SESSION_AUTH, AuthenticationFailedCause.NoCredentials) { challenge, call ->
                            call.respond(HttpStatusCode.Unauthorized, ApiError("auth.error.signIn"))
                            challenge.complete()
                        }
                    }
                    return@authenticate
                }
                val token = context.call.sessionToken()
                // On the home network only a paired device's credential counts; sessions live on this computer.
                val usable = token?.takeIf { context.call.isLocal || it.startsWith(PairingApi.CREDENTIAL_PREFIX) }
                val found = usable?.let { core.auth.principal(it) }
                val viewers = core.deviceViewers
                if (found != null && found.deviceId != null && viewers != null) {
                    // Device and profile together: the profile session decides who watches.
                    val user = viewers.viewer(found.deviceId, context.call.request.headers[ProfilesApi.SESSION_HEADER])
                    if (user != null) {
                        context.principal(SessionPrincipal(user, usable, found.deviceId))
                    } else {
                        // "Invalid", not "no credentials": pages with optional sign-in refuse it too.
                        context.challenge(SESSION_AUTH, AuthenticationFailedCause.InvalidCredentials) { challenge, call ->
                            call.respond(HttpStatusCode.Forbidden, ApiError(ProfilesApi.SELECT_ERROR))
                            challenge.complete()
                        }
                    }
                } else if (found != null) {
                    context.principal(SessionPrincipal(found.user, usable, found.deviceId))
                } else {
                    // "No credentials" also for an expired token, so pages with optional sign-in
                    // simply see no user; the API answers 401.
                    context.challenge(SESSION_AUTH, AuthenticationFailedCause.NoCredentials) { challenge, call ->
                        call.respond(HttpStatusCode.Unauthorized, ApiError("auth.error.signIn"))
                        challenge.complete()
                    }
                }
            }
        }
        provider(DEVICE_AUTH) {
            authenticate { context ->
                val token = context.call.sessionToken()
                    ?.takeIf { !context.call.isBrowser && it.startsWith(PairingApi.CREDENTIAL_PREFIX) }
                val deviceId = token?.let { core.auth.principal(it) }?.deviceId
                if (deviceId != null) {
                    context.principal(DevicePrincipal(deviceId))
                } else {
                    context.challenge(DEVICE_AUTH, AuthenticationFailedCause.NoCredentials) { challenge, call ->
                        call.respond(HttpStatusCode.Unauthorized, ApiError("auth.error.signIn"))
                        challenge.complete()
                    }
                }
            }
        }
    }
    routing {
        apiRoutes(core)
        if (remote == null && browser == null) pairingRoutes(core)
        pluginRoutes.forEach { it() }
    }
}

private fun DomainException.Kind.status() = when (this) {
    DomainException.Kind.BAD_REQUEST -> HttpStatusCode.BadRequest
    DomainException.Kind.UNAUTHORIZED -> HttpStatusCode.Unauthorized
    DomainException.Kind.FORBIDDEN -> HttpStatusCode.Forbidden
    DomainException.Kind.NOT_FOUND -> HttpStatusCode.NotFound
    DomainException.Kind.CONFLICT -> HttpStatusCode.Conflict
    DomainException.Kind.TOO_MANY -> HttpStatusCode.TooManyRequests
}

private fun ApplicationCall.user(): User = principal<SessionPrincipal>()!!.user

/**
 * The item [id] if the signed-in user may see it, else "not found". For plugins' routes inside
 * `authenticate(SESSION_AUTH)`, so every plugin keeps the same access rules as the core.
 */
suspend fun ApplicationCall.visibleItem(core: Core, id: Long): com.ks.streamflix.api.Item = core.access.item(user(), id)

private fun ApplicationCall.requireOwner() = requireAdmin()

/** The `displayName` of a `PUT /libraries/{id}/name` body: null only for an explicit `null`; a missing or non-text field is a bad request (SF-089). */
private fun displayNameOf(body: String): String? {
    val json = runCatching { ApiV1.json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: throw BadRequestException("The body is not a JSON object")
    val value = json["displayName"] ?: throw BadRequestException("displayName is missing")
    if (value is JsonNull) return null
    return (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw BadRequestException("displayName is not text")
}

private fun ApplicationCall.longParam(name: String): Long =
    parameters[name]?.toLongOrNull() ?: throw DomainException("common.error.notFound", DomainException.Kind.NOT_FOUND)

private fun Route.apiRoutes(core: Core) {
    get(ApiV1.INFO) { call.respond(core.info()) }

    post(ApiV1.SETUP) {
        val body = call.receive<Credentials>()
        core.auth.createOwner(body.name, body.password)
        val (token, user) = core.auth.signIn(body.name, body.password, call.request.origin.remoteAddress)
        call.respond(HttpStatusCode.Created, Session(token, user))
    }

    post(ApiV1.LOGIN) {
        val body = call.receive<Credentials>()
        val (token, user) = core.auth.signIn(body.name, body.password, call.request.origin.remoteAddress)
        call.respond(Session(token, user))
    }

    authenticate(SESSION_AUTH) {
        post(ApiV1.LOGOUT) {
            core.auth.signOut(call.principal<SessionPrincipal>()!!.token)
            call.respond(HttpStatusCode.NoContent)
        }

        route(ApiV1.LIBRARIES) {
            get {
                // Kinds an older app cannot read are listed only when it asks (`include=photos&include=songs`).
                val include = call.request.queryParameters.getAll("include").orEmpty()
                val libraries = core.access.visibleLibraries(call.user()).filter {
                    when (it.kind) {
                        LibraryKind.MOVIES, LibraryKind.SHOWS -> true
                        LibraryKind.PHOTOS -> "photos" in include
                        LibraryKind.SONGS -> "songs" in include
                        LibraryKind.MUSIC_VIDEOS -> "musicVideos" in include
                        LibraryKind.DOCUMENTS -> "documents" in include
                    }
                }
                // The server's folder paths are the owner's alone (SF-088).
                call.respond(LibraryList(if (call.user().owner) libraries else libraries.map { it.withoutFolders() }))
            }
            post {
                call.requireOwner()
                val body = call.receive<NewLibrary>()
                call.respond(HttpStatusCode.Created, core.libraries.addLibrary(body.name, body.kind, body.folders))
            }
            get("{id}") {
                val library = core.libraries.library(call.longParam("id"))
                if (!core.access.allows(call.user(), library)) throw DomainException("library.error.notFound", DomainException.Kind.NOT_FOUND)
                call.respond(if (call.user().owner) library else library.withoutFolders())
            }
            delete("{id}") {
                call.requireOwner()
                core.libraries.removeLibrary(call.longParam("id"))
                call.respond(HttpStatusCode.NoContent)
            }
            put("{id}/name") {
                call.requireOwner()
                // The name must be in the body: only an explicit `"displayName": null` goes back to the default (SF-089).
                call.respond(core.libraries.renameLibrary(call.longParam("id"), displayNameOf(call.receiveText())))
            }
            post("{id}/scan") {
                call.requireOwner()
                call.respond(core.libraries.scan(call.longParam("id")))
            }
        }

        route(ApiV1.ITEMS) {
            get {
                val library = call.request.queryParameters["library"]?.toLongOrNull()
                    ?: throw DomainException("library.error.notFound", DomainException.Kind.NOT_FOUND)
                call.respond(ItemList(core.access.visibleItems(call.user(), core.libraries.library(library))))
            }
            get("{id}") { call.respond(call.visibleItem(core, call.longParam("id"))) }
            get("{id}/details") {
                val id = call.longParam("id")
                call.respond(core.details.details(call.visibleItem(core, id), core.libraries.fileOf(id)))
            }
            get("{id}/image/{kind}") {
                val id = call.longParam("id")
                val kind = ImageKind.entries.firstOrNull { it.name.equals(call.parameters["kind"], ignoreCase = true) }
                    ?: throw DomainException("common.error.notFound", DomainException.Kind.NOT_FOUND)
                val width = call.request.queryParameters["width"]?.toIntOrNull()?.coerceIn(32, 4096) ?: 480
                val image = core.details.image(call.visibleItem(core, id), core.libraries.fileOf(id), kind, width)
                    ?: throw DomainException("common.error.notFound", DomainException.Kind.NOT_FOUND)
                call.response.header(HttpHeaders.CacheControl, "private, max-age=86400")
                call.respond(LocalPathContent(image, ContentType.Image.JPEG))
            }
            post("{id}/link") {
                val id = call.longParam("id")
                call.visibleItem(core, id).also(::noOriginalPhoto)
                val principal = call.principal<SessionPrincipal>()!!
                val holder = principal.deviceId?.let { StreamKeys.Holder.OfDevice(it, principal.user.id.takeIf { core.deviceViewers != null }) }
                    ?: StreamKeys.Holder.OfUser(principal.user.id)
                val (key, expires) = core.streamKeys.create(id, holder)
                call.respond(StreamLink("${ApiV1.stream(id)}?key=$key", expires))
            }
        }
    }

    // A stream needs a session, or a stream link's key for this item (for players that cannot send the header).
    authenticate(SESSION_AUTH, optional = true) {
        get("${ApiV1.ITEMS}/{id}/stream") {
            val id = call.longParam("id")
            val viewer = call.streamViewer(core, id)
            val item = core.libraries.item(id).also(::noOriginalPhoto)
            val file = core.libraries.fileOf(id)
            val type = contentTypeOf(file.fileName.toString())
            // A video among photos goes out without what its file says about itself (SP6).
            val content = if (item.kind != ItemKind.VIDEO) LocalPathContent(file, type)
            else core.photoVideos?.of(file, type) ?: throw DomainException("item.error.notFound", DomainException.Kind.NOT_FOUND)
            call.response.header(HttpHeaders.CacheControl, "private, max-age=3600")
            call.response.header("X-Content-Type-Options", "nosniff")
            // issue: SF-097 — untrusted documents/HTML/XML/SVG must never run inline scripts in a session-authenticated origin.
            if (isUntrustedActiveContent(item.kind, type)) {
                call.response.header("Content-Security-Policy", "sandbox")
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, safeDispositionName(file.fileName.toString())).toString(),
                )
            }
            // Byte ranges (seeking) come from the PartialContent plugin; revoking the device closes it.
            core.openStreams.track(viewer.deviceId) {
                core.streaming.serving { call.respond(content) }
            }
        }
    }
}

/**
 * Who may watch item [id] in this request: the signed-in principal, or the holder of the link's
 * `key` (a device still paired, a user still there), checked against the access rules now.
 */
suspend fun ApplicationCall.streamViewer(core: Core, id: Long): com.ks.streamflix.server.domain.Principal {
    principal<SessionPrincipal>()?.let { p ->
        core.access.item(p.user, id)
        return com.ks.streamflix.server.domain.Principal(p.user, p.deviceId)
    }
    val key = request.queryParameters["key"] ?: throw DomainException("auth.error.signIn", DomainException.Kind.UNAUTHORIZED)
    val viewer = when (val holder = core.streamKeys.holderOf(id, key)) {
        is StreamKeys.Holder.OfDevice -> core.deviceViewer(holder.deviceId, holder.userId)
        is StreamKeys.Holder.OfUser -> runCatching { core.auth.user(holder.userId) }.getOrNull()?.let { com.ks.streamflix.server.domain.Principal(it, null) }
        null -> null
    } ?: throw DomainException("auth.error.signIn", DomainException.Kind.UNAUTHORIZED)
    // A device's link is good only on the home network; a session's only on this computer.
    if ((viewer.deviceId == null) != isLocal) throw DomainException("auth.error.signIn", DomainException.Kind.UNAUTHORIZED)
    core.access.item(viewer.user, id)
    return viewer
}

/**
 * A photo's own file is never sent: it carries where it was taken (specs/plan-songs-photos.md, SP6
 * and SP9). Apps and browsers get the resized picture, which has none of that.
 */
private fun noOriginalPhoto(item: Item) {
    if (item.kind == ItemKind.PHOTO) throw DomainException("item.error.notFound", DomainException.Kind.NOT_FOUND)
}

private fun isUntrustedActiveContent(kind: ItemKind, type: ContentType): Boolean =
    kind == ItemKind.DOCUMENT ||
        type.match(ContentType.Text.Html) ||
        type.match(ContentType.Application.Xml) ||
        type.match(ContentType.Text.Xml) ||
        type.contentSubtype.contains("svg")

private fun safeDispositionName(fileName: String): String =
    fileName.filter { !it.isISOControl() && it != '"' && it != '\\' }.ifBlank { "download" }

/** The MIME type of a video, photo or song file, by its extension. */
fun contentTypeOf(fileName: String): ContentType = when (fileName.substringAfterLast('.', "").lowercase()) {
    "mp4", "m4v" -> ContentType("video", "mp4")
    "mkv" -> ContentType("video", "x-matroska")
    "webm" -> ContentType("video", "webm")
    "mov" -> ContentType("video", "quicktime")
    "avi" -> ContentType("video", "x-msvideo")
    "ts", "m2ts", "mts" -> ContentType("video", "mp2t")
    "wmv" -> ContentType("video", "x-ms-wmv")
    "mpg", "mpeg" -> ContentType("video", "mpeg")
    "flv" -> ContentType("video", "x-flv")
    "ogv" -> ContentType("video", "ogg")
    "3gp" -> ContentType("video", "3gpp")
    "jpg", "jpeg" -> ContentType.Image.JPEG
    "png" -> ContentType.Image.PNG
    "gif" -> ContentType.Image.GIF
    "bmp" -> ContentType("image", "bmp")
    "mp3" -> ContentType("audio", "mpeg")
    "m4a" -> ContentType("audio", "mp4")
    "aac" -> ContentType("audio", "aac")
    "flac" -> ContentType("audio", "flac")
    "ogg", "opus" -> ContentType("audio", "ogg")
    "wav" -> ContentType("audio", "wav")
    "pdf" -> ContentType.Application.Pdf
    "txt", "log", "md" -> ContentType.Text.Plain
    "csv" -> ContentType.Text.CSV
    "json" -> ContentType.Application.Json
    "xml" -> ContentType.Application.Xml
    "html", "htm" -> ContentType.Text.Html
    "zip" -> ContentType.Application.Zip
    "doc" -> ContentType("application", "msword")
    "docx" -> ContentType("application", "vnd.openxmlformats-officedocument.wordprocessingml.document")
    "xls" -> ContentType("application", "vnd.ms-excel")
    "xlsx" -> ContentType("application", "vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    "ppt" -> ContentType("application", "vnd.ms-powerpoint")
    "pptx" -> ContentType("application", "vnd.openxmlformats-officedocument.presentationml.presentation")
    "epub" -> ContentType("application", "epub+zip")
    else -> ContentType.Application.OctetStream
}
