package com.ks.streamflix.windows

import com.ks.streamflix.api.Trains
import com.ks.streamflix.client.DesktopVariant
import com.ks.streamflix.client.FirewallRule
import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.http.isLocal
import com.ks.streamflix.server.http.postedForm
import com.ks.streamflix.server.http.withCsrf
import com.ks.streamflix.server.lang.Language
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.LANG_COOKIE
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.SESSION_AUTH
import com.ks.streamflix.server.plugin.ServerPlugin
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Plugin `windows-firewall` (phase 2, train C; specs/plan-phase2.md, B7): offers a Windows Firewall
 * rule for private networks only, so phones and TVs reach the server. The window asks on the first
 * start; the dashboard offers it again. `netsh` runs behind Windows' administrator prompt, through
 * PowerShell, with a fixed command: nothing anyone typed is in it, only the server's two port
 * numbers. A "no" is kept; no rule is ever changed or removed. DEV has its own rule name. Without
 * the train, or on another system, it adds nothing.
 */
class WindowsFirewall(
    private val enabled: Boolean = Trains.C && System.getProperty("os.name").startsWith("Windows"),
    private val dev: Boolean = DesktopVariant.current.dev,
    private val discoveryPort: Int = DesktopVariant.current.port,
    /** Runs a command and returns its exit code. */
    private val run: (List<String>) -> Int = ::runCommand,
) : ServerPlugin, FirewallRule {
    override val id = "windows-firewall"

    private class Installed(val core: Core, val answer: Path)

    private var installed: Installed? = null

    override fun install(context: PluginContext) {
        if (!enabled) return
        Files.createDirectories(context.dataDir)
        installed = Installed(context.core, context.dataDir.resolve("answer"))
        context.addAdminPage("firewall.title", HOME)
        val strings = context.strings
        context.routes {
            authenticate(SESSION_AUTH, optional = true) {
                get(HOME) {
                    if (!call.administrator()) return@get
                    call.page(context.core, strings::get, failed = call.request.queryParameters["failed"] != null)
                }
                post("$HOME/add") {
                    if (!call.administrator()) return@post
                    call.postedForm() ?: return@post
                    // Windows asks on this computer's screen, which takes a while.
                    val added = withContext(Dispatchers.IO) { add() }
                    call.respondRedirect(if (added) HOME else "$HOME?failed")
                }
            }
        }
    }

    /** True until the question has been answered, one way or the other. */
    override val askNow: Boolean get() = installed?.answer?.exists() == false

    override fun decline() {
        val here = installed ?: return
        if (askNow) here.answer.writeText(DECLINED)
    }

    /** Asks Windows to add the rule; a refusal is kept as a "no". Waits for the administrator prompt. */
    @Synchronized
    override fun add(): Boolean {
        val here = installed ?: return false
        val port = runBlocking { here.core.info().port }
        val added = runCatching { run(command(ruleName(dev), port, discoveryPort)) == 0 }.getOrDefault(false)
        if (added) here.answer.writeText(addedFor(port)) else if (askNow) here.answer.writeText(DECLINED)
        return added
    }

    private fun addedFor(port: Int) = "added $port $discoveryPort"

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

    private suspend fun ApplicationCall.page(core: Core, text: (Language, String, Map<String, Any>) -> String, failed: Boolean) {
        val lang = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])
        fun t(key: String, params: Map<String, Any> = emptyMap()) = esc(text(lang, key, params))
        val info = core.info()
        val here = installed ?: return
        val added = here.answer.exists() && here.answer.readText() == addedFor(info.port)
        val body = StringBuilder("<p><a href=\"/\">← ${t("common.back")}</a></p><h1>${t("firewall.title")}</h1>")
        body.append("<p>${t("firewall.intro", mapOf("port" to info.port.toString(), "discovery" to discoveryPort.toString()))}</p>")
        if (failed) body.append("<p class=e role=alert>${t("firewall.failed")}</p>")
        body.append("<p><b>${t(if (added) "firewall.added" else "firewall.none")}</b></p>")
        body.append("<form method=post action=\"$HOME/add\"><button>${t("firewall.add")}</button></form><p class=m>${t("firewall.public")}</p>")
        response.header(HttpHeaders.CacheControl, "no-store")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
        val page = "<!doctype html><html lang=${lang.code}><head><meta charset=utf-8><meta name=viewport content=\"width=device-width, initial-scale=1\">" +
            "<title>${t("firewall.title")} · KS StreamFlix${if (info.dev) " DEV" else ""}</title><style>$CSS</style></head><body>$body</body></html>"
        respondText(withCsrf(page), ContentType.Text.Html.withParameter("charset", "utf-8"))
    }

    companion object {
        const val HOME = "/plugins/windows-firewall"
        private const val DECLINED = "declined"
        private const val CSS = ":root{color-scheme:light dark}body{font:15px/1.5 ui-sans-serif,system-ui,\"Segoe UI\",\"Noto Sans Devanagari\",sans-serif;" +
            "max-width:640px;margin:0 auto;padding:1.5rem;overflow-wrap:anywhere}.m{opacity:.7;font-size:13px}.e{color:#dc2626}button{height:2.25rem;padding:0 .75rem;font:inherit}"

        private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

        /** Each variant's own rule name, so one never stands for the other. */
        fun ruleName(dev: Boolean) = if (dev) "KS StreamFlix DEV (home network)" else "KS StreamFlix (home network)"

        /** What runs with the administrator's rights: two rules, both for private networks only. */
        fun elevatedScript(name: String, port: Int, discoveryPort: Int): String {
            require(port in 1..65_535 && discoveryPort in 1..65_535)
            // netsh by its full path: an elevated process must not take another one from PATH.
            fun rule(protocol: String, port: Int) = "& \"${'$'}env:SystemRoot\\System32\\netsh.exe\" advfirewall firewall add rule " +
                "'name=$name' dir=in action=allow profile=private protocol=$protocol localport=$port"
            return listOf(rule("TCP", port), "if (${'$'}LASTEXITCODE -ne 0) { exit ${'$'}LASTEXITCODE }", rule("UDP", discoveryPort), "exit ${'$'}LASTEXITCODE")
                .joinToString("\n")
        }

        /** Starts [elevatedScript] behind the administrator prompt and passes its exit code on; refused: 1. */
        fun launcherScript(name: String, port: Int, discoveryPort: Int): String =
            "try { ${'$'}p = Start-Process -FilePath \"${'$'}PSHOME\\powershell.exe\" -Verb RunAs -WindowStyle Hidden -Wait -PassThru " +
                "-ArgumentList '-NoProfile','-NonInteractive','-EncodedCommand','${WindowsSystem.encoded(elevatedScript(name, port, discoveryPort))}'; " +
                "exit ${'$'}p.ExitCode } catch { exit 1 }"

        fun command(name: String, port: Int, discoveryPort: Int): List<String> = listOf(
            "powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
            "-EncodedCommand", WindowsSystem.encoded(launcherScript(name, port, discoveryPort)),
        )

        /** Up to two minutes for someone to answer the administrator prompt. */
        private fun runCommand(command: List<String>): Int {
            val process = ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            if (process.waitFor(2, TimeUnit.MINUTES)) return process.exitValue()
            process.destroy()
            return -1
        }
    }
}
