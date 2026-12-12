package com.ks.streamflix.server

import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Credentials
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.ItemList
import com.ks.streamflix.api.LibraryList
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.NewLibrary
import com.ks.streamflix.api.ScanResult
import com.ks.streamflix.api.ServerInfo
import kotlinx.serialization.encodeToString
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ServerApiTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)

    @Test fun setupSignInLibraryScanAndStream() = TestServer().use { s ->
        assertTrue(s.send(ApiV1.INFO).body().decode<ServerInfo>().setupNeeded)
        assertEquals(401, s.send(ApiV1.LIBRARIES).statusCode(), "the API needs a session")

        s.setupOwner()
        assertEquals(409, s.send(ApiV1.SETUP, "POST", ApiV1.json.encodeToString(Credentials("x", "another-pass"))).statusCode())
        assertEquals(false, s.send(ApiV1.INFO).body().decode<ServerInfo>().setupNeeded)
        assertEquals(401, s.send(ApiV1.LOGIN, "POST", ApiV1.json.encodeToString(Credentials("owner", "wrong-pass"))).statusCode())
        assertEquals(200, s.send(ApiV1.LOGIN, "POST", ApiV1.json.encodeToString(Credentials("OWNER", "secret-pass"))).statusCode())

        val media = mediaFolder(
            "The Long Road (2019).mp4" to 200_000,
            "Quiet Hills (2008)/qh.mkv" to 1_000,
            "Quiet Hills (2008)/Sample/qh-sample.mkv" to 10,
            "notes.txt" to 10,
        )
        val created = s.send(ApiV1.LIBRARIES, "POST", ApiV1.json.encodeToString(NewLibrary("Films", LibraryKind.MOVIES, listOf(media.toString()))))
        assertEquals(201, created.statusCode(), created.body())
        val library = created.body().decode<Library>()
        assertEquals(400, s.send(ApiV1.LIBRARIES, "POST", ApiV1.json.encodeToString(NewLibrary("X", LibraryKind.MOVIES, listOf("/no/such/folder")))).statusCode())

        assertEquals(ScanResult(2, 0, 0), s.send(ApiV1.libraryScan(library.id), "POST").body().decode<ScanResult>())
        assertEquals(ScanResult(0, 0, 0), s.send(ApiV1.libraryScan(library.id), "POST").body().decode<ScanResult>(), "a rescan changes nothing")

        val items = s.send("${ApiV1.ITEMS}?library=${library.id}").body().decode<ItemList>().items
        assertEquals(listOf("Quiet Hills" to 2008, "The Long Road" to 2019), items.map { it.title to it.year })
        assertTrue(items.all { it.kind == ItemKind.MOVIE })
        val film = items.single { it.title == "The Long Road" }
        assertEquals("mp4", film.container)

        val original = Files.readAllBytes(media.resolve("The Long Road (2019).mp4"))
        val full = s.bytes(ApiV1.stream(film.id))
        assertEquals(200, full.statusCode())
        assertEquals("video/mp4", full.headers().firstValue("Content-Type").get())
        assertEquals("bytes", full.headers().firstValue("Accept-Ranges").get())
        assertContentEquals(original, full.body())

        val part = s.bytes(ApiV1.stream(film.id), mapOf("Range" to "bytes=100-199"))
        assertEquals(206, part.statusCode())
        assertEquals("bytes 100-199/200000", part.headers().firstValue("Content-Range").get())
        assertContentEquals(original.copyOfRange(100, 200), part.body())

        val tail = s.bytes(ApiV1.stream(film.id), mapOf("Range" to "bytes=-10"))
        assertContentEquals(original.copyOfRange(original.size - 10, original.size), tail.body())
        assertEquals(416, s.bytes(ApiV1.stream(film.id), mapOf("Range" to "bytes=300000-")).statusCode())

        // A stream link works without the header, for this item only, and not with a changed key.
        val link = s.send(ApiV1.link(film.id), "POST").body().decode<com.ks.streamflix.api.StreamLink>()
        val saved = s.token
        s.token = null
        assertEquals(401, s.bytes(ApiV1.stream(film.id)).statusCode())
        assertEquals(206, s.bytes(link.path, mapOf("Range" to "bytes=0-9")).statusCode())
        assertEquals(401, s.bytes(link.path.replace("/${film.id}/", "/${items.first().id}/")).statusCode())
        assertEquals(401, s.bytes(link.path.dropLast(2) + "xx").statusCode())
        s.token = saved

        // A removed file: the stream is refused and a rescan drops the item.
        Files.delete(media.resolve("The Long Road (2019).mp4"))
        assertEquals(404, s.bytes(ApiV1.stream(film.id)).statusCode())
        assertEquals(ScanResult(0, 0, 1), s.send(ApiV1.libraryScan(library.id), "POST").body().decode<ScanResult>())

        assertEquals(404, s.send(ApiV1.item(99_999)).statusCode())
        assertEquals(204, s.send(ApiV1.LOGOUT, "POST").statusCode())
        assertEquals(401, s.send(ApiV1.LIBRARIES).statusCode(), "the token no longer works")
    }

    @Test fun aFolderBelongsToOneLibrary() = TestServer().use { s ->
        s.setupOwner()
        val media = mediaFolder("Films/One (2020).mkv" to 100)
        fun add(name: String, folder: java.nio.file.Path) = runCatching {
            kotlinx.coroutines.runBlocking { s.server.libraries.addLibrary(name, LibraryKind.MOVIES, listOf(folder.toString())) }
        }
        assertTrue(add("Films", media.resolve("Films")).isSuccess)
        for ((name, folder) in listOf("Same" to media.resolve("Films"), "Around" to media)) {
            assertEquals("library.error.folderUsed", (add(name, folder).exceptionOrNull() as DomainException).code)
        }
        assertEquals(1, kotlinx.coroutines.runBlocking { s.server.libraries.libraries() }.size, "nothing half added")
    }

    @Test fun theOwnerCanRenameTheServer() = TestServer().use { s ->
        val computer = s.server.name
        val file = java.nio.file.Files.createTempDirectory("sf-name").resolve("server-name")
        val name = com.ks.streamflix.server.domain.ServerName(file, "Computer")
        name.set("  Living\u0007 Room Server  ")
        assertEquals("Living Room Server", name.current)
        assertEquals("Living Room Server", com.ks.streamflix.server.domain.ServerName(file, "Computer").current, "kept")
        name.set("x".repeat(200))
        assertEquals(60, name.current.length)
        name.set("   ")
        assertEquals("Computer", name.current)
        assertEquals(computer, s.send(ApiV1.INFO).body().decode<com.ks.streamflix.api.ServerInfo>().name)
    }

    @Test fun aPhotoLibraryListsPicturesOnlyForAppsThatAsk() = TestServer().use { s ->
        s.setupOwner()
        val media = mediaFolder("Trip/beach.jpg" to 100, "Trip/sample.png" to 100, "Trip/clip.mp4" to 100, "notes.txt" to 10)
        val library = s.server.run { kotlinx.coroutines.runBlocking { ensureLibrary("Photos", LibraryKind.PHOTOS, media.toString()) } }
        s.send(ApiV1.libraryScan(library.id), "POST")
        val items = s.send("${ApiV1.ITEMS}?library=${library.id}").body().decode<ItemList>().items
        assertEquals(listOf("beach" to ItemKind.PHOTO, "clip" to ItemKind.VIDEO, "sample" to ItemKind.PHOTO), items.map { it.title to it.kind })
        assertEquals(emptyList(), s.send(ApiV1.LIBRARIES).body().decode<LibraryList>().libraries, "an older app does not see it")
        assertEquals(listOf("Photos"), s.send("${ApiV1.LIBRARIES}?${ApiV1.WITH_PHOTOS}").body().decode<LibraryList>().libraries.map { it.name })
        // The file itself, with its location data, is never sent.
        assertEquals(404, s.send(ApiV1.stream(items.first().id)).statusCode())
        assertEquals(404, s.send(ApiV1.link(items.first().id), "POST").statusCode())
        // Nor is a video among them, with no plugin to leave that out of it.
        assertEquals(404, s.send(ApiV1.stream(items[1].id)).statusCode())
    }

    @Test fun musicVideosAndDocumentsLibrariesListOnlyForAppsThatAsk() = TestServer().use { s ->
        s.setupOwner()
        val mvDir = mediaFolder("Clip.mp4" to 100, "Track.mp3" to 50)
        val docsDir = mediaFolder("Guide.pdf" to 100, "Notes.txt" to 50, ".hidden" to 10)
        val mvLib = s.server.run { kotlinx.coroutines.runBlocking { ensureLibrary("Music Videos", LibraryKind.MUSIC_VIDEOS, mvDir.toString()) } }
        val docsLib = s.server.run { kotlinx.coroutines.runBlocking { ensureLibrary("Documents", LibraryKind.DOCUMENTS, docsDir.toString()) } }
        s.send(ApiV1.libraryScan(mvLib.id), "POST")
        s.send(ApiV1.libraryScan(docsLib.id), "POST")

        val mvItems = s.send("${ApiV1.ITEMS}?library=${mvLib.id}").body().decode<ItemList>().items
        assertEquals(listOf("Clip" to ItemKind.MUSIC_VIDEO), mvItems.map { it.title to it.kind })
        val docItems = s.send("${ApiV1.ITEMS}?library=${docsLib.id}").body().decode<ItemList>().items
        assertEquals(listOf("Guide" to ItemKind.DOCUMENT, "Notes" to ItemKind.DOCUMENT), docItems.map { it.title to it.kind })

        assertEquals(emptyList(), s.send(ApiV1.LIBRARIES).body().decode<LibraryList>().libraries, "older apps skip new library kinds")
        assertEquals(
            listOf("Music Videos"),
            s.send("${ApiV1.LIBRARIES}?${ApiV1.WITH_MUSIC_VIDEOS}").body().decode<LibraryList>().libraries.map { it.name },
        )
        assertEquals(
            listOf("Documents"),
            s.send("${ApiV1.LIBRARIES}?${ApiV1.WITH_DOCUMENTS}").body().decode<LibraryList>().libraries.map { it.name },
        )
        assertEquals(200, s.send(ApiV1.stream(docItems.first().id)).statusCode())
    }

    @Test fun seriesLibrary() = TestServer().use { s ->
        s.setupOwner()
        val media = mediaFolder(
            "Night Shift/Season 01/Night Shift S01E02 The Pilot.mkv" to 100,
            "Night Shift/Season 01/Night Shift S01E01.mkv" to 100,
            "Garden Tales/2x05 - Rain.mp4" to 100,
        )
        val library = s.server.run { kotlinx.coroutines.runBlocking { ensureLibrary("Series", LibraryKind.SHOWS, media.toString()) } }
        s.send(ApiV1.libraryScan(library.id), "POST")
        val items = s.send("${ApiV1.ITEMS}?library=${library.id}").body().decode<ItemList>().items
        assertEquals(
            listOf(Triple("Garden Tales", 2, 5), Triple("Night Shift", 1, 1), Triple("Night Shift", 1, 2)),
            items.map { Triple(it.series, it.season, it.episode) },
        )
    }

    @Test fun linksOutOfTheLibraryAreNotServed() = TestServer().use { s ->
        s.setupOwner()
        val outside = mediaFolder("secret.mkv" to 100)
        val media = mediaFolder("Film (2020).mkv" to 100)
        // Windows allows links only with extra rights; there the test has nothing to check.
        try {
            Files.createSymbolicLink(media.resolve("Linked (2021).mkv"), outside.resolve("secret.mkv"))
        } catch (e: Exception) {
            if (System.getProperty("os.name").startsWith("Windows")) return@use else throw e
        }
        val library = kotlinx.coroutines.runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()) }
        assertEquals(1, s.send(ApiV1.libraryScan(library.id), "POST").body().decode<ScanResult>().added, "links are not followed")
    }

    @Test fun repeatedWrongPasswordsAreLimited() = TestServer().use { s ->
        s.setupOwner()
        val wrong = ApiV1.json.encodeToString(Credentials("owner", "wrong-pass"))
        repeat(5) { assertEquals(401, s.send(ApiV1.LOGIN, "POST", wrong).statusCode()) }
        assertEquals(429, s.send(ApiV1.LOGIN, "POST", ApiV1.json.encodeToString(Credentials("owner", "secret-pass"))).statusCode())
    }

    @Test fun databaseSurvivesARestart() {
        val data = Files.createTempDirectory("sf-data")
        val media = mediaFolder("Film (2020).mkv" to 100)
        TestServer(data).use { s ->
            s.setupOwner()
            val library = kotlinx.coroutines.runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()) }
            s.send(ApiV1.libraryScan(library.id), "POST")
        }
        TestServer(data).use { s ->
            assertEquals(false, s.send(ApiV1.INFO).body().decode<ServerInfo>().setupNeeded)
            s.send(ApiV1.LOGIN, "POST", ApiV1.json.encodeToString(Credentials("owner", "secret-pass"))).also {
                s.token = it.body().decode<com.ks.streamflix.api.Session>().token
            }
            assertEquals(1, s.send(ApiV1.LIBRARIES).body().decode<com.ks.streamflix.api.LibraryList>().libraries.single().itemCount)
        }
    }
}
