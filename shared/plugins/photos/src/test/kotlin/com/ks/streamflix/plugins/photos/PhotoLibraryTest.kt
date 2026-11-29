package com.ks.streamflix.plugins.photos

import com.ks.streamflix.api.AlbumName
import com.ks.streamflix.api.AlbumPhotos
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Credentials
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.NewUser
import com.ks.streamflix.api.PhotoAlbum
import com.ks.streamflix.api.PhotoAlbumList
import com.ks.streamflix.api.PhotoEntry
import com.ks.streamflix.api.PhotoFolderList
import com.ks.streamflix.api.PhotoMonth
import com.ks.streamflix.api.PhotoMonths
import com.ks.streamflix.api.PhotoPage
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.api.Session
import com.ks.streamflix.api.UsersApi
import com.ks.streamflix.plugins.users.UsersPlugin
import com.ks.streamflix.server.TestServer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString

class PhotoLibraryTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)
    private inline fun <reified T> T.json(): String = ApiV1.json.encodeToString(this)
    private inline fun <reified T> TestServer.get(path: String): T = send(path).let { check(it.statusCode() == 200) { "$path: ${it.statusCode()} ${it.body()}" }; it.body().decode() }

    /** A JPEG taken at [date] (`2024:03:15 14:22:01`); [padding] makes each file's content its own. */
    private fun photo(root: Path, name: String, date: String, padding: Int) {
        val file = root.resolve(name)
        Files.createDirectories(file.parent)
        Files.write(file, TestPictures.jpeg(date = date) + ByteArray(padding))
    }

    private fun TestServer.scan(plugin: PhotosPlugin, library: Library) = runBlocking {
        server.libraries.scan(library.id)
        plugin.index.await()
    }

    private fun TestServer.library(name: String, folder: Path) = runBlocking { server.ensureLibrary(name, LibraryKind.PHOTOS, folder.toString()) }

    private fun PhotoPage.titles() = photos.map { it.item.title }

    @Test fun timelineMonthsFoldersAndPaging() {
        val root = Files.createTempDirectory("sf-timeline")
        photo(root, "old.jpg", "2023:12:31 23:59:59", 1)
        photo(root, "Trips/Goa/a.jpg", "2024:03:15 14:22:01", 2)
        photo(root, "Trips/Goa/b.jpg", "2024:03:15 14:22:01", 3)
        photo(root, "Trips/c.jpg", "2024:04:01 08:00:00", 4)
        // No date inside: the file's modified time.
        val plain = Files.write(root.resolve("plain.png"), TestPictures.png(30, 10))
        Files.setLastModifiedTime(plain, FileTime.from(LocalDateTime.of(2022, 5, 6, 7, 8, 9).atZone(ZoneId.systemDefault()).toInstant()))
        val plugin = PhotosPlugin()
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val library = s.library("Photos", root)
            s.scan(plugin, library)

            val all = s.get<PhotoPage>(PhotosApi.TIMELINE)
            // Newest first; of two taken in the same second, the later item first.
            assertEquals(all.photos.sortedWith(compareByDescending<PhotoEntry> { it.takenAt }.thenByDescending { it.item.id }), all.photos)
            assertEquals(listOf("c", "a", "b", "old", "plain"), all.titles().let { listOf(it[0]) + it.subList(1, 3).sorted() + it.drop(3) })
            assertNull(all.nextCursor)
            assertEquals("2022-05-06T07:08:09", all.photos.last().takenAt)
            assertEquals(30 to 10, all.photos.last().let { it.width to it.height })
            assertEquals(40 to 20, all.photos.first().let { it.width to it.height })

            // Page by page: the same photos in the same order, two with one date included.
            val paged = mutableListOf<String>()
            var cursor: String? = null
            var pages = 0
            do {
                val page = s.get<PhotoPage>("${PhotosApi.TIMELINE}?limit=2" + (cursor?.let { "&cursor=$it" } ?: ""))
                paged += page.titles()
                cursor = page.nextCursor
                pages++
            } while (cursor != null)
            assertEquals(all.titles(), paged)
            assertEquals(3, pages)
            assertEquals(400, s.send("${PhotosApi.TIMELINE}?limit=0").statusCode())
            assertEquals(400, s.send("${PhotosApi.TIMELINE}?cursor=nonsense").statusCode())

            assertEquals(
                listOf(PhotoMonth("2024-04", 1), PhotoMonth("2024-03", 2), PhotoMonth("2023-12", 1), PhotoMonth("2022-05", 1)),
                s.get<PhotoMonths>(PhotosApi.MONTHS).months,
            )

            val folders = s.get<PhotoFolderList>(PhotosApi.FOLDERS).folders
            assertEquals(listOf("" to "Photos", "Trips" to "Trips", "Trips/Goa" to "Goa"), folders.map { it.folder to it.name })
            assertEquals(listOf(2, 1, 2), folders.map { it.count })
            val goa = s.get<PhotoPage>("${PhotosApi.FOLDER_PHOTOS}?library=${library.id}&folder=Trips%2FGoa&limit=1")
            assertEquals(1, goa.photos.size)
            assertEquals(1, s.get<PhotoPage>("${PhotosApi.FOLDER_PHOTOS}?library=${library.id}&folder=Trips%2FGoa&cursor=${goa.nextCursor}").photos.size)
            assertEquals(404, s.send("${PhotosApi.FOLDER_PHOTOS}?library=${library.id}&folder=..").statusCode())

            // Only new and changed files are read again; removed ones leave the timeline.
            assertEquals(5, plugin.index.filesRead)
            s.scan(plugin, library)
            assertEquals(5, plugin.index.filesRead)
            photo(root, "new.jpg", "2025:01:01 00:00:00", 9)
            Files.delete(root.resolve("old.jpg"))
            s.scan(plugin, library)
            assertEquals(6, plugin.index.filesRead)
            assertEquals("new", s.get<PhotoPage>(PhotosApi.TIMELINE).titles().first())
            assertEquals(5, s.get<PhotoPage>(PhotosApi.TIMELINE).photos.size)
        }
    }

    @Test fun albumsKeepMovedPhotosAndOutlastARestart() {
        val root = Files.createTempDirectory("sf-albums")
        photo(root, "a.jpg", "2024:01:01 10:00:00", 1)
        photo(root, "b.jpg", "2024:02:01 10:00:00", 2)
        val data = Files.createTempDirectory("sf-albums-data")
        var plugin = PhotosPlugin()
        var albumId = 0L
        var kept = 0L
        TestServer(data, listOf(plugin)).use { s ->
            s.setupOwner()
            val library = s.library("Photos", root)
            s.scan(plugin, library)
            val ids = s.get<PhotoPage>(PhotosApi.TIMELINE).photos.associate { it.item.title to it.item.id }
            kept = ids.getValue("a")

            assertEquals(400, s.send(PhotosApi.ALBUMS, "POST", AlbumName("  ").json()).statusCode())
            val made = s.send(PhotosApi.ALBUMS, "POST", AlbumName("Best").json())
            assertEquals(201, made.statusCode(), made.body())
            albumId = made.body().decode<PhotoAlbum>().id
            assertEquals(404, s.send(PhotosApi.albumPhotos(albumId), "POST", AlbumPhotos(listOf(kept, 9999)).json()).statusCode())
            assertEquals(0, s.get<PhotoAlbumList>(PhotosApi.ALBUMS).albums.single().count, "nothing added when one is wrong")
            val added = s.send(PhotosApi.albumPhotos(albumId), "POST", AlbumPhotos(ids.values.toList() + kept).json())
            assertEquals(PhotoAlbum(albumId, "Best", 2, ids.getValue("b")), added.body().decode<PhotoAlbum>())
            assertEquals("Favourites", s.send(PhotosApi.album(albumId), "PUT", AlbumName("Favourites").json()).body().decode<PhotoAlbum>().name)
            assertEquals(204, s.send(PhotosApi.albumPhoto(albumId, ids.getValue("b")), "DELETE").statusCode())

            // Moved and renamed: the same item, still in the album, now in its new folder.
            Files.createDirectories(root.resolve("Sorted"))
            Files.move(root.resolve("a.jpg"), root.resolve("Sorted/renamed.jpg"))
            s.scan(plugin, library)
            val inAlbum = s.get<PhotoPage>(PhotosApi.albumPhotos(albumId)).photos.single()
            assertEquals(kept to "renamed", inAlbum.item.id to inAlbum.item.title)
            assertEquals(listOf("", "Sorted"), s.get<PhotoFolderList>(PhotosApi.FOLDERS).folders.map { it.folder })
        }
        plugin = PhotosPlugin()
        TestServer(data, listOf(plugin)).use { s ->
            s.token = s.send(ApiV1.LOGIN, "POST", Credentials("owner", "secret-pass").json()).body().decode<Session>().token
            assertEquals(listOf(PhotoAlbum(albumId, "Favourites", 1, kept)), s.get<PhotoAlbumList>(PhotosApi.ALBUMS).albums)

            // A missing drive leaves its photos out and keeps the album; they come back with it.
            val away = root.resolveSibling("${root.fileName}-away")
            Files.move(root, away)
            val library = s.library("Photos", away)
            s.scan(plugin, library)
            assertEquals(emptyList(), s.get<PhotoPage>(PhotosApi.TIMELINE).photos)
            assertEquals(0, s.get<PhotoAlbumList>(PhotosApi.ALBUMS).albums.single().count)
            Files.move(away, root)
            s.scan(plugin, library)
            assertEquals(1, s.get<PhotoAlbumList>(PhotosApi.ALBUMS).albums.single().count)

            // A deleted photo leaves the album.
            Files.delete(root.resolve("Sorted/renamed.jpg"))
            s.scan(plugin, library)
            assertEquals(0, s.get<PhotoAlbumList>(PhotosApi.ALBUMS).albums.single().count)
            assertEquals(204, s.send(PhotosApi.album(albumId), "DELETE").statusCode())
            assertEquals(404, s.send(PhotosApi.albumPhotos(albumId)).statusCode())
        }
    }

    @Test fun aUserSeesOnlyTheirLibrariesAndChangesNothing() {
        val family = Files.createTempDirectory("sf-family").also { photo(it, "Park/kid.jpg", "2024:01:01 10:00:00", 1) }
        val private = Files.createTempDirectory("sf-private").also { photo(it, "Bank/secret.jpg", "2024:02:01 10:00:00", 2) }
        val plugin = PhotosPlugin()
        TestServer(plugins = listOf(plugin, UsersPlugin())).use { s ->
            s.setupOwner()
            val shared = s.library("Family", family)
            val hidden = s.library("Private", private)
            s.scan(plugin, shared)
            s.scan(plugin, hidden)
            val ids = s.get<PhotoPage>(PhotosApi.TIMELINE).photos.associate { it.item.title to it.item.id }
            fun album(name: String, vararg photos: Long) = s.send(PhotosApi.ALBUMS, "POST", AlbumName(name).json()).body().decode<PhotoAlbum>().id
                .also { s.send(PhotosApi.albumPhotos(it), "POST", AlbumPhotos(photos.toList()).json()) }
            val mixed = album("Mixed", ids.getValue("kid"), ids.getValue("secret"))
            val secrets = album("Secrets", ids.getValue("secret"))
            fun userWith(name: String, libraries: List<Long>): String {
                s.send(UsersApi.BASE, "POST", NewUser(name, "$name-pass-123", libraries).json())
                return s.send(ApiV1.LOGIN, "POST", Credentials(name, "$name-pass-123").json()).body().decode<Session>().token
            }
            val kid = userWith("kid", listOf(shared.id))
            val nobody = userWith("nobody", emptyList())

            s.token = kid
            assertEquals(listOf("kid"), s.get<PhotoPage>("${PhotosApi.TIMELINE}?limit=1").titles())
            assertNull(s.get<PhotoPage>("${PhotosApi.TIMELINE}?limit=1").nextCursor)
            assertEquals(listOf(PhotoMonth("2024-01", 1)), s.get<PhotoMonths>(PhotosApi.MONTHS).months)
            assertEquals(listOf("Park"), s.get<PhotoFolderList>(PhotosApi.FOLDERS).folders.map { it.folder })
            assertEquals(listOf(PhotoAlbum(mixed, "Mixed", 1, ids.getValue("kid"))), s.get<PhotoAlbumList>(PhotosApi.ALBUMS).albums)
            assertEquals(listOf("kid"), s.get<PhotoPage>(PhotosApi.albumPhotos(mixed)).titles())
            for (path in listOf(
                PhotosApi.albumPhotos(secrets), "${PhotosApi.TIMELINE}?library=${hidden.id}", "${PhotosApi.MONTHS}?library=${hidden.id}",
                "${PhotosApi.FOLDERS}?library=${hidden.id}", "${PhotosApi.FOLDER_PHOTOS}?library=${hidden.id}&folder=Bank",
            )) assertEquals(404, s.send(path).statusCode(), path)
            assertEquals(403, s.send(PhotosApi.ALBUMS, "POST", AlbumName("Mine").json()).statusCode())
            assertEquals(403, s.send(PhotosApi.album(mixed), "PUT", AlbumName("Mine").json()).statusCode())
            assertEquals(403, s.send(PhotosApi.album(mixed), "DELETE").statusCode())
            assertEquals(403, s.send(PhotosApi.albumPhotos(mixed), "POST", AlbumPhotos(listOf(ids.getValue("kid"))).json()).statusCode())
            assertEquals(403, s.send(PhotosApi.albumPhoto(mixed, ids.getValue("kid")), "DELETE").statusCode())

            s.token = nobody
            assertEquals(emptyList(), s.get<PhotoPage>(PhotosApi.TIMELINE).photos)
            assertEquals(emptyList(), s.get<PhotoMonths>(PhotosApi.MONTHS).months)
            assertEquals(emptyList(), s.get<PhotoFolderList>(PhotosApi.FOLDERS).folders)
            assertEquals(emptyList(), s.get<PhotoAlbumList>(PhotosApi.ALBUMS).albums)
            assertEquals(404, s.send(PhotosApi.albumPhotos(mixed)).statusCode())

            s.token = null
            assertEquals(401, s.send(PhotosApi.TIMELINE).statusCode())
        }
    }
}
