package com.ks.streamflix.plugins.songs

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/** The plugin's own database, `songs.db`: one thread owns the one connection, as in the core's store. */
internal class SongStore(dir: Path) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "streamflix-songs-db").apply { isDaemon = true } }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val driver: JdbcSqliteDriver

    init {
        Files.createDirectories(dir)
        driver = executor.submit<JdbcSqliteDriver> {
            JdbcSqliteDriver(
                "jdbc:sqlite:${dir.resolve("songs.db").toAbsolutePath()}",
                Properties().apply { put("foreign_keys", "true"); put("journal_mode", "WAL"); put("busy_timeout", "5000") },
                // Creates the schema in a new file and runs the migrations (N.sqm) on an older one.
                SongsDb.Schema,
            )
        }.get()
    }

    private val queries by lazy { SongsDb(driver).songsQueries }

    /** Runs [block] on the database thread. */
    suspend fun <T> run(block: SongsQueries.() -> T): T = withContext(dispatcher) { queries.block() }

    override fun close() {
        executor.submit { driver.close() }.get()
        dispatcher.close()
    }
}
