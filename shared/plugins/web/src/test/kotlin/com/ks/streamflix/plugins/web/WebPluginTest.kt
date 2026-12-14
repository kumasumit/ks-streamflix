package com.ks.streamflix.plugins.web

import com.ks.streamflix.server.ServerConfig
import com.ks.streamflix.server.StreamflixServer
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebPluginTest {
    private val server = StreamflixServer(
        ServerConfig(Files.createTempDirectory("sf-web"), port = 0, host = "127.0.0.1", name = "test", passwordIterations = 1_000),
        listOf(WebPlugin()),
    )
    private val base = "http://127.0.0.1:${server.start().local}"
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
    private var cookie = ""
    /** The CSRF token from the last page, sent with the next post (specs/plan-phase1-security.md). */
    private var csrf = ""

    /** Keeps the CSRF cookie and the form field from a page. */
    private fun HttpResponse<String>.keepCsrf(): HttpResponse<String> {
        headers().allValues("Set-Cookie").firstOrNull { it.startsWith("sf_csrf=") }?.let { c ->
            val pair = c.substringBefore(';')
            cookie = (cookie.split("; ").filter { it.isNotEmpty() && !it.startsWith("sf_csrf=") } + pair).joinToString("; ")
        }
        Regex("name=csrf value=\"([^\"]+)\"").find(body())?.let { csrf = it.groupValues[1] }
        return this
    }

    private fun get(path: String, lang: String = "en") = http.send(
        HttpRequest.newBuilder(URI("$base$path")).header("Accept-Language", lang)
            .apply { if (cookie.isNotEmpty()) header("Cookie", cookie) }.build(),
        HttpResponse.BodyHandlers.ofString(),
    ).keepCsrf()

    private fun post(path: String, form: Map<String, String>, origin: String? = null, withCsrf: Boolean = true) = http.send(
        HttpRequest.newBuilder(URI("$base$path"))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .apply { if (cookie.isNotEmpty()) header("Cookie", cookie) }
            .apply { origin?.let { header("Origin", it) } }
            .POST(HttpRequest.BodyPublishers.ofString((form + if (withCsrf) mapOf("csrf" to csrf) else emptyMap()).entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" }))
            .build(),
        HttpResponse.BodyHandlers.ofString(),
    ).keepCsrf()

    private fun HttpResponse<String>.location() = headers().firstValue("Location").orElse("")

    @Test fun onlyADevServersPagesSayDev() = server.use {
        val prod = get("/setup").body()
        assertContains(prod, " · KS StreamFlix</title>")
        assertContains(prod, ">KS StreamFlix</a>")
        assertFalse("KS StreamFlix DEV" in prod)
        StreamflixServer(
            ServerConfig(Files.createTempDirectory("sf-web-dev"), port = 0, host = "127.0.0.1", name = "test", passwordIterations = 1_000, dev = true),
            listOf(WebPlugin()),
        ).use { dev ->
            val page = http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${dev.start().local}/setup")).build(), HttpResponse.BodyHandlers.ofString()).body()
            assertContains(page, " · KS StreamFlix DEV</title>")
            assertContains(page, ">KS StreamFlix DEV</a>")
        }
    }

    @Test fun setupAddLibraryBrowseAndWatch() = server.use {
        assertEquals("/setup", get("/").location())
        val setup = get("/setup", lang = "hi-IN,en;q=0.5")
        assertContains(setup.body(), "मालिक का अकाउंट बनाएं", message = "the browser's language is followed")
        assertContains(setup.body(), "<html lang=hi>")

        assertEquals(403, post("/setup", mapOf("name" to "owner", "password" to "secret-pass"), withCsrf = false).statusCode(), "a form without the CSRF token is refused")
        val created = post("/setup", mapOf("name" to "owner", "password" to "secret-pass"))
        assertEquals("/", created.location())
        val setCookie = created.headers().allValues("Set-Cookie").first { it.startsWith("sf_session=") }
        assertTrue("HttpOnly" in setCookie && "SameSite=Strict" in setCookie, setCookie)
        cookie = (cookie.split("; ").filter { it.startsWith("sf_csrf=") } + setCookie.substringBefore(';')).joinToString("; ")
        get("/")

        val media = Files.createDirectory(Files.createTempDirectory("sf-media").resolve("Cinema"))
        Files.write(media.resolve("The Long Road (2019).mp4"), ByteArray(1000))
        assertEquals(403, post("/libraries", mapOf("name" to "x"), origin = "http://evil.example").statusCode(), "posts from other sites are refused")
        val added = post("/libraries", mapOf("name" to "Films <b>", "kind" to "movies", "folder" to media.toString()))
        assertContains(added.body(), "Scan finished: 1 added, 0 updated, 0 removed.")
        assertContains(added.body(), "Films &lt;b&gt;", message = "names are escaped")
        assertFalse("Films <b>" in added.body())

        // The dashboard always shows the six libraries, each with Add folder; one without a folder says it is not used (owner, 2026-12-14).
        for (kind in listOf("movies", "shows", "songs", "musicVideos", "photos", "documents")) {
            assertContains(added.body(), "<li class=card id=\"library-$kind\">", message = "$kind has its own section")
            assertContains(added.body(), "<input type=hidden name=kind value=\"$kind\">")
        }
        assertEquals(6, Regex("""<button>Add folder</button>""").findAll(added.body()).count())
        assertEquals(5, Regex("Not used on this server\\. Add a folder to use it\\.").findAll(added.body()).count(), "only Movies has a folder")
        assertContains(added.body(), "<b class=title>Series</b>", message = "Series is the default name of the shows kind")
        assertFalse("TV Shows" in added.body())
        assertContains(get("/", lang = "hi").body(), "<b class=title>सीरीज़</b>")
        assertContains(get("/", lang = "hi").body(), "इस सर्वर पर इस्तेमाल में नहीं है। इसे इस्तेमाल करने के लिए फ़ोल्डर जोड़ें।")
        // An unknown kind is refused, not made a Movies library.
        assertContains(post("/libraries", mapOf("name" to "x", "kind" to "books", "folder" to media.toString())).body(), "This kind of library does not exist.")
        assertContains(added.body(), "Movies · 1 video", message = "each library card shows its kind and count")
        val mvFolder = Files.createDirectory(Files.createTempDirectory("sf-mv").resolve("MV"))
        Files.write(mvFolder.resolve("Live Concert.mp4"), ByteArray(500))
        val addedMv = post("/libraries", mapOf("name" to "Concerts", "kind" to "musicVideos", "folder" to mvFolder.toString()))
        assertContains(addedMv.body(), "Music Videos · 1 video")
        val docsFolder = Files.createDirectory(Files.createTempDirectory("sf-docs").resolve("Docs"))
        Files.write(docsFolder.resolve("Manual.pdf"), ByteArray(500))
        val addedDocs = post("/libraries", mapOf("name" to "My Docs", "kind" to "documents", "folder" to docsFolder.toString()))
        assertContains(addedDocs.body(), "Documents &amp; Files · 1 file")
        val docsLibId = Regex("""href="/library/(\d+)">My Docs""").find(addedDocs.body())!!.groupValues[1]
        val docsList = get("/library/$docsLibId").body()
        assertContains(docsList, "Manual")
        val docItemId = Regex("""href="/watch/(\d+)"""").find(docsList)!!.groupValues[1]
        assertContains(get("/watch/$docItemId").body(), "Open or download file")
        assertContains(added.body(), ">Browse</button>")
        // Settings, then Appearance, then Theme: three choices, kept in this browser; DEV and PROD servers have their own origin.
        val body = added.body()
        assertTrue(body.indexOf(">Settings</h2>") < body.indexOf(">Appearance</h3>") && body.indexOf(">Appearance</h3>") < body.indexOf("<legend>Theme</legend>"))
        listOf("system" to "System default", "light" to "Light", "dark" to "Dark").forEach { (value, label) ->
            assertContains(body, "<input type=radio name=theme value=$value> $label</label>")
        }
        assertContains(body, "localStorage.getItem('theme')", message = "the choice is read before the page is drawn")
        assertContains(body, ":root[data-theme=dark]{", message = "a chosen Dark does not wait for the system")
        val hindiHome = get("/", lang = "hi").body()
        assertContains(hindiHome, "दिखावट")
        assertContains(hindiHome, "सिस्टम डिफ़ॉल्ट")
        val folders = get("/folders?path=" + URLEncoder.encode(media.parent.toString(), Charsets.UTF_8))
        assertEquals(200, folders.statusCode())
        assertContains(folders.body(), "\"name\":\"Cinema\"")
        val library = Regex("""href="/library/(\d+)"""").find(added.body())!!.groupValues[1]
        val list = get("/library/$library")
        assertContains(list.body(), "The Long Road (2019)")
        val item = Regex("""href="/watch/(\d+)"""").find(list.body())!!.groupValues[1]
        assertContains(get("/watch/$item").body(), """data-src="/api/v1/items/$item/stream"""")

        val hindi = get("/lang?set=hi&back=/library/$library")
        assertEquals("/library/$library", hindi.location())
        cookie += "; " + hindi.headers().allValues("Set-Cookie").first { it.startsWith("sf_lang=") }.substringBefore(';')
        assertContains(get("/", lang = "en").body(), "लाइब्रेरी", message = "the saved choice wins over the browser")
        assertEquals("/", get("/lang?set=hi&back=//evil.example").location(), "no redirect to another site")

        get("/")
        assertEquals("/login", post("/logout", emptyMap()).location())
        cookie = cookie.split("; ").filter { it.startsWith("sf_csrf=") }.joinToString("; ")
        assertEquals("/login", get("/").location())
        assertEquals(403, get("/folders?path=").statusCode(), "folders are listed to the signed-in owner only")
        get("/login")
        assertEquals(401, post("/login", mapOf("name" to "owner", "password" to "nope-nope")).statusCode())
    }

    @Test fun theDashboardTokenOpensTheOwnersSessionOnce() = server.use {
        get("/setup")
        post("/setup", mapOf("name" to "owner", "password" to "secret-pass"))
        cookie = ""
        val link = server.dashboardLink()
        val path = link.substringAfter(base.substringAfter("127.0.0.1")).let { "/admin?" + link.substringAfter("?") }
        val opened = get(path)
        assertEquals("/", opened.location())
        val session = opened.headers().allValues("Set-Cookie").first { it.startsWith("sf_session=") }
        assertTrue("HttpOnly" in session && "SameSite=Strict" in session, session)
        assertEquals(403, get(path).statusCode(), "the token works once")
        assertEquals(403, get("/admin?t=made-up").statusCode())
    }

    @Test fun anEpisodesPageLeadsToTheNextOneOnlyWithTrainA() {
        for (on in listOf(true, false)) {
            val other = StreamflixServer(
                ServerConfig(Files.createTempDirectory("sf-web"), port = 0, host = "127.0.0.1", name = "test", passwordIterations = 1_000),
                listOf(WebPlugin(trainA = on)),
            )
            val at = "http://127.0.0.1:${other.start().local}"
            try {
                val media = Files.createTempDirectory("sf-shows")
                val season = Files.createDirectories(media.resolve("Show/Season 01"))
                listOf(1, 2).forEach { Files.write(season.resolve("Show S01E0$it.mp4"), ByteArray(1000 + it)) }
                val browser = HttpClient.newBuilder().cookieHandler(java.net.CookieManager()).followRedirects(HttpClient.Redirect.NORMAL).build()
                fun send(request: HttpRequest.Builder) = browser.send(request.build(), HttpResponse.BodyHandlers.ofString()).body()
                fun open(path: String) = send(HttpRequest.newBuilder(URI("$at$path")).header("Accept-Language", "en"))
                fun submit(path: String, form: Map<String, String>, token: String) = send(
                    HttpRequest.newBuilder(URI("$at$path")).header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString((form + ("csrf" to token)).entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" })),
                )
                fun token(page: String) = Regex("name=csrf value=\"([^\"]+)\"").find(page)!!.groupValues[1]
                val home = submit("/setup", mapOf("name" to "owner", "password" to "secret-pass"), token(open("/setup")))
                val added = submit("/libraries", mapOf("name" to "Shows", "kind" to "shows", "folder" to media.toString()), token(open("/").ifEmpty { home }))
                val library = Regex("""href="/library/(\d+)"""").find(added)!!.groupValues[1]
                val ids = Regex("""href="/watch/(\d+)"""").findAll(open("/library/$library")).map { it.groupValues[1] }.toList()
                assertEquals(2, ids.size)
                val first = open("/watch/${ids[0]}")
                val last = open("/watch/${ids[1]}")
                if (on) {
                    assertContains(first, "const next={id:${ids[1]},")
                    assertContains(first, "Skip intro")
                    assertContains(last, "const next=null,")
                } else {
                    assertFalse("id=guide" in first)
                }
            } finally {
                other.close()
            }
        }
    }

    @Test fun pluginPageHiddenUntilMatchingLibraryExists() {
        val gatePlugin = object : com.ks.streamflix.server.plugin.ServerPlugin {
            override val id = "test-gate"
            override fun install(context: com.ks.streamflix.server.plugin.PluginContext) {
                context.addPage("web.library.kind.photos", "/plugins/photos/timeline") { libs ->
                    libs.any { it.kind == com.ks.streamflix.api.LibraryKind.PHOTOS }
                }
            }
        }
        StreamflixServer(
            ServerConfig(Files.createTempDirectory("sf-web-gate"), port = 0, host = "127.0.0.1", name = "test", passwordIterations = 1_000),
            listOf(WebPlugin(), gatePlugin),
        ).use { gated ->
            val at = "http://127.0.0.1:${gated.start().local}"
            val browser = HttpClient.newBuilder().cookieHandler(java.net.CookieManager()).followRedirects(HttpClient.Redirect.NORMAL).build()
            fun open(path: String) = browser.send(HttpRequest.newBuilder(URI("$at$path")).header("Accept-Language", "en").build(), HttpResponse.BodyHandlers.ofString()).body()
            fun token(page: String) = Regex("name=csrf value=\"([^\"]+)\"").find(page)!!.groupValues[1]
            fun submit(path: String, form: Map<String, String>, t: String) = browser.send(
                HttpRequest.newBuilder(URI("$at$path")).header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString((form + ("csrf" to t)).entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" }))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            ).body()

            val home = submit("/setup", mapOf("name" to "owner", "password" to "secret-pass"), token(open("/setup")))
            assertFalse("/plugins/photos/timeline" in home, "timeline link stays hidden when no Photos library exists")

            val showsDir = Files.createTempDirectory("sf-shows-only")
            val afterShows = submit("/libraries", mapOf("name" to "Tv Series", "kind" to "shows", "folder" to showsDir.toString()), token(home))
            assertFalse("/plugins/photos/timeline" in afterShows, "timeline link stays hidden with only a Series library")

            val photosDir = Files.createTempDirectory("sf-photos")
            val afterPhotos = submit("/libraries", mapOf("name" to "Photos", "kind" to "photos", "folder" to photosDir.toString()), token(afterShows))
            assertContains(afterPhotos, "/plugins/photos/timeline", message = "timeline link appears once a Photos library exists")
        }
    }
}
