package com.ks.streamflix.plugins.documents

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/** One full-text match: the document's id and a piece of its text with the matches between [MARK_OPEN] and [MARK_CLOSE]. */
internal class TextMatch(val itemId: Long, val snippet: String)

/**
 * The plugin's own database, `documents.db`: one thread owns the one connection, as in the core's
 * store. The table `document` is plain SQL (SQLDelight, with its schema version and migrations);
 * the text is in an FTS5 table made here, because SQLDelight cannot describe one. Everything in it
 * is derived from the files, so a file that cannot be opened (damaged or not a database) is
 * replaced by a new one and filled again by the next scan: no library is ever lost, as libraries
 * are in the core's database, not here.
 *
 * With [fts] false, or when this SQLite has no FTS5, [contentSearch] is false and only names are searched.
 */
internal class DocumentStore(dir: Path, fts: Boolean = true) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "streamflix-documents-db").apply { isDaemon = true } }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val driver: JdbcSqliteDriver

    /** Whether the text of documents is kept and searched. */
    val contentSearch: Boolean

    init {
        Files.createDirectories(dir)
        val file = dir.resolve("documents.db")
        val opened = executor.submit<JdbcSqliteDriver> { open(file) }.get()
        driver = opened
        contentSearch = fts && executor.submit<Boolean> { createFts() }.get()
    }

    private fun open(file: Path): JdbcSqliteDriver {
        fun create() = JdbcSqliteDriver(
            "jdbc:sqlite:${file.toAbsolutePath()}",
            Properties().apply { put("foreign_keys", "true"); put("journal_mode", "WAL"); put("busy_timeout", "5000") },
            // Creates the schema in a new file and runs the migrations (N.sqm) on an older one.
            DocumentsDb.Schema,
        )
        return try {
            create().also { it.execute(null, "SELECT count(*) FROM document", 0) }
        } catch (e: Exception) {
            // Derived data: start again from the files rather than stop the server.
            listOf("", "-wal", "-shm").forEach { Files.deleteIfExists(file.resolveSibling(file.fileName.toString() + it)) }
            create()
        }
    }

    private fun createFts(): Boolean = runCatching {
        driver.execute(
            null,
            "CREATE VIRTUAL TABLE IF NOT EXISTS document_fts USING fts5(name, body, tokenize = 'unicode61 remove_diacritics 2')",
            0,
        )
        true
    }.getOrDefault(false)

    private val queries by lazy { DocumentsDb(driver).documentsQueries }

    /** Runs [block] on the database thread. */
    suspend fun <T> run(block: DocumentStore.(DocumentsQueries) -> T): T = withContext(dispatcher) { block(queries) }

    /** Keeps [body] (and [name]) as the searchable text of [itemId]; call on the database thread. */
    fun putText(itemId: Long, name: String, body: String) {
        if (!contentSearch) return
        driver.execute(null, "DELETE FROM document_fts WHERE rowid = ?", 1) { bindLong(0, itemId) }
        driver.execute(null, "INSERT INTO document_fts(rowid, name, body) VALUES (?, ?, ?)", 3) {
            bindLong(0, itemId)
            bindString(1, name)
            bindString(2, body)
        }
    }

    fun deleteText(itemId: Long) {
        if (!contentSearch) return
        driver.execute(null, "DELETE FROM document_fts WHERE rowid = ?", 1) { bindLong(0, itemId) }
    }

    /**
     * The documents of [libraryIds] whose name or text match [match] (an FTS5 query), best first.
     * A document whose text did not match has no mark in its snippet.
     */
    fun searchText(match: String, libraryIds: List<Long>, limit: Int): List<TextMatch> {
        if (!contentSearch || libraryIds.isEmpty()) return emptyList()
        val sql = "SELECT d.item_id, snippet(document_fts, 1, char(1), char(2), '…', 14) FROM document_fts " +
            "JOIN document d ON d.item_id = document_fts.rowid " +
            "WHERE document_fts MATCH ? AND d.library_id IN (${libraryIds.joinToString(",") { "?" }}) " +
            "ORDER BY bm25(document_fts, 10.0, 1.0), d.name COLLATE NOCASE LIMIT ?"
        return driver.executeQuery(
            null, sql,
            { cursor ->
                val found = ArrayList<TextMatch>()
                while (cursor.next().value) found += TextMatch(cursor.getLong(0)!!, cursor.getString(1).orEmpty())
                QueryResult.Value(found)
            },
            libraryIds.size + 2,
        ) {
            bindString(0, match)
            libraryIds.forEachIndexed { i, id -> bindLong(1 + i, id) }
            bindLong(1 + libraryIds.size, limit.toLong())
        }.value
    }

    override fun close() {
        executor.submit { driver.close() }.get()
        dispatcher.close()
    }

    companion object {
        /** SQLite's `snippet()` puts these around the matched words; neither occurs in text we keep. */
        const val MARK_OPEN = '\u0001'
        const val MARK_CLOSE = '\u0002'
    }
}
