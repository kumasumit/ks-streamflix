package com.ks.streamflix.plugins.networkadmin

import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.http.isLocal
import com.ks.streamflix.server.http.postedForm
import com.ks.streamflix.server.http.withCsrf
import com.ks.streamflix.server.lang.Strings
import com.ks.streamflix.server.plugin.Core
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

/** The administrator's page on the server computer: the passphrase, and on or off. Nowhere else. */
internal class ComputerPages(private val core: Core, private val strings: Strings, private val admin: NetworkAdmin, private val addresses: () -> List<String>) {
    companion object {
        const val HOME = "/plugins/network-admin"
    }

    fun routes(route: Route) = with(route) {
        authenticate(SESSION_AUTH, optional = true) {
            get(HOME) {
                if (!call.administrator()) return@get
                call.page()
            }
            post("$HOME/passphrase") {
                if (!call.administrator()) return@post
                val form = call.postedForm() ?: return@post
                val passphrase = form["passphrase"].orEmpty()
                val error = if (passphrase != form["again"].orEmpty()) "netadmin.error.differ" else admin.setPassphrase(passphrase)
                call.page(error, "netadmin.saved".takeIf { error == null })
            }
            post("$HOME/on") {
                if (!call.administrator()) return@post
                call.postedForm() ?: return@post
                val error = admin.turnOn()
                if (error == null) call.respondRedirect(HOME) else call.page(error)
            }
            post("$HOME/off") {
                if (!call.administrator()) return@post
                call.postedForm() ?: return@post
                admin.turnOff()
                call.respondRedirect(HOME)
            }
        }
    }

    /** True for the administrator on this computer; otherwise the call is answered. */
    private suspend fun ApplicationCall.administrator(): Boolean {
        if (!isLocal) {
            respondText("", status = HttpStatusCode.NotFound)
            return false
        }
        val principal = principal<SessionPrincipal>()
        if (principal == null) respondRedirect("/login")
        else if (!principal.admin) respondText("", status = HttpStatusCode.Forbidden)
        return principal?.admin == true
    }

    private suspend fun ApplicationCall.page(error: String? = null, notice: String? = null) {
        val lang = language()
        fun t(key: String, params: Map<String, Any> = emptyMap()) = esc(strings.get(lang, key, params))
        val body = StringBuilder()
        body.append("<p><a href=\"/\">← ${t("common.back")}</a></p><h1>${t("netadmin.title")}</h1><p>${t("netadmin.intro")}</p>")
        error?.let { body.append("<p class=e role=alert>${t(it, mapOf("min" to NetworkAdmin.MIN_LENGTH, "max" to NetworkAdmin.MAX_LENGTH))}</p>") }
        notice?.let { body.append("<p class=n role=status>${t(it)}</p>") }
        if (admin.isOn) {
            body.append("<p class=n><b>${t("netadmin.on")}</b></p><p>${t("netadmin.open")}</p>")
            val port = core.info().port
            val reach = addresses()
            if (reach.isEmpty()) body.append("<p class=e>${t("netadmin.noNetwork")}</p>")
            reach.forEach { body.append("<p><code>https://${esc(it)}:$port${NetworkPages.HOME}</code></p>") }
            body.append("<p class=m>${t("netadmin.certificate")}</p><p><code>${esc(core.certificateSha256)}</code></p>")
            body.append("<p class=m>${t("netadmin.publicKey")}</p><p><code>${esc(core.info().serverId.orEmpty())}</code></p>")
            body.append("<form method=post action=\"$HOME/off\"><button>${t("netadmin.turnOff")}</button></form>")
        } else {
            body.append("<p><b>${t("netadmin.off")}</b></p>")
            if (admin.hasPassphrase) body.append("<form method=post action=\"$HOME/on\"><button>${t("netadmin.turnOn")}</button></form>")
        }
        body.append("<h2>${t(if (admin.hasPassphrase) "netadmin.change" else "netadmin.set")}</h2>")
        body.append("<p class=m>${t("netadmin.rules", mapOf("min" to NetworkAdmin.MIN_LENGTH))}</p>")
        body.append("<form method=post action=\"$HOME/passphrase\">")
        listOf("passphrase" to "netadmin.passphrase", "again" to "netadmin.again").forEach { (name, label) ->
            body.append("<label>${t(label)}<input type=password name=$name required minlength=${NetworkAdmin.MIN_LENGTH} maxlength=${NetworkAdmin.MAX_LENGTH} autocomplete=new-password></label>")
        }
        body.append("<button>${t("common.save")}</button></form>")
        response.header(HttpHeaders.CacheControl, "no-store")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
        respondText(withCsrf(html(core, lang, strings.get(lang, "netadmin.title"), body.toString())), ContentType.Text.Html.withParameter("charset", "utf-8"))
    }
}
