package com.ks.streamflix.plugins.tmdb

import com.ks.streamflix.server.plugin.StoredSetting
import com.ks.streamflix.server.plugin.StoredData
import com.ks.streamflix.secrets.ProtectedSecrets
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.TmdbApi
import com.ks.streamflix.api.TmdbSettings
import com.ks.streamflix.api.TmdbSettingsUpdate
import com.ks.streamflix.server.details.MetadataProvider
import com.ks.streamflix.server.details.PartialDetails
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.lang.Language
import com.ks.streamflix.server.lang.Strings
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
import io.ktor.server.request.host
import io.ktor.server.request.receive
import com.ks.streamflix.server.http.postedForm
import com.ks.streamflix.server.http.withCsrf
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import com.ks.streamflix.secrets.PlainCopy
import com.ks.streamflix.secrets.SecretUnavailableException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Plugin `tmdb`: details and posters from The Movie Database, with the owner's own free API key.
 * Off until the owner turns it on; then only titles and years are sent to TMDB, nothing about the
 * owner. Local files (`local-metadata`) win over it. Clients show TMDB's attribution notice.
 * A series' audio languages, read on this computer, choose between series of one name ([pickShow]).
 */
class TmdbPlugin(
    private val apiBase: String = "https://api.themoviedb.org/3",
    private val imageBase: String = "https://image.tmdb.org/t/p",
    private val audioLanguages: suspend (Path) -> List<String> = ffmpegLanguages(Ffmpeg.locate()),
) : ServerPlugin {
    override val id = "tmdb"

    @Serializable
    private data class Settings(val enabled: Boolean = false, val apiKey: String? = null, val language: String = "en-US")

    @Serializable
    private data class Found(val details: PartialDetails? = null, val poster: String? = null, val backdrop: String? = null)

    private val KEEP_MILLIS = 180L * 24 * 60 * 60 * 1000

    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    private val lock = Mutex()

    private fun settingsIn(file: Path) = runCatching { ApiV1.json.decodeFromString<Settings>(file.readText()) }.getOrNull()

    private fun write(file: Path, s: Settings) {
        file.writeText(ApiV1.json.encodeToString(s))
        runCatching { Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")) }
    }

    /** The API key is also kept in the system's secure store (specs/secure-storage.md). */
    private fun apiKey(dir: Path, secrets: ProtectedSecrets?): ProtectedSecrets.Secret? {
        val settingsFile = dir.resolve("settings.json")
        return secrets?.secret("the TMDB key", dir.resolve("api-key.sealed"), object : PlainCopy {
            override fun read() = settingsIn(settingsFile)?.apiKey?.toByteArray()
            override fun write(value: ByteArray?) = write(settingsFile, (settingsIn(settingsFile) ?: Settings()).copy(apiKey = value?.decodeToString()))
        })
    }

    // The key is only in an encrypted backup; that one fails rather than leave a stored key out.
    override fun storedData(dir: Path, secrets: ProtectedSecrets?) = StoredData(
        settings = listOf(
            StoredSetting("settings.json") { all ->
                settingsIn(dir.resolve("settings.json"))?.let { found ->
                    val key = if (!all) null else apiKey(dir, secrets)?.read()?.decodeToString() ?: settingsIn(dir.resolve("settings.json"))?.apiKey
                    ApiV1.json.encodeToString(found.copy(apiKey = key)).toByteArray()
                }
            },
        ),
        replaced = listOf("api-key.sealed", "cache"),
    )

    override fun install(context: PluginContext) {
        val dir = context.dataDir
        Files.createDirectories(dir.resolve("cache"))
        val settingsFile = dir.resolve("settings.json")
        fun file() = settingsIn(settingsFile) ?: Settings()
        fun write(s: Settings) = write(settingsFile, s)
        val key = apiKey(dir, context.core.secrets)
        fun load(): Settings {
            if (key == null) return file()
            // Unavailable: no key for this run, and the stored one is left alone.
            val found = try {
                key.read()?.decodeToString()
            } catch (_: SecretUnavailableException) {
                null
            }
            return file().copy(apiKey = found)
        }
        fun save(s: Settings) {
            write(s)
            load()
        }
        // Moved into the store at the start, not at the first look-up.
        load()

        context.addMetadataProvider(object : MetadataProvider {
            override val id = "tmdb"
            override val priority = 10
            override suspend fun details(item: Item, file: Path) = lookup(item, file, load(), dir)?.details
            override suspend fun image(item: Item, file: Path, kind: ImageKind): Path? {
                val found = lookup(item, file, load(), dir) ?: return null
                val path = (if (kind == ImageKind.POSTER) found.poster else found.backdrop) ?: return null
                return download(path, if (kind == ImageKind.POSTER) "w780" else "w1280", dir)
            }
        })

        context.addAdminPage("tmdb.page.title", "/plugins/tmdb")
        val strings = context.strings
        context.routes {
            authenticate(SESSION_AUTH) {
                get(TmdbApi.SETTINGS) {
                    call.requireOwner()
                    val s = load()
                    call.respond(TmdbSettings(s.enabled, s.apiKey != null, s.language))
                }
                put(TmdbApi.SETTINGS) {
                    call.requireOwner()
                    val u = call.receive<TmdbSettingsUpdate>()
                    val old = load()
                    save(old.copy(enabled = u.enabled, apiKey = u.apiKey?.trim()?.ifEmpty { null } ?: old.apiKey, language = u.language ?: old.language))
                    val s = load()
                    call.respond(TmdbSettings(s.enabled, s.apiKey != null, s.language))
                }
            }
            authenticate(SESSION_AUTH, optional = true) {
                get("/plugins/tmdb") {
                    val user = call.principal<SessionPrincipal>()?.user ?: return@get call.respondRedirect("/login")
                    if (!user.owner) return@get call.respondText("", status = HttpStatusCode.Forbidden)
                    call.page(strings, load(), saved = call.request.queryParameters["saved"] != null)
                }
                post("/plugins/tmdb") {
                    val user = call.principal<SessionPrincipal>()?.user ?: return@post call.respondRedirect("/login")
                    if (!user.owner) return@post call.respondText("", status = HttpStatusCode.Forbidden)
                    // The CSRF token and a same-origin Origin (specs/plan-phase1-security.md).
                    val form = call.postedForm() ?: return@post
                    val old = load()
                    save(old.copy(enabled = form["enabled"] == "on", apiKey = form["key"]?.trim()?.ifEmpty { null } ?: old.apiKey, language = form["language"]?.trim()?.ifEmpty { null } ?: old.language))
                    call.respondRedirect("/plugins/tmdb?saved")
                }
            }
        }
    }

    private fun ApplicationCall.requireOwner() {
        // The owner on the server computer only, never through a paired device.
        if (principal<SessionPrincipal>()?.admin != true) throw DomainException("auth.error.ownerOnly", DomainException.Kind.FORBIDDEN)
    }

    // ---- Looking things up -------------------------------------------------------------------------

    /** What TMDB says about [item], from the cache or from TMDB (one lookup at a time). */
    private suspend fun lookup(item: Item, file: Path, settings: Settings, dir: Path): Found? {
        val key = settings.apiKey
        // Photos and phone videos are never looked up: their names are the owner's own.
        if (!settings.enabled || key == null || item.kind == ItemKind.PHOTO || item.kind == ItemKind.VIDEO) return null
        val query = when (item.kind) {
            ItemKind.MOVIE -> "movie|${item.title}|${item.year}"
            // "2": answers from before the series was chosen by its language are looked up again.
            ItemKind.EPISODE -> "episode2|${item.series}|${item.season}|${item.episode}"
            ItemKind.PHOTO, ItemKind.VIDEO -> return null
        } + "|${settings.language}"
        val cache = dir.resolve("cache/${sha(query)}.json")
        if (fresh(cache)) return runCatching { ApiV1.json.decodeFromString<Found>(cache.readText()) }.getOrNull()
        return lock.withLock {
            if (fresh(cache)) return@withLock runCatching { ApiV1.json.decodeFromString<Found>(cache.readText()) }.getOrNull()
            val found = runCatching { fetch(item, file, key, settings.language) }.getOrNull() ?: return@withLock null
            cache.writeText(ApiV1.json.encodeToString(found))
            found
        }
    }

    private suspend fun fetch(item: Item, file: Path, key: String, language: String): Found = withContext(Dispatchers.IO) {
        fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
        when (item.kind) {
            ItemKind.MOVIE -> {
                val year = item.year?.let { "&year=$it" } ?: ""
                val hit = get("/search/movie?query=${enc(item.title)}$year&language=$language", key)?.firstResult()
                    ?: return@withContext Found()
                Found(
                    PartialDetails(hit.str("title"), hit.str("overview")?.ifEmpty { null }, emptyList(), hit.num("vote_average")?.takeIf { it > 0 }),
                    hit.str("poster_path"), hit.str("backdrop_path"),
                )
            }
            ItemKind.PHOTO, ItemKind.VIDEO -> Found()
            ItemKind.EPISODE -> {
                val name = item.series ?: item.title
                val results = get("/search/tv?query=${enc(name)}&language=$language", key)?.results().orEmpty()
                val show = pickShow(results, name, if (results.isEmpty()) emptyList() else audioLanguages(file))
                    ?: return@withContext Found()
                val showId = (show["id"] as? JsonPrimitive)?.longOrNull ?: return@withContext Found()
                val ep = if (item.season != null && item.episode != null) get("/tv/$showId/season/${item.season}/episode/${item.episode}?language=$language", key) else null
                Found(
                    PartialDetails(ep?.str("name"), ep?.str("overview")?.ifEmpty { null } ?: show.str("overview")?.ifEmpty { null }, emptyList(), ep?.num("vote_average")?.takeIf { it > 0 }),
                    show.str("poster_path"), ep?.str("still_path") ?: show.str("backdrop_path"),
                )
            }
        }
    }

    /** A GET to TMDB. A v4 read token (long, with dots) goes in the header; a v3 key in the query. */
    private fun get(path: String, key: String): JsonObject? {
        val bearer = key.length > 40 && '.' in key
        val url = apiBase + path + if (bearer) "" else "&api_key=${URLEncoder.encode(key, Charsets.UTF_8)}"
        val request = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(15)).header("Accept", "application/json")
            .apply { if (bearer) header("Authorization", "Bearer $key") }.GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) return null
        return ApiV1.json.parseToJsonElement(response.body()).jsonObject
    }

    private fun download(path: String, size: String, dir: Path): Path? {
        val file = dir.resolve("cache/${sha("$size$path")}.${path.substringAfterLast('.', "jpg")}")
        if (fresh(file)) return file
        val response = runCatching {
            http.send(HttpRequest.newBuilder(URI("$imageBase/$size$path")).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofByteArray())
        }.getOrNull() ?: return null
        if (response.statusCode() != 200) return null
        Files.write(file, response.body())
        return file
    }

    /** TMDB's terms allow keeping its data for six months; older files are fetched again. */
    private fun fresh(file: Path): Boolean =
        file.isRegularFile() && System.currentTimeMillis() - file.getLastModifiedTime().toMillis() < KEEP_MILLIS

    private fun JsonObject.firstResult() = results()?.firstOrNull()
    private fun JsonObject.results() = (this["results"] as? JsonArray)?.filterIsInstance<JsonObject>()
    private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    // ---- The owner's settings page -----------------------------------------------------------------

    private suspend fun ApplicationCall.page(strings: Strings, s: Settings, saved: Boolean) {
        val lang = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])
        fun t(key: String) = esc(strings.get(lang, key))
        val html = """<!doctype html><html lang=${lang.code}><head><meta charset=utf-8><meta name=viewport content="width=device-width, initial-scale=1">
<title>${t("tmdb.page.title")} · KS StreamFlix</title><style>
:root{color-scheme:light dark;--b:#e4e4e7;--m:#71717a}@media(prefers-color-scheme:dark){:root{--b:#27272a;--m:#a1a1aa}}
body{font:15px/1.5 ui-sans-serif,system-ui,-apple-system,"Segoe UI","Noto Sans Devanagari",sans-serif;max-width:560px;margin:2rem auto;padding:0 1rem}
form{display:grid;gap:.9rem}label{display:grid;gap:.35rem;font-weight:500}input[type=text],input[type=password]{height:2.25rem;padding:0 .75rem;border:1px solid var(--b);border-radius:8px;background:transparent;color:inherit;font:inherit}
button{height:2.25rem;border:0;border-radius:8px;background:#18181b;color:#fafafa;font:inherit;font-weight:500;padding:0 1rem;justify-self:start}
@media(prefers-color-scheme:dark){button{background:#fafafa;color:#18181b}}.m{color:var(--m);font-size:13px}.ok{color:#16a34a}.row{display:flex;gap:.5rem;align-items:center;font-weight:500}
</style></head><body><p><a href="/">← ${t("common.back")}</a></p><h1>${t("tmdb.page.title")}</h1>
<p class=m>${t("tmdb.page.intro")}</p><p class=m>${t("tmdb.page.attribution")}</p>${if (saved) "<p class=ok role=status>${t("common.saved")}</p>" else ""}
<form method=post action="/plugins/tmdb">
<label class=row><input type=checkbox name=enabled ${if (s.enabled) "checked" else ""}> ${t("tmdb.page.enabled")}</label>
<label>${t("tmdb.page.key")}<input type=password name=key autocomplete=off placeholder="${if (s.apiKey != null) t("tmdb.page.keySaved") else ""}"></label>
<label>${t("tmdb.page.language")}<input type=text name=language value="${esc(s.language)}"></label>
<button>${t("common.save")}</button></form>
<p class=m>${t("details.attribution.tmdb")}</p></body></html>"""
        response.headers.append("Content-Security-Policy", "default-src 'self'; style-src 'unsafe-inline'")
        respondText(withCsrf(html), ContentType.Text.Html.withParameter("charset", "utf-8"))
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
}

