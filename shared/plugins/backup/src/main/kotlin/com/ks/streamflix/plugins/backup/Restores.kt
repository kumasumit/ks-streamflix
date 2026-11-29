package com.ks.streamflix.plugins.backup

import com.ks.streamflix.server.domain.ServerIdentity
import com.ks.streamflix.server.plugin.DataFolder
import com.ks.streamflix.server.plugin.StoredData
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.util.Base64
import java.util.UUID

/** What a checked backup holds, shown before the administrator confirms it. */
internal class Preview(
    val id: String,
    val created: Long,
    val appVersion: String,
    val platform: String,
    /** It carries the server's identity: restoring it moves that server here. */
    val serverId: String?,
    val libraries: List<String>,
    val users: Int,
    val items: Int,
)

/** What happened to a restore at this start. */
internal enum class Outcome {
    /** The restored data is in place; the replaced data goes once the server has started. */
    APPLIED,
    /** The server started cleanly with the restored data. */
    RESTORED,
    /** The last start did not finish: the data from before is back. */
    UNDONE,
    /** The files could not be put in place: the data from before is back. */
    FAILED,
}

/**
 * Restoring a backup (specs/backup-restore.md). [check] unpacks it beside the data, checks it and
 * brings its databases up to date; [confirm] marks it ready. The data is swapped at the next start,
 * before anything opens it ([apply]); what it replaces is kept until the server has started cleanly
 * ([startedCleanly]), and put back when it did not.
 *
 * `restore/journal.json` says how far this is, so an interruption anywhere is finished or undone.
 */
internal class Restores(private val folder: DataFolder, private val backups: Backups, private val clock: Clock) {
    private companion object {
        const val READY = "ready"
        const val APPLYING = "applying"
        const val APPLIED = "applied"
        const val DONE = "done"
        const val IDENTITY = "identity"
        const val INSTANCE = "instance"
    }

    /** One file or folder that changes places; [existed]: the data folder had it before. */
    @Serializable
    private data class Entry(val path: String, val existed: Boolean)

    @Serializable
    private data class Journal(val state: String, val identity: Boolean = false, val entries: List<Entry> = emptyList(), val keepReplaced: Boolean = false)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val dir = folder.dir.resolve("restore")
    private val journalFile = dir.resolve("journal.json")
    private val checked = dir.resolve("check")
    private val staged = dir.resolve("staged")
    private val replaced = dir.resolve("replaced")
    private val failed = dir.resolve("failed")

    @Volatile var preview: Preview? = null
        private set

    /** What happened at this start, for the dashboard. */
    @Volatile var outcome: Outcome? = null
        private set

    /** For tests: called after each file or folder has changed places. */
    internal var afterMove: (String) -> Unit = {}

    /** A restore confirmed here waits for the next start. */
    val pending: Boolean get() = journal()?.state == READY

    private fun journal(): Journal? =
        if (!present(journalFile)) null
        // Unreadable: nothing is guessed and nothing is touched.
        else json.decodeFromString<Journal>(Files.readString(journalFile))

    private fun record(journal: Journal) = writeAtOnce(journalFile, json.encodeToString(journal).toByteArray())

    // ---- Checking and confirming, while the server runs ---------------------------------------------

    /** Checks the backup in [file] and unpacks it, ready to be confirmed. Nothing of the data changes. */
    @Synchronized fun check(file: Path, passphrase: CharArray?): Preview {
        if (journal() != null) throw BackupException("backup.error.pending")
        cancel()
        privateDirectory(dir)
        privateDirectory(checked)
        try {
            val stored = folder.stored()
            val databases = stored.databases.associateBy { it.file }
            val variant = Archive.manifest(file).variant
            if (variant != variant(folder.dev)) throw BackupException("backup.error.variant")
            val (manifest, contents) = Archive.read(file, checked, databases.keys, stored.settings.map { it.file }.toSet(), passphrase)
            if (stored.databases.any { it.required && it.file !in contents.databases }) throw BackupException("backup.error.damaged")
            contents.databases.forEach { (path, copy) ->
                val database = databases.getValue(path)
                Sqlite.check(copy, database)
                Sqlite.migrate(copy, database)
            }
            contents.settings.forEach { (path, text) -> writeAtOnce(checked.resolve(path), text.toByteArray()) }
            val serverId = contents.identity?.let { identity ->
                val bytes = runCatching { Base64.getDecoder().decode(identity.keyStore) }.getOrNull()
                val id = bytes?.let { runCatching { ServerIdentity.idOf(it, identity.password) }.getOrNull() }
                if (id == null || id != manifest.serverId) throw BackupException("backup.error.damaged")
                val to = checked.resolve(IDENTITY)
                ServerIdentity.import(to, bytes, identity.password)
                // A move is a new copy of this identity, later than the one it came from and than any
                // other restore of the same file, so clients can tell them apart.
                writeAtOnce(to.resolve(INSTANCE), maxOf(manifest.instance + 1, clock.millis()).toString().toByteArray())
                id
            }
            val core = contents.databases.getValue(stored.databases.first { it.required }.file)
            return Preview(
                UUID.randomUUID().toString(), manifest.created, manifest.appVersion, manifest.platform, serverId,
                Sqlite.query(core, "SELECT name FROM library ORDER BY name COLLATE NOCASE"),
                Sqlite.query(core, "SELECT COUNT(*) FROM user").single().toInt(),
                Sqlite.query(core, "SELECT COUNT(*) FROM item").single().toInt(),
            ).also { preview = it }
        } catch (e: Throwable) {
            deleteTree(checked)
            throw e
        }
    }

