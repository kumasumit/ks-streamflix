package com.ks.streamflix.server

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.LibraryList
import com.ks.streamflix.api.LibraryName
import com.ks.streamflix.api.NewLibrary
import com.ks.streamflix.api.cleanLibraryDisplayName
import com.ks.streamflix.server.data.Store
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The six library kinds and the owner's own library names (owner, 2026-12-14; specs/plan-homehub.md, "The six libraries"). */
class LibraryNamesTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)

    private fun TestServer.rename(id: Long, name: String?) =
        send(ApiV1.libraryName(id), "PUT", ApiV1.json.encodeToString(LibraryName(name)))

    // issue: SF-078
    @Test fun exactlySixKindsWithTheirDefaultNames() {
        assertEquals(
            listOf("movies", "shows", "photos", "songs", "musicVideos", "documents"),
            LibraryKind.entries.map { ApiV1.json.encodeToString(it).trim('"') },
        )
        assertEquals(
            listOf("Movies", "Series", "Photos", "Songs", "Music Videos", "Documents"),
            LibraryKind.entries.map { it.defaultName },
        )
        assertTrue(LibraryKind.SHOWS.isPlainName("TV Shows"), "what an older version called it is no name of the owner's own")
        assertTrue(!LibraryKind.MOVIES.isPlainName("Bollywood"))
    }

    // issue: SF-078
    @Test fun theApiRefusesAnUnknownKind() = TestServer().use { s ->
        s.setupOwner()
        val media = mediaFolder("a.mp4" to 10)
        for (kind in listOf("books", "tv", "SHOWS", "")) {
            val answer = s.send(ApiV1.LIBRARIES, "POST", """{"name":"X","kind":"$kind","folders":["$media"]}""")
            assertEquals(400, answer.statusCode(), "kind '$kind': ${answer.body()}")
        }
        assertEquals(emptyList(), runBlocking { s.server.libraries.libraries() }, "nothing was created")
    }

    // issue: SF-078
    @Test fun renameRoundTripAndBackToTheDefault() = TestServer().use { s ->
        s.setupOwner()
        val media = mediaFolder("Show/Season 1/Show S01E01.mkv" to 100)
        val library = runBlocking { s.server.ensureLibrary("Series", LibraryKind.SHOWS, media.toString()) }
        assertNull(library.displayName, "a new library has no name of the owner's own")

        val renamed = s.rename(library.id, "  TV Shows  ")
        assertEquals(200, renamed.statusCode(), renamed.body())
        assertEquals("TV Shows", renamed.body().decode<Library>().displayName)
        val listed = s.send(ApiV1.LIBRARIES).body().decode<LibraryList>().libraries.single()
        assertEquals("TV Shows", listed.displayName)
        assertEquals(LibraryKind.SHOWS, listed.kind, "the kind never changes")
        assertEquals(library.id, listed.id)
        assertEquals(listOf(media.toRealPath().toString()), listed.folders)

        assertEquals(200, s.rename(library.id, null).statusCode())
        assertNull(s.send(ApiV1.LIBRARIES).body().decode<LibraryList>().libraries.single().displayName, "null goes back to the default")
    }

    // issue: SF-078
    @Test fun theNameIsValidated() = TestServer().use { s ->
        s.setupOwner()
        val library = runBlocking { s.server.ensureLibrary("Movies", LibraryKind.MOVIES, mediaFolder("a.mp4" to 10).toString()) }
        for (bad in listOf("", "   ", "x".repeat(41), "Tab\there", "Line\nbreak", "Bell\u0007")) {
            assertEquals(400, s.rename(library.id, bad).statusCode(), "'${bad.replace("\n", "\\n")}' is refused")
        }
        assertEquals(200, s.rename(library.id, "x".repeat(40)).statusCode(), "40 characters are allowed")
        assertEquals(200, s.rename(library.id, "फ़िल्में").statusCode(), "any language")
        assertEquals(404, s.rename(9999, "Nope").statusCode())
        assertEquals("a b", cleanLibraryDisplayName(" a b "))
        assertNull(cleanLibraryDisplayName("a\u0000b"))
    }

    // issue: SF-089
    @Test fun aRenameWithoutDisplayNameIsRefusedAndKeepsTheName() = TestServer().use { s ->
        s.setupOwner()
        val library = runBlocking { s.server.ensureLibrary("Movies", LibraryKind.MOVIES, mediaFolder("a.mp4" to 10).toString()) }
        assertEquals(200, s.rename(library.id, "Bollywood").statusCode())
        for (body in listOf("""{"name":"X"}""", "{}", "[]", "", "not json", """{"displayName":5}""", """{"displayName":true}""", """{"displayName":{"a":1}}""")) {
            val answer = s.send(ApiV1.libraryName(library.id), "PUT", body)
            assertEquals(400, answer.statusCode(), "body '$body' answered ${answer.statusCode()}: ${answer.body()}")
            assertEquals("Bollywood", s.send(ApiV1.LIBRARIES).body().decode<LibraryList>().libraries.single().displayName, "'$body' left the name alone")
        }
        // Only an explicit null goes back to the default.
        val reset = s.send(ApiV1.libraryName(library.id), "PUT", """{"displayName":null}""")
        assertEquals(200, reset.statusCode(), reset.body())
        assertNull(reset.body().decode<Library>().displayName)
    }

    // issue: SF-090
    @Test fun librariesAreListedInTheFixedKindOrder() = TestServer().use { s ->
        s.setupOwner()
        // Added in the reverse order, with names that sort the other way alphabetically.
        val kinds = listOf(LibraryKind.DOCUMENTS, LibraryKind.PHOTOS, LibraryKind.MUSIC_VIDEOS, LibraryKind.SONGS, LibraryKind.SHOWS, LibraryKind.MOVIES)
        for (kind in kinds) runBlocking { s.server.ensureLibrary("${kind.defaultName}", kind, mediaFolder("a.mp4" to 1).toString()) }
        val all = "${ApiV1.LIBRARIES}?${ApiV1.WITH_PHOTOS}&${ApiV1.WITH_SONGS}&${ApiV1.WITH_MUSIC_VIDEOS}&${ApiV1.WITH_DOCUMENTS}"
        assertEquals(
            listOf("Movies", "Series", "Songs", "Music Videos", "Photos", "Documents"),
            s.send(all).body().decode<LibraryList>().libraries.map { it.name },
        )
        assertEquals(listOf("Movies", "Series"), s.send(ApiV1.LIBRARIES).body().decode<LibraryList>().libraries.map { it.name })
        assertEquals(listOf(0, 1, 2, 3, 4, 5), LibraryKind.entries.map { it.listOrder }.sorted())
    }

    // issue: SF-078
    @Test fun aLibraryCreatedByTheApiKeepsOnlyANameThatIsNotThePlainOne() = TestServer().use { s ->
        s.setupOwner()
        val a = s.send(ApiV1.LIBRARIES, "POST", ApiV1.json.encodeToString(NewLibrary("TV Shows", LibraryKind.SHOWS, listOf(mediaFolder("a.mp4" to 1).toString()))))
        assertNull(a.body().decode<Library>().displayName)
        val b = s.send(ApiV1.LIBRARIES, "POST", ApiV1.json.encodeToString(NewLibrary("Family Trips", LibraryKind.PHOTOS, listOf(mediaFolder("b.jpg" to 1).toString()))))
        assertEquals("Family Trips", b.body().decode<Library>().displayName)
    }

    // issue: SF-078
    @Test fun foldersAreAddedAndRemovedButTheLibraryStays() = TestServer().use { s ->
        s.setupOwner()
        val one = mediaFolder("Night Shift/Night Shift S01E01.mkv" to 100)
        val two = mediaFolder("Garden Tales/2x05 - Rain.mp4" to 100)
        val libraries = s.server.libraries
        val first = runBlocking { libraries.addFolder(LibraryKind.SHOWS, one.toString()) }
        assertEquals("Series", first.name, "a new library of the kind is named by the default")
        runBlocking { libraries.scan(first.id) }
        val both = runBlocking { libraries.addFolder(LibraryKind.SHOWS, two.toString()) }
        assertEquals(first.id, both.id, "the kind's folders share one library")
        assertEquals(2, both.folders.size)
        assertFailsWith<com.ks.streamflix.server.domain.DomainException> { runBlocking { libraries.addFolder(LibraryKind.SHOWS, two.toString()) } }

        val scan = runBlocking { libraries.removeFolder(first.id, two.toRealPath().toString()) }
        assertEquals(0, scan.added)
        runBlocking { libraries.removeFolder(first.id, one.toRealPath().toString()) }
        val emptied = runBlocking { libraries.library(first.id) }
        assertEquals(emptyList(), emptied.folders)
        assertEquals(0, emptied.itemCount, "its items are forgotten")
        assertEquals(listOf(first.id), runBlocking { libraries.libraries() }.map { it.id }, "the library itself stays")
        // A folder added again goes back to the same library.
        assertEquals(first.id, runBlocking { libraries.addFolder(LibraryKind.SHOWS, one.toString()) }.id)
    }

    // issue: SF-078
    @Test fun anOldDatabaseWithoutNamesIsMigratedAndLosesNothing() {
        val dir = Files.createTempDirectory("sf-migrate")
        val file = dir.resolve("streamflix.db")
        // The first released schema (version 1), kept by SQLDelight: libraries as an old server stored them.
        Files.copy(Path.of("src/main/sqldelight/databases/1.db"), file, StandardCopyOption.REPLACE_EXISTING)
        DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
            // SQLDelight's schema file carries no version number; the driver reads it from SQLite's user_version.
            c.createStatement().execute("PRAGMA user_version = 1")
            val insert = c.prepareStatement("INSERT INTO library(name, kind, created_at) VALUES (?, ?, 1)")
            listOf("TV Shows" to "SHOWS", "Movies" to "MOVIES", "Bollywood" to "MOVIES", "Music" to "SONGS", "Family Trips" to "PHOTOS", "Files" to "DOCUMENTS").forEach { (n, k) ->
                insert.setString(1, n); insert.setString(2, k); insert.executeUpdate()
            }
            c.createStatement().executeUpdate("INSERT INTO library_folder(library_id, path) VALUES (1, '/old/shows')")
        }
        Store.open(file).use { store ->
            val all = runBlocking { store.run { libraries() } }
            assertEquals(6, all.size, "no library is lost")
            assertEquals(
                mapOf("TV Shows" to null, "Movies" to null, "Bollywood" to "Bollywood", "Music" to null, "Family Trips" to "Family Trips", "Files" to null),
                all.associate { it.name to it.displayName },
                "plain names become the default, the owner's own names stay as display names",
            )
            assertEquals(listOf("/old/shows"), all.single { it.name == "TV Shows" }.folders)
            runBlocking { store.run { setDisplayName(all.first().id, "Renamed") } }
        }
        // Reopened (already current): nothing is migrated twice, the name stays.
        Store.open(file).use { store ->
            assertEquals(1, runBlocking { store.run { libraries() } }.count { it.displayName == "Renamed" })
        }
    }
}
