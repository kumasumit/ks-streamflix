package com.ks.streamflix.plugins.playbackmarks

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.api.MarkSource
import com.ks.streamflix.api.PlaybackMark
import com.ks.streamflix.api.PlaybackMarks
import com.ks.streamflix.api.PlaybackMarksApi
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.server.Measurement
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class PlaybackMarksPluginTest {
    private val ff = Ffmpeg.locate()
    private val hasFfmpeg = ff.ffmpeg != null && ff.ffprobe != null

    private fun waitFor(what: String, millis: Long = 120_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + millis
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }; Thread.sleep(50) }
    }

    private fun TestServer.scanShows(folder: Path): List<Item> = runBlocking {
        val library = server.ensureLibrary("Shows", LibraryKind.SHOWS, folder.toString())
        server.libraries.scan(library.id)
        server.libraries.items(library.id).sortedBy { it.episode }
    }

    private fun TestServer.marks(item: Item): List<PlaybackMark> {
        val r = send(PlaybackMarksApi.item(item.id))
        assertEquals(200, r.statusCode(), r.body())
        return ApiV1.json.decodeFromString<PlaybackMarks>(r.body()).marks
    }

    private fun encode(file: File, samples: ShortArray, bitrate: String, chapters: String? = null) {
        file.parentFile.mkdirs()
        val wav = File.createTempFile("sf-sound", ".wav")
        TestSound.wav(wav, samples)
        val meta = chapters?.let { File.createTempFile("sf-chapters", ".txt").apply { writeText(";FFMETADATA1\n$it") } }
        val args = listOf("-i", wav.path) + (meta?.let { listOf("-i", it.path, "-map_chapters", "1") } ?: emptyList()) +
            listOf("-c:a", "aac", "-ar", "44100", "-b:a", bitrate, "-y", file.path)
        runBlocking { checkNotNull(ff.ffmpegOutput(args)) { "encoding ${file.name}" } }
        wav.delete()
    }

    private fun chapter(start: Int, end: Int, title: String) = "[CHAPTER]\nTIMEBASE=1/1000\nSTART=${start * 1000}\nEND=${end * 1000}\ntitle=$title\n"

    /** Acceptance criterion 1: a season of ten with one intro, each at its own place and encoded on its own. */
    @Test fun aSeasonsIntroAndCreditsAreFound() {
        if (!hasFfmpeg) return
        val folder = Files.createTempDirectory("sf-season")
        val intro = TestSound.music(100, 30_000)
        val credits = TestSound.music(101, 25_000)
        val starts = (1..10).map { 3_000 + it * 2_130 }
        starts.forEachIndexed { i, start ->
            val episode = i + 1
            val sound = TestSound.join(
                TestSound.music(200 + episode, start), intro, TestSound.music(300 + episode, 60_000), credits, TestSound.music(400 + episode, 2_000),
            )
            encode(folder.resolve("Test Show/Season 1/Test Show S01E${episode.toString().padStart(2, '0')}.mkv").toFile(), sound, if (i % 2 == 0) "96k" else "64k")
        }
        // Shorter ends than a real episode's, to match these short files.
        val plugin = PlaybackMarksPlugin(ff, enabled = true, headMs = 70_000, tailMs = 45_000)
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val began = System.currentTimeMillis()
            val items = s.scanShows(folder)
            assertEquals(10, items.size)
            waitFor("analysis") { plugin.idle }
            Measurement.record("marks-ten-short-episodes", "${System.currentTimeMillis() - began} ms")
            var introsFound = 0
            var creditsFound = 0
            items.forEachIndexed { i, item ->
                val marks = s.marks(item).associateBy { it.kind }
                val introAt = starts[i].toLong()
                val creditsAt = introAt + 90_000
                marks[MarkKind.INTRO]?.let { if (abs(it.startMs - introAt) <= 2_000 && abs(it.endMs - introAt - 30_000) <= 2_000) introsFound++ }
                marks[MarkKind.CREDITS]?.let { if (abs(it.startMs - creditsAt) <= 2_000) creditsFound++ }
                marks.values.forEach { assertEquals(MarkSource.SEASON, it.source) }
            }
            assertTrue(introsFound >= 9, "intros within 2 s: $introsFound of 10; ${items.map { s.marks(it) }}")
            assertTrue(creditsFound >= 9, "credits within 2 s: $creditsFound of 10; ${items.map { s.marks(it) }}")
        }
    }

    /** Criteria 2, 4 and 8: chapters give their own times, nothing found shows nothing, the owner's marks come first. */
    @Test fun chaptersAndTheOwnersMarks() {
        if (!hasFfmpeg) return
        val folder = Files.createTempDirectory("sf-chapters")
        val chapters = chapter(0, 5, "Cold open") + chapter(5, 15, "Intro") + chapter(15, 50, "Story") + chapter(50, 60, "End Credits")
        encode(folder.resolve("Show/Season 1/Show S01E01.mkv").toFile(), TestSound.music(1, 60_000), "64k", chapters)
        encode(folder.resolve("Show/Season 1/Show S01E02.mkv").toFile(), TestSound.music(2, 60_000), "64k")
        val plugin = PlaybackMarksPlugin(ff, enabled = true)
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val (first, second) = s.scanShows(folder)
            waitFor("analysis") { plugin.idle }
            assertEquals(
                listOf(PlaybackMark(MarkKind.INTRO, 5_000, 15_000, MarkSource.CHAPTERS), PlaybackMark(MarkKind.CREDITS, 50_000, 60_000, MarkSource.CHAPTERS)),
                s.marks(first),
            )
            assertEquals(emptyList(), s.marks(second), "nothing shared and no chapters: no button")

            // The dashboard: signed in, with the CSRF token.
            val page = s.send("/plugins/playback-marks/season?library=${first.libraryId}&series=Show&season=1", headers = mapOf("Accept-Language" to "hi"))
            assertEquals(200, page.statusCode(), page.body())
            assertTrue("इंट्रो" in page.body() && "0:05 – 0:15" in page.body(), page.body())
            val csrf = Regex("name=csrf value=\"([^\"]+)\"").find(page.body())!!.groupValues[1]
            val cookie = page.headers().allValues("set-cookie").first { it.startsWith("sf_csrf") }.substringBefore(';')
            fun post(action: String, form: String, token: String = csrf): HttpResponse<String> = s.http.send(
                HttpRequest.newBuilder(URI("${s.base}/plugins/playback-marks/$action"))
                    .header("Authorization", "Bearer ${s.token}").header("Cookie", cookie).header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("csrf=$token&$form")).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            val season = "library=${first.libraryId}&series=Show&season=1"
            fun time(t: String) = URLEncoder.encode(t, Charsets.UTF_8)
            assertEquals(403, post("set", "$season&kind=INTRO&start=1&end=2", "wrong").statusCode())

            post("set", "$season&kind=INTRO&start=${time("0:10")}&end=${time("0:20")}")
            val whole = PlaybackMark(MarkKind.INTRO, 10_000, 20_000, MarkSource.OWNER)
            assertEquals(whole, s.marks(first).first(), "the season's mark overrides the chapter")
            assertEquals(listOf(whole), s.marks(second))

            post("set", "$season&item=${first.id}&kind=INTRO&start=7&end=17")
            assertEquals(PlaybackMark(MarkKind.INTRO, 7_000, 17_000, MarkSource.OWNER), s.marks(first).first(), "the episode's own mark comes first")
            val bad = post("set", "$season&item=${first.id}&kind=INTRO&start=20&end=10")
            assertTrue("marks.error.times" in bad.headers().firstValue("location").get())

            post("remove", "$season&item=${first.id}&kind=INTRO")
            post("remove", "$season&kind=INTRO")
            assertEquals(MarkSource.CHAPTERS, s.marks(first).first().source)

            s.token = null
            assertEquals(401, s.send(PlaybackMarksApi.item(first.id)).statusCode())
        }
    }

    /** Criterion 7: nothing is read while someone watches. */
    @Test fun nothingRunsWhileSomeoneIsWatching() {
        if (!hasFfmpeg) return
        val folder = Files.createTempDirectory("sf-busy")
        val intro = TestSound.music(1, 20_000)
        (1..2).forEach { encode(folder.resolve("Show/Season 1/Show S01E0$it.mkv").toFile(), TestSound.join(intro, TestSound.music(10 + it, 40_000)), "64k") }
        val watching = AtomicBoolean(true)
        val plugin = PlaybackMarksPlugin(ff, enabled = true, busy = { watching.get() }, waitMillis = 50)
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val items = s.scanShows(folder)
            Thread.sleep(1_500)
            assertTrue(!plugin.idle)
            assertEquals(emptyList(), items.flatMap { s.marks(it) })
            watching.set(false)
            waitFor("analysis") { plugin.idle }
            assertTrue(items.all { item -> s.marks(item).any { it.kind == MarkKind.INTRO && it.startMs == 0L } }, "${items.map { s.marks(it) }}")
        }
    }

    @Test fun withoutItsFlagThePluginAddsNothing() {
        val plugin = PlaybackMarksPlugin(ff, enabled = false)
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val item = s.scanShows(mediaFolder("Show/Season 1/Show S01E01.mkv" to 100)).single()
            assertEquals(404, s.send(PlaybackMarksApi.item(item.id)).statusCode())
            assertEquals(404, s.send("/plugins/playback-marks").statusCode())
            assertTrue(!Files.exists(s.dataDir.resolve("plugins/playback-marks")))
        }
    }
}
