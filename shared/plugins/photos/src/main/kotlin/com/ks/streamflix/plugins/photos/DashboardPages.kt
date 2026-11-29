package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.PhotoEntry
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.api.User
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.http.postedForm
import com.ks.streamflix.server.http.withCsrf
import com.ks.streamflix.server.lang.Language
import com.ks.streamflix.server.lang.Strings
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.LANG_COOKIE
import com.ks.streamflix.server.plugin.SESSION_AUTH
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.net.URLEncoder

/**
 * The plugin's browser pages on the server computer: the timeline for every signed-in user; albums,
 * locations and downloads for the administrator only (specs/plan-songs-photos.md, SP9a).
 */
internal class DashboardPages(private val core: Core, private val strings: Strings, private val photos: PhotoService) {

    fun routes(route: Route) = with(route) {
        authenticate(SESSION_AUTH, optional = true) {
            get(HOME) {
                call.admin() ?: return@get
                call.home()
            }
            get("$HOME/timeline") {
                val principal = call.principal<SessionPrincipal>() ?: return@get call.respondRedirect("/login")
                call.shown { timeline(principal.user, principal.admin) }
            }
            get("$HOME/albums/{album}") {
                val user = call.admin() ?: return@get
                call.shown { album(user) }
            }
            post("$HOME/{action}") {
                val user = call.admin() ?: return@post
                // The CSRF token and a same-origin Origin (specs/plan-phase1-security.md).
                val form = call.postedForm() ?: return@post
                call.act(user, form)
            }
        }
    }

    /** The administrator, or null after answering: sign-in first; anyone else is refused. */
    private suspend fun ApplicationCall.admin(): User? {
        val principal = principal<SessionPrincipal>()
        if (principal == null) respondRedirect("/login")
        else if (!principal.admin) respondText("", status = HttpStatusCode.Forbidden)
        return principal?.takeIf { it.admin }?.user
    }

    private suspend fun ApplicationCall.shown(page: suspend ApplicationCall.() -> Unit) {
        try {
            page()
        } catch (e: DomainException) {
            // Only the administrator has a page that can say what was wrong.
            respondRedirect(if (principal<SessionPrincipal>()?.admin == true) "$HOME?error=${e.code}" else "/")
        }
    }

    private suspend fun ApplicationCall.act(user: User, form: Parameters) {
        val album = form["album"]?.toLongOrNull() ?: -1
        val chosen = form.getAll("item").orEmpty().mapNotNull { it.toLongOrNull() }
        var back = HOME
        val error = try {
            when (parameters["action"]) {
                "create" -> back = "$HOME/albums/${photos.createAlbum(form["name"].orEmpty()).id}"
                "rename" -> { back = "$HOME/albums/$album"; photos.renameAlbum(album, form["name"].orEmpty()) }
                "delete" -> photos.deleteAlbum(album)
                "add" -> { back = "$HOME/albums/$album"; photos.addToAlbum(user, album, chosen) }
                "remove" -> { back = "$HOME/albums/$album"; photos.removeFromAlbum(album, chosen) }
                "location" -> photos.setShowLocation(form["show"] == "on")
                "download" -> photos.setOriginals(form["device"]?.toLongOrNull() ?: -1, form["allow"] == "true")
                else -> throw photos.notFound("common.error.notFound")
            }
            null
        } catch (e: DomainException) {
            if (e.code == PhotoService.ALBUM_NOT_FOUND) back = HOME
            e.code
        }
        respondRedirect(back + (error?.let { "?error=$it" } ?: ""))
    }

    private suspend fun ApplicationCall.home() {
        val user = principal<SessionPrincipal>()!!.user
        val albums = photos.albums(user)
        val show = photos.showLocation()
        val allowed = photos.originalDevices()
        val devices = core.auth.devices()
        page("photos.page.title", back = "/") { t ->
            append("<p><a href=\"$HOME/timeline\">${t("photos.page.timeline")}</a></p>")
            append("<h2>${t("photos.page.albums")}</h2>")
            if (albums.isEmpty()) append("<p class=m>${t("photos.page.noAlbums")}</p>")
            if (albums.isNotEmpty()) {
                append("<ul>")
                albums.forEach { a ->
                    append("<li><a href=\"$HOME/albums/${a.id}\">${esc(a.name)}</a> <span class=m>${t("photos.page.count", mapOf("count" to a.count))}</span></li>")
                }
                append("</ul>")
            }
            append("<form method=post action=\"$HOME/create\" class=line><input name=name required maxlength=100 aria-label=\"${t("photos.page.albumName")}\" placeholder=\"${t("photos.page.albumName")}\">")
            append("<button>${t("photos.page.create")}</button></form>")

            append("<h2>${t("photos.page.location")}</h2><form method=post action=\"$HOME/location\">")
            append("<label class=row><input type=checkbox name=show ${if (show) "checked" else ""}> ${t("photos.page.showLocation")}</label>")
            append("<p class=m>${t("photos.page.locationHelp")}</p><button>${t("common.save")}</button></form>")

            append("<h2>${t("photos.page.downloads")}</h2><p class=m>${t("photos.page.downloadsHelp")}</p>")
            if (devices.isEmpty()) append("<p class=m>${t("photos.page.noDevices")}</p>")
            if (devices.isNotEmpty()) {
                append("<table>")
                devices.forEach { d ->
                    val on = d.id in allowed
                    append("<tr><td><b>${esc(d.name)}</b> <span class=m>${esc(d.userName)}</span></td>")
                    append("<td>${t(if (on) "photos.page.allowed" else "photos.page.notAllowed")}</td>")
                    append("<td><form method=post action=\"$HOME/download\"><input type=hidden name=device value=${d.id}><input type=hidden name=allow value=${!on}>")
                    append("<button class=ghost>${t(if (on) "photos.page.stop" else "photos.page.allow")}</button></form></td></tr>")
                }
                append("</table>")
            }
        }
    }