private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

/** Films and series made in other languages are most often dubbed into these. */
private val USUAL_DUBS = setOf("hi", "en")

/**
 * The series among TMDB's [results] for [name], given the file's audio languages [spoken]
 * (two-letter codes). Series called exactly [name] come first; among them, one made in a language
 * of the file, a language that is not a usual dub before one that is. With none: the first result,
 * unless that is a guess (several of that name, or the file speaks a language it was not made in
 * that is no usual dub). Then there is no answer, and a frame of the video is shown instead.
 */
internal fun pickShow(results: List<JsonObject>, name: String, spoken: List<String>): JsonObject? {
    val exact = results.filter { r -> r.str("name").equals(name, ignoreCase = true) || r.str("original_name").equals(name, ignoreCase = true) }
    val candidates = exact.ifEmpty { results }
    spoken.sortedBy { it in USUAL_DUBS }.forEach { code ->
        candidates.firstOrNull { it.str("original_language") == code }?.let { return it }
    }
    val guess = spoken.isNotEmpty() && (exact.size > 1 || spoken.any { it !in USUAL_DUBS })
    return candidates.firstOrNull().takeUnless { guess }
}

/** Three-letter codes as files write them (`tam`, `ger`) to TMDB's two letters (`ta`, `de`). */
private val TWO_LETTERS: Map<String, String> = Locale.getISOLanguages().associateBy { Locale(it).isO3Language } +
    mapOf(
        "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "chi" to "zh", "cze" to "cs", "dut" to "nl", "fre" to "fr",
        "geo" to "ka", "ger" to "de", "gre" to "el", "ice" to "is", "mac" to "mk", "may" to "ms", "per" to "fa", "rum" to "ro",
        "slo" to "sk", "tib" to "bo", "wel" to "cy",
    )

internal fun twoLetters(code: String): String? {
    val c = code.lowercase().substringBefore('-')
    return if (c.length == 2) c else TWO_LETTERS[c]
}

internal fun ffmpegLanguages(ffmpeg: Ffmpeg): suspend (Path) -> List<String> = { file ->
    ffmpeg.probe(0, file)?.audio.orEmpty().mapNotNull { it.language?.let(::twoLetters) }.distinct()
}
