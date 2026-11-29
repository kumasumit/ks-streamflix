package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.PhotoAlbumList
import com.ks.streamflix.api.PhotoDetails
import com.ks.streamflix.api.PhotoFolderList
import com.ks.streamflix.api.PhotoLocation
import com.ks.streamflix.api.PhotoPage
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class PhotoDashboardTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)
    private inline fun <reified T> TestServer.get(path: String): T = send(path).let { check(it.statusCode() == 200) { "$path: ${it.statusCode()} ${it.body()}" }; it.body().decode() }

    /** Gives the test the core's services, to pair devices without the PIN exchange. */
    private class Probe : ServerPlugin {
        override val id = "probe"
        lateinit var core: Core
        override fun install(context: PluginContext) { core = context.core }
    }

    private fun TestServer.scan(plugin: PhotosPlugin, name: String, vararg folders: Path): Library = runBlocking {
        val library = server.libraries.addLibrary(name, LibraryKind.PHOTOS, folders.map { it.toString() })
        server.libraries.scan(library.id)
        plugin.index.await()
        library
    }

    private fun folder(vararg files: Pair<String, ByteArray>): Path = Files.createTempDirectory("sf-dash").also { root ->
        files.forEach { (name, content) -> root.resolve(name).also { Files.createDirectories(it.parent); Files.write(it, content) } }
    }

    private fun photo(date: String, padding: Int) = TestPictures.jpeg(date = date) + ByteArray(padding)

    @Test fun equalFoldersOfTwoLibraryFoldersStayTwoAlbums() {
        val first = folder("2024/Trip/a.jpg" to photo("2024:01:01 10:00:00", 1), "Only/c.jpg" to photo("2023:01:01 10:00:00", 3))
        val second = folder("2024/Trip/b.jpg" to photo("2024:02:01 10:00:00", 2))
        val plugin = PhotosPlugin()
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val library = s.scan(plugin, "Photos", first, second)
            val folders = s.get<PhotoFolderList>(PhotosApi.FOLDERS).folders
            assertEquals(
                setOf("2024/Trip · ${first.toRealPath().fileName}", "2024/Trip · ${second.toRealPath().fileName}", "Only"),
                folders.map { it.name }.toSet(),
            )
            assertEquals(3, folders.map { it.folder }.toSet().size, "each folder is named apart")
            val titles = folders.associate { f ->
                val path = "${PhotosApi.FOLDER_PHOTOS}?library=${library.id}&folder=${URLEncoder.encode(f.folder, Charsets.UTF_8)}"
                f.name to s.get<PhotoPage>(path).photos.map { it.item.title }
            }
            assertEquals(listOf("a"), titles.getValue("2024/Trip · ${first.toRealPath().fileName}"))
            assertEquals(listOf("b"), titles.getValue("2024/Trip · ${second.toRealPath().fileName}"))
            for (bad in listOf("2024%2FTrip", "2024%2FTrip%2F%2F9", "2024%2FTrip%2F%2Fx")) {
                assertEquals(404, s.send("${PhotosApi.FOLDER_PHOTOS}?library=${library.id}&folder=$bad").statusCode(), bad)
            }
        }
    }

    @Test fun locationsAndOriginalsOnlyAsTheOwnerAllows() {
        val placed = TestPictures.withExif(TestPictures.tiffWithLocation())
        val plain = photo("2024:01:01 10:00:00", 5)
        // A PNG with the same location in its EXIF chunk.
        val block = TestPictures.tiffWithLocation()
        val png = TestPictures.png(4, 4)
        val other = png.copyOfRange(0, 33) + TestPictures.bytes(4, block.size) + "eXIf".toByteArray() + block + ByteArray(4) + png.copyOfRange(33, png.size)
        val root = folder("placed.jpg" to placed, "plain.jpg" to plain, "other.png" to other)
        val plugin = PhotosPlugin()
        val probe = Probe()
        TestServer(plugins = listOf(plugin, probe)).use { s ->
            s.setupOwner()
            s.scan(plugin, "Photos", root)
            val ids = s.get<PhotoPage>(PhotosApi.TIMELINE).photos.associate { it.item.title to it.item.id }
            val placedId = ids.getValue("placed")
            val plainId = ids.getValue("plain")
            val owner = runBlocking { probe.core.auth.users().single().id }
            val (device, credential) = runBlocking { probe.core.auth.addDevice(owner, "Phone") }
            val client = s.pinnedClient()
            fun network(path: String) = s.networkSend(client, path, credential)
            fun download(id: Long): HttpResponse<ByteArray> = client.send(
                HttpRequest.newBuilder(java.net.URI("${s.networkBase}${PhotosApi.original(id)}")).header("Authorization", "Bearer $credential").build(),
                HttpResponse.BodyHandlers.ofByteArray(),
            )

            // Off by default: nothing carries the location.
            val hidden = network(PhotosApi.item(placedId))
            assertEquals(200, hidden.statusCode(), hidden.body())
            assertFalse("latitude" in hidden.body() || "73.75" in hidden.body(), hidden.body())
            assertNull(hidden.body().decode<PhotoDetails>().location)
            assertFalse(hidden.body().decode<PhotoDetails>().canDownload)
            assertFalse("latitude" in network(PhotosApi.TIMELINE).body())
            val picture = client.send(
                HttpRequest.newBuilder(java.net.URI("${s.networkBase}${ApiV1.item(placedId)}/image/poster?width=320")).header("Authorization", "Bearer $credential").build(),
                HttpResponse.BodyHandlers.ofByteArray(),
            )
            assertEquals(200, picture.statusCode())
            assertFalse(String(picture.body(), Charsets.ISO_8859_1).contains("Exif"), "the picture sent has no EXIF")

            // Originals are refused by default, to the device and to this computer; the core's routes refuse them always.
            assertEquals(403, download(plainId).statusCode())
            assertEquals(403, s.send(PhotosApi.original(plainId)).statusCode())
            assertEquals(404, network("${ApiV1.item(plainId)}/stream").statusCode())

            // The dashboard: CSRF protected, administrator only.
            assertEquals(403, s.http.send(HttpRequest.newBuilder(java.net.URI("${s.base}/plugins/photos/download")).header("Authorization", "Bearer ${s.token}").header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("device=$device&allow=true")).build(), HttpResponse.BodyHandlers.ofString()).statusCode(), "no CSRF token")
            val page = s.send("/plugins/photos")
            assertEquals(200, page.statusCode(), page.body())
            assertTrue("Phone" in page.body() && "Show where photos were taken" in page.body())
            val csrf = Regex("name=csrf value=\"([^\"]+)\"").find(page.body())!!.groupValues[1]
            val cookie = page.headers().allValues("set-cookie").first { it.startsWith("sf_csrf") }.substringBefore(';')
            fun post(action: String, form: String) = s.http.send(
                HttpRequest.newBuilder(java.net.URI("${s.base}/plugins/photos/$action"))
                    .header("Authorization", "Bearer ${s.token}").header("Cookie", cookie)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("csrf=$csrf&$form")).build(),
                HttpResponse.BodyHandlers.ofString(),
            ).also { assertEquals(302, it.statusCode(), "$action ${it.body()}") }.headers().firstValue("location").get()

            post("download", "device=$device&allow=true")
            assertTrue(network(PhotosApi.item(plainId)).body().decode<PhotoDetails>().canDownload)
            val allowed = download(plainId)
            assertEquals(200, allowed.statusCode())
            assertContentEquals(plain, allowed.body())
            assertEquals(403, s.send(PhotosApi.original(plainId)).statusCode(), "only the allowed device")
            // While locations are hidden, a JPEG goes without its own, and the picture itself is untouched.
            val cleaned = download(placedId)
            assertEquals(200, cleaned.statusCode())
            assertEquals(placed.size, cleaned.body().size)
            assertFalse(OriginalLocation.saidBy(Files.write(Files.createTempFile("sf-clean", ".jpg"), cleaned.body())))
            assertContentEquals(picturePart(placed), picturePart(cleaned.body()))
            // Another format that holds one stays here, with the reason.
            val refused = download(ids.getValue("other"))
            assertEquals(403, refused.statusCode())
            assertTrue("photos.error.originalHasLocation" in String(refused.body()), String(refused.body()))

            post("location", "show=on")
            assertEquals(PhotoLocation(-15.5, 73.75), network(PhotosApi.item(placedId)).body().decode<PhotoDetails>().location)
            assertContentEquals(placed, download(placedId).body())
            post("location", "")
            assertNull(network(PhotosApi.item(placedId)).body().decode<PhotoDetails>().location)

            // Albums on the dashboard.
            val album = post("create", "name=Holiday").substringAfterLast('/').toLong()
            post("add", "album=$album&item=$placedId&item=$plainId")
            post("remove", "album=$album&item=$placedId")
            post("rename", "album=$album&name=Goa")
            assertEquals(listOf("Goa" to 1), s.get<PhotoAlbumList>(PhotosApi.ALBUMS).albums.map { it.name to it.count })
            assertTrue("Remove selected" in s.send("/plugins/photos/albums/$album").body())
            assertTrue("Add selected photos" in s.send("/plugins/photos/timeline?album=$album").body())
            val timeline = s.send("/plugins/photos/timeline").body()
            assertTrue("January 2024" in timeline, timeline)
            assertTrue("जनवरी 2024" in s.send("/plugins/photos/timeline", headers = mapOf("Accept-Language" to "hi")).body())
            assertTrue(post("rename", "album=$album&name=").endsWith("error=photos.error.albumName"))
            post("delete", "album=$album")
            assertEquals(emptyList(), s.get<PhotoAlbumList>(PhotosApi.ALBUMS).albums)

            // Revoked: refused, and a new device does not inherit the permission.
            runBlocking { probe.core.auth.revokeDevice(device) }
            assertEquals(401, download(plainId).statusCode())
            val (_, second) = runBlocking { probe.core.auth.addDevice(owner, "Another") }
            assertEquals(403, s.networkSend(client, PhotosApi.original(plainId), second).statusCode())
        }
    }

    @Test fun aRawFileShowsThePreviewInsideItUpright() {
        val root = folder("shot.dng" to TestPictures.raw(orientation = 6), "empty.nef" to ByteArray(500))
        val plugin = PhotosPlugin()
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            s.scan(plugin, "Photos", root)
            val shot = s.get<PhotoPage>(PhotosApi.TIMELINE).photos.single { it.item.title == "shot" }
            assertEquals("2024-05-06T07:08:09", shot.takenAt)
            assertEquals(40 to 80, shot.width to shot.height)
            val image = s.bytes("${ApiV1.item(shot.item.id)}/image/poster?width=160")
            assertEquals(200, image.statusCode())
            assertEquals(40 to 80, ImageIO.read(image.body().inputStream()).let { it.width to it.height })
            val empty = s.get<PhotoPage>(PhotosApi.TIMELINE).photos.single { it.item.title == "empty" }
            assertEquals(404, s.send("${ApiV1.item(empty.item.id)}/image/poster").statusCode())
        }
    }

    /** The compressed picture of a JPEG: from its first scan on. */
    private fun picturePart(jpeg: ByteArray): ByteArray {
        val scan = (0 until jpeg.size - 1).last { jpeg[it] == 0xFF.toByte() && jpeg[it + 1] == 0xDA.toByte() }
        return jpeg.copyOfRange(scan, jpeg.size)
    }

    @Test fun aLocationAnywhereInTheFileIsFound() {
        val root = Files.createTempDirectory("sf-gps")
        fun said(content: ByteArray) = OriginalLocation.saidBy(Files.write(root.resolve("a.jpg"), content))
        assertFalse(said(TestPictures.jpeg(date = "2024:01:01 10:00:00")))
        assertTrue(said(TestPictures.withExif(TestPictures.tiffWithLocation())))
        // A second picture inside the file, and XMP text.
        assertTrue(said(TestPictures.withExif(null) + TestPictures.withExif(TestPictures.tiffWithLocation())))
        assertTrue(said(TestPictures.withExif(null) + "<exif:GPSLatitude>".toByteArray()))
        assertTrue(OriginalLocation.saidBy(root.resolve("missing.jpg")), "unreadable counts as saying so")
    }

}
