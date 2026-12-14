package com.ks.streamflix.plugins.users

import com.ks.streamflix.server.plugin.fileBytes
import com.ks.streamflix.server.plugin.StoredSetting
import com.ks.streamflix.server.plugin.StoredData
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Device
import com.ks.streamflix.api.DeviceName
import com.ks.streamflix.api.DevicePermissions
import com.ks.streamflix.api.DeviceProfiles
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.NewUser
import com.ks.streamflix.api.PasswordChange
import com.ks.streamflix.api.ProfileList
import com.ks.streamflix.api.ProfilePin
import com.ks.streamflix.api.ProfileSelect
import com.ks.streamflix.api.ProfileNames
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.api.Trains
import com.ks.streamflix.api.User
import com.ks.streamflix.api.UserList
import com.ks.streamflix.api.UserSettings
import com.ks.streamflix.api.UserUpdate
import com.ks.streamflix.api.UsersApi
import com.ks.streamflix.server.domain.AccessPolicy
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.Passwords
import com.ks.streamflix.server.http.DevicePrincipal
import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.http.fromThisServer
import com.ks.streamflix.server.http.isCsrfToken
import com.ks.streamflix.server.http.postedForm
import com.ks.streamflix.server.http.withCsrf
import com.ks.streamflix.server.lang.Language
import com.ks.streamflix.server.lang.Strings
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.DEVICE_AUTH
import com.ks.streamflix.server.plugin.LANG_COOKIE
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.SESSION_AUTH
import com.ks.streamflix.server.plugin.ServerPlugin
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.contentType
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Age certifications, as written in many countries, turned into the age they are for. */
object Certifications {
    private val ages: Map<String, Int> = buildMap {
        listOf("G", "U", "TV-Y", "TV-G", "0", "ALL", "A.L.", "FSK 0", "TP").forEach { put(it, 0) }
        listOf("TV-Y7", "7", "6", "FSK 6").forEach { put(it, 7) }
        listOf("PG", "TV-PG", "8", "10").forEach { put(it, 10) }
        listOf("12", "12A", "UA", "U/A", "UA 13+", "11", "FSK 12").forEach { put(it, 12) }
        listOf("PG-13", "13", "TV-14", "14").forEach { put(it, 14) }
        listOf("15", "16", "FSK 16").forEach { put(it, 16) }
        listOf("R", "TV-MA", "17").forEach { put(it, 17) }
        listOf("18", "NC-17", "A", "R18", "X", "FSK 18", "S").forEach { put(it, 18) }
    }

    /** The age for a certification, or null when it is not known. */
    fun age(certification: String?): Int? {
        val c = certification?.trim()?.uppercase()?.removePrefix("RATED ")?.ifEmpty { null } ?: return null
        return ages[c] ?: c.removeSuffix("+").toIntOrNull()?.takeIf { it in 0..21 }
    }
}

/**
 * Plugin `users`: the owner adds users, chooses the libraries each one sees and an age limit (from
 * the items' certifications, read by the metadata plugins). The rules are an access policy, so the
 * core and every plugin keep them. Each user can change their own password.
 *
 * With [profiles] (phase 2, train B; specs/viewing-profiles.md) the users are viewing profiles: a
 * paired device chooses one it may use, with its PIN if it has one, and every request it makes
 * then counts as that profile's.
 */