    private suspend fun ApplicationCall.album(user: User) {
        val id = parameters["album"]?.toLongOrNull() ?: -1
        val album = photos.album(user, id)
        val cursor = request.queryParameters["cursor"]
        val found = photos.albumPage(user, id, PAGE.toString(), cursor)
        page("photos.page.albums", album.name, back = HOME) { t ->
            append("<form method=post action=\"$HOME/rename\" class=line><input type=hidden name=album value=$id>")
            append("<input name=name required maxlength=100 value=\"${esc(album.name)}\" aria-label=\"${t("photos.page.albumName")}\"><button>${t("photos.page.rename")}</button></form>")
            append("<p><a href=\"$HOME/timeline?album=$id\">${t("photos.page.addPhotos")}</a></p>")
            if (found.photos.isEmpty()) append("<p class=m>${t("photos.page.emptyAlbum")}</p>")
            if (found.photos.isNotEmpty()) {
                append("<form method=post action=\"$HOME/remove\"><input type=hidden name=album value=$id>")
                grid(found.photos, choose = true)
                append("<button>${t("photos.page.removeSelected")}</button></form>")
            }
            found.nextCursor?.let { append("<p><a href=\"$HOME/albums/$id?cursor=${url(it)}\">${t("photos.page.older")}</a></p>") }
            val confirm = quoted(strings.get(language(), "photos.page.deleteConfirm", mapOf("name" to album.name)))
            append("<form method=post action=\"$HOME/delete\" onsubmit=\"return confirm(${esc(confirm)})\"><input type=hidden name=album value=$id>")
            append("<button class=ghost>${t("photos.page.deleteAlbum")}</button></form>")
        }
    }

    /** The timeline by date taken, a heading per month; with `album=` the administrator adds photos from it. */
    private suspend fun ApplicationCall.timeline(user: User, admin: Boolean) {
        val adding = request.queryParameters["album"]?.takeIf { admin }?.let { photos.album(user, it.toLongOrNull() ?: -1) }
        val libraries = photos.libraries(user).map { it.id }
        val months = photos.months(user, libraries)
        val cursor = request.queryParameters["cursor"]
        val found = photos.page(user, PAGE.toString(), cursor) { takenAt, itemId, count -> timelinePage(libraries, takenAt, itemId, count).executeAsList() }
        val keep = adding?.let { "&album=${it.id}" }.orEmpty()
        page("photos.page.timeline", back = adding?.let { "$HOME/albums/${it.id}" } ?: "/") { t ->
            fun month(value: String): String {
                val number = value.substringAfter('-').toIntOrNull()?.takeIf { it in 1..12 } ?: return esc(value)
                return t("photos.month.${MONTHS[number - 1]}") + " " + esc(value.substringBefore('-'))
            }
            adding?.let { append("<p><b>${t("photos.page.addingTo", mapOf("name" to it.name))}</b></p>") }
            if (months.isEmpty()) append("<p class=m>${t("photos.page.noPhotos")}</p>")
            if (months.size > 1) {
                append("<nav>")
                months.forEach { append("<a href=\"$HOME/timeline?cursor=${url(PhotosApi.monthCursor(it.month))}$keep\">${month(it.month)} (${it.count})</a> ") }
                append("</nav>")
            }
            if (adding != null) append("<form method=post action=\"$HOME/add\"><input type=hidden name=album value=${adding.id}>")
            found.photos.groupBy { it.takenAt.take(7) }.forEach { (value, group) ->
                append("<h2>${month(value)}</h2>")
                grid(group, choose = adding != null)
            }
            if (adding != null) {
                if (found.photos.isNotEmpty()) append("<button>${t("photos.page.addSelected")}</button>")
                append("</form>")
            }
            found.nextCursor?.let { append("<p><a href=\"$HOME/timeline?cursor=${url(it)}$keep\">${t("photos.page.older")}</a></p>") }
        }
    }

