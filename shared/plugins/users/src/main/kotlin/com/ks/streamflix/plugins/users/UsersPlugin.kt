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
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.host
import io.ktor.server.request.receive
import com.ks.streamflix.server.http.postedForm
import com.ks.streamflix.server.http.withCsrf
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.Route
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.net.URI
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
        ),
    )

    @Serializable
    private data class Rules(val libraries: List<Long>? = null, val maxAge: Int? = null, val blockUnrated: Boolean = false)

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

        val viewing = if (profiles) Profiles(core, context.dataDir.resolve("profiles.json"), clock, pinIterations) else null
        viewing?.let(context::setDeviceViewers)
        // A profile needs no password: it gets one nobody knows (browser sign-in stays closed to it).
        suspend fun add(name: String, password: String) =
            core.auth.addUser(name, if (viewing != null && password.isEmpty()) Passwords.newToken() else password)

        suspend fun settings(user: User) = rules[user.id].let { UserSettings(user.id, user.name, user.owner, it?.libraries, it?.maxAge, it?.blockUnrated ?: false) }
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
        }

        context.addAdminPage(if (profiles) "profiles.page.title" else "users.page.title", "/plugins/users")
        val strings = context.strings
        // Choosing who watches, also away from home (phase 2, train D). No password and nothing of
        // the administrator's answers there.
        if (viewing != null) {
            context.openToRemote("GET ${ProfilesApi.BASE}", "POST ${ProfilesApi.BASE}/{id}/session", "DELETE ${ProfilesApi.SESSION}")
        }
        context.routes {
            if (viewing != null) profileRoutes(core, viewing)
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
            }
            // The owner's page in the browser.
            authenticate(SESSION_AUTH, optional = true) {
                get("/plugins/users") {
                    val user = call.principal<SessionPrincipal>()?.user ?: return@get call.respondRedirect("/login")
                    if (!mayAdminister(call)) return@get call.respondText("", status = HttpStatusCode.Forbidden)
                    val shown = viewing?.let { v ->
                        val users = core.auth.users()
                        ProfilePage(
                            pins = users.map { it.id }.filter { v.hasPin(it) }.toSet(),
                            devices = core.auth.devices().map { d -> DeviceChoice(d, v.allowed(d.id).map { it.id }.toSet(), v.permissions(d)) },
                            broken = v.broken,
                        )
                    }
                    call.page(strings, core, core.auth.users().map { settings(it) }, call.request.queryParameters["error"], shown)
                }
                post("/plugins/users/{action}") {
                    val user = call.principal<SessionPrincipal>()?.user ?: return@post call.respondRedirect("/login")
                    if (!mayAdminister(call)) return@post call.respondText("", status = HttpStatusCode.Forbidden)
                    // The CSRF token and a same-origin Origin (specs/plan-phase1-security.md).
                    val form = call.postedForm() ?: return@post
                    val error = runCatching {
                        when (call.parameters["action"]) {
                            "add" -> {
                                // The PIN is checked before the profile is made.
                                val pin = form["pin"]?.takeIf { viewing != null && it.isNotEmpty() }?.also(::requirePinFormat)
                                val created = add(form["name"].orEmpty(), form["password"].orEmpty())
                                apply(created.id, form.libraries(), form["maxAge"]?.toIntOrNull(), form["blockUnrated"] == "on")
                                pin?.let { viewing?.setPin(created.id, it) }
                            }
                            "update" -> {
                                val id = form["id"]?.toLongOrNull() ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND)
                                val pin = form["pin"]?.takeIf { viewing != null && it.isNotEmpty() }?.also(::requirePinFormat)
                                val name = form["name"]?.trim()
                                if (viewing != null && name != null && !core.auth.user(id).owner && name != core.auth.user(id).name) core.auth.renameUser(id, name)
                                apply(id, form.libraries(), form["maxAge"]?.toIntOrNull(), form["blockUnrated"] == "on")
                                form["password"]?.takeIf { it.isNotEmpty() }?.let { core.auth.setPassword(id, it) }
                                if (pin != null) viewing?.setPin(id, pin) else if (form["removePin"] == "on") viewing?.setPin(id, null)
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
                            }
                            "remove" -> remove(form["id"]?.toLongOrNull() ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND))
                            else -> throw DomainException("common.error.notFound", DomainException.Kind.NOT_FOUND)
                        }
                    }.exceptionOrNull()?.let { (it as? DomainException)?.code ?: "common.error.generic" }
                    call.respondRedirect("/plugins/users" + (error?.let { "?error=$it" } ?: ""))
                }
            }
        }
    }

    /** The owner; with profiles, only as the administrator on this computer, never through a device. */
    private fun mayAdminister(call: ApplicationCall): Boolean {
        val principal = call.principal<SessionPrincipal>() ?: return false
        return if (profiles) principal.admin else principal.user.owner
    }

    /** What a device calls to choose who watches, and the administrator's PINs and device choices. */
    private fun Route.profileRoutes(core: Core, viewing: Profiles) {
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

    /** "All libraries" when every box is ticked or the form says so; otherwise the ticked ones. */
    private fun Parameters.libraries(): List<Long>? =
        if (this["allLibraries"] == "on") null else getAll("library").orEmpty().mapNotNull { it.toLongOrNull() }

    private fun ApplicationCall.requireOwner() {
        // The owner on the server computer only, never through a paired device.
        if (principal<SessionPrincipal>()?.admin != true) throw DomainException("auth.error.ownerOnly", DomainException.Kind.FORBIDDEN)
    }

    // ---- The owner's page ---------------------------------------------------------------------------

    private suspend fun ApplicationCall.page(strings: Strings, core: Core, users: List<UserSettings>, error: String?, viewing: ProfilePage?) {
        val lang = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])
        fun t(key: String, params: Map<String, Any> = emptyMap()) = esc(strings.get(lang, key, params))
        val libraries = core.libraries.libraries()
        val ages = listOf(null, 0, 7, 10, 12, 14, 16, 17)
        fun rulesForm(u: UserSettings?): String = buildString {
            append("<fieldset><legend>${t("users.page.libraries")}</legend>")
            append("<label class=row><input type=checkbox name=allLibraries ${if (u?.libraries == null) "checked" else ""}> ${t("users.page.allLibraries")}</label>")
            libraries.forEach { l ->
                val on = u?.libraries?.contains(l.id) == true
                append("<label class=row><input type=checkbox name=library value=${l.id} ${if (on) "checked" else ""}> ${esc(l.name)}</label>")
            }
            append("</fieldset><label>${t("users.page.maxAge")}<select name=maxAge>")
            ages.forEach { a ->
                val label = if (a == null) t("users.page.noLimit") else t("users.page.age", mapOf("age" to a.toString()))
                append("<option value=\"${a ?: ""}\" ${if (u?.maxAge == a) "selected" else ""}>$label</option>")
            }
            append("</select></label><label class=row><input type=checkbox name=blockUnrated ${if (u?.blockUnrated == true) "checked" else ""}> ${t("users.page.blockUnrated")}</label>")
        }
        val title = if (viewing == null) "users.page.title" else "profiles.page.title"
        fun pinFields(u: UserSettings?): String = buildString {
            val label = if (u != null && viewing?.pins?.contains(u.id) == true) "profiles.page.newPin" else "profiles.page.pin"
            append("<label>${t(label)}<input type=password name=pin inputmode=numeric autocomplete=off pattern=\"[0-9]{4,8}\" maxlength=${ProfilesApi.PIN_MAX}></label>")
            if (u != null && viewing?.pins?.contains(u.id) == true) append("<label class=row><input type=checkbox name=removePin> ${t("profiles.page.removePin")}</label>")
        }
        val html = buildString {
            append("""<!doctype html><html lang=${lang.code}><head><meta charset=utf-8><meta name=viewport content="width=device-width, initial-scale=1">
<title>${t(title)} · KS StreamFlix</title><style>
:root{color-scheme:light dark;--b:#e4e4e7;--m:#71717a}@media(prefers-color-scheme:dark){:root{--b:#27272a;--m:#a1a1aa}}
body{font:15px/1.5 ui-sans-serif,system-ui,-apple-system,"Segoe UI","Noto Sans Devanagari",sans-serif;max-width:720px;margin:2rem auto;padding:0 1rem}
form{display:grid;gap:.75rem}label{display:grid;gap:.3rem;font-weight:500}fieldset{border:1px solid var(--b);border-radius:8px;display:grid;gap:.3rem}
input[type=text],input[type=password],select{height:2.25rem;padding:0 .75rem;border:1px solid var(--b);border-radius:8px;background:transparent;color:inherit;font:inherit}
button{height:2.25rem;border:0;border-radius:8px;background:#18181b;color:#fafafa;font:inherit;font-weight:500;padding:0 1rem;justify-self:start}
@media(prefers-color-scheme:dark){button{background:#fafafa;color:#18181b}}button.ghost{background:transparent;color:inherit;border:1px solid var(--b)}
.card{border:1px solid var(--b);border-radius:10px;padding:1rem;margin:1rem 0}.m{color:var(--m);font-size:13px}.e{color:#dc2626}.row{display:flex;gap:.5rem;align-items:center;font-weight:400}
</style></head><body><p><a href="/">← ${t("common.back")}</a></p><h1>${t(title)}</h1>""")
            error?.let { append("<p class=e role=alert>${t(it)}</p>") }
            if (viewing != null) {
                append("<p class=m>${t("profiles.page.intro")}</p>")
                if (viewing.broken) append("<p class=e role=alert>${t("profiles.error.unavailable")} ${t("profiles.page.broken")}</p>")
            }
            users.forEach { u ->
                append("<div class=card><h2>${esc(u.name)}</h2>")
                if (u.owner) {
                    append("<p class=m>${t("users.page.owner")}</p>")
                    if (viewing != null) {
                        append("<form method=post action=\"/plugins/users/update\"><input type=hidden name=id value=${u.id}><input type=hidden name=allLibraries value=on>")
                        append("${pinFields(u)}<button>${t("common.save")}</button></form>")
                    }
                } else if (viewing != null) {
                    append("<form method=post action=\"/plugins/users/update\"><input type=hidden name=id value=${u.id}>")
                    append("<label>${t("users.page.name")}<input type=text name=name required maxlength=64 value=\"${esc(u.name)}\"></label>")
                    append(rulesForm(u)).append(pinFields(u)).append("<button>${t("common.save")}</button></form>")
                    append("<form method=post action=\"/plugins/users/remove\" style=\"margin-top:.5rem\"><input type=hidden name=id value=${u.id}><button class=ghost>${t("common.remove")}</button></form>")
                } else {
                    append("<form method=post action=\"/plugins/users/update\"><input type=hidden name=id value=${u.id}>${rulesForm(u)}")
                    append("<label>${t("users.page.newPassword")}<input type=password name=password autocomplete=new-password minlength=8></label>")
                    append("<button>${t("common.save")}</button></form>")
                    append("<form method=post action=\"/plugins/users/remove\" style=\"margin-top:.5rem\"><input type=hidden name=id value=${u.id}><button class=ghost>${t("common.remove")}</button></form>")
                }
                append("</div>")
            }
            append("<div class=card><h2>${t(if (viewing == null) "users.page.add" else "profiles.page.add")}</h2><form method=post action=\"/plugins/users/add\">")
            append("<label>${t("users.page.name")}<input type=text name=name required maxlength=64></label>")
            if (viewing == null) append("<label>${t("users.page.password")}<input type=password name=password required minlength=8 autocomplete=new-password></label>")
            else append(pinFields(null))
            append(rulesForm(null)).append("<button>${t("common.add")}</button></form></div>")
            if (viewing != null && viewing.devices.isNotEmpty()) {
                append("<h2>${t("profiles.page.devices")}</h2><p class=m>${t("profiles.page.devicesHint")}</p>")
                viewing.devices.forEach { choice ->
                    val device = choice.device
                    val allowed = choice.profiles
                    val only = choice.permissions.libraries
                    append("<div class=card><h3>${esc(device.name)}</h3><form method=post action=\"/plugins/users/device\"><input type=hidden name=id value=${device.id}>")
                    append("<label>${t("profiles.page.deviceName")}<input type=text name=name required maxlength=64 value=\"${esc(device.name)}\"></label>")
                    append("<fieldset><legend>${t("profiles.page.deviceProfiles")}</legend>")
                    users.forEach { u ->
                        // The profile the device was paired for stays allowed.
                        val fixed = if (u.id == device.userId) "checked disabled" else if (u.id in allowed) "checked" else ""
                        append("<label class=row><input type=checkbox name=profile value=${u.id} $fixed> ${esc(u.name)}</label>")
                    }
                    append("</fieldset><fieldset><legend>${t("users.page.libraries")}</legend>")
                    append("<label class=row><input type=checkbox name=allLibraries ${if (only == null) "checked" else ""}> ${t("users.page.allLibraries")}</label>")
                    libraries.forEach { l ->
                        val on = only?.contains(l.id) == true
                        append("<label class=row><input type=checkbox name=library value=${l.id} ${if (on) "checked" else ""}> ${esc(l.name)}</label>")
                    }
                    append("</fieldset><label class=row><input type=checkbox name=remote ${if (choice.permissions.remote) "checked" else ""}> ${t("profiles.page.remote")}</label>")
                    append("<p class=m>${t(if (core.remoteSwitch == null) "profiles.page.remoteHint" else "profiles.page.remoteOnHint")}</p>")
                    append("<button>${t("common.save")}</button></form></div>")
                }
            }
            append("<p class=m>${t("users.page.ratingsHint")}</p></body></html>")
        }
        response.headers.append("Content-Security-Policy", "default-src 'self'; style-src 'unsafe-inline'")
        respondText(withCsrf(html), ContentType.Text.Html.withParameter("charset", "utf-8"))
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
}
