package com.ks.streamflix.plugins.networkadmin

import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.Passwords
import com.ks.streamflix.server.http.homeAddress
import com.ks.streamflix.server.http.isHomeNetworkPage
import com.ks.streamflix.server.lang.Language
import com.ks.streamflix.server.lang.Strings
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.LANG_COOKIE
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpVersion
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.net.InetAddress
import java.security.MessageDigest

/**
 * The pages for a browser elsewhere on the home network (specs/network-admin.md): sign in with the
 * passphrase, then scan a library, remove a paired device, rename the server. Nothing else exists
 * here, and its session opens nothing else: not the API, not the server computer's pages.
 */
internal class NetworkPages(private val core: Core, private val strings: Strings, private val admin: NetworkAdmin, private val computerName: () -> String?) {
    companion object {
        const val HOME = "/home-admin"
        private const val LOGIN = "$HOME/login"
        private const val LOGOUT = "$HOME/logout"
        private const val LANGUAGE = "$HOME/lang"
        private const val SCAN = "$HOME/scan"
        private const val REVOKE = "$HOME/revoke"
        private const val NAME = "$HOME/name"

        /** Exactly these answer on the home network. */
        val PATHS = setOf(HOME, LOGIN, LOGOUT, LANGUAGE, SCAN, REVOKE, NAME)

        private val SUFFIX = if (System.getProperty("streamflix.variant") == "dev") "_dev" else ""
        /** `__Host-`: a browser keeps it only if it is Secure, for this host and every path. */
        val SESSION = "__Host-sf_admin$SUFFIX"
        /** The sign-in form's CSRF token, before there is a session. */
        val SIGN_IN_CSRF = "__Host-sf_admin_csrf$SUFFIX"

        private const val MAX_FORM_BYTES = 4_096L
        private val IPV4 = Regex("""((25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(25[0-5]|2[0-4]\d|1?\d?\d)""")
        private val IPV6 = Regex("""[0-9a-fA-F:.]+(%25[\w.-]+)?""")
    }

    fun routes(route: Route) = with(route) {
        get(HOME) {
            if (!call.fromHome()) return@get
            val session = call.session()
            if (session == null) call.signInPage() else call.dashboard(session.second)
        }
        get(LANGUAGE) {
            if (!call.fromHome()) return@get
            val choice = call.request.queryParameters["set"].takeIf { Language.ofCode(it) != null } ?: ""
            call.response.cookies.append(
                Cookie(LANG_COOKIE, choice, maxAge = if (choice.isEmpty()) 0 else 60 * 60 * 24 * 365, path = "/", secure = true, extensions = mapOf("SameSite" to "Lax")),
            )
            call.respondRedirect(HOME)
        }
        post(LOGIN) {
            if (!call.fromHome()) return@post
            val form = call.form { call.request.cookies[SIGN_IN_CSRF] } ?: return@post
            when (val result = admin.signIn(form["passphrase"].orEmpty(), call.request.local.remoteAddress)) {
                is NetworkAdmin.SignIn.Done -> {
                    call.cookie(SESSION, result.token, (NetworkAdmin.ABSOLUTE_MILLIS / 1000).toInt())
                    call.cookie(SIGN_IN_CSRF, "", 0)
                    call.respondRedirect(HOME)
                }
                NetworkAdmin.SignIn.Wrong -> call.signInPage("netadmin.error.wrong", HttpStatusCode.Unauthorized)
                NetworkAdmin.SignIn.Locked -> call.signInPage("netadmin.error.locked", HttpStatusCode.TooManyRequests)
                NetworkAdmin.SignIn.Off -> call.respondText("", status = HttpStatusCode.NotFound)
            }
        }
        action(LOGOUT) { token, _ ->
            admin.signOut(token)
            cookie(SESSION, "", 0)
            respondRedirect(HOME)
        }
        action(SCAN) { _, form ->
            val result = core.libraries.scan(form["library"]?.toLongOrNull() ?: -1)
            done(strings.get(language(), "netadmin.scanned", mapOf("added" to result.added, "updated" to result.updated, "removed" to result.removed)))
        }
        action(REVOKE) { _, form ->
            core.auth.revokeDevice(form["device"]?.toLongOrNull() ?: -1)
            done(strings.get(language(), "netadmin.revoked"))
        }
        action(NAME) { _, form ->
            core.serverName.set(form["name"].orEmpty())
            done(strings.get(language(), "common.saved"))
        }
    }