    private fun StringBuilder.grid(entries: List<PhotoEntry>, choose: Boolean) {
        append("<ul class=grid>")
        entries.forEach { e ->
            val id = e.item.id
            val image = "<img loading=lazy src=\"/api/v1/items/$id/image/poster?width=240\" alt=\"${esc(e.item.title)}\">"
            append("<li>")
            val video = e.item.kind == ItemKind.VIDEO
            val mark = if (video) "<span class=play aria-hidden=true>▶</span>" else ""
            if (choose) append("<label>$image$mark<input type=checkbox name=item value=$id aria-label=\"${esc(e.item.title)}\"></label>")
            // A video opens the player page; a photo its picture.
            else append("<a href=\"${if (video) "/watch/$id" else "/api/v1/items/$id/image/poster?width=1920"}\">$image$mark</a>")
            append("</li>")
        }
        append("</ul>")
    }

    private fun ApplicationCall.language() = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])

    /** A page headed [heading] (else the text of [titleKey]); [body] gets the escaped texts. */
    private suspend fun ApplicationCall.page(
        titleKey: String,
        heading: String? = null,
        back: String,
        body: StringBuilder.(Texts) -> Unit,
    ) {
        val lang = language()
        val text = { key: String, params: Map<String, Any> -> esc(strings.get(lang, key, params)) }
        val title = heading?.let(::esc) ?: text(titleKey, emptyMap())
        val html = StringBuilder()
        html.append("<!doctype html><html lang=${lang.code}><head><meta charset=utf-8><meta name=viewport content=\"width=device-width, initial-scale=1\">")
        html.append("<title>$title · KS StreamFlix</title><style>$CSS</style></head><body>")
        html.append("<p><a href=\"${esc(back)}\">← ${text("common.back", emptyMap())}</a></p><h1>$title</h1>")
        request.queryParameters["error"]?.takeIf(strings::has)?.let { html.append("<p class=e role=alert>${text(it, emptyMap())}</p>") }
        html.body(Texts(text))
        html.append("</body></html>")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("Cache-Control", "no-store")
        response.header("Content-Security-Policy", "default-src 'self'; img-src 'self'; style-src 'unsafe-inline'; script-src 'unsafe-inline'")
        respondText(withCsrf(html.toString()), ContentType.Text.Html.withParameter("charset", "utf-8"))
    }

    private companion object {
        const val HOME = "/plugins/photos"
        const val PAGE = 60
        val MONTHS = "january february march april may june july august september october november december".split(" ")
        val CSS = """
:root{color-scheme:light dark;--b:#e4e4e7;--m:#71717a}@media(prefers-color-scheme:dark){:root{--b:#27272a;--m:#a1a1aa}}
body{font:15px/1.5 ui-sans-serif,system-ui,-apple-system,"Segoe UI","Noto Sans Devanagari",sans-serif;max-width:960px;margin:2rem auto;padding:0 1rem}
a{color:inherit}nav{display:flex;flex-wrap:wrap;gap:.75rem}.line{display:flex;flex-wrap:wrap;gap:.5rem;margin:.75rem 0}.row{display:flex;gap:.5rem;align-items:center}
input:not([type=checkbox]){height:2.25rem;padding:0 .75rem;border:1px solid var(--b);border-radius:8px;background:transparent;color:inherit;font:inherit}
button{height:2.25rem;border:0;border-radius:8px;background:#18181b;color:#fafafa;font:inherit;font-weight:500;padding:0 1rem;margin:.5rem 0}
@media(prefers-color-scheme:dark){button{background:#fafafa;color:#18181b}}button.ghost{background:transparent;color:inherit;border:1px solid var(--b)}
.grid{list-style:none;padding:0;display:grid;gap:.75rem;grid-template-columns:repeat(auto-fill,minmax(140px,1fr))}.grid label,.grid a{display:block;position:relative}.play{position:absolute;right:.5rem;bottom:.5rem;background:#000a;color:#fff;border-radius:6px;padding:0 .5rem;font-size:13px}
.grid img{width:100%;aspect-ratio:1;object-fit:cover;border-radius:12px;display:block}.grid input{position:absolute;top:.5rem;left:.5rem;width:1.25rem;height:1.25rem}
table{border-collapse:collapse}td{padding:.25rem 1rem .25rem 0;border-bottom:1px solid var(--b)}.m{color:var(--m);font-size:13px}.e{color:#dc2626}
""".trimIndent().replace("\n", "")
    }
}

/** The page's texts, escaped; `t("key")` or `t("key", parameters)`. */
internal class Texts(private val text: (String, Map<String, Any>) -> String) {
    operator fun invoke(key: String, params: Map<String, Any> = emptyMap()): String = text(key, params)
}

private fun url(s: String) = URLEncoder.encode(s, Charsets.UTF_8)

/** [s] as a JavaScript string. */
private fun quoted(s: String) = com.ks.streamflix.api.ApiV1.json.encodeToString(kotlinx.serialization.serializer<String>(), s)

private fun esc(s: String) = buildString {
    s.forEach {
        when (it) {
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '&' -> append("&amp;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(it)
        }
    }
}
