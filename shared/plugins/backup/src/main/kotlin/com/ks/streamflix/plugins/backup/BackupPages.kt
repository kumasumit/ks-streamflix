package com.ks.streamflix.plugins.backup

import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.http.fromThisServer
import com.ks.streamflix.server.http.isCsrfToken
import com.ks.streamflix.server.http.isLocal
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
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The administrator's backup page, on the server computer only. */
internal class BackupPages(private val core: Core, private val strings: Strings, private val service: BackupService) {
    companion object {
        const val HOME = "/plugins/backup"
        private val date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }

    fun routes(route: Route) = with(route) {
        authenticate(SESSION_AUTH, optional = true) {
            get(HOME) {
                if (!call.administrator()) return@get
                call.page()
            }
            post("$HOME/now") {
                if (!call.administrator()) return@post
                call.postedForm() ?: return@post
                withContext(Dispatchers.IO) { service.backUp(Kind.MANUAL) }
                call.respondRedirect(HOME)
            }
            get("$HOME/file/{name}") {
                if (!call.administrator()) return@get
                val kept = service.backups.named(call.parameters["name"].orEmpty())
                    ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
                call.download(kept.file.fileName.toString(), withContext(Dispatchers.IO) { Files.readAllBytes(kept.file) })
            }
            post("$HOME/export") {
                if (!call.administrator()) return@post
                val form = call.postedForm() ?: return@post
                val passphrase = form["passphrase"].orEmpty()
                if (passphrase != form["again"].orEmpty()) return@post call.page("backup.error.differ")
                val identity = core.identity ?: return@post call.page("backup.error.failed")
                val bytes = try {
                    withContext(Dispatchers.IO) { service.export(passphrase, identity) }
                } catch (e: Exception) {
                    return@post call.page(problem(e))
                }
                val day = DateTimeFormatter.ofPattern("yyyyMMdd").format(Instant.now().atZone(ZoneId.systemDefault()))
                call.download("streamflix-move-$day${Archive.EXTENSION}", bytes)
            }
            // A kept backup, chosen from the list.
            post("$HOME/restore") {
                if (!call.administrator()) return@post
                val form = call.postedForm() ?: return@post
                val kept = service.backups.named(form["name"].orEmpty()) ?: return@post call.page("backup.error.again")
                call.check(kept.file, null)
            }
            // A file from elsewhere, perhaps encrypted.
            post("$HOME/check") {
                if (!call.administrator()) return@post
                if (!call.fromThisServer()) return@post call.respondText("", status = HttpStatusCode.Forbidden)
                call.upload()
            }
            post("$HOME/confirm") {
                if (!call.administrator()) return@post
                val form = call.postedForm() ?: return@post
                try {
                    withContext(Dispatchers.IO) { service.restores.confirm(form["id"].orEmpty(), form["retired"] == "yes") }
                } catch (e: Exception) {
                    return@post call.page(problem(e))
                }
                call.respondRedirect(HOME)
            }
            post("$HOME/cancel") {
                if (!call.administrator()) return@post
                call.postedForm() ?: return@post
                withContext(Dispatchers.IO) { service.restores.cancel() }
                call.respondRedirect(HOME)
            }
        }
    }

