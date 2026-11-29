package com.ks.streamflix.server.http

import com.ks.streamflix.server.plugin.CSRF_COOKIE
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.host
import io.ktor.server.request.port
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondText
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

private val CsrfKey = io.ktor.util.AttributeKey<String>("streamflix.csrf")
private val random = SecureRandom()

/**
 * The browser pages' CSRF token (double submit, specs/plan-phase1-security.md): a random value in a
 * `SameSite=Strict`, `HttpOnly` cookie, repeated in every form. A page from another site can neither
 * read the cookie nor send it.
 */
fun ApplicationCall.csrfToken(): String {
    attributes.getOrNull(CsrfKey)?.let { return it }
    val token = request.cookies[CSRF_COOKIE]?.takeIf { it.length in 20..100 }
        ?: Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24).also(random::nextBytes)).also {
            response.cookies.append(Cookie(CSRF_COOKIE, it, path = "/", httpOnly = true, extensions = mapOf("SameSite" to "Strict")))
        }
    attributes.put(CsrfKey, token)
    return token
}

/** [html] with the CSRF token added to every `<form method=post …>`. */
fun ApplicationCall.withCsrf(html: String): String {
    val field = "<input type=hidden name=csrf value=\"${csrfToken()}\">"
    return html.replace(Regex("(<form method=post[^>]*>)")) { it.value + field }
}

/**
 * The posted form, or null after answering 403: the form must carry this browser's CSRF token, and
 * the Origin header, when sent, must be this server (the same host and port).
 */
suspend fun ApplicationCall.postedForm(): Parameters? {
    val form = if (fromThisServer()) receiveParameters() else null
    if (form == null || !isCsrfToken(form["csrf"])) {
        respondText("", status = HttpStatusCode.Forbidden)
        return null
    }
    return form
}

/** The Origin header, when sent, is this server (the same host and port). A form with files checks this itself. */
fun ApplicationCall.fromThisServer(): Boolean {
    val origin = request.headers[HttpHeaders.Origin]
    return origin == null || origin == "null" || runCatching {
        val uri = java.net.URI(origin)
        uri.host.equals(request.host(), ignoreCase = true) && (if (uri.port == -1) 80 else uri.port) == request.port()
    }.getOrDefault(false)
}

/** [sent], a form's `csrf` field, is the token in this browser's cookie. */
fun ApplicationCall.isCsrfToken(sent: String?): Boolean {
    val cookie = request.cookies[CSRF_COOKIE]
    return cookie != null && sent != null && MessageDigest.isEqual(cookie.toByteArray(), sent.toByteArray())
}
