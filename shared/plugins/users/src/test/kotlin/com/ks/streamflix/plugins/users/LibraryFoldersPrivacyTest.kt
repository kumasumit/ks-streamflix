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
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
