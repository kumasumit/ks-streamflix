package com.ks.streamflix.plugins.documents

import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.server.TestServer
import com.ks.utility.file.FileResult
import com.ks.utility.file.FileType
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The index with a parser that stalls: the documents behind it are still indexed, and nothing is saved as failed (SF-102). */
class DocumentIndexStallTest {
    private fun stubbornThenFine(release: CountDownLatch) = Extraction(
        timeoutMillis = 300L,
        graceMillis = 100L,
        detect = { FileType.TXT },
        extract = { file, _, _ ->
            if (file.fileName.toString().startsWith("aaa-stall")) {
                while (true) try { release.await(); break } catch (_: InterruptedException) { }
            }
            FileResult.Success("text of ${file.fileName}")
        },
    )

    private fun states(plugin: DocumentsPlugin, libraryId: Long) =
        runBlocking { plugin.store.run { it.inLibrary(libraryId).executeAsList() } }.associate { it.name to it.text_state }

    // issue: SF-102
    @Test fun healthyFilesAfterAStalledOneAreIndexedAndTheStalledOneIsRetriedAtTheNextScan() {
        val release = CountDownLatch(1)
        val plugin = DocumentsPlugin().also { it.extraction = stubbornThenFine(release) }
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val folder = TestDocuments.folder(
                Files.createTempDirectory("sf-stall"),
                mapOf("aaa-stall.txt" to TestDocuments.text("x"), "zzz-fine.txt" to TestDocuments.text("y"), "zzz-more.txt" to TestDocuments.text("z")),
            )
            val library = runBlocking { s.server.ensureLibrary("Docs", LibraryKind.DOCUMENTS, folder.toString()) }
            runBlocking { s.server.libraries.scan(library.id); plugin.index.await() }
            val first = states(plugin, library.id)
            assertEquals(TextState.TIMED_OUT, first["aaa-stall.txt"], "a read given up for time is retried later, not failed")
            assertEquals(TextState.INDEXED, first["zzz-fine.txt"])
            assertEquals(TextState.INDEXED, first["zzz-more.txt"])
            // The parser is free again: the next scan reads the stalled file once more.
            release.countDown()
            val reads = plugin.index.filesRead
            plugin.index.request(library.id)
            runBlocking { plugin.index.await() }
            assertEquals(TextState.INDEXED, states(plugin, library.id)["aaa-stall.txt"])
            assertEquals(reads + 1, plugin.index.filesRead, "only the stalled file was read again")
        }
    }

    // issue: SF-102
    @Test fun rowsOfAnOlderExtractionAreReadAgain() {
        val plugin = DocumentsPlugin().also { it.extraction = Extraction(detect = { FileType.TXT }, extract = { f, _, _ -> FileResult.Success("t ${f.fileName}") }) }
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val folder = TestDocuments.folder(Files.createTempDirectory("sf-old"), mapOf("one.txt" to TestDocuments.text("x")))
            val library = runBlocking { s.server.ensureLibrary("Docs", LibraryKind.DOCUMENTS, folder.toString()) }
            runBlocking { s.server.libraries.scan(library.id); plugin.index.await() }
            val row = runBlocking { plugin.store.run { it.inLibrary(library.id).executeAsList() } }.single()
            assertEquals(DocumentIndex.VERSION, row.extract_version)
            assertTrue(DocumentIndex.VERSION >= 2, "the version was raised so rows saved as failed by an earlier build are read again")
            // A row an older build saved as failed (version 1) is read again at the next scan.
            runBlocking { plugin.store.run { q -> q.upsert(row.copy(extract_version = 1, text_state = TextState.FAILED)) } }
            plugin.index.request(library.id)
            runBlocking { plugin.index.await() }
            val after = runBlocking { plugin.store.run { it.inLibrary(library.id).executeAsList() } }.single()
            assertEquals(TextState.INDEXED, after.text_state)
            assertEquals(DocumentIndex.VERSION, after.extract_version)
        }
    }

    // issue: SF-102
    @Test fun stoppingTheIndexWhileAReadIsRunningSavesNothingForThatFile() {
        val release = CountDownLatch(1)
        val plugin = DocumentsPlugin().also { it.extraction = stubbornThenFine(release) }
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val folder = TestDocuments.folder(Files.createTempDirectory("sf-stop"), mapOf("aaa-stall.txt" to TestDocuments.text("x")))
            val library = runBlocking { s.server.ensureLibrary("Docs", LibraryKind.DOCUMENTS, folder.toString()) }
            runBlocking { s.server.libraries.scan(library.id) }
            Thread.sleep(100) // the read has begun and is stuck
            plugin.index.close()
            release.countDown()
            assertTrue(states(plugin, library.id).isEmpty(), "a read cut short by the stop is not saved as failed or timed out")
        }
    }
}
