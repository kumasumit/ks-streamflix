package com.ks.streamflix.plugins.browserremote

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.plugins.web.playerMessages
import com.ks.streamflix.plugins.web.playerScript
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.Passwords
import com.ks.streamflix.server.http.BrowserPaths
import com.ks.streamflix.server.http.BrowserVisitor
import com.ks.streamflix.server.http.browserVisitor
import com.ks.streamflix.server.http.countedAs
import com.ks.streamflix.server.http.isBrowser
import com.ks.streamflix.server.http.literalAddress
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
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.security.MessageDigest

/**
 * The pages of the browser listener, and nowhere else: sign in, the user's libraries, their items,
 * and playing one. No setup, setting, folder path, device or address of this computer is on them.
 */
internal class SitePages(private val core: Core, private val strings: Strings, private val accounts: BrowserAccounts) {
    companion object {
        private const val HOME = BrowserPaths.HOME
        private const val SIGN_IN = "$HOME/sign-in"
        private const val SIGN_OUT = "$HOME/sign-out"
        private const val LANGUAGE = "$HOME/lang"

        private val SUFFIX = if (System.getProperty("streamflix.variant") == "dev") "_dev" else ""
        /** `__Host-`: a browser keeps it only if it is Secure, for this host and every path. */
        val SESSION = "__Host-sf_remote$SUFFIX"
        /** The sign-in form's CSRF token, before there is a session. */
        val SIGN_IN_CSRF = "__Host-sf_remote_csrf$SUFFIX"

        /** What answers without a sign-in. */
        val OPEN_PATHS = listOf("GET $SIGN_IN", "POST $SIGN_IN", "GET $LANGUAGE")
        /** What a signed-in browser may ask for. */
        val PATHS = listOf("GET $HOME", "GET $HOME/library/{id}", "GET $HOME/watch/{id}", "POST $SIGN_OUT")

        private const val MAX_FORM_BYTES = 4_096L
    }

