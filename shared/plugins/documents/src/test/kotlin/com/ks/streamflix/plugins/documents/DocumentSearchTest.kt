package com.ks.streamflix.plugins.documents

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Credentials
import com.ks.streamflix.api.DocumentSearch
import com.ks.streamflix.api.DocumentsApi
import com.ks.streamflix.api.ItemList
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.NewUser
import com.ks.streamflix.api.Session
import com.ks.streamflix.api.UserSettings
import com.ks.streamflix.api.UserUpdate
import com.ks.streamflix.api.UsersApi
import com.ks.streamflix.plugins.users.UsersPlugin
import com.ks.streamflix.server.TestServer
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString

/** Search by name and content against a real server and tiny documents the tests write. */
class DocumentSearchTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)

    private fun TestServer.search(q: String, library: Long? = null, limit: Int? = null): DocumentSearch {
        val extra = (library?.let { "&library=$it" } ?: "") + (limit?.let { "&limit=$it" } ?: "")
        val r = send("${DocumentsApi.SEARCH}?q=${URLEncoder.encode(q, Charsets.UTF_8)}$extra")
        assertEquals(200, r.statusCode(), "$q: ${r.body()}")
        return r.body().decode()
    }

    private fun DocumentSearch.names() = hits.map { "${it.item.title}.${it.item.container}" }

    private fun library(s: TestServer, name: String, folder: Path, plugin: DocumentsPlugin): Library = runBlocking {
        s.server.ensureLibrary(name, LibraryKind.DOCUMENTS, folder.toString()).also {
            s.server.libraries.scan(it.id)
            plugin.index.await()
        }
    }

    private val files = mapOf(
        "notes.txt" to TestDocuments.text("The quarterly budget review mentions zebra stripes and a long list of other things."),
        "readme.md" to TestDocuments.text("# Garden plan\n\nPlant **tomatoes** beside the basil.\n"),
        "table.csv" to TestDocuments.text("city,population\nPune,7400000\nKochi,2100000\n"),
        "Annual Report.docx" to TestDocuments.docx("Annual report", "Revenue grew because of pineapple exports."),
        "Sheet.xlsx" to TestDocuments.xlsx("Groceries", "Mangoes", "Lentils"),
        "scan.pdf" to TestDocuments.pdf(),
        "old.doc" to TestDocuments.oldDoc(),
        "hindi.txt" to TestDocuments.text("नमस्ते दुनिया, यह एक परीक्षण दस्तावेज़ है।"),
        // Broken and hostile files: listed, found by name, never in the way of the scan.
        "broken.docx" to byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3, 4),
        "bomb.docx" to TestDocuments.bombDocx(120),
        "entity.docx" to TestDocuments.xxeDocx(),
        "empty.txt" to ByteArray(0),
    )

    // issue: SF-076
    @Test fun findsDocumentsByNameAndByContentWithTheMatchedSnippet() {
        val plugin = DocumentsPlugin()
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            library(s, "Docs", TestDocuments.folder(Files.createTempDirectory("sf-docs"), files), plugin)

            val zebra = s.search("zebra")
            assertEquals(listOf("notes.txt"), zebra.names())
            val hit = zebra.hits.single()
            assertTrue(hit.matchedContent && !hit.matchedName)
            val snippet = assertNotNull(hit.snippet)
            val mark = hit.highlights.single()
            assertEquals("zebra", snippet.substring(mark.start, mark.end))

            // Markdown, CSV, Word, Excel and Hindi text are all read; the word is not found by its name.
            assertEquals(listOf("readme.md"), s.search("tomatoes").names())
            assertEquals(listOf("table.csv"), s.search("Kochi").names())
            assertEquals(listOf("Annual Report.docx"), s.search("pineapple").names())
            assertEquals(listOf("Sheet.xlsx"), s.search("lentils").names())
            assertEquals(listOf("hindi.txt"), s.search("दुनिया").names())

            // A beginning of a word finds it; all the words must be there, in any order.
            assertEquals(listOf("notes.txt"), s.search("budg").names())
            assertEquals(listOf("notes.txt"), s.search("stripes quarterly").names())
            assertTrue(s.search("zebra giraffe").hits.isEmpty())

            // By name, also in the middle of a word, and for files with no text we read.
            val byName = s.search("scan").hits.single()
            assertTrue(byName.matchedName && !byName.matchedContent && byName.snippet == null)
            assertEquals(listOf("Annual Report.docx"), s.search("nual").names())
            assertEquals(listOf("broken.docx"), s.search("broken").names())
            assertEquals(listOf("old.doc"), s.search("old").names())

            // A word in both: the name's hit says so.
            assertTrue(s.search("report").hits.single { it.item.title == "Annual Report" }.matchedName)

            // Anything a person types is only words: no search syntax reaches the index.
            listOf("\"", "*", "zebra OR", "NEAR(a b)", "col:umn", "a' OR '1'='1", "%", "_", "\\", "((", "-zebra").forEach { q ->
                s.search(q)
            }
            assertTrue(s.search("   ").hits.isEmpty())
            assertTrue(s.search("").hits.isEmpty())
            assertTrue(s.search("x".repeat(1500)).query.length <= DocumentsApi.MAX_QUERY)
            assertEquals(1, s.search("e", limit = 1).hits.size)
        }
    }

    // issue: SF-076
    @Test fun brokenAndHostileFilesStayListedAndNeverBreakTheScan() {
        val plugin = DocumentsPlugin()
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val library = library(s, "Docs", TestDocuments.folder(Files.createTempDirectory("sf-docs"), files), plugin)
            val items = s.send("${ApiV1.ITEMS}?library=${library.id}").body().decode<ItemList>().items
            assertEquals(files.size, items.size)
            // Every file got a row, and the files with text that could not be read were not given any.
            val rows = runBlocking { plugin.store.run { it.inLibrary(library.id).executeAsList() } }.associateBy { it.name }
            assertEquals(files.size, rows.size)
            assertEquals(TextState.INDEXED, rows.getValue("notes.txt").text_state)
            assertEquals(TextState.FAILED, rows.getValue("broken.docx").text_state)
            assertEquals(TextState.FAILED, rows.getValue("entity.docx").text_state)
            // The bomb is stopped by the engine's limits (or the size limit): either way no text is kept.
            assertTrue(rows.getValue("bomb.docx").text_state in setOf(TextState.FAILED, TextState.TOO_LARGE))
            assertEquals(TextState.NONE, rows.getValue("old.doc").text_state)
            assertEquals(TextState.NONE, rows.getValue("scan.pdf").text_state)
            // The server still answers and the good files are still found.
            assertEquals(listOf("notes.txt"), s.search("zebra").names())
        }
    }

    // issue: SF-076
    @Test fun aSlowReadIsGivenUpAndTheDocumentIsStillFoundByName() {
        val folder = Files.createTempDirectory("sf-docs")
        // About 4 MB of CSV cannot be read in a millisecond.
        TestDocuments.folder(folder, mapOf("big.csv" to TestDocuments.text("a,b,c\n" + "word1,word2,word3\n".repeat(220_000))))
        val plugin = DocumentsPlugin(readTimeoutMillis = 1)
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            library(s, "Docs", folder, plugin)
            assertEquals(listOf("big.csv"), s.search("big").names())
            assertTrue(s.search("word1").hits.isEmpty())
            assertTrue(plugin.timedOut >= 1)
        }
    }

    // issue: SF-076
    @Test fun aRescanReadsOnlyNewAndChangedFilesAndForgetsRemovedOnes() {
        val folder = TestDocuments.folder(Files.createTempDirectory("sf-docs"), files)
        val plugin = DocumentsPlugin()
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val library = library(s, "Docs", folder, plugin)
            val first = plugin.index.filesRead
            assertEquals(files.size, first)

            fun rescan() = runBlocking { s.server.libraries.scan(library.id); plugin.index.await() }
            rescan()
            assertEquals(first, plugin.index.filesRead, "nothing changed, nothing is read")

            // A changed file: its new words are found and the old ones are not.
            val notes = folder.resolve("notes.txt")
            Files.write(notes, TestDocuments.text("Now it is about giraffes only."))
            Files.setLastModifiedTime(notes, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5_000))
            Files.write(folder.resolve("new.txt"), TestDocuments.text("A brand new walrus."))
            rescan()
            assertEquals(first + 2, plugin.index.filesRead)
            assertEquals(listOf("notes.txt"), s.search("giraffes").names())
            assertTrue(s.search("zebra").hits.isEmpty())
            assertEquals(listOf("new.txt"), s.search("walrus").names())

            // A removed file leaves the index.
            Files.delete(folder.resolve("readme.md"))
            rescan()
            assertTrue(s.search("tomatoes").hits.isEmpty())
            assertTrue(s.search("readme").hits.isEmpty())
            assertEquals(first + 2, plugin.index.filesRead)
        }
    }

    // issue: SF-076
    @Test fun aNewerExtractionVersionReadsTheFilesAgainAndLosesNothing() {
        val folder = TestDocuments.folder(Files.createTempDirectory("sf-docs"), files)
        val plugin = DocumentsPlugin()
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val library = library(s, "Docs", folder, plugin)
            val first = plugin.index.filesRead
            // As if this index had been made by an older extraction.
            runBlocking { plugin.store.run { q -> q.inLibrary(library.id).executeAsList().forEach { q.upsert(it.copy(extract_version = 0)) } } }
            runBlocking { s.server.libraries.scan(library.id); plugin.index.await() }
            assertEquals(first * 2, plugin.index.filesRead)
            assertEquals(listOf("notes.txt"), s.search("zebra").names())
            assertEquals(files.size, s.send("${ApiV1.ITEMS}?library=${library.id}").body().decode<ItemList>().items.size)
        }
    }

    // issue: SF-076
    @Test fun withoutFullTextOnlyNamesAreSearchedAndTheScanStillWorks() {
        val plugin = DocumentsPlugin(fullText = false)
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            library(s, "Docs", TestDocuments.folder(Files.createTempDirectory("sf-docs"), files), plugin)
            val answer = s.search("notes")
            assertFalse(answer.contentSearch)
            assertEquals(listOf("notes.txt"), answer.names())
            assertTrue(s.search("zebra").hits.isEmpty())
        }
    }

    // issue: SF-076
    @Test fun aDocumentTheUserMayNotSeeIsNeverFoundAndItsLibraryIsNotFound() {
        val plugin = DocumentsPlugin()
        TestServer(plugins = listOf(plugin, UsersPlugin(profiles = false))).use { s ->
            s.setupOwner()
            val open = library(s, "Open", TestDocuments.folder(Files.createTempDirectory("sf-open"), mapOf("lunch.txt" to TestDocuments.text("Shared menu with dumplings."))), plugin)
            val secret = library(s, "Secret", TestDocuments.folder(Files.createTempDirectory("sf-secret"), mapOf("diary.txt" to TestDocuments.text("Private dumplings recipe."))), plugin)
            val owner = s.token

            fun userWith(name: String, libraries: List<Long>): String {
                s.token = owner
                val id = s.send(UsersApi.BASE, "POST", ApiV1.json.encodeToString(NewUser(name, "$name-pass-123", libraries))).body().decode<UserSettings>().id
                s.send(UsersApi.user(id), "PUT", ApiV1.json.encodeToString(UserUpdate(libraries, null, blockUnrated = false)))
                return s.send(ApiV1.LOGIN, "POST", ApiV1.json.encodeToString(Credentials(name, "$name-pass-123"))).body().decode<Session>().token
            }
            val limited = userWith("limited", listOf(open.id))
            val nobody = userWith("nobody", emptyList())

            s.token = owner
            assertEquals(listOf("diary.txt", "lunch.txt"), s.search("dumplings").names().sorted())

            s.token = limited
            // Not by content, not by name, with or without a library.
            assertEquals(listOf("lunch.txt"), s.search("dumplings").names())
            assertTrue(s.search("diary").hits.isEmpty())
            assertEquals(listOf("lunch.txt"), s.search("dumplings", library = open.id).names())
            assertEquals(404, s.send("${DocumentsApi.SEARCH}?q=dumplings&library=${secret.id}").statusCode())
            // The item itself and its thumbnail are as hidden.
            val hiddenId = runBlocking { s.server.libraries.items(secret.id).single().id }
            assertEquals(404, s.send("${ApiV1.ITEMS}/$hiddenId").statusCode())
            assertEquals(404, s.send("${ApiV1.ITEMS}/$hiddenId/image/poster").statusCode())

            s.token = nobody
            assertTrue(s.search("dumplings").hits.isEmpty())
            assertEquals(404, s.send("${DocumentsApi.SEARCH}?q=dumplings&library=${open.id}").statusCode())

            // Not signed in: nothing at all.
            s.token = null
            assertEquals(401, s.send("${DocumentsApi.SEARCH}?q=dumplings").statusCode())
            assertNull(s.token)
        }
    }
}
