package com.ks.streamflix.plugins.tmdb

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.DetailsApi
import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.ItemDetails
import com.ks.streamflix.api.ItemList
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.TmdbApi
import com.ks.streamflix.api.TmdbSettings
import com.ks.streamflix.api.TmdbSettingsUpdate
import com.ks.streamflix.secrets.FakeStore
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.io.path.readText

class TmdbPluginTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)

    @Test fun theApiKeyIsAlsoKeptInTheSecureStore() {
        val data = Files.createTempDirectory("sf-tmdb")
        val file = data.resolve("plugins/tmdb/settings.json")
        val store = FakeStore()
        fun <T> server(secure: Boolean, block: (TestServer) -> T) =
            TestServer(data, listOf(TmdbPlugin()), secureStore = store.takeIf { secure }).use(block)
        fun TestServer.settings(update: TmdbSettingsUpdate? = null) = if (update == null) send(TmdbApi.SETTINGS).body().decode<TmdbSettings>()
        else send(TmdbApi.SETTINGS, "PUT", ApiV1.json.encodeToString(update)).body().decode<TmdbSettings>()
        val session = server(false) { it.setupOwner(); it.settings(TmdbSettingsUpdate(true, "test-key-123")); it.token }
        fun <T> signedIn(secure: Boolean, block: TestServer.() -> T) = server(secure) { it.token = session; it.block() }

        // The first start with the store moves the key: it leaves the settings file.
        assertTrue(signedIn(true) { settings().hasKey })
        assertFalse("test-key-123" in file.readText())
        assertTrue(store.entries.values.any { it.decodeToString() == "test-key-123" })
        // A change without a new key keeps the stored one.
        assertTrue(signedIn(true) { settings(TmdbSettingsUpdate(false)).hasKey })
        assertTrue(signedIn(true) { settings().hasKey })
        assertFalse("test-key-123" in file.readText())
    }

    private fun show(id: Int, language: String, name: String = "Love") =
        ApiV1.json.parseToJsonElement("""{"id":$id,"name":"$name","original_language":"$language","overview":"$language"}""").jsonObject

    private fun picked(vararg results: JsonObject, spoken: List<String>) = pickShow(results.toList(), "Love", spoken)?.get("overview").toString().trim('"')

    // issue: SF-011
    @Test fun aSeriesOfTheSameNameIsChosenByTheFilesLanguage() {
        val turkish = show(1, "tr"); val english = show(2, "en"); val hindi = show(3, "hi"); val tamil = show(4, "ta")
        // The language that is no usual dub wins over the dub on the same file.
        assertEquals("ta", picked(turkish, english, hindi, tamil, spoken = listOf("hi", "ta")))
        assertEquals("en", picked(turkish, english, spoken = listOf("en")))
        // Not sure: nothing rather than another series' pictures.
        assertEquals("null", picked(turkish, spoken = listOf("hi", "ta")))
        assertEquals("null", picked(turkish, english, spoken = listOf("hi")))
        // The only series of that name, dubbed.
        assertEquals("ko", picked(show(5, "ko"), spoken = listOf("hi")))
        // Nothing to judge with: TMDB's first, as before.
        assertEquals("tr", picked(turkish, tamil, spoken = emptyList()))
        // An exact name before a longer one.
        assertEquals("en", picked(show(6, "tr", "Love Is in the Air"), english, spoken = emptyList()))
    }

    @Test fun theFoldersYearChoosesBetweenSeriesOfOneName() {
        fun dated(id: Int, language: String, date: String) =
            ApiV1.json.parseToJsonElement("""{"id":$id,"name":"Love","original_language":"$language","first_air_date":"$date"}""").jsonObject
        val old = dated(1, "tr", "2011-01-01"); val new = dated(2, "ko", "2020-05-01")
        fun id(show: JsonObject?) = show?.get("id").toString()
        // The year decides, even for a dubbed file.
        assertEquals("2", id(pickShow(listOf(old, new), "Love", listOf("hi"), 2020)))
        assertEquals("1", id(pickShow(listOf(old, new), "Love", emptyList(), 2011)))
        // A year no answer has changes nothing.
        assertEquals("null", id(pickShow(listOf(old, new), "Love", listOf("hi"), 1999)))
        assertTrue(sureShow(new, "Love", listOf("hi", "ko"), 2020))
        assertFalse(sureShow(old, "Love", listOf("ta"), null))
    }

    @Test fun laterPagesFolderIdsAndTheOwnersChoiceFindTheSeries() {
        fun show(id: Int, language: String, plot: String) = """{"id":$id,"name":"Love","original_language":"$language","overview":"$plot"}"""
        val fake = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val path = ex.requestURI.path
                val body = when {
                    path == "/3/search/tv" && "page=2" in ex.requestURI.query -> """{"total_pages":2,"results":[${show(2, "ta", "The Tamil one.")}]}"""
                    path == "/3/search/tv" -> """{"total_pages":2,"results":[${show(1, "tr", "The Turkish one.")}]}"""
                    path == "/3/tv/7" -> show(7, "ko", "The folder's one.")
                    path == "/3/tv/9" -> show(9, "en", "The chosen one.")
                    else -> null
                }?.toByteArray()
                ex.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1)
                ex.responseBody.use { if (body != null) it.write(body) }
            }
            start()
        }
        val base = "http://127.0.0.1:${fake.address.port}"
        try {
            TestServer(plugins = listOf(TmdbPlugin("$base/3", "$base/t/p", fallbackApiBase = null) { listOf("ta") })).use { s ->
                s.setupOwner()
                val media = mediaFolder("Love/Love S01E01.mp4" to 100, "Other [tmdbid-7]/Other S01E01.mp4" to 100)
                val lib = runBlocking { s.server.ensureLibrary("Shows", LibraryKind.SHOWS, media.toString()).also { s.server.libraries.scan(it.id) } }
                s.send(TmdbApi.SETTINGS, "PUT", ApiV1.json.encodeToString(TmdbSettingsUpdate(true, "test-key-123")))
                val items = s.send("${ApiV1.ITEMS}?library=${lib.id}").body().decode<ItemList>().items
                fun plot(series: String) = s.send(DetailsApi.details(items.single { it.series == series }.id)).body().decode<ItemDetails>().plot

                // The file speaks Tamil: the series on the second page of answers.
                assertEquals("The Tamil one.", plot("Love"))
                // The id in the folder name, which is no part of the title.
                assertEquals("The folder's one.", plot("Other"))

                // The owner chooses another title on the "Fix match" page.
                val list = s.send("/plugins/tmdb/matches")
                assertEquals(200, list.statusCode())
                assertTrue("title=Love" in list.body() && "title=Other" in list.body())
                val page = s.send("/plugins/tmdb/match?kind=tv&title=Love&year=")
                assertTrue("The Turkish one." in page.body())
                val csrf = Regex("name=csrf value=\"([^\"]+)\"").find(page.body())!!.groupValues[1]
                val cookie = page.headers().allValues("set-cookie").first { it.startsWith("sf_csrf") }.substringBefore(';')
                fun choose(form: String, token: String = "csrf=$csrf&") = s.http.send(
                    HttpRequest.newBuilder(URI("${s.base}/plugins/tmdb/match"))
                        .header("Authorization", "Bearer ${s.token}").header("Cookie", cookie)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("${token}$form")).build(),
                    HttpResponse.BodyHandlers.ofString(),
                ).statusCode()
                assertEquals(403, choose("kind=tv&title=Love&year=&id=9", token = ""), "no CSRF token")
                assertEquals(302, choose("kind=tv&title=Love&year=&id=9"))
                assertEquals("The chosen one.", plot("Love"))
                // And back to automatic.
                assertEquals(302, choose("kind=tv&title=Love&year="))
                assertEquals("The Tamil one.", plot("Love"))

                s.token = null
                assertEquals(302, s.send("/plugins/tmdb/matches").statusCode())
            }
        } finally {
            fake.stop(0)
        }
    }

    @Test fun fileLanguageCodesBecomeTmdbCodes() {
        assertEquals(listOf("ta", "hi", "de", "de", "fr", "en"), listOf("tam", "hin", "ger", "deu", "fre", "en").map(::twoLetters))
        assertEquals(null, twoLetters("und"))
    }

    @Test fun offUntilTurnedOnThenFillsDetailsAndPosters() {
        val asked = CopyOnWriteArrayList<String>()
        val poster = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(500, 750, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()
        val fake = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                asked += ex.requestURI.toString()
                val (status, body, type) = when {
                    ex.requestURI.path == "/3/search/movie" -> Triple(200, """{"results":[{"id":1,"title":"The Long Road","overview":"From TMDB.","vote_average":8.1,"poster_path":"/p.jpg"}]}""".toByteArray(), "application/json")
                    ex.requestURI.path == "/t/p/w780/p.jpg" -> Triple(200, poster, "image/jpeg")
                    else -> Triple(404, ByteArray(0), "text/plain")
                }
                ex.responseHeaders.add("Content-Type", type)
                ex.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            start()
        }
        val base = "http://127.0.0.1:${fake.address.port}"
        try {
            TestServer(plugins = listOf(TmdbPlugin("$base/3", "$base/t/p"))).use { s ->
                s.setupOwner()
                val media = mediaFolder("The Long Road (2019).mp4" to 100)
                val lib = runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }
                val item = s.send("${ApiV1.ITEMS}?library=${lib.id}").body().decode<ItemList>().items.single()

                assertEquals(null, s.send(DetailsApi.details(item.id)).body().decode<ItemDetails>().plot)
                assertTrue(asked.isEmpty(), "nothing is sent to TMDB while the plugin is off")

                val saved = s.send(TmdbApi.SETTINGS, "PUT", ApiV1.json.encodeToString(TmdbSettingsUpdate(true, "test-key-123"))).body().decode<TmdbSettings>()
                assertEquals(TmdbSettings(true, true, "en-US"), saved)
                assertFalse("test-key-123" in s.send(TmdbApi.SETTINGS).body(), "the key is never sent back")

                val details = s.send(DetailsApi.details(item.id)).body().decode<ItemDetails>()
                assertEquals("From TMDB.", details.plot)
                assertEquals(8.1, details.rating)
                assertEquals(listOf(ImageKind.POSTER), details.images)
                assertEquals(listOf("tmdb"), details.sources)
                assertTrue(asked.first().contains("query=The+Long+Road") && asked.first().contains("year=2019") && asked.first().contains("api_key=test-key-123"))
                assertEquals(200, s.bytes(DetailsApi.image(item.id, ImageKind.POSTER, 240)).statusCode())

                val before = asked.size
                s.send(DetailsApi.details(item.id))
                assertEquals(before, asked.size, "answers are cached")

                // The settings page is for the owner; others are sent to sign in.
                s.token = null
                assertEquals(302, s.send("/plugins/tmdb").statusCode())
            }
        } finally {
            fake.stop(0)
        }
    }

    // issue: SF-070
    @Test fun apiErrorsAreNotCachedAndUnreachablePrimaryFallsBack() {
        var rejectAuth = true
        val poster = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(400, 600, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()
        val still = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()
        val fake = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val path = ex.requestURI.path
                val (status, body, type) = when {
                    path.startsWith("/3/") && rejectAuth -> Triple(401, """{"status_code":7,"status_message":"Invalid API key"}""".toByteArray(), "application/json")
                    path == "/3/search/tv" -> Triple(200, """{"total_pages":1,"results":[{"id":95480,"name":"Slow Horses","original_language":"en","overview":"MI5 rejects.","vote_average":8.2,"poster_path":"/sh.jpg"}]}""".toByteArray(), "application/json")
                    path == "/3/tv/95480/season/2/episode/1" -> Triple(200, """{"name":"Last Stop","overview":"River investigates.","still_path":"/ep.jpg","vote_average":7.9}""".toByteArray(), "application/json")
                    path == "/t/p/w780/sh.jpg" -> Triple(200, poster, "image/jpeg")
                    path == "/t/p/w1280/ep.jpg" -> Triple(200, still, "image/jpeg")
                    else -> Triple(404, ByteArray(0), "text/plain")
                }
                ex.responseHeaders.add("Content-Type", type)
                ex.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            start()
        }
        val base = "http://127.0.0.1:${fake.address.port}"
        try {
            // Primary host unreachable (simulates ISP blocking api.themoviedb.org); fallback host answers.
            TestServer(plugins = listOf(TmdbPlugin("http://127.0.0.1:1/3", "$base/t/p", fallbackApiBase = "$base/3") { listOf("en") })).use { s ->
                s.setupOwner()
                val media = mediaFolder("Slow Horses/Season 2/Slow Horses S02E01 - Last Stop.mkv" to 100)
                val lib = runBlocking { s.server.ensureLibrary("TV Shows", LibraryKind.SHOWS, media.toString()).also { s.server.libraries.scan(it.id) } }
                val item = s.send("${ApiV1.ITEMS}?library=${lib.id}").body().decode<ItemList>().items.single()
                s.send(TmdbApi.SETTINGS, "PUT", ApiV1.json.encodeToString(TmdbSettingsUpdate(true, "bad-key")))

                // A 401 failure returns no details, and must NOT be cached as an empty result.
                assertEquals(null, s.send(DetailsApi.details(item.id)).body().decode<ItemDetails>().plot)
                assertEquals(404, s.bytes(DetailsApi.image(item.id, ImageKind.POSTER, 320)).statusCode())

                // Once the key works, the next lookup succeeds immediately via the fallback host.
                rejectAuth = false
                s.send(TmdbApi.SETTINGS, "PUT", ApiV1.json.encodeToString(TmdbSettingsUpdate(true, "good-key")))
                val details = s.send(DetailsApi.details(item.id)).body().decode<ItemDetails>()
                assertEquals("River investigates.", details.plot)
                assertEquals(7.9, details.rating)
                assertEquals(listOf("tmdb"), details.sources)
                assertEquals(200, s.bytes(DetailsApi.image(item.id, ImageKind.POSTER, 320)).statusCode())
                assertEquals(200, s.bytes(DetailsApi.image(item.id, ImageKind.BACKDROP, 320)).statusCode())
            }
        } finally {
            fake.stop(0)
        }
    }
}