    fun routes(route: Route) = with(route) {
        get(SIGN_IN) {
            if (!call.here()) return@get
            if (call.browserVisitor != null) return@get call.respondRedirect(HOME)
            call.signInPage()
        }
        post(SIGN_IN) {
            if (!call.here()) return@post
            val form = call.form { call.request.cookies[SIGN_IN_CSRF] } ?: return@post
            val address = call.request.local.remoteAddress
            val caller = literalAddress(address.substringBefore('%'))?.let(::countedAs) ?: address
            when (val result = accounts.signIn(form["name"].orEmpty(), form["password"].orEmpty(), caller)) {
                is BrowserAccounts.SignIn.Done -> {
                    call.cookie(SESSION, result.token, (BrowserAccounts.ABSOLUTE_MILLIS / 1000).toInt())
                    call.cookie(SIGN_IN_CSRF, "", 0)
                    call.respondRedirect(HOME)
                }
                BrowserAccounts.SignIn.Wrong -> call.signInPage("browser.error.wrong", HttpStatusCode.Unauthorized)
                BrowserAccounts.SignIn.Locked -> call.signInPage("browser.error.locked", HttpStatusCode.TooManyRequests)
            }
        }
        post(SIGN_OUT) {
            val visitor = call.visitor() ?: return@post
            call.form { visitor.csrf } ?: return@post
            accounts.signOut(visitor.session)
            call.cookie(SESSION, "", 0)
            call.respondRedirect(SIGN_IN)
        }
        get(LANGUAGE) {
            if (!call.here()) return@get
            val choice = call.request.queryParameters["set"].takeIf { Language.ofCode(it) != null } ?: ""
            call.response.cookies.append(
                Cookie(LANG_COOKIE, choice, maxAge = if (choice.isEmpty()) 0 else 60 * 60 * 24 * 365, path = "/", secure = true, extensions = mapOf("SameSite" to "Lax")),
            )
            call.respondRedirect(HOME)
        }
        get(HOME) {
            val visitor = call.visitor() ?: return@get
            val lang = call.language()
            val body = StringBuilder("<h1>${text(lang, "web.libraries.heading")}</h1>")
            // A library shows once it has a file to show.
            val libraries = core.access.visibleLibraries(visitor.user).filter { it.itemCount > 0 }
            if (libraries.isEmpty()) body.append("<p class=m>${text(lang, "browser.site.empty")}</p>")
            body.append("<ul>")
            libraries.forEach { body.append("<li><a href=\"$HOME/library/${it.id}\">${esc(libraryName(lang, it))}</a></li>") }
            body.append("</ul>")
            call.send(lang, strings.get(lang, "web.libraries.heading"), body.toString(), visitor)
        }
        get("$HOME/library/{id}") {
            val visitor = call.visitor() ?: return@get
            val lang = call.language()
            try {
                val library = core.libraries.library(call.parameters["id"]?.toLongOrNull() ?: -1)
                val items = core.access.visibleItems(visitor.user, library)
                val body = StringBuilder("<p><a href=\"$HOME\">← ${text(lang, "web.libraries.heading")}</a></p><h1>${esc(libraryName(lang, library))}</h1>")
                if (items.isEmpty()) body.append("<p class=m>${text(lang, "web.library.empty")}</p>")
                fun rows(some: List<Item>) {
                    body.append("<ul>")
                    some.forEach {
                        body.append("<li><a href=\"$HOME/watch/${it.id}\"><img class=thumb alt=\"\" loading=lazy src=\"${ApiV1.ITEMS}/${it.id}/image/poster?width=160\">${esc(title(lang, it))}</a>")
                        if (!it.available) body.append("<span class=m>${text(lang, "web.item.unavailable")}</span>")
                        body.append("</li>")
                    }
                    body.append("</ul>")
                }
                when (library.kind) {
                    LibraryKind.SHOWS -> items.groupBy { it.series ?: it.title }.forEach { (series, episodes) ->
                        body.append("<h2>${esc(series)}</h2>")
                        rows(episodes)
                    }
                    LibraryKind.PHOTOS -> {
                        body.append("<div class=grid>")
                        items.filter { it.available }.forEach {
                            body.append("<a href=\"$HOME/watch/${it.id}\"><img loading=lazy src=\"${ApiV1.ITEMS}/${it.id}/image/poster?width=320\" alt=\"${esc(it.title)}\"></a>")
                        }
                        body.append("</div>")
                    }
                    else -> rows(items)
                }
                // A poster there is none of is not shown.
                call.send(lang, libraryName(lang, library), body.toString(), visitor, "document.querySelectorAll('img.thumb').forEach(i=>{const gone=()=>i.remove();i.addEventListener('error',gone);if(i.complete&&i.naturalWidth===0&&i.loading!=='lazy')gone()})")
            } catch (e: DomainException) {
                call.missing(lang, visitor, e.code)
            }
        }
        get("$HOME/watch/{id}") {
            val visitor = call.visitor() ?: return@get
            val lang = call.language()
            try {
                val item = core.access.item(visitor.user, call.parameters["id"]?.toLongOrNull() ?: -1)
                val name = title(lang, item)
                val body = StringBuilder("<p><a href=\"$HOME/library/${item.libraryId}\">← ${text(lang, "web.libraries.heading")}</a></p><h1>${esc(name)}</h1>")
                var script: String? = null
                if (item.kind == ItemKind.PHOTO) {
                    body.append("<img class=photo src=\"${ApiV1.ITEMS}/${item.id}/image/poster?width=1920\" alt=\"${esc(item.title)}\">")
                } else {
                    val source = ApiV1.stream(item.id)
                    // A song has no picture of its own to play: its cover stands in.
                    val cover = if (item.kind == ItemKind.SONG) " poster=\"${ApiV1.ITEMS}/${item.id}/image/poster?width=640\"" else ""
                    body.append("<video controls autoplay playsinline preload=metadata data-src=\"$source\"$cover></video>")
                    body.append("<p id=unsupported class=e hidden>${text(lang, "web.watch.unsupported")}</p><p id=plot></p>")
                    script = "document.querySelector('video').addEventListener('error',()=>{document.getElementById('unsupported').hidden=false});" +
                        playerScript(item.id, playerMessages { strings.get(lang, it) }, BrowserPaths.CSRF_HEADER to visitor.csrf)
                }
                call.send(lang, name, body.toString(), visitor, script)
            } catch (e: DomainException) {
                call.missing(lang, visitor, e.code)
            }
        }
    }

    private fun text(lang: Language, key: String) = esc(strings.get(lang, key))

    /** The owner's name for the library, else its kind's default name in the page's language ("Series" for shows). */
    private fun libraryName(lang: Language, library: com.ks.streamflix.api.Library): String = library.displayName ?: strings.get(
        lang,
        when (library.kind) {
            com.ks.streamflix.api.LibraryKind.MOVIES -> "web.library.kind.movies"
            com.ks.streamflix.api.LibraryKind.SHOWS -> "web.library.kind.shows"
            com.ks.streamflix.api.LibraryKind.PHOTOS -> "web.library.kind.photos"
            com.ks.streamflix.api.LibraryKind.SONGS -> "web.library.kind.songs"
            com.ks.streamflix.api.LibraryKind.MUSIC_VIDEOS -> "web.library.kind.musicVideos"
            com.ks.streamflix.api.LibraryKind.DOCUMENTS -> "web.library.kind.documents"
        },
    )

