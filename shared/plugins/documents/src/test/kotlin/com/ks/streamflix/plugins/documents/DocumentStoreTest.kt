package com.ks.streamflix.plugins.documents

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The plugin's database: kept across restarts, and rebuilt rather than lost when it cannot be used. */
class DocumentStoreTest {
    private fun row(id: Long) = Document(id, 1, 10, 20, "a$id.txt", "TXT", DocumentIndex.VERSION, TextState.INDEXED, "head", 0)

    // issue: SF-076
    @Test fun rowsAndTextSurviveARestart() {
        val dir = Files.createTempDirectory("sf-store")
        DocumentStore(dir).use { store ->
            runBlocking { store.run { q -> q.transaction { q.upsert(row(1)); putText(1, "a1.txt", "marmalade for breakfast") } } }
        }
        DocumentStore(dir).use { store ->
            assertTrue(store.contentSearch)
            assertEquals(1, runBlocking { store.run { it.inLibrary(1).executeAsList() } }.size)
            assertEquals(listOf(1L), runBlocking { store.run { searchText("\"marmal\"*", listOf(1), 10) } }.map { it.itemId })
        }
    }

    // issue: SF-076
    @Test fun aDatabaseThatCannotBeOpenedIsReplacedByAnEmptyOneNotAnError() {
        val dir = Files.createTempDirectory("sf-store")
        DocumentStore(dir).close()
        Files.write(dir.resolve("documents.db"), ByteArray(4096) { 7 })
        DocumentStore(dir).use { store ->
            assertTrue(runBlocking { store.run { it.inLibrary(1).executeAsList() } }.isEmpty())
            runBlocking { store.run { q -> q.upsert(row(2)) } }
            assertEquals(1, runBlocking { store.run { it.forItem(2).executeAsOneOrNull() } }?.let { 1 })
        }
    }

    // issue: SF-076
    @Test fun withoutFullTextNothingIsKeptOrFound() {
        DocumentStore(Files.createTempDirectory("sf-store"), fts = false).use { store ->
            assertFalse(store.contentSearch)
            runBlocking { store.run { putText(1, "a.txt", "words") } }
            assertTrue(runBlocking { store.run { searchText("\"words\"", listOf(1), 10) } }.isEmpty())
        }
    }

    private inline fun <T> DocumentStore.use(block: (DocumentStore) -> T): T = try { block(this) } finally { close() }
}
