package com.ks.streamflix.plugins.playbackmarks

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.api.PlaybackMark
import com.ks.streamflix.ffmpeg.Ffmpeg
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

/** The administrator's pages on the server computer: the marks of each season, and the owner's own. */
internal class DashboardPages(private val core: Core, private val strings: Strings, private val marks: MarksService, private val ffmpeg: Ffmpeg) {

    fun routes(route: Route) = with(route) {
        authenticate(SESSION_AUTH, optional = true) {
            get(HOME) {
                if (!call.admin()) return@get
                call.home()
            }
            get("$HOME/season") {
                if (!call.admin()) return@get
                val season = seasonFrom(call.request.queryParameters)
                if (season == null || runCatching { marks.episodes(season) }.getOrDefault(emptyList()).isEmpty()) call.respondRedirect(HOME)
                else call.season(season)
            }
            post("$HOME/{action}") {
                if (!call.admin()) return@post
                // The CSRF token and a same-origin Origin (specs/plan-phase1-security.md).
                val form = call.postedForm() ?: return@post
                call.act(form)
            }
        }
    }

    /** True for the administrator; otherwise the call is answered: sign in first, anyone else is refused. */
    private suspend fun ApplicationCall.admin(): Boolean {
        val principal = principal<SessionPrincipal>()
        if (principal == null) respondRedirect("/login")
        else if (!principal.admin) respondText("", status = HttpStatusCode.Forbidden)
        return principal?.admin == true
    }

    private fun seasonFrom(values: Parameters): Season? {
        return Season(values["library"]?.toLongOrNull() ?: return null, values["series"] ?: return null, values["season"]?.toIntOrNull() ?: return null)
    }

    private suspend fun ApplicationCall.act(form: Parameters) {
        val season = seasonFrom(form) ?: return respondRedirect(HOME)
        val kind = MarkKind.entries.firstOrNull { it.name == form["kind"] }
        val item = form["item"]?.toLongOrNull()
        val error = try {
            if (kind == null) throw DomainException("common.error.notFound", DomainException.Kind.BAD_REQUEST)
            val episode = item?.let { id ->
                marks.episodes(season).firstOrNull { it.id == id } ?: throw DomainException("item.error.notFound", DomainException.Kind.NOT_FOUND)
            }
            when (parameters["action"]) {
                "set" -> {
                    val start = MarksService.parseTime(form["start"].orEmpty())
                    val end = MarksService.parseTime(form["end"].orEmpty())
                    if (start == null || end == null) throw DomainException(MarksService.BAD_TIMES, DomainException.Kind.BAD_REQUEST)
                    if (episode == null) marks.markSeason(season, kind, start, end) else marks.markItem(episode, kind, start, end)
                }
                "remove" -> if (episode == null) marks.unmarkSeason(season, kind) else marks.unmarkItem(episode.id, kind)
                else -> throw DomainException("common.error.notFound", DomainException.Kind.NOT_FOUND)
            }
            null
        } catch (e: DomainException) {
            e.code
        }
        respondRedirect(link(season) + (error?.let { "&error=$it" } ?: ""))
    }

    private fun link(s: Season) = "$HOME/season?library=${s.libraryId}&series=${url(s.series)}&season=${s.season}"

    private suspend fun ApplicationCall.home() {
        val libraries = core.libraries.libraries().filter { it.kind == LibraryKind.SHOWS }
        val seasons = libraries.map { library ->
            library to core.libraries.items(library.id).map(::seasonOf).distinct().sortedWith(compareBy({ it.series.lowercase() }, { it.season }))
        }
        page("marks.page.title", back = "/") { t ->
            append("<p class=m>${t("marks.page.help")}</p>")
            if (ffmpeg.ffmpeg == null || ffmpeg.ffprobe == null) append("<p class=e>${t("marks.page.noFfmpeg")}</p>")
            if (seasons.all { it.second.isEmpty() }) append("<p class=m>${t("marks.page.noSeries")}</p>")
            seasons.filter { it.second.isNotEmpty() }.forEach { (library, found) ->
                append("<h2>${esc(library.displayName ?: library.name)}</h2><ul>")
                found.forEach { s ->
                    append("<li><a href=\"${esc(link(s))}\">${esc(s.series)} · ${t("marks.page.season", mapOf("season" to s.season))}</a></li>")
                }
                append("</ul>")
            }
        }
    }

