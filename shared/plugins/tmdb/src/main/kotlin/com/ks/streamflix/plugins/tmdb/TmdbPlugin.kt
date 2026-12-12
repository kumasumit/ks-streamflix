package com.ks.streamflix.plugins.tmdb

import com.ks.streamflix.server.plugin.StoredSetting
import com.ks.streamflix.server.plugin.StoredData
import com.ks.streamflix.secrets.ProtectedSecrets
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.TmdbApi
import com.ks.streamflix.api.TmdbSettings
import com.ks.streamflix.api.TmdbSettingsUpdate
import com.ks.streamflix.server.details.MetadataProvider
import com.ks.streamflix.server.details.PartialDetails
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.NameParser
import com.ks.streamflix.server.plugin.Core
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
 * A series' audio languages, read on this computer, and the year its folder names choose between
 * series of one name ([pickShow]). The owner can say which title a film or series is: a TMDB id in
 * a folder or file name (`Name [tmdbid-12345]`), or the "Fix match" page, which wins over it.
 */
class TmdbPlugin(
    private val apiBase: String = DEFAULT_API_BASE,
    private val imageBase: String = "https://image.tmdb.org/t/p",
    private val fallbackApiBase: String? = if (apiBase == DEFAULT_API_BASE) FALLBACK_API_BASE else null,
    private val audioLanguages: suspend (Path) -> List<String> = ffmpegLanguages(Ffmpeg.locate()),
) : ServerPlugin {
    override val id = "tmdb"

    @Serializable
    private data class Settings(val enabled: Boolean = false, val apiKey: String? = null, val language: String = "en-US")

    @Serializable
    private data class Found(val details: PartialDetails? = null, val poster: String? = null, val backdrop: String? = null) {
        val isEmpty: Boolean get() = details == null && poster == null && backdrop == null
    }

    /** The titles the owner chose on the "Fix match" page: [Title.key] to TMDB id. */
    @Serializable
    private data class Matches(val ids: Map<String, Long> = emptyMap())

    private val KEEP_MILLIS = 180L * 24 * 60 * 60 * 1000
    private val MISS_KEEP_MILLIS = 24L * 60 * 60 * 1000

    private val http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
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
            StoredSetting(MATCHES) { dir.resolve(MATCHES).takeIf { it.isRegularFile() }?.let(Files::readAllBytes) },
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
            clearEmptyCache(dir)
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
        val core = context.core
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
                // "Fix match": the films and series, then TMDB's answers for one of them.
                get(MATCHES_PAGE) {
                    val user = call.principal<SessionPrincipal>()?.user ?: return@get call.respondRedirect("/login")
                    if (!user.owner) return@get call.respondText("", status = HttpStatusCode.Forbidden)
                    call.matchesPage(strings, titles(core), matches(dir), saved = call.request.queryParameters["saved"] != null)
                }
                get(MATCH_PAGE) {
                    val user = call.principal<SessionPrincipal>()?.user ?: return@get call.respondRedirect("/login")
                    if (!user.owner) return@get call.respondText("", status = HttpStatusCode.Forbidden)
                    val asked = call.request.queryParameters
                    val title = Title.of(asked["kind"], asked["title"], asked["year"]) ?: return@get call.respondRedirect(MATCHES_PAGE)
                    val query = asked["q"]?.trim()?.ifEmpty { null } ?: title.name
                    val queryYear = if (asked["q"] == null) title.year else asked["qyear"]?.trim()?.toIntOrNull()
                    val settings = load()
                    val key = settings.apiKey?.takeIf { settings.enabled }
                    val results = key?.let {
                        withContext(Dispatchers.IO) { runCatching { search(title.kind, query, queryYear, it, settings.language) }.getOrNull() }
                    }
                    call.matchPage(strings, title, query, queryYear, key != null, results, matches(dir).ids[title.key])
                }
                post(MATCH_PAGE) {
                    val user = call.principal<SessionPrincipal>()?.user ?: return@post call.respondRedirect("/login")
                    if (!user.owner) return@post call.respondText("", status = HttpStatusCode.Forbidden)
                    val form = call.postedForm() ?: return@post
                    val title = Title.of(form["kind"], form["title"], form["year"])
                        ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
                    // No id: back to the automatic choice.
                    val id = form["id"]?.toLongOrNull()?.takeIf { it > 0 }
                    lock.withLock {
                        val ids = matches(dir).ids
                        val changed = Matches(if (id == null) ids - title.key else ids + (title.key to id))
                        dir.resolve(MATCHES).writeText(ApiV1.json.encodeToString(changed))
                    }
                    call.respondRedirect("$MATCHES_PAGE?saved")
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
        // Only films and series are looked up: photos' names are the owner's own, and songs have no online lookups (SP7).
        if (!settings.enabled || key == null) return null
        val segments = file.map { it.toString() }
        val title = Title.of(item, segments) ?: return null
        // The owner's choice on the "Fix match" page, else the id in a folder or file name.
        val id = matches(dir).ids[title.key] ?: NameParser.tmdbId(segments)
        val query = when (item.kind) {
            // "2" / "4": answers cached before the api.tmdb.org switch and error-cache fix are looked up again.
            ItemKind.MOVIE -> "movie2|${item.title}|${item.year}"
            ItemKind.EPISODE -> "episode4|${item.series}|${title.year}|${item.season}|${item.episode}"
            ItemKind.PHOTO, ItemKind.VIDEO, ItemKind.SONG, ItemKind.MUSIC_VIDEO, ItemKind.DOCUMENT -> return null
        } + "|${settings.language}" + (id?.let { "|id=$it" } ?: "")
        val cache = dir.resolve("cache/${sha(query)}.json")
        cached(cache)?.let { return it }
        return lock.withLock {
            cached(cache)?.let { return@withLock it }
            val found = runCatching { fetch(item, file, title, id, key, settings.language) }.getOrNull() ?: return@withLock null
            cache.writeText(ApiV1.json.encodeToString(found))
            found
        }
    }

    private fun cached(file: Path): Found? {
        if (!file.isRegularFile()) return null
        val found = runCatching { ApiV1.json.decodeFromString<Found>(file.readText()) }.getOrNull() ?: return null
        return if (fresh(file, if (found.isEmpty) MISS_KEEP_MILLIS else KEEP_MILLIS)) found else null
    }

    private fun clearEmptyCache(dir: Path) {
        val cacheDir = dir.resolve("cache")
        if (!Files.isDirectory(cacheDir)) return
        runCatching {
            Files.list(cacheDir).use { files ->
                files.filter { it.isRegularFile() && it.fileName.toString().endsWith(".json") }.forEach { file ->
                    val found = runCatching { ApiV1.json.decodeFromString<Found>(file.readText()) }.getOrNull()
                    if (found == null || found.isEmpty) runCatching { Files.deleteIfExists(file) }
                }
            }
        }
    }

    private suspend fun fetch(item: Item, file: Path, title: Title, id: Long?, key: String, language: String): Found = withContext(Dispatchers.IO) {
        when (item.kind) {
            ItemKind.MOVIE -> {
                val hit = (if (id != null) get("/movie/$id?language=$language", key) else search(MOVIE, title.name, title.year, key, language).firstOrNull())
                    ?: return@withContext Found()
                Found(
                    PartialDetails(hit.str("title"), hit.str("overview")?.ifEmpty { null }, emptyList(), hit.num("vote_average")?.takeIf { it > 0 }),
                    hit.str("poster_path"), hit.str("backdrop_path"),
                )
            }
            ItemKind.PHOTO, ItemKind.VIDEO, ItemKind.SONG, ItemKind.MUSIC_VIDEO, ItemKind.DOCUMENT -> Found()
            ItemKind.EPISODE -> {
                val show = (if (id != null) get("/tv/$id?language=$language", key) else findShow(title, file, key, language))
                    ?: return@withContext Found()
                val showId = (show["id"] as? JsonPrimitive)?.longOrNull ?: return@withContext Found()
                val ep = if (item.season != null && item.episode != null) get("/tv/$showId/season/${item.season}/episode/${item.episode}?language=$language", key) else null
                Found(
                    PartialDetails(
                        ep?.str("name"),
                        ep?.str("overview")?.ifEmpty { null } ?: show.str("overview")?.ifEmpty { null },
                        emptyList(),
                        ep?.num("vote_average")?.takeIf { it > 0 } ?: show.num("vote_average")?.takeIf { it > 0 },
                    ),
                    show.str("poster_path"), ep?.str("still_path") ?: show.str("backdrop_path"),
                )
            }
        }
    }

    /**
     * The series [title] names. A regional series is often far down TMDB's answers for a common name,
     * so further pages are read until one fits the name, the year and the file's language.
     */
    private suspend fun findShow(title: Title, file: Path, key: String, language: String): JsonObject? {
        val results = mutableListOf<JsonObject>()
        var spoken: List<String>? = null
        for (page in 1..MAX_PAGES) {
            val answer = get(searchPath(SERIES, title.name, language) + "&page=$page", key) ?: break
            results += answer.results().orEmpty()
            if (results.isEmpty()) return null
            val languages = spoken ?: audioLanguages(file).also { spoken = it }
            val show = pickShow(results, title.name, languages, title.year)
            if (show != null && sureShow(show, title.name, languages, title.year)) return show
            if (page >= (answer.num("total_pages")?.toInt() ?: 1)) break
        }
        return pickShow(results, title.name, spoken.orEmpty(), title.year)
    }

    private fun searchPath(kind: String, name: String, language: String) =
        "/search/$kind?query=${URLEncoder.encode(name, Charsets.UTF_8)}&language=$language"

    /** TMDB's first page of answers for a film ([MOVIE]) or series ([SERIES]) name. */
    private fun search(kind: String, name: String, year: Int?, key: String, language: String): List<JsonObject> {
        val of = year?.let { (if (kind == MOVIE) "&year=" else "&first_air_date_year=") + it }.orEmpty()
        return get(searchPath(kind, name, language) + of, key)?.results().orEmpty()
    }

    private fun matches(dir: Path): Matches =
        runCatching { ApiV1.json.decodeFromString<Matches>(dir.resolve(MATCHES).readText()) }.getOrNull() ?: Matches()

    /** The films and series in the libraries, each once, with the id its folders name. */
    private suspend fun titles(core: Core): List<Pair<Title, Long?>> {
        val found = LinkedHashMap<String, Pair<Title, Long?>>()
        core.libraries.libraries().filter { it.kind == LibraryKind.MOVIES || it.kind == LibraryKind.SHOWS }.forEach { library ->
            core.libraries.items(library.id).forEach items@{ item ->
                val segments = core.libraries.fileOf(item.id)?.map { it.toString() } ?: return@items
                val title = Title.of(item, segments) ?: return@items
                found.getOrPut(title.key) { title to NameParser.tmdbId(segments) }
            }
        }
        return found.values.sortedWith(compareBy({ it.first.name.lowercase() }, { it.first.year }))
    }

    /**
     * A GET to TMDB. A v4 read token (long, with dots) goes in the header; a v3 key in the query.
     * Tries [fallbackApiBase] on network failure (some ISPs reset connections to one TMDB host).
     * Returns null only on 404; throws on other HTTP errors so transient/auth failures are never cached.
     */
    private fun get(path: String, key: String): JsonObject? {
        val bearer = key.length > 40 && '.' in key
        val suffix = if (bearer) "" else "&api_key=${URLEncoder.encode(key, Charsets.UTF_8)}"
        val bases = listOfNotNull(apiBase, fallbackApiBase)
        var lastError: java.io.IOException? = null
        for (base in bases) {
            val request = HttpRequest.newBuilder(URI(base + path + suffix))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .apply { if (bearer) header("Authorization", "Bearer $key") }
                .GET().build()
            val response = try {
                http.send(request, HttpResponse.BodyHandlers.ofString())
            } catch (e: java.io.IOException) {
                lastError = e
                continue
            }
            if (response.statusCode() == 404) return null
            if (response.statusCode() != 200) throw java.io.IOException("TMDB HTTP ${response.statusCode()}")
            return ApiV1.json.parseToJsonElement(response.body()).jsonObject
        }
        throw lastError ?: java.io.IOException("TMDB unreachable")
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
    private fun fresh(file: Path, maxAgeMillis: Long = KEEP_MILLIS): Boolean =
        file.isRegularFile() && System.currentTimeMillis() - file.getLastModifiedTime().toMillis() < maxAgeMillis

    private fun JsonObject.results() = (this["results"] as? JsonArray)?.filterIsInstance<JsonObject>()
    private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    // ---- The owner's settings page -----------------------------------------------------------------

    private suspend fun ApplicationCall.page(strings: Strings, s: Settings, saved: Boolean) {
        val lang = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])
        fun t(key: String) = esc(strings.get(lang, key))
        val html = """${head(lang, t("tmdb.page.title"))}<p><a href="/">← ${t("common.back")}</a></p><h1>${t("tmdb.page.title")}</h1>
<p class=m>${t("tmdb.page.intro")}</p><p class=m>${t("tmdb.page.attribution")}</p>${if (saved) "<p class=ok role=status>${t("common.saved")}</p>" else ""}
<form method=post action="/plugins/tmdb">
<label class=row><input type=checkbox name=enabled ${if (s.enabled) "checked" else ""}> ${t("tmdb.page.enabled")}</label>
<label>${t("tmdb.page.key")}<input type=password name=key autocomplete=off placeholder="${if (s.apiKey != null) t("tmdb.page.keySaved") else ""}"></label>
<label>${t("tmdb.page.language")}<input type=text name=language value="${esc(s.language)}"></label>
<button>${t("common.save")}</button></form>
<p><a href="$MATCHES_PAGE">${t("tmdb.match.title")}</a></p>
<p class=m>${t("details.attribution.tmdb")}</p></body></html>"""
        respondPage(html)
    }

    // ---- The owner's "Fix match" pages --------------------------------------------------------------

    private suspend fun ApplicationCall.matchesPage(strings: Strings, titles: List<Pair<Title, Long?>>, matches: Matches, saved: Boolean) {
        val lang = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])
        fun t(key: String) = esc(strings.get(lang, key))
        val rows = titles.joinToString("") { (title, folderId) ->
            val state = when {
                title.key in matches.ids -> t("tmdb.match.chosen")
                folderId != null -> t("tmdb.match.fromFolder")
                else -> ""
            }
            val link = "$MATCH_PAGE?kind=${title.kind}&title=${URLEncoder.encode(title.name, Charsets.UTF_8)}&year=${title.year ?: ""}"
            "<li><span>${esc(title.label)} <span class=m>$state</span></span><a href=\"${esc(link)}\">${t("tmdb.match.fix")}</a></li>"
        }
        respondPage(
            """${head(lang, t("tmdb.match.title"))}<p><a href="/plugins/tmdb">← ${t("common.back")}</a></p><h1>${t("tmdb.match.title")}</h1>
<p class=m>${t("tmdb.match.intro")}</p>${if (saved) "<p class=ok role=status>${t("common.saved")}</p>" else ""}
${if (titles.isEmpty()) "<p>${t("tmdb.match.empty")}</p>" else "<ul>$rows</ul>"}</body></html>""",
        )
    }

    private suspend fun ApplicationCall.matchPage(
        strings: Strings, title: Title, query: String, queryYear: Int?, on: Boolean, results: List<JsonObject>?, chosen: Long?,
    ) {
        val lang = Language.resolve(request.cookies[LANG_COOKIE], request.headers[HttpHeaders.AcceptLanguage])
        fun t(key: String) = esc(strings.get(lang, key))
        val hidden = "<input type=hidden name=kind value=\"${title.kind}\"><input type=hidden name=title value=\"${esc(title.name)}\">" +
            "<input type=hidden name=year value=\"${title.year ?: ""}\">"
        val rows = results.orEmpty().mapNotNull { r ->
            val id = (r["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val name = r.str("title") ?: r.str("name") ?: return@mapNotNull null
            val facts = listOfNotNull(
                (r.str("release_date") ?: r.str("first_air_date"))?.take(4)?.ifEmpty { null },
                r.str("original_language")?.let { Locale(it).getDisplayLanguage(Locale(lang.code)) },
                (r.str("original_title") ?: r.str("original_name"))?.takeIf { it != name },
            ).joinToString(" · ")
            "<li><span><b>${esc(name)}</b> <span class=m>${esc(facts)}</span><br><span class=m>${esc(r.str("overview").orEmpty().take(200))}</span></span>" +
                "<form method=post action=\"$MATCH_PAGE\">$hidden<input type=hidden name=id value=\"$id\"><button>${t("tmdb.match.use")}</button></form></li>"
        }.joinToString("")
        val found = when {
            !on -> "<p>${t("tmdb.match.off")}</p>"
            rows.isEmpty() -> "<p>${t("tmdb.match.none")}</p>"
            else -> "<ul>$rows</ul>"
        }
        val automatic = if (chosen == null) "" else "<form method=post action=\"$MATCH_PAGE\">$hidden<button>${t("tmdb.match.automatic")}</button></form>"
        respondPage(
            """${head(lang, t("tmdb.match.title"))}<p><a href="$MATCHES_PAGE">← ${t("common.back")}</a></p><h1>${esc(title.label)}</h1>
$automatic<form method=get action="$MATCH_PAGE">$hidden
<label>${t("tmdb.match.name")}<input type=text name=q value="${esc(query)}"></label>
<label>${t("tmdb.match.year")}<input type=text name=qyear inputmode=numeric value="${queryYear ?: ""}"></label>
<button>${t("tmdb.match.search")}</button></form>
$found
<p class=m>${t("details.attribution.tmdb")}</p></body></html>""",
        )
    }

    private suspend fun ApplicationCall.respondPage(html: String) {
        response.headers.append("Content-Security-Policy", "default-src 'self'; style-src 'unsafe-inline'")
        respondText(withCsrf(html), ContentType.Text.Html.withParameter("charset", "utf-8"))
    }

    /** The start of an owner page, up to the opening `<body>`; [title] is already escaped. */
    private fun head(lang: Language, title: String) = """<!doctype html><html lang=${lang.code}><head><meta charset=utf-8><meta name=viewport content="width=device-width, initial-scale=1">
<title>$title · KS StreamFlix</title><style>
:root{color-scheme:light dark;--b:#e4e4e7;--m:#71717a}@media(prefers-color-scheme:dark){:root{--b:#27272a;--m:#a1a1aa}}
body{font:15px/1.5 ui-sans-serif,system-ui,-apple-system,"Segoe UI","Noto Sans Devanagari",sans-serif;max-width:560px;margin:2rem auto;padding:0 1rem}
form{display:grid;gap:.9rem}label{display:grid;gap:.35rem;font-weight:500}input[type=text],input[type=password]{height:2.25rem;padding:0 .75rem;border:1px solid var(--b);border-radius:8px;background:transparent;color:inherit;font:inherit}
button{height:2.25rem;border:0;border-radius:8px;background:#18181b;color:#fafafa;font:inherit;font-weight:500;padding:0 1rem;justify-self:start;white-space:nowrap}
ul{list-style:none;padding:0}li{display:flex;gap:1rem;justify-content:space-between;align-items:center;border-top:1px solid var(--b);padding:.6rem 0}
@media(prefers-color-scheme:dark){button{background:#fafafa;color:#18181b}}.m{color:var(--m);font-size:13px;font-weight:400}.ok{color:#16a34a}.row{display:flex;gap:.5rem;align-items:center;font-weight:500}
</style></head><body>"""

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
}

private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

private const val DEFAULT_API_BASE = "https://api.tmdb.org/3"
private const val FALLBACK_API_BASE = "https://api.themoviedb.org/3"
private const val MOVIE = "movie"
private const val SERIES = "tv"
private const val MATCHES = "matches.json"
private const val MATCHES_PAGE = "/plugins/tmdb/matches"
private const val MATCH_PAGE = "/plugins/tmdb/match"

/** The most pages of search answers read for one series. */
private const val MAX_PAGES = 3

/** A film or series as the files name it: what the owner's choice of a TMDB title belongs to. */
private data class Title(val kind: String, val name: String, val year: Int?) {
    val key get() = "$kind|$name|${year ?: ""}"
    val label get() = if (year == null) name else "$name ($year)"

    companion object {
        fun of(item: Item, segments: List<String>): Title? = when (item.kind) {
            ItemKind.MOVIE -> Title(MOVIE, item.title, item.year)
            // Two series of one name are told apart by the year their folders name.
            ItemKind.EPISODE -> Title(SERIES, item.series ?: item.title, NameParser.seriesYear(segments))
            ItemKind.PHOTO, ItemKind.VIDEO, ItemKind.SONG, ItemKind.MUSIC_VIDEO, ItemKind.DOCUMENT -> null
        }

        /** The title a page's address or form names. */
        fun of(kind: String?, name: String?, year: String?): Title? =
            if ((kind != MOVIE && kind != SERIES) || name.isNullOrBlank()) null else Title(kind, name, year?.toIntOrNull())
    }
}

/** Films and series made in other languages are most often dubbed into these. */
private val USUAL_DUBS = setOf("hi", "en")

/**
 * The series among TMDB's [results] for [name], given the file's audio languages [spoken]
 * (two-letter codes) and the [year] its folders name. Series called exactly [name] come first, and
 * of those the ones first shown that year; among them, one made in a language of the file, a
 * language that is not a usual dub before one that is. With none: the only one of that year, else
 * the first result, unless that is a guess (several of that name, or the file speaks a language it
 * was not made in that is no usual dub). Then there is no answer, and a frame of the video is shown
 * instead.
 */
internal fun pickShow(results: List<JsonObject>, name: String, spoken: List<String>, year: Int? = null): JsonObject? {
    val exact = results.filter { it.isCalled(name) }
    val named = exact.ifEmpty { results }
    val ofYear = if (year == null) emptyList() else named.filter { it.isOf(year) }
    val candidates = ofYear.ifEmpty { named }
    spoken.sortedBy { it in USUAL_DUBS }.forEach { code ->
        candidates.firstOrNull { it.str("original_language") == code }?.let { return it }
    }
    ofYear.singleOrNull()?.let { return it }
    val several = if (ofYear.isEmpty()) exact.size > 1 else ofYear.size > 1
    val guess = spoken.isNotEmpty() && (several || spoken.any { it !in USUAL_DUBS })
    return candidates.firstOrNull().takeUnless { guess }
}

/** [show] fits all that is known, so no further page of answers can hold a better one. */
internal fun sureShow(show: JsonObject, name: String, spoken: List<String>, year: Int?): Boolean {
    val language = spoken.minByOrNull { it in USUAL_DUBS }
    return show.isCalled(name) && (year == null || show.isOf(year)) && (language == null || show.str("original_language") == language)
}

private fun JsonObject.isCalled(name: String) =
    str("name").equals(name, ignoreCase = true) || str("original_name").equals(name, ignoreCase = true)

private fun JsonObject.isOf(year: Int) = str("first_air_date")?.startsWith("$year-") == true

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