    /** A change: only from this server's own page, by a signed-in browser. */
    private fun Route.action(path: String, change: suspend ApplicationCall.(token: String, form: Parameters) -> Unit) {
        post(path) {
            if (!call.fromHome()) return@post
            if (call.session() == null) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
            val form = call.form { call.session()?.second?.csrf } ?: return@post
            // Asked again: it may have been turned off while the form was on its way.
            val (token, _) = call.session() ?: return@post call.respondText("", status = HttpStatusCode.Unauthorized)
            try {
                call.change(token, form)
            } catch (e: DomainException) {
                call.session()?.let { call.dashboard(it.second, error = e.code) }
            }
        }
    }

    private suspend fun ApplicationCall.done(notice: String) {
        val session = session() ?: return respondText("", status = HttpStatusCode.Unauthorized)
        dashboard(session.second, notice = notice)
    }

    private fun ApplicationCall.session(): Pair<String, NetworkAdmin.Session>? {
        val token = request.cookies[SESSION]?.ifEmpty { null } ?: return null
        return admin.session(token)?.let { token to it }
    }

    /**
     * The core let the request in on the home-network listener (else "not found"), and the browser
     * asked for this computer by an address or its own name: another site's name that resolves here
     * (DNS rebinding) is refused.
     */
    private suspend fun ApplicationCall.fromHome(): Boolean {
        if (!isHomeNetworkPage) {
            respondText("", status = HttpStatusCode.NotFound)
            return false
        }
        if (askedFor()?.let { (name, port) -> port == request.local.localPort && ownName(name) } != true) {
            respondText("", status = HttpStatusCode.Forbidden)
            return false
        }
        return true
    }

    /**
     * The host (without brackets) and port the browser asked for: HTTP/1.1's Host header, or
     * HTTP/2's :authority, which Ktor gives only as the request's server host and port.
     */
    private fun ApplicationCall.askedFor(): Pair<String, Int>? {
        if (request.httpVersion.startsWith("HTTP/2")) return request.local.serverHost.removeSurrounding("[", "]") to request.local.serverPort
        val host = request.headers[HttpHeaders.Host] ?: return null
        val bracket = host.startsWith("[")
        val name = if (bracket) host.substringAfter('[').substringBefore(']') else host.substringBeforeLast(':')
        val rest = if (bracket) host.substringAfter(']') else host.removePrefix(name)
        val port = if (rest.isEmpty()) 443 else rest.removePrefix(":").toIntOrNull()?.takeIf { rest.startsWith(":") } ?: return null
        // A literal IPv6 address, and nothing else, comes in brackets.
        return if (bracket == (':' in name)) name to port else null
    }

    private fun ownName(name: String): Boolean {
        // Only a literal address is looked at as one, so nothing is ever asked of the DNS.
        if (if (':' in name) IPV6.matches(name) else IPV4.matches(name)) {
            return runCatching { homeAddress(InetAddress.getByName(name.replace("%25", "%"))) }.getOrDefault(false)
        }
        if (name.equals("localhost", ignoreCase = true)) return true
        val own = computerName()?.lowercase()?.removeSuffix(".local")?.ifEmpty { null } ?: return false
        return name.lowercase().let { it == own || it == "$own.local" }
    }

    /**
     * The posted form, or null after refusing it: the browser must say it comes from this very page
     * (Origin), and the form must repeat [csrf]. A form is small; a larger one is not read.
     */
    private suspend fun ApplicationCall.form(csrf: () -> String?): Parameters? {
        val sameOrigin = askedFor()?.let { (name, port) ->
            val base = "https://" + if (':' in name) "[$name]" else name
            val origin = request.headers[HttpHeaders.Origin]?.lowercase()
            origin == "$base:$port".lowercase() || port == 443 && origin == base.lowercase()
        } == true
        val length = request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        val form = if (sameOrigin && length != null && length <= MAX_FORM_BYTES) receiveParameters() else null
        val expected = csrf()
        val sent = form?.get("csrf")
        if (form == null || expected.isNullOrEmpty() || sent == null || !MessageDigest.isEqual(expected.toByteArray(), sent.toByteArray())) {
            respondText("", status = HttpStatusCode.Forbidden)
            return null
        }
        return form
    }