    /**
     * The administrator's yes to the preview [id]. A backup with the identity also needs [retired]:
     * that the server it came from is shut down for good.
     */
    @Synchronized fun confirm(id: String, retired: Boolean) {
        val found = preview?.takeIf { it.id == id } ?: throw BackupException("backup.error.again")
        if (found.serverId != null && !retired) throw BackupException("backup.error.retire")
        if (journal() != null) throw BackupException("backup.error.pending")
        deleteTree(staged)
        move(checked, staged)
        record(Journal(READY, identity = found.serverId != null))
        preview = null
    }

    /** Drops a checked or confirmed restore that has not been applied. */
    @Synchronized fun cancel() {
        preview = null
        val state = journal()?.state
        if (state != null && state != READY) return
        Files.deleteIfExists(journalFile)
        deleteTree(checked)
        deleteTree(staged)
        // Only when nothing is left in it.
        runCatching { Files.delete(dir) }
    }

    // ---- Applying, at a start -----------------------------------------------------------------------

    /**
     * Called before anything opens the data folder: applies a confirmed restore, or puts the earlier
     * data back after a start that did not finish. [instance] is the running copy's number.
     */
    @Synchronized fun apply(instance: Long) {
        val journal = journal()
        when (journal?.state) {
            // Checked but never confirmed, or cut short before it was: it goes.
            null -> {
                deleteTree(checked)
                deleteTree(staged)
            }
            READY -> swap(journal, instance)
            APPLYING, APPLIED -> {
                undo(journal)
                outcome = Outcome.UNDONE
            }
            DONE -> finish(journal)
            else -> error("A restore journal of a newer version: nothing was changed")
        }
    }

    private fun swap(ready: Journal, instance: Long) {
        // Without its files there is nothing to apply: the data stays as it is.
        if (!Files.isDirectory(staged)) {
            cancel()
            outcome = Outcome.FAILED
            return
        }
        // The data as it is, before it is replaced. If that fails (damaged data may be why it is
        // restored), the replaced files themselves are kept for good instead.
        val backedUp = !backups.hasData() || runCatching { backups.create(Kind.RESTORE, instance) }
            .onFailure { System.err.println("Backup before the restore failed (${it.javaClass.simpleName}); the replaced data will be kept") }
            .isSuccess
        // Every one, there or not: what a failed start makes beside restored data (a database's log) goes too.
        val entries = paths(folder.stored()).map { Entry(it, present(folder.dir.resolve(it))) }
        deleteTree(replaced)
        val applying = ready.copy(state = APPLYING, entries = entries, keepReplaced = !backedUp)
        record(applying)
        try {
            entries.forEach { entry ->
                val live = folder.dir.resolve(entry.path)
                if (entry.existed) move(live, replaced.resolve(entry.path))
                val new = staged.resolve(entry.path)
                if (present(new)) move(new, live)
                afterMove(entry.path)
            }
            record(applying.copy(state = APPLIED))
            outcome = Outcome.APPLIED
        } catch (e: java.io.IOException) {
            System.err.println("The restore could not be applied (${e.javaClass.simpleName}); the earlier data is put back")
            undo(applying)
            outcome = Outcome.FAILED
        }
    }

    /** Every file or folder a restore replaces: what is backed up, and what must not outlive it. */
    private fun paths(stored: StoredData): List<String> {
        val databases = stored.databases.flatMap { db -> listOf("", "-wal", "-shm", "-journal").map { db.file + it } }
        // The identity changes places as a whole folder: the core lists it among what is replaced.
        return (databases + stored.settings.map { it.file } + stored.replaced).distinct()
    }

    /** Puts everything back. Safe to repeat after an interruption of its own. */
    private fun undo(journal: Journal) {
        journal.entries.asReversed().forEach { entry ->
            val live = folder.dir.resolve(entry.path)
            val old = replaced.resolve(entry.path)
            // Not moved yet: what is there is still the earlier data.
            if (!present(old) && entry.existed) return@forEach
            if (present(live)) {
                val aside = failed.resolve(entry.path)
                deleteTree(aside)
                move(live, aside)
            }
            if (present(old)) move(old, live)
        }
        deleteTree(failed)
        deleteTree(staged)
        Files.deleteIfExists(journalFile)
        deleteTree(dir)
    }

    /** The server listens with the restored data: what it replaced may go. */
    @Synchronized fun startedCleanly() {
        val journal = journal()?.takeIf { it.state == APPLIED } ?: return
        val done = journal.copy(state = DONE)
        record(done)
        finish(done)
        outcome = Outcome.RESTORED
    }

    private fun finish(done: Journal) {
        if (done.keepReplaced && present(replaced)) move(replaced, backups.dir.resolve("replaced-${clock.millis()}"))
        deleteTree(replaced)
        deleteTree(staged)
        Files.deleteIfExists(journalFile)
        deleteTree(dir)
    }
}
