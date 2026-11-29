package com.ks.streamflix.plugins.qrpairing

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
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

/** The administrator's page on the server computer: the QR code, and the same link as text. */
internal class QrPages(private val core: Core, private val strings: Strings, private val pairing: QrPairingService, private val addresses: () -> List<String>) {
    companion object {
        const val HOME = "/devices/qr"
    }

    fun routes(route: Route) = with(route) {
        authenticate(SESSION_AUTH, optional = true) {
            get(HOME) {
                if (!call.admin()) return@get
                call.page(null)
            }
            /** What the open page asks every few seconds, to show the end of the window. */
            get("$HOME/state") {
                if (!call.admin()) return@get
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(if (pairing.current() != null) "open" else "closed")
            }
            post("$HOME/open") {
                if (!call.admin()) return@post
                val form = call.postedForm() ?: return@post
                try {
                    pairing.open(form["user"]?.toLongOrNull() ?: -1)
                    call.respondRedirect(HOME)
                } catch (e: DomainException) {
                    call.page(e.code)
                }
            }
            post("$HOME/close") {
                if (!call.admin()) return@post
                call.postedForm() ?: return@post
                pairing.close()
                call.respondRedirect(HOME)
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

    private suspend fun ApplicationCall.page(error: String?) {
        val lang = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])
        fun t(key: String, params: Map<String, Any> = emptyMap()) = esc(strings.get(lang, key, params))
        val window = pairing.current()
        val info = core.info()
        val reach = if (window == null) emptyList() else addresses().map { "$it:${info.port}" }
        val html = StringBuilder()
        html.append("<!doctype html><html lang=${lang.code}><head><meta charset=utf-8><meta name=viewport content=\"width=device-width, initial-scale=1\">")
        html.append("<title>${t("qr.page.title")} · KS StreamFlix${if (info.dev) " DEV" else ""}</title><style>$CSS</style></head><body>")
        html.append("<p><a href=\"/\">← ${t("common.back")}</a></p><h1>${t("qr.page.title")}</h1>")
        error?.takeIf(strings::has)?.let { html.append("<p class=e role=alert>${t(it)}</p>") }
        if (window != null && reach.isEmpty()) {
            html.append("<p class=e role=alert>${t("qr.page.noNetwork")}</p>")
        } else if (window != null) {
            val link = pairing.link(window, info.serverId, reach).encode(info.dev)
            val user = runCatching { core.auth.user(window.userId).name }.getOrDefault("")
            html.append("<p>${t("qr.page.scan", mapOf("user" to user))}</p>")
            html.append(QrCode.encode(link.toByteArray()).svg(320, t("qr.page.alt")))
            val minutes = ((window.expires - System.currentTimeMillis()) / 60_000).coerceAtLeast(0) + 1
            html.append("<p class=m>${t("qr.page.expires", mapOf("minutes" to minutes))}</p>")
            html.append("<details><summary>${t("qr.page.showLink")}</summary><p class=m>${t("qr.page.linkHelp")}</p>")
            html.append("<textarea readonly rows=5 aria-label=\"${t("qr.page.showLink")}\" onfocus=\"this.select()\">${esc(link)}</textarea></details>")
        }
        if (window != null) {
            html.append("<form method=post action=\"$HOME/close\"><button class=ghost>${t("common.cancel")}</button></form>")
            // Reloads only when the window ends, so the opened link stays as it is until then.
            html.append("<script>setInterval(async()=>{try{const r=await fetch('$HOME/state');if(r.ok&&await r.text()==='closed')location.reload()}catch(e){}},3000)</script>")
        } else {
            pairing.paired?.let { html.append("<p class=n role=status>${t("qr.page.paired", mapOf("device" to it))}</p>") }
            html.append("<p class=m>${t("qr.page.help")}</p><form method=post action=\"$HOME/open\"><label>${t("qr.page.for")} <select name=user>")
            core.auth.users().forEach { html.append("<option value=${it.id}>${esc(it.name)}</option>") }
            html.append("</select></label> <button>${t("qr.page.show")}</button></form>")
        }
        html.append("</body></html>")
        // The page holds the one-time secret: kept nowhere, and no address of it is passed on.
        response.header(HttpHeaders.CacheControl, "no-store")
        response.header("Referrer-Policy", "no-referrer")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("Content-Security-Policy", "default-src 'self'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'")
        respondText(withCsrf(html.toString()), ContentType.Text.Html.withParameter("charset", "utf-8"))
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
}

/** As the other dashboard pages: neutral colours, light and dark. The code itself is always black on white. */
private const val CSS = ":root{color-scheme:light dark}body{font:15px/1.5 ui-sans-serif,system-ui,-apple-system,\"Segoe UI\",\"Noto Sans Devanagari\",sans-serif;" +
    "max-width:640px;margin:0 auto;padding:1.5rem}svg{max-width:100%;height:auto;border-radius:8px}.m{opacity:.7;font-size:13px}.e{color:#dc2626}.n{color:#16a34a}" +
    "textarea{width:100%;box-sizing:border-box;font:13px ui-monospace,monospace;word-break:break-all}form{margin:1rem 0}button,select{height:2.25rem;padding:0 1rem;font:inherit}"