    private fun ApplicationCall.cookie(name: String, value: String, maxAge: Int) {
        response.cookies.append(Cookie(name, value, maxAge = maxAge, path = "/", secure = true, httpOnly = true, extensions = mapOf("SameSite" to "Strict")))
    }

    private suspend fun ApplicationCall.signInPage(error: String? = null, status: HttpStatusCode = HttpStatusCode.OK) {
        val lang = language()
        fun t(key: String) = esc(strings.get(lang, key))
        // Kept while it lasts, so a second tab does not spoil the first one's form.
        val csrf = request.cookies[SIGN_IN_CSRF]?.takeIf { it.length in 20..100 }
            ?: Passwords.newToken().also { cookie(SIGN_IN_CSRF, it, 60 * 60) }
        val body = StringBuilder("<h1>${t("netadmin.title")}</h1>")
        error?.let { body.append("<p class=e role=alert>${t(it)}</p>") }
        body.append("<form method=post action=\"$LOGIN\">").append(hidden("csrf", csrf))
        body.append("<label>${t("netadmin.passphrase")}<input type=password name=passphrase required maxlength=${NetworkAdmin.MAX_LENGTH} autocomplete=current-password autofocus></label>")
        body.append("<button>${t("netadmin.signIn")}</button></form>")
        send(lang, body.toString(), status)
    }

    private suspend fun ApplicationCall.dashboard(session: NetworkAdmin.Session, notice: String? = null, error: String? = null) {
        val lang = language()
        fun t(key: String, params: Map<String, Any> = emptyMap()) = esc(strings.get(lang, key, params))
        val token = hidden("csrf", session.csrf)
        fun button(action: String, label: String, field: String = "") = "<form method=post action=\"$action\">$token$field<button>${t(label)}</button></form>"
        val body = StringBuilder("<h1>${t("netadmin.title")}</h1>")
        error?.takeIf(strings::has)?.let { body.append("<p class=e role=alert>${t(it)}</p>") }
        notice?.let { body.append("<p class=n role=status>${esc(it)}</p>") }
        body.append("<h2>${t("netadmin.libraries")}</h2><ul>")
        core.libraries.libraries().forEach { body.append("<li><b>${esc(it.displayName ?: it.name)}</b>${button(SCAN, "netadmin.scan", hidden("library", it.id.toString()))}</li>") }
        body.append("</ul><h2>${t("netadmin.devices")}</h2>")
        val devices = core.auth.devices()
        if (devices.isEmpty()) body.append("<p class=m>${t("netadmin.noDevices")}</p>")
        body.append("<ul>")
        devices.forEach { body.append("<li><span><b>${esc(it.name)}</b> <span class=m>${t("netadmin.deviceOf", mapOf("user" to it.userName))}</span></span>${button(REVOKE, "netadmin.revoke", hidden("device", it.id.toString()))}</li>") }
        body.append("</ul><h2>${t("netadmin.name")}</h2><form method=post action=\"$NAME\">$token")
        body.append("<label><input type=text name=name aria-label=\"${t("netadmin.name")}\" value=\"${esc(core.serverName.current)}\" maxlength=${com.ks.streamflix.server.domain.ServerName.MAX_LENGTH}></label>")
        body.append("<button>${t("common.save")}</button></form><p class=m>${t("netadmin.more")}</p>")
        body.append(button(LOGOUT, "netadmin.signOut"))
        send(lang, body.toString(), HttpStatusCode.OK)
    }

    private fun hidden(name: String, value: String) = "<input type=hidden name=$name value=\"${esc(value)}\">"

    private suspend fun ApplicationCall.send(lang: Language, body: String, status: HttpStatusCode) {
        val choice = request.cookies[LANG_COOKIE].orEmpty()
        val languages = listOf("" to "common.language.system", "en" to "common.language.english", "hi" to "common.language.hindi").joinToString("") { (code, key) ->
            "<a href=\"$LANGUAGE?set=$code\"${if (code == choice) " aria-current=true" else ""}>${esc(strings.get(lang, key))}</a>"
        }
        response.header(HttpHeaders.CacheControl, "no-store")
        // "same-origin", not "no-referrer": that would make the browser send "Origin: null" with the forms.
        response.header("Referrer-Policy", "same-origin")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("X-Frame-Options", "DENY")
        response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
        respondText(html(core, lang, strings.get(lang, "netadmin.title"), "<nav>$languages</nav>$body"), ContentType.Text.Html.withParameter("charset", "utf-8"), status)
    }
}