    private fun title(lang: Language, item: Item): String = when (item.kind) {
        ItemKind.MOVIE -> item.year?.let { "${item.title} ($it)" } ?: item.title
        ItemKind.EPISODE -> strings.get(lang, "web.episode", mapOf("season" to (item.season ?: 0).toString(), "episode" to (item.episode ?: 0).toString())) + " · ${item.title}"
        ItemKind.PHOTO, ItemKind.VIDEO, ItemKind.SONG, ItemKind.MUSIC_VIDEO, ItemKind.DOCUMENT -> item.title
    }

    /** On the browser listener, or "not found": these pages exist nowhere else. */
    private suspend fun ApplicationCall.here(): Boolean {
        if (!isBrowser) respondText("", status = HttpStatusCode.NotFound)
        return isBrowser
    }

    private suspend fun ApplicationCall.visitor(): BrowserVisitor? {
        if (!here()) return null
        return browserVisitor ?: run { respondRedirect(SIGN_IN); null }
    }

    /**
     * The posted form, or null after refusing it. The listener has checked that it comes from this
     * site (Origin); it must also repeat [csrf]. A form is small; a larger one is not read.
     */
    private suspend fun ApplicationCall.form(csrf: () -> String?): Parameters? {
        val length = request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        val form = if (length != null && length <= MAX_FORM_BYTES) receiveParameters() else null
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
        // Kept while it lasts, so a second tab does not spoil the first one's form.
        val csrf = request.cookies[SIGN_IN_CSRF]?.takeIf { it.length in 20..100 }
            ?: Passwords.newToken().also { cookie(SIGN_IN_CSRF, it, 60 * 60) }
        val body = StringBuilder("<h1>${text(lang, "web.login.heading")}</h1>")
        error?.let { body.append("<p class=e role=alert>${text(lang, it)}</p>") }
        body.append("<form method=post action=\"$SIGN_IN\"><input type=hidden name=csrf value=\"${esc(csrf)}\">")
        body.append("<label>${text(lang, "web.field.name")}<input type=text name=name required maxlength=64 autocomplete=username autocapitalize=off autofocus></label>")
        body.append("<label>${text(lang, "web.field.password")}<input type=password name=password required maxlength=100 autocomplete=current-password></label>")
        body.append("<button>${text(lang, "web.login.submit")}</button></form><p class=m>${text(lang, "browser.site.help")}</p>")
        send(lang, strings.get(lang, "web.login.heading"), body.toString(), null, null, status)
    }

    private suspend fun ApplicationCall.missing(lang: Language, visitor: BrowserVisitor, code: String) =
        send(lang, strings.get(lang, code), "<p><a href=\"$HOME\">← ${text(lang, "web.libraries.heading")}</a></p><p class=e role=alert>${text(lang, code)}</p>", visitor, null, HttpStatusCode.NotFound)

    private suspend fun ApplicationCall.send(
        lang: Language, title: String, body: String, visitor: BrowserVisitor?, script: String? = null, status: HttpStatusCode = HttpStatusCode.OK,
    ) {
        val brand = if (core.info().dev) "KS StreamFlix DEV" else "KS StreamFlix"
        val choice = request.cookies[LANG_COOKIE].orEmpty()
        val nav = StringBuilder("<nav><b>$brand</b> ")
        listOf("" to "common.language.system", "en" to "common.language.english", "hi" to "common.language.hindi").forEach { (code, key) ->
            nav.append("<a href=\"$LANGUAGE?set=$code\"${if (code == choice) " aria-current=true" else ""}>${text(lang, key)}</a>")
        }
        if (visitor != null) {
            nav.append("<form method=post action=\"$SIGN_OUT\"><input type=hidden name=csrf value=\"${esc(visitor.csrf)}\"><button>${text(lang, "web.signOut")}</button></form>")
        }
        nav.append("</nav>")
        // Only the script this page was sent with runs.
        val nonce = Passwords.newToken()
        val scripted = if (script == null) "" else "<script nonce=\"$nonce\">$script</script>"
        response.header(HttpHeaders.CacheControl, "no-store")
        // "same-origin", not "no-referrer": that would make the browser send "Origin: null" with the forms.
        response.header("Referrer-Policy", "same-origin")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("X-Frame-Options", "DENY")
        response.header(
            "Content-Security-Policy",
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-$nonce'; img-src 'self' data:; media-src 'self'; connect-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
        )
        respondText(html(lang, "$title · $brand", "$nav$body$scripted"), ContentType.Text.Html.withParameter("charset", "utf-8"), status)
    }
}