    private suspend fun ApplicationCall.upload() {
        var csrf: String? = null
        var passphrase: String? = null
        var file: Path? = null
        try {
            try {
                receiveMultipart(formFieldLimit = Archive.MAX_TOTAL).forEachPart { part ->
                    try {
                        if (part is PartData.FormItem && part.name == "csrf") csrf = part.value
                        if (part is PartData.FormItem && part.name == "passphrase") passphrase = part.value
                        // Only after the token, which every form of ours sends first.
                        if (part is PartData.FileItem && part.name == "file" && file == null && isCsrfToken(csrf)) {
                            withContext(Dispatchers.IO) {
                                val target = service.backups.temporary()
                                file = target
                                part.provider().toInputStream().use { Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING) }
                                ownerOnly(target)
                            }
                        }
                    } finally {
                        part.dispose()
                    }
                }
            } catch (e: java.io.IOException) {
                System.err.println("Receiving a backup failed (${e.javaClass.simpleName})")
                return page("backup.error.failed")
            }
            if (!isCsrfToken(csrf)) return respondText("", status = HttpStatusCode.Forbidden)
            val received = file ?: return page("backup.error.notBackup")
            check(received, passphrase?.takeIf { it.isNotEmpty() }?.toCharArray())
        } finally {
            file?.let(Files::deleteIfExists)
        }
    }

    private suspend fun ApplicationCall.check(file: Path, passphrase: CharArray?) {
        try {
            withContext(Dispatchers.IO) { service.restores.check(file, passphrase) }
        } catch (e: Exception) {
            return page(problem(e))
        } finally {
            passphrase?.fill(' ')
        }
        page()
    }

    private fun problem(e: Exception): String {
        if (e is BackupException) return e.code
        System.err.println("Backup or restore failed: ${e.javaClass.simpleName}: ${e.message}")
        return "backup.error.failed"
    }

    private suspend fun ApplicationCall.download(name: String, bytes: ByteArray) {
        response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"$name\"")
        response.header(HttpHeaders.CacheControl, "no-store")
        response.header("X-Content-Type-Options", "nosniff")
        respondBytes(bytes, ContentType.Application.OctetStream)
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
        val lang = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])
        fun t(key: String, params: Map<String, Any> = emptyMap()) = esc(strings.get(lang, key, params))
        fun time(millis: Long) = date.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
        fun button(action: String, label: String, fields: String = "") =
            "<form method=post action=\"$HOME/$action\">$fields<button>${t(label)}</button></form>"
        val restores = service.restores
        val body = StringBuilder("<p><a href=\"/\">← ${t("common.back")}</a></p><h1>${t("backup.title")}</h1>")
        error?.let { body.append("<p class=e role=alert>${t(it, mapOf("min" to BackupService.MIN_PASSPHRASE, "max" to BackupService.MAX_PASSPHRASE))}</p>") }
        when (restores.outcome) {
            Outcome.RESTORED, Outcome.APPLIED -> body.append("<p class=n role=status>${t("backup.restored")}</p><p>${t("backup.after")}</p>")
            Outcome.UNDONE -> body.append("<p class=e role=alert>${t("backup.undone")}</p>")
            Outcome.FAILED -> body.append("<p class=e role=alert>${t("backup.notApplied")}</p>")
            null -> {}
        }
        val preview = restores.preview
        if (restores.pending) {
            body.append("<h2>${t("backup.pending.title")}</h2><p class=n role=status>${t("backup.pending")}</p>")
            body.append(button("cancel", "backup.cancel"))
        } else if (preview != null) {
            body.append("<h2>${t("backup.preview.title")}</h2><ul>")
            listOf(
                "backup.preview.made" to time(preview.created),
                "backup.preview.version" to preview.appVersion,
                "backup.preview.system" to preview.platform,
                "backup.preview.libraries" to preview.libraries.joinToString(", ").ifEmpty { "-" },
                "backup.preview.users" to preview.users.toString(),
                "backup.preview.items" to preview.items.toString(),
            ).forEach { (label, value) -> body.append("<li><span>${t(label)}</span><span>${esc(value)}</span></li>") }
            body.append("</ul><p><b>${t("backup.preview.replaces")}</b></p>")
            val id = "<input type=hidden name=id value=\"${esc(preview.id)}\">"
            if (preview.serverId != null) {
                body.append("<p>${t("backup.preview.move", mapOf("id" to preview.serverId.take(16)))}</p>")
                body.append(button("confirm", "backup.confirm", "$id<label><input type=checkbox name=retired value=yes required> ${t("backup.preview.retired")}</label>"))
            } else {
                // Said before restoring (specs/plan-phase2.md, B3), with the way that avoids it.
                body.append("<p class=e role=alert><b>${t("backup.preview.pairAgain")}</b></p><p>${t("backup.preview.newIdentity")} <a href=\"#move\">${t("backup.move.title")}</a></p>")
                body.append(button("confirm", "backup.confirm", id))
            }
            body.append(button("cancel", "backup.cancel"))
        }
        body.append("<h2>${t("backup.kept.title")}</h2><p>${t("backup.intro")}</p><p class=m>${t("backup.local")}</p>")
        service.problem?.let { body.append("<p class=e role=alert>${t(it)}</p>") }
        body.append(button("now", "backup.now"))
        val kept = service.backups.list()
        if (kept.isEmpty()) body.append("<p class=m>${t("backup.none")}</p>")
        else {
            body.append("<ul>")
            kept.forEach {
                val name = it.file.fileName.toString()
                val size = "%.1f MB".format(it.size / 1_048_576.0)
                body.append("<li><span>${date.format(it.made)} · ${t("backup.kind.${it.kind.name.lowercase()}")} · $size</span>")
                body.append("<span><a href=\"$HOME/file/${esc(name)}\">${t("backup.download")}</a></span>")
                if (!restores.pending) body.append(button("restore", "backup.restore", "<input type=hidden name=name value=\"${esc(name)}\">"))
                body.append("</li>")
            }
            body.append("</ul>")
        }
        body.append("<h2 id=move>${t("backup.move.title")}</h2><p>${t("backup.move")}</p><p class=m>${t("backup.move.rules", mapOf("min" to BackupService.MIN_PASSPHRASE))}</p>")
        body.append("<form method=post action=\"$HOME/export\">")
        listOf("passphrase" to "backup.passphrase", "again" to "backup.again").forEach { (name, label) ->
            body.append("<label>${t(label)}<input type=password name=$name required minlength=${BackupService.MIN_PASSPHRASE} maxlength=${BackupService.MAX_PASSPHRASE} autocomplete=new-password></label>")
        }
        body.append("<button>${t("backup.move.download")}</button></form>")
        if (!restores.pending) {
            body.append("<h2>${t("backup.file.title")}</h2><p>${t("backup.file")}</p>")
            body.append("<form method=post action=\"$HOME/check\" enctype=\"multipart/form-data\">")
            body.append("<label>${t("backup.file.choose")}<input type=file name=file accept=\"${Archive.EXTENSION}\" required></label>")
            body.append("<label>${t("backup.file.passphrase")}<input type=password name=passphrase maxlength=${BackupService.MAX_PASSPHRASE} autocomplete=off></label>")
            body.append("<button>${t("backup.file.check")}</button></form>")
        }
        response.header(HttpHeaders.CacheControl, "no-store")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
        val title = strings.get(lang, "backup.title")
        val dev = if (core.info().dev) " DEV" else ""
        respondText(
            withCsrf(
                "<!doctype html><html lang=${lang.code}><head><meta charset=utf-8><meta name=viewport content=\"width=device-width, initial-scale=1\">" +
                    "<title>${esc(title)} · KS StreamFlix$dev</title><style>$CSS</style></head><body>$body</body></html>",
            ),
            ContentType.Text.Html.withParameter("charset", "utf-8"),
        )
    }
}

private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

private const val CSS = ":root{color-scheme:light dark}body{font:15px/1.5 ui-sans-serif,system-ui,-apple-system,\"Segoe UI\",\"Noto Sans Devanagari\",sans-serif;" +
    "max-width:640px;margin:0 auto;padding:1.5rem;overflow-wrap:anywhere}.m{opacity:.7;font-size:13px}.e{color:#dc2626}.n{color:#16a34a}" +
    "form{margin:.75rem 0}label{display:block;margin:.5rem 0}button,input:not([type=checkbox]){height:2.25rem;padding:0 .75rem;font:inherit;max-width:100%;box-sizing:border-box}" +
    "input[type=password]{width:100%}ul{padding:0}li{display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:1rem;list-style:none}li form{margin:.25rem 0}"
