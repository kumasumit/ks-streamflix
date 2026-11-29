package com.ks.streamflix.plugins.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ks.streamflix.server.plugin.CopyRule
import com.ks.streamflix.server.plugin.StoredDatabase
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties

/** What a backup does with SQLite files. */
internal object Sqlite {
    private fun <T> connect(file: Path, block: (Connection) -> T): T {
        val properties = Properties().apply { put("busy_timeout", "10000") }
        return DriverManager.getConnection(url(file), properties).use(block)
    }

    private fun url(file: Path) = "jdbc:sqlite:${file.toAbsolutePath()}"

    private fun Connection.run(sql: String) = createStatement().use { it.execute(sql) }

    private fun Connection.rows(sql: String, limit: Int = Int.MAX_VALUE): List<String> = createStatement().use { statement ->
        statement.executeQuery(sql).use { found ->
            buildList { while (size < limit && found.next()) add(found.getString(1).orEmpty()) }
        }
    }

    /** A consistent copy of the database in [from], which may be in use, as the new file [to]. */
    fun copy(from: Path, to: Path) = connect(from) { c ->
        c.prepareStatement("VACUUM INTO ?").use {
            it.setString(1, to.toAbsolutePath().toString())
            it.execute()
        }
        Unit
    }

    /** Applies [rules] to the copy in [file] and rewrites it, so nothing removed stays in its free pages. */
    fun strip(file: Path, rules: List<CopyRule>) {
        if (rules.isEmpty()) return
        connect(file) { c ->
            c.run("PRAGMA secure_delete = ON")
            val tables = c.rows("SELECT name FROM sqlite_master WHERE type = 'table'").toSet()
            rules.filter { it.table in tables }.forEach { c.run(it.sql) }
            c.run("VACUUM")
        }
    }

    fun version(file: Path): Long = connect(file) { it.rows("PRAGMA user_version").single().toLong() }

    /** Whether [file], from a backup, is a sound database of at most this build's schema. */
    fun check(file: Path, database: StoredDatabase) {
        val version = try {
            inspect(file)
            version(file)
        } catch (e: java.sql.SQLException) {
            throw BackupException("backup.error.damaged", e)
        }
        if (version > database.schema.version) throw BackupException("backup.error.newer")
        if (version < 1) throw BackupException("backup.error.damaged")
    }

    private fun inspect(file: Path) = connect(file) { c ->
        c.run("PRAGMA trusted_schema = OFF")
        if (c.rows("PRAGMA integrity_check", 2) != listOf("ok")) throw BackupException("backup.error.damaged")
        if (c.rows("PRAGMA foreign_key_check", 1).isNotEmpty()) throw BackupException("backup.error.damaged")
        // This app's databases hold tables and indexes only: nothing that runs by itself.
        if (c.rows("SELECT name FROM sqlite_master WHERE type IN ('trigger', 'view')", 1).isNotEmpty()) throw BackupException("backup.error.damaged")
    }

    /** Brings the copy in [file] up to this build's schema, and checks it again. */
    fun migrate(file: Path, database: StoredDatabase) {
        try {
            JdbcSqliteDriver(url(file), Properties(), database.schema).close()
        } catch (e: Exception) {
            throw BackupException("backup.error.damaged", e)
        }
        check(file, database)
    }

    /** The first column of every row of [sql]. */
    fun query(file: Path, sql: String): List<String> = connect(file) { it.rows(sql) }
}
