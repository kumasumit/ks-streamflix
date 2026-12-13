package com.ks.streamflix.plugins.users

import com.ks.streamflix.api.AlbumName
import com.ks.streamflix.api.AlbumPhotos
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.ContinueList
import com.ks.streamflix.api.DeviceList
import com.ks.streamflix.api.DeviceName
import com.ks.streamflix.api.DevicePermissions
import com.ks.streamflix.api.DeviceProfile
import com.ks.streamflix.api.DeviceProfiles
import com.ks.streamflix.api.ItemList
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.LibraryList
import com.ks.streamflix.api.MediaInfoApi
import com.ks.streamflix.api.NewUser
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.api.PhotoAlbum
import com.ks.streamflix.api.PhotoAlbumList
import com.ks.streamflix.api.PhotoFolderList
import com.ks.streamflix.api.PhotoMonths
import com.ks.streamflix.api.PhotoPage
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.api.PlaybackDecision
import com.ks.streamflix.api.PlaybackMarksApi
import com.ks.streamflix.api.PlaybackRequest
import com.ks.streamflix.api.ProfileList
import com.ks.streamflix.api.ProfileSelect
import com.ks.streamflix.api.ProfileSession
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.api.ProgressList
import com.ks.streamflix.api.ProgressUpdate
import com.ks.streamflix.api.StreamLink
import com.ks.streamflix.api.SubtitlesApi
import com.ks.streamflix.api.TranscodeApi
import com.ks.streamflix.api.UserSettings
import com.ks.streamflix.api.UsersApi
import com.ks.streamflix.api.WatchStateApi
import com.ks.streamflix.api.WatchedUpdate
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.plugins.mediainfo.MediaInfoPlugin
import com.ks.streamflix.plugins.photos.PhotosPlugin
import com.ks.streamflix.plugins.playbackmarks.PlaybackMarksPlugin
import com.ks.streamflix.plugins.subtitles.SubtitlesPlugin
import com.ks.streamflix.plugins.transcode.TranscodePlugin
import com.ks.streamflix.plugins.watchstate.WatchStatePlugin
import com.ks.streamflix.plugins.web.WebPlugin
import com.ks.streamflix.server.Measurement
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.awt.image.BufferedImage
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the administrator allows a paired device (phase 2, train B; specs/device-permissions.md). */
class DevicePermissionsTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)
    private inline fun <reified T> T.json(): String = ApiV1.json.encodeToString(this)

    /** Only to ask the core what train D's remote listener will ask. */
    private class Probe : ServerPlugin {
        override val id = "probe"
        lateinit var context: PluginContext
        override fun install(context: PluginContext) { this.context = context }
        fun remote(device: Long) = runBlocking { context.core.mayConnectRemotely(device) }
    }

    private class Device(val server: TestServer, val id: Long, val credential: String) {
        val client: HttpClient = server.pinnedClient()
        var session: String? = null

        fun request(path: String, method: String = "GET", body: String? = null, headers: Map<String, String> = emptyMap()): HttpRequest {
            val b = HttpRequest.newBuilder(URI("${server.networkBase}$path")).header("Authorization", "Bearer $credential")
            session?.let { b.header(ProfilesApi.SESSION_HEADER, it) }
            headers.forEach(b::header)
            if (body != null) {
                if ("Content-Type" !in headers) b.header("Content-Type", "application/json")
                b.method(method, HttpRequest.BodyPublishers.ofString(body))
            } else b.method(method, HttpRequest.BodyPublishers.noBody())
            return b.build()
        }

        fun send(path: String, method: String = "GET", body: String? = null, headers: Map<String, String> = emptyMap()): HttpResponse<String> =
            client.send(request(path, method, body, headers), HttpResponse.BodyHandlers.ofString())

        /** A request with the URL alone (a stream link, a conversion's files). */
        fun open(path: String): Int =
            client.send(HttpRequest.newBuilder(URI("${server.networkBase}$path")).build(), HttpResponse.BodyHandlers.discarding()).statusCode()
    }

    private fun TestServer.device(userId: Long, name: String = "Phone"): Device {
        val (id, credential) = runBlocking { server.auth.addDevice(userId, name) }
        return Device(this, id, credential)
    }

    private fun Device.choose(profile: Long) = send(ProfilesApi.session(profile), "POST", ProfileSelect(null).json()).also {
        assertEquals(200, it.statusCode(), it.body())
        session = it.body().decode<ProfileSession>().token
    }

    private fun Device.libraries() = send(ApiV1.LIBRARIES + "?include=photos").body().decode<LibraryList>().libraries.map { it.name }.sorted()

    private fun TestServer.permit(device: Device, libraries: List<Long>?, remote: Boolean = false) =
        assertEquals(204, send(ProfilesApi.devicePermissions(device.id), "PUT", DevicePermissions(libraries, remote).json()).statusCode())

    private fun TestServer.library(name: String, kind: LibraryKind, folder: java.nio.file.Path) =
        runBlocking { server.ensureLibrary(name, kind, folder.toString()).also { server.libraries.scan(it.id) } }

    @Test fun aDeviceGetsNothingOfALibraryItMayNotSee() {
        val ff = Ffmpeg.locate()
        val converting = ff.ffmpeg != null && ff.ffprobe != null
        val films = Files.createTempDirectory("films")
        if (converting) runBlocking {
            ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25", "-t", "8", "-c:v", "mpeg4", "-y", films.resolve("Film (2020).mkv").toString()))
        } else Files.write(films.resolve("Film (2020).mkv"), ByteArray(100))
        val pictures = Files.createTempDirectory("pictures").also {
            ImageIO.write(BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB), "jpg", it.resolve("beach.jpg").toFile())
        }
        val plugins = listOf(
            WatchStatePlugin(), UsersPlugin(true, pinIterations = 1_000), TranscodePlugin(ff), MediaInfoPlugin(ff), SubtitlesPlugin(ff),
            PlaybackMarksPlugin(), PhotosPlugin(ff), WebPlugin(),
        )
        TestServer(plugins = plugins).use { s ->
            s.setupOwner()
            val movies = s.library("Films", LibraryKind.MOVIES, films)
            val shows = s.library("Series", LibraryKind.SHOWS, mediaFolder("Show/Show S01E01.mkv" to 10))
            val photos = s.library("Pictures", LibraryKind.PHOTOS, pictures)
            val film = s.send("${ApiV1.ITEMS}?library=${movies.id}").body().decode<ItemList>().items.single()
            // The owner's profile: only the device's own limit stands between it and a library.
            val device = s.device(1)
            val free = s.device(1, "TV")
            device.choose(1)
            free.choose(1)
            var photo = 0L
            for (attempt in 1..100) {
                photo = device.send(PhotosApi.TIMELINE).body().decode<PhotoPage>().photos.singleOrNull()?.item?.id ?: 0L
                if (photo != 0L) break
                Thread.sleep(100)
            }
            assertTrue(photo != 0L, "the photo is indexed")
            val album = s.send(PhotosApi.ALBUMS, "POST", AlbumName("Holiday").json()).body().decode<PhotoAlbum>().id
            assertTrue(s.send(PhotosApi.albumPhotos(album), "POST", AlbumPhotos(listOf(photo)).json()).statusCode() < 300)
            device.send(WatchStateApi.item(film.id), "PUT", ProgressUpdate(20_000, 100_000).json())

            // Before: all of it, and links and a conversion made now.
            assertEquals(listOf("Films", "Pictures", "Series"), device.libraries())
            val link = device.send(ApiV1.link(film.id), "POST").body().decode<StreamLink>().path
            assertEquals(200, device.open(link))
            val request = PlaybackRequest(DeviceProfile(listOf("mp4"), listOf("mpeg4"), listOf("aac")), 0).json()
            val playlist = if (!converting) null else device.send(TranscodeApi.playback(film.id), "POST", request).body().decode<PlaybackDecision>().path
            playlist?.let { assertEquals(200, device.open(it)) }

            s.permit(device, listOf(shows.id))
            assertEquals(listOf("Series"), device.libraries())
            fun refused(path: String, method: String = "GET", body: String? = null) {
                val answer = device.send(path, method, body)
                assertEquals(404, answer.statusCode(), "$method $path: ${answer.body()}")
            }
            for (id in listOf(movies.id, photos.id)) {
                refused("${ApiV1.LIBRARIES}/$id")
                refused("${ApiV1.ITEMS}?library=$id")
                refused(WatchStateApi.progress(id))
            }
            for (id in listOf(film.id, photo)) {
                refused(ApiV1.item(id))
                refused("${ApiV1.item(id)}/details")
                refused("${ApiV1.item(id)}/image/poster")
                refused(ApiV1.stream(id))
                refused(ApiV1.link(id), "POST")
                refused(TranscodeApi.playback(id), "POST", request)
                refused(WatchStateApi.item(id), "PUT", ProgressUpdate(1, 100).json())
                refused(WatchStateApi.watched(id), "POST", WatchedUpdate(true).json())
                refused(MediaInfoApi.item(id))
                refused(SubtitlesApi.list(id))
                refused(SubtitlesApi.track(id, "0"))
                refused(PlaybackMarksApi.item(id))
                refused("/watch/$id")
            }
            // The old link and the old conversion.
            assertEquals(404, device.open(link))
            playlist?.let {
                assertEquals(404, device.open(it))
                assertEquals(404, device.open(it.replace("index.m3u8", "init.mp4")))
                assertEquals(404, device.open(it.replace("index.m3u8", "stream.mp4")))
            }
            assertEquals(emptyList(), device.send(WatchStateApi.CONTINUE).body().decode<ContinueList>().items)
            assertEquals(emptyList(), device.send(PhotosApi.TIMELINE).body().decode<PhotoPage>().photos)
            assertEquals(emptyList(), device.send(PhotosApi.MONTHS).body().decode<PhotoMonths>().months)
            assertEquals(emptyList(), device.send(PhotosApi.FOLDERS).body().decode<PhotoFolderList>().folders)
            assertEquals(emptyList(), device.send(PhotosApi.ALBUMS).body().decode<PhotoAlbumList>().albums, "not even the album's name")
            refused(PhotosApi.albumPhotos(album))
            refused(PhotosApi.item(photo))
            refused(PhotosApi.original(photo))
            refused("${PhotosApi.TIMELINE}?library=${photos.id}")
            refused("${PhotosApi.FOLDER_PHOTOS}?library=${photos.id}&folder=")
            refused("/library/${movies.id}")
            // The browser pages' library buttons are not for a device, though it watches as the owner.
            val csrf = "abcdefghijklmnopqrstuvwx"
            val form = mapOf("Content-Type" to "application/x-www-form-urlencoded", "Cookie" to "sf_csrf=$csrf")
            for (action in listOf("remove", "scan")) device.send("/libraries/${movies.id}/$action", "POST", "csrf=$csrf", form)
            device.send("/libraries", "POST", "csrf=$csrf&name=Mine&kind=movies&folder=" + URLEncoder.encode(mediaFolder("A.mkv" to 1).toString(), "UTF-8"), form)
            assertEquals(listOf("Films", "Pictures", "Series"), runBlocking { s.server.libraries.libraries() }.map { it.name }.sorted())
            // The other device, with the same profile, is not limited.
            assertEquals(listOf("Films", "Pictures", "Series"), free.libraries())

            // Switching profiles keeps the device's limit, which never widens the profile's.
            val kid = s.send(UsersApi.BASE, "POST", NewUser("Kid", "", listOf(movies.id)).json()).body().decode<UserSettings>().id
            assertEquals(204, s.send(ProfilesApi.device(device.id), "PUT", DeviceProfiles(listOf(kid)).json()).statusCode())
            device.choose(kid)
            assertEquals(emptyList(), device.libraries(), "the profile has Films only, the device Series only")
            s.permit(device, listOf(movies.id, shows.id))
            assertEquals(listOf("Films"), device.libraries())
            // Changing profiles alone kept the libraries; changing libraries kept the profiles.
            assertEquals(listOf(1L, kid), device.send(ProfilesApi.BASE).body().decode<ProfileList>().profiles.map { it.id })
            s.permit(device, emptyList())
            assertEquals(emptyList(), device.libraries())
            s.permit(device, null)
            assertEquals(listOf("Films"), device.libraries())

            // A removed library's ID is used again: the new library is not the allowed one.
            device.choose(1)
            val last = s.library("Old", LibraryKind.MOVIES, mediaFolder("Old.mkv" to 1))
            s.permit(device, listOf(last.id))
            assertEquals(listOf("Old"), device.libraries())
            assertEquals(204, s.send("${ApiV1.LIBRARIES}/${last.id}", "DELETE").statusCode())
            Thread.sleep(5)
            assertEquals(last.id, s.library("New", LibraryKind.MOVIES, mediaFolder("New.mkv" to 1)).id, "the ID is used again")
            assertEquals(emptyList(), device.libraries())

            // Only the administrator: not the owner's profile on a device.
            assertEquals(403, device.send(ProfilesApi.devicePermissions(device.id), "PUT", DevicePermissions(null, true).json()).statusCode())
            assertEquals(403, device.send(ProfilesApi.deviceName(device.id), "PUT", DeviceName("Mine").json()).statusCode())
            assertEquals(404, s.send(ProfilesApi.devicePermissions(device.id), "PUT", DevicePermissions(listOf(999)).json()).statusCode())
            assertEquals(404, s.send(ProfilesApi.devicePermissions(999), "PUT", DevicePermissions().json()).statusCode())
        }
    }

    @Test fun takingALibraryAwayClosesItsOpenStreamWithin15Seconds() {
        val media = mediaFolder("Big.Film.2020.mkv" to 64 * 1024 * 1024)
        TestServer(plugins = listOf(UsersPlugin(true, pinIterations = 1_000))).use { s ->
            s.setupOwner()
            s.library("Films", LibraryKind.MOVIES, media)
            val device = s.device(1)
            device.choose(1)
            val link = device.send(ApiV1.link(1), "POST").body().decode<StreamLink>().path
            for (request in listOf(device.request(ApiV1.stream(1)), HttpRequest.newBuilder(URI("${s.networkBase}$link")).build())) {
                s.permit(device, null)
                val response = device.client.send(request, HttpResponse.BodyHandlers.ofInputStream())
                assertEquals(200, response.statusCode())
                response.body().readNBytes(256 * 1024)
                val started = System.nanoTime()
                s.permit(device, emptyList())
                var read = 0L
                val buffer = ByteArray(64 * 1024)
                runCatching {
                    while (true) {
                        val n = response.body().read(buffer)
                        if (n < 0) break
                        read += n
                        check(System.nanoTime() - started < 15_000_000_000L) { "still streaming after 15 s" }
                    }
                }
                val millis = (System.nanoTime() - started) / 1_000_000
                Measurement.record("permissions.streamClosed", "$millis ms")
                assertTrue(read < 63L * 1024 * 1024, "the stream was cut, not finished (read $read bytes)")
                assertTrue(millis < 15_000, "closed within 15 s ($millis ms)")
                assertEquals(404, device.client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode())
            }
        }
    }

    @Test fun theDashboardRenamesADeviceAndSetsWhatItMayDo() {
        val data = Files.createTempDirectory("sf-data")
        val probe = Probe()
        lateinit var first: Device
        var films = 0L
        TestServer(data, listOf(UsersPlugin(true, pinIterations = 1_000), WebPlugin(), probe)).use { s ->
            s.setupOwner()
            films = s.library("Films", LibraryKind.MOVIES, mediaFolder("A.mkv" to 1)).id
            s.library("Series", LibraryKind.SHOWS, mediaFolder("Show/Show S01E01.mkv" to 1))
            val device = s.device(1, "Phone")
            first = device
            assertFalse(probe.remote(device.id), "off until the administrator allows it")
            val csrf = "abcdefghijklmnopqrstuvwx"
            val cookies = mapOf("Cookie" to "sf_session=${s.token}; sf_csrf=$csrf")
            fun post(vararg fields: Pair<String, String>): String {
                val body = (fields.toList() + ("csrf" to csrf)).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
                val request = HttpRequest.newBuilder(URI("${s.base}/plugins/users/device")).header("Cookie", cookies.getValue("Cookie"))
                    .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build()
                return s.http.send(request, HttpResponse.BodyHandlers.ofString()).headers().firstValue("Location").get()
            }
            assertEquals("/plugins/users?saved=device", post("id" to "${device.id}", "name" to "  Kitchen tablet ", "library" to "$films", "remote" to "on"))
            val page = s.send("/plugins/users", headers = cookies).body()
            assertContains(page, "value=\"Kitchen tablet\"")
            assertContains(page, "name=remote checked")
            assertContains(page, "name=library value=$films checked")
            assertContains(page, "Remote access isn’t available yet.")
            assertContains(s.send("/", headers = cookies).body(), "Kitchen tablet")
            assertEquals("Kitchen tablet", s.send(PairingApi.DEVICES).body().decode<DeviceList>().devices.single().name)
            device.choose(1)
            assertEquals("Kitchen tablet", device.send(ProfilesApi.BASE).body().decode<ProfileList>().device)
            assertEquals(listOf("Films"), device.libraries())
            assertTrue(probe.remote(device.id))

            // A refused name changes nothing; the API renames too.
            assertEquals("/plugins/users?error=auth.error.name", post("id" to "${device.id}", "name" to " ", "allLibraries" to "on"))
            assertEquals(listOf("Films"), device.libraries())
            assertTrue(probe.remote(device.id))
            assertEquals(400, s.send(ProfilesApi.deviceName(device.id), "PUT", DeviceName("x".repeat(65)).json()).statusCode())
            assertEquals(404, s.send(ProfilesApi.deviceName(999), "PUT", DeviceName("x").json()).statusCode())
            assertEquals(204, s.send(ProfilesApi.deviceName(device.id), "PUT", DeviceName("Hall TV").json()).statusCode())
            assertEquals("Hall TV", device.send(ProfilesApi.BASE).body().decode<ProfileList>().device)
            // Another device with a revoked one's ID inherits nothing.
            val other = s.device(1, "Other")
            s.permit(other, emptyList(), remote = true)
            runBlocking { s.server.auth.revokeDevice(other.id) }
            assertFalse(probe.remote(other.id))
            Thread.sleep(5)
            val next = s.device(1, "Next")
            assertEquals(other.id, next.id, "the ID is used again")
            next.choose(1)
            assertEquals(listOf("Films", "Series"), next.libraries())
            assertFalse(probe.remote(next.id))
        }
        val file = data.resolve("plugins/users/profiles.json")
        val saved = file.readText()

        // The flag off: no limit and no API, the new name stays, the file is left as it was.
        TestServer(data, listOf(UsersPlugin(false), probe)).use { s ->
            s.token = s.server.ownerSession()
            val device = Device(s, first.id, first.credential)
            assertEquals(listOf("Films", "Series"), device.libraries())
            assertFalse(probe.remote(device.id))
            assertEquals(404, s.send(ProfilesApi.deviceName(device.id), "PUT", DeviceName("x").json()).statusCode())
            assertEquals(404, s.send(ProfilesApi.devicePermissions(device.id), "PUT", DevicePermissions().json()).statusCode())
            assertEquals("Hall TV", s.send(PairingApi.DEVICES).body().decode<DeviceList>().devices.first { it.id == device.id }.name)
        }
        assertEquals(saved, file.readText())

        // And on again: the limit holds.
        TestServer(data, listOf(UsersPlugin(true, pinIterations = 1_000), probe)).use { s ->
            val device = Device(s, first.id, first.credential)
            device.choose(1)
            assertEquals(listOf("Films"), device.libraries())
            assertTrue(probe.remote(device.id))
        }
    }
}
