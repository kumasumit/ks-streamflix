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

/** The server dashboard's six libraries and the library names the owner sets (owner, 2026-12-14; specs/plan-homehub.md, "The six libraries"). */
class LibraryNamesWebTest {
    private val server = StreamflixServer(
        ServerConfig(Files.createTempDirectory("sf-names"), port = 0, host = "127.0.0.1", name = "test", passwordIterations = 1_000),
        listOf(WebPlugin()),
    )
    private val base = "http://127.0.0.1:${server.start().local}"
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
    private var cookie = ""
    private var csrf = ""

    private fun HttpResponse<String>.keep(): HttpResponse<String> {
        headers().allValues("Set-Cookie").forEach { c ->
            val pair = c.substringBefore(';')
            cookie = (cookie.split("; ").filter { it.isNotEmpty() && it.substringBefore('=') != pair.substringBefore('=') } + pair).joinToString("; ")
        }
        Regex("name=csrf value=\"([^\"]+)\"").find(body())?.let { csrf = it.groupValues[1] }
        return this
    }

    private fun get(path: String, lang: String = "en") = http.send(
        HttpRequest.newBuilder(URI("$base$path")).header("Accept-Language", lang).apply { if (cookie.isNotEmpty()) header("Cookie", cookie) }.build(),
        HttpResponse.BodyHandlers.ofString(),
    ).keep()

    private fun post(path: String, form: Map<String, String>) = http.send(
        HttpRequest.newBuilder(URI("$base$path")).header("Content-Type", "application/x-www-form-urlencoded")
            .apply { if (cookie.isNotEmpty()) header("Cookie", cookie) }
            .POST(HttpRequest.BodyPublishers.ofString((form + ("csrf" to csrf)).entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" }))
            .build(),
        HttpResponse.BodyHandlers.ofString(),
    ).keep()

    private fun signIn() {
        get("/setup")
        post("/setup", mapOf("name" to "owner", "password" to "secret-pass"))
    }

    // issue: SF-078
    @Test fun anOwnerNamesALibraryAndGoesBackToTheDefault() = server.use {
        signIn()
        val folder = Files.createDirectories(Files.createTempDirectory("sf-series").resolve("Night Shift/Season 01"))
        Files.write(folder.resolve("Night Shift S01E01.mp4"), ByteArray(100))
        val added = post("/libraries/folder", mapOf("kind" to "shows", "folder" to folder.parent.parent.toString()))
        assertContains(added.body(), "Scan finished: 1 added")
        assertContains(added.body(), "<a class=title href=\"/library/1\">Series</a>", message = "Series is the default name")
        assertFalse("TV Shows" in added.body())
        assertContains(get("/", "hi").body(), ">सीरीज़</a>")

        // The owner's own name: shown on the dashboard, the library's page and in every language, as typed.
        assertEquals("/", post("/libraries/1/name", mapOf("name" to "  TV Shows ")).headers().firstValue("Location").orElse(""))
        val renamed = get("/").body()
        assertContains(renamed, "<a class=title href=\"/library/1\">TV Shows</a>")
        assertContains(renamed, "value=\"TV Shows\"", message = "the rename form holds it")
        assertContains(get("/library/1").body(), "<h1>TV Shows</h1>")
        assertContains(get("/", "hi").body(), ">TV Shows</a>")
        assertContains(get("/", "hi").body(), "placeholder=\"सीरीज़\"")

        // Too long, or empty after the last use: refused / back to the default.
        assertContains(post("/libraries/1/name", mapOf("name" to "x".repeat(41))).body(), "Enter a library name of 1 to 40 characters")
        assertContains(get("/").body(), "<a class=title href=\"/library/1\">TV Shows</a>", message = "a refused name changes nothing")
        post("/libraries/1/name", mapOf("name" to ""))
        assertContains(get("/").body(), "<a class=title href=\"/library/1\">Series</a>")

        // Removing the only folder leaves the library: it says it is not used and can take a folder again.
        assertEquals("/", post("/libraries/1/folder/remove", mapOf("folder" to folder.parent.parent.toRealPath().toString())).headers().firstValue("Location").orElse(""))
        val emptied = get("/").body()
        assertContains(emptied, "<b class=title>Series</b>")
        assertEquals(6, Regex("Not used on this server\\. Add a folder to use it\\.").findAll(emptied).count())
        assertContains(post("/libraries/folder", mapOf("kind" to "shows", "folder" to folder.parent.parent.toString())).body(), "<a class=title href=\"/library/1\">Series</a>")
    }

    // issue: SF-078
    @Test fun aKindThatIsNotOneOfTheSixIsRefused() = server.use {
        signIn()
        val folder = Files.createTempDirectory("sf-any")
        for (kind in listOf("books", "", "SHOWS")) {
            assertContains(post("/libraries/folder", mapOf("kind" to kind, "folder" to folder.toString())).body(), "This kind of library does not exist.")
        }
        assertEquals(6, Regex("Add folder</button>").findAll(get("/").body()).count(), "nothing was added: still the six")
    }
}
