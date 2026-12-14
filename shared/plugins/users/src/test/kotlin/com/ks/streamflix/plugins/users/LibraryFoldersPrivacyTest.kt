package com.ks.streamflix.plugins.users

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Credentials
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.LibraryList
import com.ks.streamflix.api.NewUser
import com.ks.streamflix.api.Session
import com.ks.streamflix.api.UserSettings
import com.ks.streamflix.api.UsersApi
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import com.ks.streamflix.api.PhotoFolderList
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.plugins.photos.PhotosPlugin
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** SF-088: the server's folder paths are the owner's information; a restricted viewer never gets them. */
class LibraryFoldersPrivacyTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)

    // issue: SF-088
    @Test fun onlyTheOwnerSeesTheFolderPaths() {
        val movies = mediaFolder("Film (2020)/Film (2020).mp4" to 10)
        val photos = mediaFolder("a.jpg" to 10)
        TestServer(plugins = listOf(UsersPlugin(profiles = false))).use { s ->
            s.setupOwner()
            val libraries = runBlocking {
                listOf(s.server.ensureLibrary("Movies", LibraryKind.MOVIES, movies.toString()), s.server.ensureLibrary("Photos", LibraryKind.PHOTOS, photos.toString()))
            }
            val ownerToken = s.token
            val everything = "${ApiV1.LIBRARIES}?${ApiV1.WITH_PHOTOS}"

            // The owner sees them, in the list and by ID.
            assertTrue(s.send(everything).body().decode<LibraryList>().libraries.all { it.folders.isNotEmpty() })
            assertTrue(s.send("${ApiV1.LIBRARIES}/${libraries[0].id}").body().decode<Library>().folders.isNotEmpty())

            val id = s.send(UsersApi.BASE, "POST", ApiV1.json.encodeToString(NewUser("Viewer", "viewer-pass-123", libraries.map { it.id }))).body().decode<UserSettings>().id
            assertTrue(id > 0)
            s.token = s.send(ApiV1.LOGIN, "POST", ApiV1.json.encodeToString(Credentials("Viewer", "viewer-pass-123"))).body().decode<Session>().token

            val list = s.send(everything)
            assertEquals(200, list.statusCode())
            val listed = list.body().decode<LibraryList>().libraries
            assertEquals(listOf("Movies", "Photos"), listed.map { it.name }, "the viewer still sees the libraries")
            assertEquals(listOf(emptyList(), emptyList()), listed.map { it.folders })
            val one = s.send("${ApiV1.LIBRARIES}/${libraries[0].id}")
            assertEquals(200, one.statusCode())
            assertEquals(emptyList(), one.body().decode<Library>().folders)
            for (body in listOf(list.body(), one.body())) {
                assertTrue(movies.toString() !in body && photos.toString() !in body && movies.toRealPath().toString() !in body, "no folder path in $body")
            }
            // The owner's routes stay the owner's.
            assertEquals(403, s.send("${ApiV1.LIBRARIES}/${libraries[0].id}/name", "PUT", """{"displayName":null}""").statusCode())
            s.token = ownerToken
            assertTrue(s.send("${ApiV1.LIBRARIES}/${libraries[0].id}").body().decode<Library>().folders.isNotEmpty())
        }
    }

    private fun photoFolder(root: String, vararg files: String): Path = Files.createTempDirectory(root).also { dir ->
        val jpeg = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()
        files.forEach { f -> dir.resolve(f).also { Files.createDirectories(it.parent); Files.write(it, jpeg) } }
    }

    // issue: SF-094
    @Test fun photoAlbumNamesShowOnlyTheOwnerAnyPartOfAServerPath() {
        val first = photoFolder("sf-private-alpha", "2024/Trip/a.jpg")
        val second = photoFolder("sf-private-beta", "2024/Trip/b.jpg")
        val plugin = PhotosPlugin()
        TestServer(plugins = listOf(UsersPlugin(profiles = false), plugin)).use { s ->
            s.setupOwner()
            val library = runBlocking {
                s.server.libraries.addLibrary("Photos", LibraryKind.PHOTOS, listOf(first.toString(), second.toString())).also { s.server.libraries.scan(it.id) }
            }
            val ownerToken = s.token

            // The owner tells the two "Trip" albums apart by the end of the server folder's path (the index is made after the scan).
            fun ownerFolders() = s.send(PhotosApi.FOLDERS).body().decode<PhotoFolderList>().folders
            val until = System.currentTimeMillis() + 20_000
            while (ownerFolders().size < 2 && System.currentTimeMillis() < until) Thread.sleep(100)
            val ownerNames = ownerFolders().map { it.name }.toSet()
            assertEquals(setOf("2024/Trip · ${first.toRealPath().fileName}", "2024/Trip · ${second.toRealPath().fileName}"), ownerNames)

            s.send(UsersApi.BASE, "POST", ApiV1.json.encodeToString(NewUser("Viewer", "viewer-pass-123", listOf(library.id)))).body().decode<UserSettings>()
            s.token = s.send(ApiV1.LOGIN, "POST", ApiV1.json.encodeToString(Credentials("Viewer", "viewer-pass-123"))).body().decode<Session>().token
            val viewer = s.send(PhotosApi.FOLDERS)
            assertEquals(200, viewer.statusCode())
            val folders = viewer.body().decode<PhotoFolderList>().folders
            assertEquals(setOf("Trip (1)", "Trip (2)"), folders.map { it.name }.toSet(), "the folder's own name and its number")
            val shown = folders.joinToString { it.name }
            for (word in listOf("sf-private", first.toRealPath().fileName.toString(), second.toRealPath().fileName.toString(), "2024")) {
                assertFalse(word in shown, "no part of a path in the names: $word")
            }
            s.token = ownerToken
        }
    }
}
