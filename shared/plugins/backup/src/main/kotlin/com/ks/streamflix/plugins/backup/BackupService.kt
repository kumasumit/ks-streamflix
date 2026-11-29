package com.ks.streamflix.plugins.backup

import com.ks.streamflix.server.domain.ServerIdentity
import com.ks.streamflix.server.plugin.DataFolder
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.LocalDateTime
import java.util.Base64

/** One server's backups and restores. */
internal class BackupService(private val folder: DataFolder, private val clock: Clock, iterations: Int) {
    companion object {
        /** As for the home-network administrator: the file holds the server's key, and may be tried at leisure. */
        const val MIN_PASSPHRASE = 15
        const val MAX_PASSPHRASE = 200
        private const val MIN_DIFFERENT = 5
    }

    val backups = Backups(folder, clock, iterations)
    val restores = Restores(folder, backups, clock)

    /** Why the last automatic or asked-for backup failed (a language-file key), until one succeeds. */
    @Volatile var problem: String? = null
        private set

    /** Which copy of its identity this server is: set by a move, kept beside the identity; 0: never moved. */
    fun instance(): Long = runCatching { Files.readString(folder.dir.resolve("identity/instance")).trim().toLong() }.getOrDefault(0)

    /**
     * Before anything opens the data folder: a confirmed restore is applied (or an unfinished one
     * undone), then, if a database is about to be brought to a newer schema, a backup is made. Without
     * that backup the server does not start, and nothing is changed.
     */
    fun prepare() {
        backups.clearWork()
        restores.apply(instance())
        val older = folder.stored().databases.any { database ->
            val file = folder.dir.resolve(database.file)
            Files.isRegularFile(file) && runCatching { Sqlite.version(file) }.getOrNull()?.let { it in 1 until database.schema.version } == true
        }
        if (older) {
            try {
                backups.create(Kind.UPDATE, instance())
            } catch (e: Exception) {
                throw IllegalStateException("The data could not be backed up before this update, so nothing was changed (${e.javaClass.simpleName})", e)
            }
        }
    }

    fun backUp(kind: Kind) {
        try {
            backups.create(kind, instance())
            problem = null
        } catch (e: Exception) {
            problem = (e as? BackupException)?.code ?: "backup.error.failed"
            System.err.println("Backup failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Makes today's backup if the last daily one is a day old. */
    fun backUpIfDue() {
        val last = backups.list().firstOrNull { it.kind == Kind.DAILY }?.made
        val now = LocalDateTime.now(clock)
        // A clock set back must not stop the backups for good.
        if (last == null || Duration.between(last, now).abs() >= Duration.ofHours(24)) backUp(Kind.DAILY)
    }

    /** The encrypted file that moves this server to another computer: its bytes, for the download. */
    fun export(passphrase: String, identity: ServerIdentity): ByteArray {
        if (passphrase.length !in MIN_PASSPHRASE..MAX_PASSPHRASE) throw BackupException("backup.error.passphraseLength")
        if (passphrase.toSet().size < MIN_DIFFERENT) throw BackupException("backup.error.passphraseSimple")
        val part = backups.temporary()
        try {
            val (keyStore, password) = identity.export()
            backups.write(part, instance(), passphrase.toCharArray(), Identity(Base64.getEncoder().encodeToString(keyStore), password), identity.id)
            return Files.readAllBytes(part)
        } catch (e: com.ks.streamflix.secrets.SecretUnavailableException) {
            throw BackupException("backup.error.store", e)
        } finally {
            Files.deleteIfExists(part)
        }
    }
}
