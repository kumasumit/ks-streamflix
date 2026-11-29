package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.UsersApi
import com.ks.streamflix.api.Session
import com.ks.streamflix.api.NewUser
import com.ks.streamflix.api.Credentials
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.LibraryList
import com.ks.streamflix.api.PhotoDetails
import com.ks.streamflix.api.PhotoFolderList
import com.ks.streamflix.api.PhotoPage
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.api.StreamLink
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.plugins.users.UsersPlugin
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString

class PhotoVideoTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)

    private class Probe : ServerPlugin {
        override val id = "probe"
        lateinit var core: Core
        override fun install(context: PluginContext) { core = context.core }
    }

    private fun ByteArray.holds(s: String) = String(this, Charsets.ISO_8859_1).contains(s)

    @Test fun aVideoIsDatedByItsOwnMetadataElseItsFile() {
        val dir = Files.createTempDirectory("sf-mp4")
        fun facts(content: ByteArray) = Mp4.facts(Files.write(dir.resolve("a.mov"), content), ZoneId.of("Asia/Kolkata"))
        val created = Instant.parse("2024-03-15T08:52:01Z").epochSecond
        val plain = facts(TestVideos.phone(created))
        assertEquals(LocalDateTime.of(2024, 3, 15, 14, 22, 1), plain.taken)
        assertEquals(1080 to 1920, plain.shown, "filmed upright")
        assertEquals(LocalDateTime.of(2023, 1, 2, 3, 4, 5), facts(TestVideos.phone(created, apple = "2023-01-02T03:04:05+0900")).taken)
        assertEquals(null, facts(TestVideos.phone()).taken)
        assertEquals(PhotoFacts(), facts(ByteArray(40) { 7 }))
    }

    /** With FFmpeg here: a real file stays playable once cleaned, and has a picture. Skipped without it. */
    @Test fun aRealVideoStillDecodesWithoutItsPlace() {
        val ffmpeg = Ffmpeg.locate()
        if (ffmpeg.ffmpeg == null) return
        val dir = Files.createTempDirectory("sf-real")
        val raw = Files.write(dir.resolve("in.yuv"), ByteArray(256 * 144 * 3 / 2 * 50) { (it % 251).toByte() })
        for (name in listOf("a.mov", "b.mp4")) {
            val file = dir.resolve(name)
            val made = runBlocking {
                ffmpeg.ffmpegOutput(listOf(
                    "-f", "rawvideo", "-pix_fmt", "yuv420p", "-s", "256x144", "-r", "25", "-i", Ffmpeg.path(raw.toString()),
                    "-c:v", "mpeg4", "-timecode", "00:00:00:00", "-metadata", "location=+15.5000+073.7500/",
                    "-metadata", "creation_time=2024-03-15T08:52:01Z", "-y", Ffmpeg.path(file.toString()),
                ))
            }
            if (made == null) return
            // QuickTime writes the place as text (©xyz); MP4 as numbers (3GPP "loci").
            val place = if (name == "a.mov") "+15.5000" else "loci"
            assertTrue(Files.readAllBytes(file).holds(place), name)
            val clean = Files.readAllBytes(file)
            for (part in Mp4.hidden(file)) {
                for (i in part.from until part.to) clean[i.toInt()] = 0
            }
            Mp4.hidden(file).forEach { part -> part.text?.copyInto(clean, part.from.toInt()) }
            assertFalse(clean.holds(place), name)
            val out = Files.write(dir.resolve("clean-$name"), clean)
            runBlocking {
                val before = ffmpeg.ffmpegOutput(listOf("-i", Ffmpeg.path(file.toString()), "-map", "0:v", "-f", "rawvideo", "-"))!!
                val after = ffmpeg.ffmpegOutput(listOf("-xerror", "-i", Ffmpeg.path(out.toString()), "-map", "0:v", "-f", "rawvideo", "-"))!!
                assertContentEquals(before, after, name)
                assertTrue(PhotosPlugin(ffmpeg).frame(file, dir.resolve("frames")) != null, name)
            }
            assertEquals(Instant.parse("2024-03-15T08:52:01Z"), Mp4.facts(file, ZoneId.of("UTC")).taken?.atZone(ZoneId.of("UTC"))?.toInstant(), name)
        }
    }

    @Test fun aVideoFollowsLibraryAccessAndNoAgeLimit() {
        val family = Files.createTempDirectory("sf-family").also { Files.write(it.resolve("kid.mp4"), TestVideos.phone()) }
        val private = Files.createTempDirectory("sf-private").also { Files.write(it.resolve("secret.mp4"), TestVideos.phone() + ByteArray(9)) }
        val plugin = PhotosPlugin()
        TestServer(plugins = listOf(plugin, UsersPlugin())).use { s ->
            s.setupOwner()
            val libraries = runBlocking {
                listOf(family, private).map { root ->
                    s.server.libraries.addLibrary(root.fileName.toString(), LibraryKind.PHOTOS, listOf(root.toString())).also {
                        s.server.libraries.scan(it.id)
                        plugin.index.await()
                    }
                }
            }
            val ids = s.send(PhotosApi.TIMELINE).body().decode<PhotoPage>().photos.associate { it.item.title to it.item.id }
            s.send(UsersApi.BASE, "POST", ApiV1.json.encodeToString(NewUser("kid", "kid-pass-123", listOf(libraries[0].id), maxAge = 7, blockUnrated = true)))
            s.token = s.send(ApiV1.LOGIN, "POST", ApiV1.json.encodeToString(Credentials("kid", "kid-pass-123"))).body().decode<Session>().token
            assertEquals(listOf("kid"), s.send(PhotosApi.TIMELINE).body().decode<PhotoPage>().photos.map { it.item.title })
            assertEquals(200, s.send(ApiV1.stream(ids.getValue("kid"))).statusCode())
            assertEquals(404, s.send(ApiV1.stream(ids.getValue("secret"))).statusCode())
        }
    }

    @Test fun videosSitAmongThePhotosAndPlayWithoutTheirMetadata() {
        val content = TestVideos.phone(Instant.parse("2024-02-10T10:00:00Z").epochSecond)
        val root = Files.createTempDirectory("sf-videos")
        Files.createDirectories(root.resolve("Trip"))
        Files.write(root.resolve("Trip/clip.MOV"), content)
        Files.write(root.resolve("Trip/new.jpg"), TestPictures.jpeg(date = "2024:03:01 10:00:00"))
        Files.write(root.resolve("old.mp4"), ByteArray(300) { 7 })
        Files.setLastModifiedTime(root.resolve("old.mp4"), FileTime.from(LocalDateTime.of(2020, 5, 6, 7, 8, 9).atZone(ZoneId.systemDefault()).toInstant()))
        Files.write(root.resolve("film.mkv"), ByteArray(100))
        val plugin = PhotosPlugin()
        val probe = Probe()
        TestServer(plugins = listOf(plugin, probe)).use { s ->
            s.setupOwner()
            val library = runBlocking {
                s.server.libraries.addLibrary("Photos", LibraryKind.PHOTOS, listOf(root.toString())).also {
                    s.server.libraries.scan(it.id)
                    plugin.index.await()
                }
            }
            val owner = runBlocking { probe.core.auth.users().single().id }
            val (device, credential) = runBlocking { probe.core.auth.addDevice(owner, "Phone") }
            val client = s.pinnedClient()
            fun network(path: String, range: String? = null): HttpResponse<ByteArray> = client.send(
                HttpRequest.newBuilder(java.net.URI("${s.networkBase}$path")).header("Authorization", "Bearer $credential")
                    .apply { range?.let { header("Range", it) } }.build(),
                HttpResponse.BodyHandlers.ofByteArray(),
            )
            fun text(path: String) = network(path).also { assertEquals(200, it.statusCode(), path) }.body().decodeToString()

            val timeline = text(PhotosApi.TIMELINE).decode<PhotoPage>().photos
            assertEquals(listOf("new" to ItemKind.PHOTO, "clip" to ItemKind.VIDEO, "old" to ItemKind.VIDEO), timeline.map { it.item.title to it.item.kind })
            assertEquals("2020-05-06T07:08:09", timeline.last().takenAt)
            assertEquals(2, text(PhotosApi.FOLDERS).decode<PhotoFolderList>().folders.single { it.name == "Trip" }.count)
            // An app that does not ask for photo libraries sees none.
            assertEquals(emptyList(), text(ApiV1.LIBRARIES).decode<LibraryList>().libraries)

            val clip = timeline[1].item.id
            val details = text(PhotosApi.item(clip)).decode<PhotoDetails>()
            assertFalse(details.canDownload)
            assertEquals(null, details.location)
            assertEquals(404, network(PhotosApi.original(clip)).statusCode())

            // Played: the same length with picture and sound in place, and no trace of the place.
            val played = network(ApiV1.stream(clip))
            assertEquals(200, played.statusCode())
            val body = played.body()
            assertEquals(content.size, body.size)
            assertTrue(body.holds(TestVideos.PICTURE))
            for (secret in listOf(TestVideos.USER_PLACE, TestVideos.TRACK_PLACE, "udta", "uuid", "end")) assertFalse(body.holds(secret), secret)
            val at = String(content, Charsets.ISO_8859_1).indexOf(TestVideos.TRACK_PLACE) - 3
            val part = network(ApiV1.stream(clip), "bytes=$at-${at + 40}")
            assertEquals(206, part.statusCode())
            assertContentEquals(body.copyOfRange(at, at + 41), part.body())
            // A stream link, for a player without the header, is cleaned the same way.
            val link = client.send(
                HttpRequest.newBuilder(java.net.URI("${s.networkBase}${ApiV1.link(clip)}")).header("Authorization", "Bearer $credential")
                    .POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString(),
            ).body().decode<StreamLink>()
            assertContentEquals(body, client.send(HttpRequest.newBuilder(java.net.URI("${s.networkBase}${link.path}")).build(), HttpResponse.BodyHandlers.ofByteArray()).body())

            // A file that cannot be cleaned for sure is not sent.
            assertEquals(403, network(ApiV1.stream(timeline[2].item.id)).statusCode())
            // The browser's grid marks videos and opens them in the player.
            assertTrue("class=play" in s.send("/plugins/photos/timeline").body())
            assertTrue("href=\"/watch/$clip\"" in s.send("/plugins/photos/timeline").body())
            assertEquals(library.id, timeline[1].item.libraryId)

            runBlocking { probe.core.auth.revokeDevice(device) }
            assertEquals(401, network(ApiV1.stream(clip)).statusCode())
        }
    }
}
