package com.ks.streamflix.plugins.remoteaccess

import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.http.literalAddress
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The administrator's page on the server computer: setting up remote access, step by step. Nowhere else. */
internal class RemotePages(
    private val core: Core,
    private val strings: Strings,
    private val remote: RemoteAccess,
    private val addresses: () -> List<String>,
    private val interfaces: () -> List<InetAddress>,
) {
    companion object {
        const val HOME = "/plugins/remote-access"
        /** The same in every language, and needing no locale data. */
        private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }

    fun routes(route: Route) = with(route) {
        authenticate(SESSION_AUTH, optional = true) {
            get(HOME) {
                if (!call.administrator()) return@get
                call.page()
            }
            post("$HOME/on") {
                if (!call.administrator()) return@post
                val form = call.postedForm() ?: return@post
                val port = form["port"]?.trim()?.toIntOrNull()?.takeIf { it in 1024..65_535 }
                val error = if (port == null) "remote.error.port" else withContext(Dispatchers.IO) { remote.turnOn(port, form["proxies"].orEmpty()) }
                if (error == null) call.respondRedirect(HOME) else call.page(error)
            }
            post("$HOME/address") {
                if (!call.administrator()) return@post
                val form = call.postedForm() ?: return@post
                val error = withContext(Dispatchers.IO) { remote.setAddresses(form["address"].orEmpty(), form["router"].orEmpty()) }
                if (error == null) call.respondRedirect(HOME) else call.page(error)
            }
            post("$HOME/off") {
                if (!call.administrator()) return@post
                call.postedForm() ?: return@post
                // "Stop remote access" closes everything opened to the internet, a browser's port too.
                withContext(Dispatchers.IO) { (core.remoteSwitch ?: remote).turnOff() }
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

    private suspend fun ApplicationCall.page(error: String? = null) {
        val lang = language()
        fun t(key: String, params: Map<String, Any> = emptyMap()) = esc(strings.get(lang, key, params))
        val body = StringBuilder()
        body.append("<p><a href=\"/\">← ${t("common.back")}</a></p><h1>${t("remote.title")}</h1><p>${t("remote.intro")}</p>")
        error?.let { body.append("<p class=e role=alert>${t(it)}</p>") }
        val port = remote.listeningOn
        if (remote.isOn) {
            if (port == null) body.append("<p class=e role=alert>${t("remote.error.open")}</p>")
            else body.append("<p class=n><b>${t("remote.on", mapOf("port" to port.toString()))}</b></p>")
            body.append("<form method=post action=\"$HOME/off\"><button>${t("remote.stop")}</button></form>")
        } else {
            body.append("<p><b>${t("remote.off")}</b></p>")
        }

        body.append("<h2>${t("remote.step.devices")}</h2><p><a href=\"/plugins/users\">${t("remote.devices")}</a></p>")

        body.append("<h2>${t("remote.step.on")}</h2>")
        body.append("<form method=post action=\"$HOME/on\">")
        body.append("<label>${t("remote.port")}<input type=text inputmode=numeric name=port required value=\"${remote.port}\"></label>")
        body.append("<label>${t("remote.proxies")}<input type=text name=proxies autocomplete=off value=\"${esc(remote.proxies.joinToString(" "))}\"></label>")
        body.append("<p class=m>${t("remote.proxiesHelp")}</p>")
        body.append("<button>${t(if (remote.isOn) "common.save" else "remote.turnOn")}</button></form>")

        body.append("<h2>${t("remote.step.router")}</h2><p>${t("remote.forward")}</p>")
        addresses().forEach { body.append("<p><code>${esc(it)}:${port ?: remote.port}</code></p>") }
        body.append("<ul class=l>")
        listOf("reserve", "firewall", "upnp", "vpn").forEach { body.append("<li>${t("remote.router.$it")}</li>") }
        body.append("</ul>")

        body.append("<h2>${t("remote.step.address")}</h2>")
        body.append("<form method=post action=\"$HOME/address\">")
        body.append("<label>${t("remote.address")}<input type=text name=address autocomplete=off autocapitalize=off value=\"${esc(remote.publicAddress?.toString().orEmpty())}\"></label>")
        body.append("<p class=m>${t("remote.addressHelp")}</p>")
        body.append("<label>${t("remote.router")}<input type=text name=router autocomplete=off value=\"${esc(remote.routerAddress.orEmpty())}\"></label>")
        body.append("<p class=m>${t("remote.routerHelp")}</p>")
        body.append("<button>${t("common.save")}</button></form>")

        body.append("<h2>${t("remote.step.checks")}</h2>")
        val findings = withContext(Dispatchers.IO) {
            reachFindings(remote.publicAddress, remote.routerAddress?.let(::literalAddress), interfaces(), remote.ipv6(), remote.listensIpv6)
        }
        findings.forEach { body.append("<p${if (it.warning) " class=e" else ""}>${t(it.key, it.params)}</p>") }
        body.append("<p class=m>${t("remote.notChecked")}</p>")

        body.append("<h2>${t("remote.step.test")}</h2><p>${t("remote.test")}</p>")
        val verified = remote.verifiedAt.takeIf { remote.isOn }
        if (verified != null) {
            val date = DATE.format(Instant.ofEpochMilli(verified).atZone(ZoneId.systemDefault()))
            body.append("<p class=n><b>${t("remote.verified", mapOf("date" to date))}</b></p><p class=m>${t("remote.verifiedNote")}</p>")
        } else {
            body.append("<p><b>${t("remote.notVerified")}</b></p>")
        }
        body.append("<p class=m>${t("remote.publicKey")}</p><p><code>${esc(core.info().serverId)}</code></p>")
        response.header(HttpHeaders.CacheControl, "no-store")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
        respondText(withCsrf(html(core, lang, strings.get(lang, "remote.title"), body.toString())), ContentType.Text.Html.withParameter("charset", "utf-8"))
    }
}
