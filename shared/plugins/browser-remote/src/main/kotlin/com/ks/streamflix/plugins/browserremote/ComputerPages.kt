package com.ks.streamflix.plugins.browserremote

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The administrator's page on the server computer: the certificate, the router and the sign-ins. Nowhere else. */
internal class ComputerPages(
    private val core: Core,
    private val strings: Strings,
    private val remote: BrowserRemote,
    private val accounts: BrowserAccounts,
    private val addresses: () -> List<String>,
) {
    companion object {
        const val HOME = "/plugins/browser-remote"
        /** Where Let's Encrypt keeps its terms; the dashboard only links there. */
        const val TERMS = "https://letsencrypt.org/repository/"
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
                fun port(field: String) = form[field]?.trim()?.toIntOrNull()?.takeIf { it in 1024..65_535 }
                val port = port("port")
                val challenge = port("challenge")
                val error = if (port == null || challenge == null) "browser.error.ports"
                else withContext(Dispatchers.IO) { remote.turnOn(form["name"].orEmpty(), port, challenge, form["terms"] != null, form["address"].orEmpty()) }
                if (error == null) call.respondRedirect(HOME) else call.page(error)
            }
            post("$HOME/off") {
                if (!call.administrator()) return@post
                call.postedForm() ?: return@post
                // "Stop remote access" closes everything opened to the internet, paired apps' port too.
                withContext(Dispatchers.IO) { (core.remoteSwitch ?: remote).turnOff() }
                call.respondRedirect(HOME)
            }
            post("$HOME/account") {
                if (!call.administrator()) return@post
                val form = call.postedForm() ?: return@post
                call.made(accounts.add(form["name"].orEmpty(), form["user"]?.toLongOrNull() ?: -1))
            }
            post("$HOME/account/{id}/password") {
                if (!call.administrator()) return@post
                call.postedForm() ?: return@post
                call.made(accounts.newPasswordFor(call.parameters["id"]?.toLongOrNull() ?: -1))
            }
            post("$HOME/account/{id}/remove") {
                if (!call.administrator()) return@post
                call.postedForm() ?: return@post
                withContext(Dispatchers.IO) { accounts.remove(call.parameters["id"]?.toLongOrNull() ?: -1) }
                call.respondRedirect(HOME)
            }
        }
    }

    private suspend fun ApplicationCall.made(result: BrowserAccounts.Made) = when (result) {
        is BrowserAccounts.Made.Done -> page(made = result)
        is BrowserAccounts.Made.Refused -> page(result.error)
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

    private fun date(millis: Long) = DATE.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

    private suspend fun ApplicationCall.page(error: String? = null, made: BrowserAccounts.Made.Done? = null) {
        val lang = language()
        fun t(key: String, params: Map<String, Any> = emptyMap()) = esc(strings.get(lang, key, params))
        val body = StringBuilder()
        body.append("<p><a href=\"/\">← ${t("common.back")}</a></p><h1>${t("browser.title")}</h1><p>${t("browser.intro")}</p>")
        error?.let { body.append("<p class=e role=alert>${t(it)}</p>") }
        made?.let {
            body.append("<div class=n role=status><p><b>${t("browser.made", mapOf("name" to it.name))}</b></p><p><code>${esc(it.password)}</code></p><p>${t("browser.madeOnce")}</p></div>")
        }
        val name = remote.name
        if (remote.isOn) {
            val certificate = remote.certificate
            val port = remote.listeningOn
            if (certificate != null && port != null && name != null) {
                body.append("<p class=n><b>${t("browser.on", mapOf("port" to port.toString()))}</b></p><p><code>${esc(name.url + com.ks.streamflix.server.http.BrowserPaths.HOME)}</code></p>")
                val leaf = certificate.chain[0]
                body.append("<p>${t("browser.certificate", mapOf("until" to date(leaf.notAfter.time), "renewal" to date(BrowserRemote.renewAt(certificate))))}</p>")
            } else {
                body.append("<p><b>${t(if (remote.ordering) "browser.ordering" else "browser.waiting")}</b></p>")
                // The page looks again by itself while the first certificate is on its way.
                if (remote.ordering) body.append("<meta http-equiv=refresh content=5>")
            }
            remote.openError?.let { body.append("<p class=e role=alert>${t(it)}</p>") }
            val saved = remote.saved
            saved.error?.let { key ->
                body.append("<p class=e role=alert>${t(key)}</p>")
                saved.detail?.let { body.append("<p class=m><code>${esc(it)}</code></p>") }
                body.append("<p class=m>${t("browser.nextTry", mapOf("date" to date(saved.nextTry)))}</p>")
            }
            body.append("<form method=post action=\"$HOME/off\"><button>${t("browser.stop")}</button></form><p class=m>${t("browser.stopNote")}</p>")
        } else {
            body.append("<p><b>${t("browser.off")}</b></p>")
        }

        body.append("<h2>${t("browser.step.accounts")}</h2><p>${t("browser.accountsNote")}</p>")
        val users = core.auth.users()
        if (accounts.accounts.isEmpty()) body.append("<p class=m>${t("browser.noAccounts")}</p>")
        body.append("<ul>")
        accounts.accounts.forEach { account ->
            val user = users.firstOrNull { it.id == account.userId }?.name.orEmpty()
            body.append("<li><span><b>${esc(account.name)}</b> <span class=m>${t("browser.accountOf", mapOf("user" to user))}</span></span>")
            body.append("<form method=post action=\"$HOME/account/${account.id}/password\"><button>${t("browser.newPassword")}</button></form>")
            body.append("<form method=post action=\"$HOME/account/${account.id}/remove\"><button>${t("common.remove")}</button></form></li>")
        }
        body.append("</ul><form method=post action=\"$HOME/account\">")
        body.append("<label>${t("browser.accountName")}<input type=text name=name required minlength=3 maxlength=64 autocomplete=off autocapitalize=off></label>")
        body.append("<label>${t("browser.accountUser")}<select name=user>" + users.joinToString("") { "<option value=${it.id}>${esc(it.name)}</option>" } + "</select></label>")
        body.append("<button>${t("browser.addAccount")}</button></form>")

        val publicPort = name?.port ?: 443
        body.append("<h2>${t("browser.step.router")}</h2><p>${t("browser.forward")}</p><ul class=l>")
        addresses().forEach {
            body.append("<li><code>80 → ${esc(it)}:${remote.challengePort}</code></li>")
            body.append("<li><code>$publicPort → ${esc(it)}:${remote.port}</code></li>")
        }
        body.append("</ul><p class=m>${t("browser.forwardNote")}</p>")

        body.append("<h2>${t("browser.step.on")}</h2>")
        body.append("<form method=post action=\"$HOME/on\">")
        body.append("<label>${t("browser.name")}<input type=text name=name required autocomplete=off autocapitalize=off value=\"${esc(remote.saved.name.orEmpty())}\"></label>")
        body.append("<p class=m>${t("browser.nameHelp")}</p>")
        body.append("<label>${t("browser.address")}<input type=text name=address autocomplete=off autocapitalize=off value=\"${esc(remote.saved.address.orEmpty())}\"></label>")
        body.append("<p class=m>${t("browser.addressHelp")}</p>")
        body.append("<label>${t("browser.port")}<input type=text inputmode=numeric name=port required value=\"${remote.port}\"></label>")
        body.append("<label>${t("browser.challengePort")}<input type=text inputmode=numeric name=challenge required value=\"${remote.challengePort}\"></label>")
        body.append("<p>${t("browser.termsIntro")} <a href=\"$TERMS\" target=_blank rel=\"noreferrer noopener\">$TERMS</a></p>")
        body.append("<label><input type=checkbox name=terms value=yes required>${t("browser.terms")}</label>")
        body.append("<button>${t(if (remote.isOn) "common.save" else "browser.turnOn")}</button></form>")
        body.append("<p class=m>${t("browser.notChecked")}</p>")

        response.header(HttpHeaders.CacheControl, "no-store")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; img-src data:; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
        val brand = if (core.info().dev) "KS StreamFlix DEV" else "KS StreamFlix"
        respondText(withCsrf(html(lang, strings.get(lang, "browser.title") + " · $brand", body.toString())), ContentType.Text.Html.withParameter("charset", "utf-8"))
    }
}
