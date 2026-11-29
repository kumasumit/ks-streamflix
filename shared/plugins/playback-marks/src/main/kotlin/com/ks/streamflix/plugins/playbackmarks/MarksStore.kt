package com.ks.streamflix.plugins.playbackmarks

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/** The plugin's own database, `playback-marks.db`: one thread owns the one connection, as in the core's store. */
internal class MarksStore(dir: Path) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "streamflix-marks-db").apply { isDaemon = true } }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val driver: JdbcSqliteDriver

    init {
        Files.createDirectories(dir)
        driver = executor.submit<JdbcSqliteDriver> {
            JdbcSqliteDriver(
                "jdbc:sqlite:${dir.resolve("playback-marks.db").toAbsolutePath()}",
                Properties().apply { put("journal_mode", "WAL"); put("busy_timeout", "5000") },
                // Creates the schema in a new file and runs the migrations (N.sqm) on an older one.
                MarksDb.Schema,
            )
        }.get()
    }

    private val queries by lazy { MarksDb(driver).marksQueries }

    /** Runs [block] on the database thread. */
    suspend fun <T> run(block: MarksQueries.() -> T): T = withContext(dispatcher) { queries.block() }

    override fun close() {
        executor.submit { driver.close() }.get()
        dispatcher.close()
    }
}