    private suspend fun ApplicationCall.season(season: Season) {
        val episodes = marks.episodes(season)
        val whole = marks.seasonMarks(season)
        val shown: List<Pair<Item, List<PlaybackMark>>> = episodes.map { it to marks.marks(it) }
        page("marks.page.title", "${season.series} · ${strings.get(language(), "marks.page.season", mapOf("season" to season.season))}", back = HOME) { t ->
            append("<h2>${t("marks.page.wholeSeason")}</h2><p class=m>${t("marks.page.timeHelp")}</p>")
            whole.forEach { m ->
                append("<form method=post action=\"$HOME/remove\" class=line>${hidden(season, null)}<input type=hidden name=kind value=${m.kind.name}>")
                append("<span>${t(kindKey(m.kind))}: ${times(m)}</span> <button class=ghost>${t("marks.page.remove")}</button></form>")
            }
            form(season, null, t)
            append("<h2>${t("marks.page.episodes")}</h2>")
            shown.forEach { (item, found) ->
                val number = item.episode?.let { "$it. " }.orEmpty()
                append("<h3>$number${esc(item.title)}</h3>")
                if (found.isEmpty()) append("<p class=m>${t("marks.page.none")}</p>")
                found.forEach { m ->
                    val source = t("marks.source.${m.source.name.lowercase()}")
                    append("<form method=post action=\"$HOME/remove\" class=line>${hidden(season, item.id)}<input type=hidden name=kind value=${m.kind.name}>")
                    append("<span>${t(kindKey(m.kind))}: ${times(m)} <span class=m>($source)</span></span>")
                    // Only the episode's own mark can be removed here; the season's is removed above.
                    if (m.source == com.ks.streamflix.api.MarkSource.OWNER && whole.none { it == m }) append(" <button class=ghost>${t("marks.page.remove")}</button>")
                    append("</form>")
                }
                form(season, item.id, t)
            }
        }
    }

    private fun kindKey(kind: MarkKind) = "marks.kind.${kind.name.lowercase()}"

    private fun times(m: PlaybackMark) = "${MarksService.formatTime(m.startMs)} – ${MarksService.formatTime(m.endMs)}"

    private fun hidden(season: Season, item: Long?) =
        "<input type=hidden name=library value=${season.libraryId}><input type=hidden name=series value=\"${esc(season.series)}\">" +
            "<input type=hidden name=season value=${season.season}>" + (item?.let { "<input type=hidden name=item value=$it>" } ?: "")

    private fun StringBuilder.form(season: Season, item: Long?, t: Texts) {
        append("<form method=post action=\"$HOME/set\" class=line>${hidden(season, item)}")
        append("<select name=kind aria-label=\"${t("marks.page.kind")}\">")
        MarkKind.entries.forEach { append("<option value=${it.name}>${t(kindKey(it))}</option>") }
        append("</select>")
        listOf("start" to "marks.page.start", "end" to "marks.page.end").forEach { (name, key) ->
            append("<input name=$name required size=8 pattern=\"[0-9]+(:[0-9]{1,2}){0,2}\" placeholder=\"${t(key)}\" aria-label=\"${t(key)}\">")
        }
        append("<button>${t("common.save")}</button></form>")
    }

    private fun ApplicationCall.language() = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])

    /** A page headed [heading] (else the text of [titleKey]); [body] gets the escaped texts. */
    private suspend fun ApplicationCall.page(titleKey: String, heading: String? = null, back: String, body: StringBuilder.(Texts) -> Unit) {
        val lang = language()
        val text = Texts { key, params -> esc(strings.get(lang, key, params)) }
        val title = heading?.let(::esc) ?: text(titleKey)
        val html = StringBuilder()
        html.append("<!doctype html><html lang=${lang.code}><head><meta charset=utf-8><meta name=viewport content=\"width=device-width, initial-scale=1\">")
        html.append("<title>$title · KS StreamFlix</title><style>$CSS</style></head><body>")
        html.append("<p><a href=\"${esc(back)}\">← ${text("common.back")}</a></p><h1>$title</h1>")
        request.queryParameters["error"]?.takeIf(strings::has)?.let { html.append("<p class=e role=alert>${text(it)}</p>") }
        html.body(text)
        html.append("</body></html>")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("Cache-Control", "no-store")
        response.header("Content-Security-Policy", "default-src 'self'; style-src 'unsafe-inline'")
        respondText(withCsrf(html.toString()), ContentType.Text.Html.withParameter("charset", "utf-8"))
    }

    companion object {
        const val HOME = "/plugins/playback-marks"
        private val CSS = """
:root{color-scheme:light dark;--b:#e4e4e7;--m:#71717a}@media(prefers-color-scheme:dark){:root{--b:#27272a;--m:#a1a1aa}}
body{font:15px/1.5 ui-sans-serif,system-ui,-apple-system,"Segoe UI","Noto Sans Devanagari",sans-serif;max-width:960px;margin:2rem auto;padding:0 1rem}
a{color:inherit}h3{font-size:1rem;margin-bottom:.25rem}.line{display:flex;flex-wrap:wrap;gap:.5rem;align-items:center;margin:.5rem 0}
input,select{height:2.25rem;padding:0 .75rem;border:1px solid var(--b);border-radius:8px;background:transparent;color:inherit;font:inherit}
button{height:2.25rem;border:0;border-radius:8px;background:#18181b;color:#fafafa;font:inherit;font-weight:500;padding:0 1rem}
@media(prefers-color-scheme:dark){button{background:#fafafa;color:#18181b}}button.ghost{background:transparent;color:inherit;border:1px solid var(--b)}
.m{color:var(--m);font-size:13px}.e{color:#dc2626}
""".trimIndent().replace("\n", "")
    }
}

/** The page's texts, escaped; `t("key")` or `t("key", parameters)`. */
internal class Texts(private val text: (String, Map<String, Any>) -> String) {
    operator fun invoke(key: String, params: Map<String, Any> = emptyMap()): String = text(key, params)
}

private fun url(s: String) = URLEncoder.encode(s, Charsets.UTF_8)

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
