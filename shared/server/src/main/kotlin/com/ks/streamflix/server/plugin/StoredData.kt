package com.ks.streamflix.server.plugin

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlSchema
import com.ks.streamflix.server.data.StreamflixDb
import java.nio.file.Files
import java.nio.file.Path

/**
 * What the core or a plugin keeps in its part of the data folder, for backups and restores (phase 2,
 * train C; specs/backup-restore.md). Paths are relative to that part. Only what is listed is ever
 * copied. Nothing reads this unless a backup plugin does.
 */
class StoredData(
    val databases: List<StoredDatabase> = emptyList(),
    val settings: List<StoredSetting> = emptyList(),
    /**
     * Never copied: caches, and keys or references to the system's secure store. A restore sets them
     * aside, so nothing that belongs to the replaced data is used with the restored one.
     */
    val replaced: List<String> = emptyList(),
) {
    /** The same, inside [folder]. */
    fun under(folder: String) = StoredData(
        databases.map { StoredDatabase("$folder/${it.file}", it.schema, it.sessions, it.credentials, it.required) },
        settings.map { StoredSetting("$folder/${it.file}", it.read) },
        replaced.map { "$folder/$it" },
    )
}

/** One statement that empties a [table] (or a column of it) in a copy of a database. */
class CopyRule(val table: String, val sql: String)

/** A SQLite database. A backup holds a consistent copy of it. */
class StoredDatabase(
    val file: String,
    /** Brings an older copy up to this build's schema; a newer one is refused. */
    val schema: SqlSchema<QueryResult.Value<Unit>>,
    /** Applied to every copy: sign-ins, which are never worth keeping. */
    val sessions: List<CopyRule> = emptyList(),
    /** Applied to copies that are not encrypted: keys and credential hashes. */
    val credentials: List<CopyRule> = emptyList(),
    /** A backup without it is refused. */
    val required: Boolean = false,
)

/**
 * A small settings file (text). [read] gives what a backup keeps of it: with `true` everything,
 * secrets included (encrypted backups only), with `false` nothing secret; null leaves it out.
 */
class StoredSetting(val file: String, val read: (withSecrets: Boolean) -> ByteArray?)

/** The bytes of [file], or null when there is none. */
fun fileBytes(file: Path): ByteArray? = if (Files.isRegularFile(file)) Files.readAllBytes(file) else null

/** The data folder as a whole, as the server hands it to its plugins before opening anything in it. */
class DataFolder(
    val dir: Path,
    /** This build's version. */
    val version: String,
    /** A DEV build's data (specs/dev-variant.md). */
    val dev: Boolean,
    private val parts: () -> List<StoredData>,
) {
    /** Everything the core and the plugins keep, with paths relative to [dir]. */
    fun stored(): StoredData = parts().let { all ->
        StoredData(all.flatMap { it.databases }, all.flatMap { it.settings }, all.flatMap { it.replaced })
    }
}

/** What the core keeps. */
internal fun coreData(dir: Path) = StoredData(
    databases = listOf(
        StoredDatabase(
            "streamflix.db", StreamflixDb.Schema,
            sessions = listOf(CopyRule("session", "DELETE FROM session")),
            credentials = listOf(
                CopyRule("device", "DELETE FROM device"),
                CopyRule("user", "UPDATE user SET password_hash = ''"),
            ),
            required = true,
        ),
    ),
    settings = listOf(StoredSetting("server-name") { fileBytes(dir.resolve("server-name")) }),
    replaced = listOf("identity", "stream-key", "stream-key.sealed", "cache"),
)