class UsersPlugin(
    private val profiles: Boolean = Trains.B,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pinIterations: Int = Passwords.DEFAULT_ITERATIONS,
) : ServerPlugin {
    override val id = "users"

    override fun storedData(dir: java.nio.file.Path, secrets: com.ks.streamflix.secrets.ProtectedSecrets?) = StoredData(
        settings = listOf(
            StoredSetting("rules.json") { fileBytes(dir.resolve("rules.json")) },
            // PIN hashes stay out of an unencrypted copy.
            StoredSetting("profiles.json") { all ->
                fileBytes(dir.resolve("profiles.json"))?.let { if (all) it else Profiles.withoutPins(it) }
            },
            StoredSetting("avatars.json") { Avatars.exportForBackup(dir) },
            StoredSetting(DisplayNames.FILE) { fileBytes(dir.resolve(DisplayNames.FILE)) },
        ),
        replaced = listOf("avatars"),
    )

    @Serializable
    private data class Rules(val libraries: List<Long>? = null, val maxAge: Int? = null, val blockUnrated: Boolean = false)

    @Serializable
    private data class AvatarPresetBody(val preset: String)

    override fun install(context: PluginContext) {
        val core = context.core
        val file = context.dataDir.resolve("rules.json").also { Files.createDirectories(it.parent) }
        val rules = ConcurrentHashMap<Long, Rules>()
        if (file.exists()) runCatching { ApiV1.json.decodeFromString<Map<Long, Rules>>(file.readText()) }.getOrNull()?.let(rules::putAll)
        fun save() = synchronized(rules) { file.writeText(ApiV1.json.encodeToString(rules.toMap())) }
        // Item ages, read once from the metadata plugins and forgotten after every scan.
        val ages = ConcurrentHashMap<Long, Int>()
        val unknown = -1
        core.libraries.onScanned { _, _ -> ages.clear() }

        context.addAccessPolicy(object : AccessPolicy {
            override suspend fun allowsLibrary(user: User, library: Library): Boolean =
                rules[user.id]?.libraries?.contains(library.id) ?: true

            override suspend fun allowsItem(user: User, item: Item): Boolean {
                // Photos, phone videos and songs have no age rating: only access to their library decides (specs/plan-songs-photos.md, SP5a).
                if (item.kind != ItemKind.MOVIE && item.kind != ItemKind.EPISODE) return true
                val r = rules[user.id] ?: return true
                val max = r.maxAge ?: return true
                val age = ages.getOrPut(item.id) { Certifications.age(runCatching { core.itemDetails(item).certification }.getOrNull()) ?: unknown }
                return if (age == unknown) !r.blockUnrated else age <= max
            }
        })

        val avatars = Avatars(core, context.dataDir)
        val names = DisplayNames(core, context.dataDir.resolve(DisplayNames.FILE), clock)
        val viewing = if (profiles) {
            Profiles(core, context.dataDir.resolve("profiles.json"), clock, pinIterations, avatars::versionOf, names::of) { user ->
                ProfileNames.isKids(user.owner, rules[user.id]?.maxAge)
            }
        } else null
        viewing?.let(context::setDeviceViewers)
        // A profile needs no password: it gets one nobody knows (browser sign-in stays closed to it).
        suspend fun add(name: String, password: String) =
            core.auth.addUser(name, if (viewing != null && password.isEmpty()) Passwords.newToken() else password)

        suspend fun settings(user: User) = rules[user.id].let {
            UserSettings(user.id, user.name, user.owner, it?.libraries, it?.maxAge, it?.blockUnrated ?: false, avatars.versionOf(user.id), names.of(user.id))
        }
        suspend fun apply(id: Long, libraries: List<Long>?, maxAge: Int?, blockUnrated: Boolean) {
            if (core.auth.user(id).owner) return // the owner sees everything
            rules[id] = Rules(libraries?.distinct(), maxAge?.coerceIn(0, 21), blockUnrated)
            save()
        }
        suspend fun remove(id: Long) {
            core.auth.removeUser(id)
            rules.remove(id)
            save()
            viewing?.forget(id)
            avatars.forget(id)
            names.forget(id)
        }

        context.addAdminPage(if (profiles) "profiles.page.title" else "users.page.title", "/plugins/users")
        val strings = context.strings
        // Choosing who watches, also away from home (phase 2, train D). No password and nothing of
        // the administrator's answers there.
        if (viewing != null) {
            context.openToRemote(
                "GET ${ProfilesApi.BASE}",
                "POST ${ProfilesApi.BASE}/{id}/session",
                "DELETE ${ProfilesApi.SESSION}",
                "GET ${ProfilesApi.BASE}/{id}/avatar",
            )
        }
        context.routes {
            avatarReadRoute(viewing, avatars)
            if (viewing != null) profileRoutes(core, viewing, avatars)
            authenticate(SESSION_AUTH) {
                route(UsersApi.BASE) {
                    put("me/password") {
                        val me = call.principal<SessionPrincipal>()!!.user
                        val body = call.receive<PasswordChange>()
                        if (!core.auth.checkPassword(me.id, body.current)) throw DomainException("users.error.wrongPassword", DomainException.Kind.FORBIDDEN)
                        core.auth.setPassword(me.id, body.new)
                        call.respond(HttpStatusCode.NoContent)
                    }
                    get {
                        call.requireOwner()
                        call.respond(UserList(core.auth.users().map { settings(it) }))
                    }
                    post {
                        call.requireOwner()
                        val body = call.receive<NewUser>()
                        val user = add(body.name, body.password)
                        apply(user.id, body.libraries, body.maxAge, body.blockUnrated)
                        call.respond(HttpStatusCode.Created, settings(user))
                    }
                    put("{id}") {
                        call.requireOwner()
                        val id = call.parameters["id"]?.toLongOrNull() ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND)
                        val body = call.receive<UserUpdate>()
                        // Checked first: a refused name changes nothing.
                        body.displayNames?.let { names.set(id, it) }
                        apply(id, body.libraries, body.maxAge, body.blockUnrated)
                        body.password?.takeIf { it.isNotEmpty() }?.let { core.auth.setPassword(id, it) }
                        call.respond(settings(core.auth.user(id)))
                    }
                    delete("{id}") {
                        call.requireOwner()
                        remove(call.parameters["id"]?.toLongOrNull() ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND))
                        call.respond(HttpStatusCode.NoContent)
                    }
                }
                put("${ProfilesApi.BASE}/{id}/avatar") {
                    call.requireOwner()
                    val id = call.parameters["id"]?.toLongOrNull() ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND)
                    if (call.request.contentType().match(ContentType.Application.Json)) {
                        val preset = call.receive<AvatarPresetBody>().preset
                        avatars.setPreset(id, preset)
                    } else {
                        val raw = withContext(Dispatchers.IO) { readBounded(call.receiveChannel().toInputStream(), Avatars.MAX_BYTES + 1) }
                        avatars.setUpload(id, raw)
                    }
                    call.respond(settings(core.auth.user(id)))
                }
                delete("${ProfilesApi.BASE}/{id}/avatar") {
                    call.requireOwner()
                    val id = call.parameters["id"]?.toLongOrNull() ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND)
                    avatars.remove(id)
                    call.respond(HttpStatusCode.NoContent)
                }
            }
            // The owner's page in the browser.
            authenticate(SESSION_AUTH, optional = true) {
                get("/plugins/users") {
                    call.principal<SessionPrincipal>()?.user ?: return@get call.respondRedirect("/login")
                    if (!mayAdminister(call)) return@get call.respondText("", status = HttpStatusCode.Forbidden)
                    val shown = viewing?.let { v ->
                        val users = core.auth.users()
                        ProfilePage(
                            pins = users.map { it.id }.filter { v.hasPin(it) }.toSet(),
                            devices = core.auth.devices().map { d -> DeviceChoice(d, v.allowed(d.id).map { it.id }.toSet(), v.permissions(d)) },
                            broken = v.broken,
                        )
                    }
                    call.page(
                        strings, core, core.auth.users().map { settings(it) },
                        call.request.queryParameters["error"], call.request.queryParameters["saved"], shown,
                    )
                }
                post("/plugins/users/avatar") {
                    call.principal<SessionPrincipal>()?.user ?: return@post call.respondRedirect("/login")
                    if (!mayAdminister(call)) return@post call.respondText("", status = HttpStatusCode.Forbidden)
                    if (call.request.contentType().match(ContentType.MultiPart.FormData)) {
                        if (!call.fromThisServer()) return@post call.respondText("", status = HttpStatusCode.Forbidden)
                        var csrf: String? = null
                        var id: Long? = null
                        var bytes: ByteArray? = null
                        call.receiveMultipart(formFieldLimit = Avatars.MAX_BYTES.toLong() + 65_536L).forEachPart { part ->
                            try {
                                when {
                                    part is PartData.FormItem && part.name == "csrf" -> csrf = part.value
                                    part is PartData.FormItem && part.name == "id" -> id = part.value.toLongOrNull()
                                    part is PartData.FileItem && part.name == "avatar" && bytes == null && call.isCsrfToken(csrf) -> {
                                        bytes = withContext(Dispatchers.IO) { readBounded(part.provider().toInputStream(), Avatars.MAX_BYTES + 1) }
                                    }
                                }
                            } finally {
                                part.dispose()
                            }
                        }
                        if (!call.isCsrfToken(csrf)) return@post call.respondText("", status = HttpStatusCode.Forbidden)
                        val error = runCatching {
                            val target = id ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND)
                            avatars.setUpload(target, bytes ?: ByteArray(0))
                        }.exceptionOrNull()?.let { (it as? DomainException)?.code ?: "common.error.generic" }
                        call.respondRedirect("/plugins/users" + (error?.let { "?error=$it" } ?: "?saved=avatar"))
                    } else {
                        val form = call.postedForm() ?: return@post
                        val error = runCatching {
                            val target = form["id"]?.toLongOrNull() ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND)
                            when {
                                form["remove"] == "on" -> avatars.remove(target)
                                !form["preset"].isNullOrEmpty() -> avatars.setPreset(target, form["preset"]!!)
                                else -> throw DomainException("profiles.error.avatarFormat", DomainException.Kind.BAD_REQUEST)
                            }
                        }.exceptionOrNull()?.let { (it as? DomainException)?.code ?: "common.error.generic" }
                        call.respondRedirect("/plugins/users" + (error?.let { "?error=$it" } ?: "?saved=avatar"))
                    }
                }
                post("/plugins/users/{action}") {
                    call.principal<SessionPrincipal>()?.user ?: return@post call.respondRedirect("/login")
                    if (!mayAdminister(call)) return@post call.respondText("", status = HttpStatusCode.Forbidden)
                    // The CSRF token and a same-origin Origin (specs/plan-phase1-security.md).
                    val form = call.postedForm() ?: return@post
                    val action = call.parameters["action"]
                    var savedCode: String? = null
                    val error = runCatching {
                        when (action) {
                            "add" -> {
                                // The PIN is checked before the profile is made.
                                val pin = form["pin"]?.takeIf { viewing != null && it.isNotEmpty() }?.also(::requirePinFormat)
                                val hindi = form[HINDI_FIELD]?.takeIf { viewing != null }?.let { names.clean("hi", it) }
                                val created = add(form["name"].orEmpty(), form["password"].orEmpty())
                                apply(created.id, form.libraries(), form["maxAge"]?.toIntOrNull(), form["blockUnrated"] == "on")
                                pin?.let { viewing?.setPin(created.id, it) }
                                hindi?.let { names.set(created.id, mapOf("hi" to it)) }
                                savedCode = "added"
                            }
                            "update" -> {
                                val id = form["id"]?.toLongOrNull() ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND)
                                val pin = form["pin"]?.takeIf { viewing != null && it.isNotEmpty() }?.also(::requirePinFormat)
                                // Checked and saved first: a refused name changes nothing.
                                form[HINDI_FIELD]?.takeIf { viewing != null }?.let { names.set(id, mapOf("hi" to it)) }
                                val name = form["name"]?.trim()
                                if (viewing != null && name != null && !core.auth.user(id).owner && name != core.auth.user(id).name) core.auth.renameUser(id, name)
                                apply(id, form.libraries(), form["maxAge"]?.toIntOrNull(), form["blockUnrated"] == "on")
                                form["password"]?.takeIf { it.isNotEmpty() }?.let { core.auth.setPassword(id, it) }
                                if (pin != null) viewing?.setPin(id, pin) else if (form["removePin"] == "on") viewing?.setPin(id, null)
                                savedCode = "updated"
                            }
                            "device" -> {
                                val id = form["id"]?.toLongOrNull() ?: throw DomainException("devices.error.notFound", DomainException.Kind.NOT_FOUND)
                                val choices = viewing ?: throw DomainException("common.error.notFound", DomainException.Kind.NOT_FOUND)
                                // The page sends the name and with it the libraries and remote access.
                                val name = form["name"]
                                val permissions = name?.let { DevicePermissions(form.libraries(), form["remote"] == "on") }
                                // The name is checked first: a refused one changes nothing.
                                name?.let { core.auth.renameDevice(id, it) }
                                choices.change(id, form.getAll("profile").orEmpty().mapNotNull { it.toLongOrNull() }, permissions)
                                savedCode = "device"
                            }
                            "remove" -> {
                                remove(form["id"]?.toLongOrNull() ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND))
                                savedCode = "removed"
                            }
                            else -> throw DomainException("common.error.notFound", DomainException.Kind.NOT_FOUND)
                        }
                    }.exceptionOrNull()?.let { (it as? DomainException)?.code ?: "common.error.generic" }
                    val query = error?.let { "?error=$it" } ?: savedCode?.let { "?saved=$it" } ?: ""
                    call.respondRedirect("/plugins/users$query")
                }
            }
        }
    }

    /** Serves profile pictures to paired devices (for allowed profiles only) and browser dashboard sessions. */
    private fun Route.avatarReadRoute(viewing: Profiles?, avatars: Avatars) {
        // DEVICE_AUTH first so a paired device on the profile picker (before selecting a profile) is accepted.
        authenticate(DEVICE_AUTH, SESSION_AUTH) {
            get("${ProfilesApi.BASE}/{id}/avatar") {
                val id = call.parameters["id"]?.toLongOrNull()
                    ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND)
                val device = call.principal<DevicePrincipal>()
                if (device != null) {
                    val allowed = viewing != null && viewing.allowed(device.deviceId).any { it.id == id }
                    if (!allowed) return@get call.respond(HttpStatusCode.NotFound)
                } else {
                    val session = call.principal<SessionPrincipal>()
                        ?: return@get call.respond(HttpStatusCode.Unauthorized)
                    if (!mayAdminister(call) && session.user.id != id) return@get call.respond(HttpStatusCode.Forbidden)
                }
                val image = avatars.read(id) ?: return@get call.respond(HttpStatusCode.NotFound)
                val etag = "\"${image.version}\""
                call.response.header(HttpHeaders.ETag, etag)
                val cache = if (call.request.queryParameters["v"] == image.version) "private, max-age=31536000, immutable" else "private, no-cache"
                call.response.header(HttpHeaders.CacheControl, cache)
                val inm = call.request.headers[HttpHeaders.IfNoneMatch]?.trim()
                if (inm == etag || inm == image.version) {
                    return@get call.respond(HttpStatusCode.NotModified)
                }
                call.respondBytes(image.bytes, ContentType.parse(image.contentType))
            }
        }
    }

    /** The owner; with profiles, only as the administrator on this computer, never through a device. */
    private fun mayAdminister(call: ApplicationCall): Boolean {
        val principal = call.principal<SessionPrincipal>() ?: return false
        return if (profiles) principal.admin else principal.user.owner
    }

    /** What a device calls to choose who watches, and the administrator's PINs and device choices. */
    private fun Route.profileRoutes(core: Core, viewing: Profiles, avatars: Avatars) {
        fun ApplicationCall.device() = principal<DevicePrincipal>()!!.deviceId
        fun ApplicationCall.id(code: String) = parameters["id"]?.toLongOrNull() ?: throw DomainException(code, DomainException.Kind.NOT_FOUND)
        authenticate(DEVICE_AUTH) {
            get(ProfilesApi.BASE) {
                val id = call.device()
                val profiles = viewing.allowed(id).map { viewing.profile(it) }
                call.respond(ProfileList(profiles, core.auth.devices().firstOrNull { it.id == id }?.name))
            }
            post("${ProfilesApi.BASE}/{id}/session") {
                val id = call.id("users.error.notFound")
                call.respond(viewing.select(call.device(), id, call.receive<ProfileSelect>().pin))
            }
            delete(ProfilesApi.SESSION) {
                viewing.leave(call.device())
                call.respond(HttpStatusCode.NoContent)
            }
        }
        authenticate(SESSION_AUTH) {
            put("${ProfilesApi.BASE}/{id}/pin") {
                call.requireOwner()
                viewing.setPin(call.id("users.error.notFound"), call.receive<ProfilePin>().pin)
                call.respond(HttpStatusCode.NoContent)
            }
            put("${ProfilesApi.BASE}/devices/{id}") {
                call.requireOwner()
                viewing.setDevice(call.id("devices.error.notFound"), call.receive<DeviceProfiles>().profiles)
                call.respond(HttpStatusCode.NoContent)
            }
            put("${ProfilesApi.BASE}/devices/{id}/name") {
                call.requireOwner()
                core.auth.renameDevice(call.id("devices.error.notFound"), call.receive<DeviceName>().name)
                call.respond(HttpStatusCode.NoContent)
            }
            put("${ProfilesApi.BASE}/devices/{id}/permissions") {
                call.requireOwner()
                viewing.setPermissions(call.id("devices.error.notFound"), call.receive<DevicePermissions>())
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }

    /** What the profiles page shows beyond the users: who has a PIN, and what each device may do. */
    private class ProfilePage(val pins: Set<Long>, val devices: List<DeviceChoice>, val broken: Boolean)

    private class DeviceChoice(val device: Device, val profiles: Set<Long>, val permissions: DevicePermissions)

    /** "All libraries" when the form says so; otherwise the ticked ones. */
    private fun Parameters.libraries(): List<Long>? =
        if (this["allLibraries"] == "on") null else getAll("library").orEmpty().mapNotNull { it.toLongOrNull() }

    private fun ApplicationCall.requireOwner() {
        // The owner on the server computer only, never through a paired device.
        if (principal<SessionPrincipal>()?.admin != true) throw DomainException("auth.error.ownerOnly", DomainException.Kind.FORBIDDEN)
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    // ---- The owner's page ---------------------------------------------------------------------------

    private suspend fun ApplicationCall.page(
        strings: Strings,
        core: Core,
        users: List<UserSettings>,
        error: String?,
        saved: String?,
        viewing: ProfilePage?,
    ) {
        val lang = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])
        fun t(key: String, params: Map<String, Any> = emptyMap()) = esc(strings.get(lang, key, params))
        val libraries = core.libraries.libraries()
        val ages = listOf(null, 0, 7, 10, 12, 14, 16, 17)
        fun hexColor(rgb: Int) = "#%06x".format(rgb)
        fun avatarThumb(u: UserSettings, big: Boolean = false): String {
            val cls = if (big) "av av-lg" else "av"
            val av = u.avatar
            return if (av != null) {
                "<img class=\"$cls\" src=\"${ProfilesApi.avatar(u.id)}?v=${esc(av)}\" alt=\"\">"
            } else {
                val bg = hexColor(ProfilesApi.avatarColor(null, u.id, u.name))
                "<span class=\"$cls av-init\" style=\"background:$bg\" aria-hidden=true>${esc(Avatars.initials(u.name))}</span>"
            }
        }
        fun rulesForm(u: UserSettings?): String = buildString {
            val allOn = u?.libraries == null
            append("<fieldset data-libs><legend>${t("users.page.libraries")}</legend>")
            append("<label class=row><input type=checkbox name=allLibraries${if (allOn) " checked" else ""}> ${t("users.page.allLibraries")}</label>")
            libraries.forEach { l ->
                val on = u?.libraries?.contains(l.id) == true
                append("<label class=row><input type=checkbox name=library value=${l.id}${if (on) " checked" else ""}> ${esc(l.name)}</label>")
            }
            append("</fieldset><label>${t("users.page.maxAge")}<select name=maxAge>")
            ages.forEach { a ->
                val label = if (a == null) t("users.page.noLimit") else t("users.page.age", mapOf("age" to a.toString()))
                append("<option value=\"${a ?: ""}\"${if (u?.maxAge == a) " selected" else ""}>$label</option>")
            }
            append("</select></label><label class=row><input type=checkbox name=blockUnrated${if (u?.blockUnrated == true) " checked" else ""}> ${t("users.page.blockUnrated")}</label>")
        }
        val title = if (viewing == null) "users.page.title" else "profiles.page.title"
        fun pinFields(u: UserSettings?): String = buildString {
            val label = if (u != null && viewing?.pins?.contains(u.id) == true) "profiles.page.newPin" else "profiles.page.pin"
            append("<label>${t(label)}<input type=password name=pin inputmode=numeric autocomplete=off pattern=\"[0-9]{4,8}\" maxlength=${ProfilesApi.PIN_MAX}></label>")
            if (u != null && viewing?.pins?.contains(u.id) == true) append("<label class=row><input type=checkbox name=removePin> ${t("profiles.page.removePin")}</label>")
        }
        // The profile's Hindi name (specs/settings-page.md): shown in the apps in Hindi; empty shows the main name.
        fun hindiNameField(u: UserSettings?): String = buildString {
            append("<label>${t("profiles.page.hindiName")}<input type=text name=$HINDI_FIELD lang=hi maxlength=${ProfileNames.MAX_LENGTH}")
            append(" value=\"${esc(u?.displayNames?.get("hi").orEmpty())}\"></label><p class=m style=\"margin:-.4rem 0 0\">${t("profiles.page.hindiNameHint")}</p>")
        }
        fun avatarSection(u: UserSettings): String = buildString {
            append("<div class=av-box><div class=av-head>${avatarThumb(u, big = true)}<div><strong>${t("users.page.avatar")}</strong>")
            append("<p class=m style=\"margin:.15rem 0 0\">${t("users.page.avatarUpload")}</p></div></div>")
            append("<form method=post action=\"/plugins/users/avatar\" enctype=\"multipart/form-data\" class=inline-form>")
            append("<input type=hidden name=id value=${u.id}>")
            append("<input type=file name=avatar accept=\"image/jpeg,image/png,image/webp\" required>")
            append("<button type=submit class=secondary>${t("users.page.avatarSave")}</button></form>")
            append("<div class=presets><span class=m>${t("users.page.avatarPresets")}</span><div class=swatches>")
            ProfilesApi.AVATAR_PRESETS.forEach { (presetId, rgb) ->
                val active = if (u.avatar == presetId) " active" else ""
                val presetName = presetId.removePrefix("preset:")
                append("<form method=post action=\"/plugins/users/avatar\" class=swatch-form>")
                append("<input type=hidden name=id value=${u.id}><input type=hidden name=preset value=\"$presetId\">")
                append("<button type=submit class=\"swatch$active\" style=\"background:${hexColor(rgb)}\" title=\"${esc(presetName)}\" aria-label=\"${esc(presetName)}\"></button></form>")
            }
            if (u.avatar != null) {
                append("<form method=post action=\"/plugins/users/avatar\" class=swatch-form>")
                append("<input type=hidden name=id value=${u.id}><input type=hidden name=remove value=on>")
                append("<button type=submit class=\"ghost sm\">${t("users.page.avatarRemove")}</button></form>")
            }
            append("</div></div></div>")
        }
        val savedKey = when (saved) {
            "added" -> "users.page.savedAdded"
            "updated" -> "users.page.savedUpdated"
            "removed" -> "users.page.savedRemoved"
            "avatar" -> "users.page.savedAvatar"
            "device" -> "users.page.savedDevice"
            else -> null
        }
        val html = buildString {
            append("""<!doctype html><html lang=${lang.code}><head><meta charset=utf-8><meta name=viewport content="width=device-width, initial-scale=1">
<title>${t(title)} · KS StreamFlix</title><script>$THEME_APPLY</script><style>
:root{--bg:#fff;--fg:#09090b;--card:#fff;--b:#e4e4e7;--b2:#d4d4d8;--m:#71717a;--sec:#f4f4f5;--pri:#18181b;--pri-fg:#fafafa;--ok:#16a34a;--err:#dc2626;color-scheme:light dark}
:root[data-theme=light]{color-scheme:light}
@media(prefers-color-scheme:dark){:root:not([data-theme=light]){$DARK_VARS}}
:root[data-theme=dark]{$DARK_VARS;color-scheme:dark}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--fg);font:15px/1.5 ui-sans-serif,system-ui,-apple-system,"Segoe UI","Noto Sans Devanagari",sans-serif;max-width:740px;margin:0 auto;padding:1.5rem 1rem 3rem}
a{color:inherit}h1{font-size:1.5rem;margin:.5rem 0 1rem}h2{font-size:1.1rem;margin:1.5rem 0 .5rem}
form{display:grid;gap:.75rem}label{display:grid;gap:.3rem;font-weight:500}fieldset{border:1px solid var(--b);border-radius:8px;display:grid;gap:.35rem;padding:.6rem .85rem}
input[type=text],input[type=password],select{height:2.25rem;padding:0 .75rem;border:1px solid var(--b);border-radius:8px;background:transparent;color:inherit;font:inherit}
input[type=file]{font:inherit;font-size:13px;max-width:100%}
button{height:2.25rem;border:0;border-radius:8px;background:var(--pri);color:var(--pri-fg);font:inherit;font-weight:500;padding:0 1rem;justify-self:start;cursor:pointer}
button.secondary{background:var(--card);color:var(--fg);border:1px solid var(--b2)}
button.ghost{background:transparent;color:inherit;border:1px solid var(--b2)}
button.sm{height:1.9rem;padding:0 .7rem;font-size:13px}
.card{background:var(--card);border:1px solid var(--b);border-radius:12px;padding:1rem;margin:.75rem 0}
details.card{padding:0}
details.card>summary{list-style:none;display:flex;align-items:center;gap:.85rem;padding:.85rem 1rem;cursor:pointer;user-select:none}
details.card>summary::-webkit-details-marker{display:none}
.sum-main{flex:1;min-width:0;display:grid;gap:.2rem}
.sum-title{font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.pills{display:flex;flex-wrap:wrap;gap:.35rem}
.pill{font-size:12px;line-height:1.4;padding:.1rem .55rem;border-radius:999px;background:var(--sec);border:1px solid var(--b);color:var(--m)}
.edit-cue{font-size:13px;color:var(--m);white-space:nowrap}
details.card[open] .edit-cue::after{content:" ▴"}
details.card:not([open]) .edit-cue::after{content:" ▾"}
.card-body{padding:0 1rem 1rem;border-top:1px solid var(--b);padding-top:1rem;display:grid;gap:1rem}
.av{width:40px;height:40px;border-radius:50%;object-fit:cover;flex:0 0 auto;display:inline-flex;align-items:center;justify-content:center;color:#fff;font-weight:700;font-size:15px}
.av-lg{width:56px;height:56px;font-size:20px}
.av-box{display:grid;gap:.65rem;padding:.75rem;border:1px solid var(--b);border-radius:10px;background:var(--bg)}
.av-head{display:flex;align-items:center;gap:.75rem}
.inline-form{display:flex;flex-wrap:wrap;gap:.6rem;align-items:center}
.inline-form input[type=file]{width:auto;max-width:260px}
.presets{display:grid;gap:.4rem}
.swatches{display:flex;flex-wrap:wrap;gap:.45rem;align-items:center}
.swatch-form{display:inline}
.swatch{width:26px;height:26px;min-width:26px;padding:0;border-radius:50%;border:2px solid transparent}
.swatch.active{outline:2px solid var(--fg);outline-offset:2px}
.m{color:var(--m);font-size:13px}.e{color:var(--err);font-weight:500}.ok{color:var(--ok);font-weight:500;padding:.6rem .9rem;border-radius:8px;border:1px solid color-mix(in srgb,var(--ok) 40%,transparent);background:color-mix(in srgb,var(--ok) 12%,transparent)}
.row{display:flex;gap:.5rem;align-items:center;font-weight:400}
.row.dim{opacity:.55}
.danger-row{border-top:1px solid var(--b);padding-top:.75rem;margin-top:.25rem}
</style></head><body><p><a href="/">← ${t("common.back")}</a></p><h1>${t(title)}</h1>""")
            savedKey?.let { append("<p class=ok role=status>${t(it)}</p>") }
            error?.let { append("<p class=e role=alert>${t(it)}</p>") }
            if (viewing != null) {
                append("<p class=m>${t("profiles.page.intro")}</p>")
                if (viewing.broken) append("<p class=e role=alert>${t("profiles.error.unavailable")} ${t("profiles.page.broken")}</p>")
            }
            users.forEach { u ->
                val pills = buildList {
                    if (u.owner) add(t("users.page.ownerBadge"))
                    if (viewing?.pins?.contains(u.id) == true) add(t("users.page.pinOn"))
                    val libs = u.libraries
                    if (u.owner || libs == null) add(t("users.page.allLibraries"))
                    else add(t("users.page.libraryCount", mapOf("count" to libs.size)))
                    if (!u.owner && u.maxAge != null) add(t("users.page.age", mapOf("age" to u.maxAge.toString())))
                }
                append("<details class=card><summary>${avatarThumb(u)}<span class=sum-main><span class=sum-title>${esc(u.name)}${u.displayNames["hi"]?.let { " · <span lang=hi>${esc(it)}</span>" }.orEmpty()}</span><span class=pills>")
                pills.forEach { p -> append("<span class=pill>$p</span>") }
                append("</span></span><span class=edit-cue>${t("users.page.edit")}</span></summary><div class=card-body>")
                append(avatarSection(u))
                if (u.owner) {
                    append("<p class=m style=\"margin:0\">${t("users.page.owner")}</p>")
                    if (viewing != null) {
                        append("<form method=post action=\"/plugins/users/update\"><input type=hidden name=id value=${u.id}><input type=hidden name=allLibraries value=on>")
                        append("${hindiNameField(u)}${pinFields(u)}<button>${t("common.save")}</button></form>")
                    }
                } else if (viewing != null) {
                    append("<form method=post action=\"/plugins/users/update\"><input type=hidden name=id value=${u.id}>")
                    append("<label>${t("users.page.name")}<input type=text name=name required maxlength=64 value=\"${esc(u.name)}\"></label>")
                    append(hindiNameField(u)).append(rulesForm(u)).append(pinFields(u)).append("<button>${t("common.save")}</button></form>")
                    val confirm = ApiV1.json.encodeToString(strings.get(lang, "users.page.removeConfirm", mapOf("name" to u.name)))
                    append("<div class=danger-row><form method=post action=\"/plugins/users/remove\" onsubmit=\"return confirm(${esc(confirm)})\"><input type=hidden name=id value=${u.id}><button class=ghost>${t("common.remove")}</button></form></div>")
                } else {
                    append("<form method=post action=\"/plugins/users/update\"><input type=hidden name=id value=${u.id}>${rulesForm(u)}")
                    append("<label>${t("users.page.newPassword")}<input type=password name=password autocomplete=new-password minlength=8></label>")
                    append("<button>${t("common.save")}</button></form>")
                    val confirm = ApiV1.json.encodeToString(strings.get(lang, "users.page.removeConfirm", mapOf("name" to u.name)))
                    append("<div class=danger-row><form method=post action=\"/plugins/users/remove\" onsubmit=\"return confirm(${esc(confirm)})\"><input type=hidden name=id value=${u.id}><button class=ghost>${t("common.remove")}</button></form></div>")
                }
                append("</div></details>")
            }
            append("<div class=card><h2 style=\"margin-top:0\">${t(if (viewing == null) "users.page.add" else "profiles.page.add")}</h2><form method=post action=\"/plugins/users/add\">")
            append("<label>${t("users.page.name")}<input type=text name=name required maxlength=64></label>")
            if (viewing == null) append("<label>${t("users.page.password")}<input type=password name=password required minlength=8 autocomplete=new-password></label>")
            else append(hindiNameField(null)).append(pinFields(null))
            append(rulesForm(null)).append("<button>${t("common.add")}</button></form></div>")
            if (viewing != null && viewing.devices.isNotEmpty()) {
                append("<h2>${t("profiles.page.devices")}</h2><p class=m>${t("profiles.page.devicesHint")}</p>")
                viewing.devices.forEach { choice ->
                    val device = choice.device
                    val allowed = choice.profiles
                    val only = choice.permissions.libraries
                    val devPills = listOf(
                        t("users.page.profileCount", mapOf("count" to allowed.size)),
                        if (only == null) t("users.page.allLibraries") else t("users.page.libraryCount", mapOf("count" to only.size)),
                        t(if (choice.permissions.remote) "users.page.remoteOn" else "users.page.localOnly"),
                    )
                    append("<details class=card><summary><span class=sum-main><span class=sum-title>${esc(device.name)}</span><span class=pills>")
                    devPills.forEach { p -> append("<span class=pill>$p</span>") }
                    append("</span></span><span class=edit-cue>${t("users.page.edit")}</span></summary><div class=card-body>")
                    append("<form method=post action=\"/plugins/users/device\"><input type=hidden name=id value=${device.id}>")
                    append("<label>${t("profiles.page.deviceName")}<input type=text name=name required maxlength=64 value=\"${esc(device.name)}\"></label>")
                    append("<fieldset><legend>${t("profiles.page.deviceProfiles")}</legend>")
                    users.forEach { u ->
                        // The profile the device was paired for stays allowed.
                        val fixed = if (u.id == device.userId) " checked disabled" else if (u.id in allowed) " checked" else ""
                        append("<label class=row><input type=checkbox name=profile value=${u.id}$fixed> ${esc(u.name)}</label>")
                    }
                    append("</fieldset><fieldset data-libs><legend>${t("users.page.libraries")}</legend>")
                    append("<label class=row><input type=checkbox name=allLibraries${if (only == null) " checked" else ""}> ${t("users.page.allLibraries")}</label>")
                    libraries.forEach { l ->
                        val on = only?.contains(l.id) == true
                        append("<label class=row><input type=checkbox name=library value=${l.id}${if (on) " checked" else ""}> ${esc(l.name)}</label>")
                    }
                    append("</fieldset><label class=row><input type=checkbox name=remote${if (choice.permissions.remote) " checked" else ""}> ${t("profiles.page.remote")}</label>")
                    append("<p class=m style=\"margin:0\">${t(if (core.remoteSwitch == null) "profiles.page.remoteHint" else "profiles.page.remoteOnHint")}</p>")
                    append("<button>${t("common.save")}</button></form></div></details>")
                }
            }
            append("<p class=m>${t("users.page.ratingsHint")}</p><script>$LIBS_SCRIPT</script></body></html>")
        }
        response.headers.append(
            "Content-Security-Policy",
            "default-src 'self'; img-src 'self'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'",
        )
        respondText(withCsrf(html), ContentType.Text.Html.withParameter("charset", "utf-8"))
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

    private companion object {
        /** The dashboard form's field for a profile's Hindi name. */
        private const val HINDI_FIELD = "displayName.hi"
        private const val DARK_VARS = "--bg:#09090b;--fg:#fafafa;--card:#18181b;--b:#27272a;--b2:#52525b;--m:#a1a1aa;--sec:#27272a;--pri:#fafafa;--pri-fg:#18181b;--ok:#4ade80;--err:#f87171"
        private const val THEME_APPLY =
            "(()=>{try{var m=localStorage.getItem('theme');if(m==='light'||m==='dark')document.documentElement.dataset.theme=m}catch(e){}})()"
        private const val LIBS_SCRIPT =
            "(()=>{document.querySelectorAll('fieldset[data-libs]').forEach(fs=>{" +
                "var all=fs.querySelector('input[name=allLibraries]');" +
                "var boxes=Array.from(fs.querySelectorAll('input[name=library]'));" +
                "if(!all||!boxes.length)return;" +
                "function sync(){boxes.forEach(b=>{if(all.checked)b.checked=false;b.parentElement.classList.toggle('dim',all.checked)});}" +
                "all.addEventListener('change',sync);" +
                "boxes.forEach(b=>b.addEventListener('change',()=>{if(b.checked){all.checked=false;sync();}}));" +
                "sync();});})()"
    }
}
