package com.ks.streamflix.plugins.backup

import com.ks.streamflix.server.plugin.DataFolder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.IsoFields

/** Why a backup was made; the start of its file name. */
internal enum class Kind(val prefix: String) {
    /** Once a day while the server runs. */
    DAILY("daily"),
    /** Asked for on the dashboard. */
    MANUAL("manual"),
    /** Before a database is brought to a newer schema. */
    UPDATE("before-update"),
    /** Before a restore replaces the data. */
    RESTORE("before-restore"),
}

/** A backup kept in the data folder. */
internal data class Kept(val file: Path, val kind: Kind, val made: LocalDateTime, val size: Long)

/**
 * Backups of the data folder (specs/backup-restore.md): consistent copies of the databases
 * (`VACUUM INTO`) and the settings files, never media. Those kept in `backups/` hold no key and no
 * credential hash.
 */
internal class Backups(private val folder: DataFolder, private val clock: Clock, private val iterations: Int) {
    companion object {
        const val DAILY = 7
        const val WEEKLY = 4
        /** Of each other kind. */
        const val OTHERS = 5
        private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
        private val name = Regex("(daily|manual|before-update|before-restore)-(\\d{8}-\\d{6})(-\\d{1,3})?\\.ksbackup")
    }

    val dir: Path = folder.dir.resolve("backups")

    /** Where unfinished files are made; emptied at every start. */
    private val work: Path = dir.resolve(".work")

    fun clearWork() = deleteTree(work)

    /** Whether there is any data to back up yet. */
    fun hasData() = folder.stored().databases.any { Files.isRegularFile(folder.dir.resolve(it.file)) }

    fun list(): List<Kept> {
        if (!Files.isDirectory(dir)) return emptyList()
        val files = Files.list(dir).use { it.toList() }
        return files.mapNotNull { file ->
            val match = name.matchEntire(file.fileName.toString()) ?: return@mapNotNull null
            val made = runCatching { LocalDateTime.parse(match.groupValues[2], stamp) }.getOrNull() ?: return@mapNotNull null
            Kept(file, Kind.entries.first { it.prefix == match.groupValues[1] }, made, Files.size(file))
        }.sortedWith(compareByDescending<Kept> { it.made }.thenByDescending { it.file.fileName.toString() })
    }

    /** The kept backup named [fileName]; only a name from [list] is ever opened. */
    fun named(fileName: String): Kept? = list().firstOrNull { it.file.fileName.toString() == fileName }

    /** A new file name for work in progress. */
    fun temporary(): Path {
        privateDirectory(dir)
        privateDirectory(work)
        return Files.createTempFile(work, "part", Archive.EXTENSION)
    }

    /**
     * Makes a backup of [kind] in `backups/`, without keys or credential hashes, then removes those
     * beyond what is kept. When it fails nothing is removed.
     */
    @Synchronized fun create(kind: Kind, instance: Long): Path {
        val part = temporary()
        try {
            write(part, instance, null, null)
            val time = LocalDateTime.now(clock).format(stamp)
            var target = dir.resolve("${kind.prefix}-$time${Archive.EXTENSION}")
            var again = 1
            while (present(target)) target = dir.resolve("${kind.prefix}-$time-${++again}${Archive.EXTENSION}")
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE)
            prune()
            return target
        } finally {
            Files.deleteIfExists(part)
        }
    }

    /**
     * Writes a backup to [target]. With [passphrase] and [identity] it is the encrypted one that
     * moves a server: credential hashes and keys included.
     */
    @Synchronized fun write(target: Path, instance: Long, passphrase: CharArray?, identity: Identity?, serverId: String? = null) {
        privateDirectory(dir)
        privateDirectory(work)
        val copies = privateDirectory(Files.createTempDirectory(work, "copy"))
        try {
            val stored = folder.stored()
            val secrets = passphrase != null
            val databases = LinkedHashMap<String, Path>()
            val versions = LinkedHashMap<String, Long>()
            stored.databases.forEachIndexed { index, database ->
                val live = folder.dir.resolve(database.file)
                if (!Files.isRegularFile(live)) return@forEachIndexed
                val copy = copies.resolve("$index.db")
                Sqlite.copy(live, copy)
                ownerOnly(copy)
                Sqlite.strip(copy, database.sessions + if (secrets) emptyList() else database.credentials)
                databases[database.file] = copy
                versions[database.file] = Sqlite.version(copy)
            }
            val settings = LinkedHashMap<String, String>()
            stored.settings.forEach { setting -> setting.read(secrets)?.let { settings[setting.file] = it.decodeToString() } }
            val manifest = Manifest(
                Archive.APP_ID, Archive.FORMAT, folder.version, System.getProperty("os.name"), variant(folder.dev),
                clock.millis(), secrets, versions, serverId, instance,
            )
            Archive.write(target, manifest, Contents(databases, settings, identity), passphrase, iterations)
        } finally {
            deleteTree(copies)
        }
    }

    /** Keeps the last backup of each of the 7 latest days and of the 4 weeks before them; 5 of each other kind. */
    private fun prune() {
        val all = list()
        val daily = all.filter { it.kind == Kind.DAILY }
        val days = daily.distinctBy { it.made.toLocalDate() }.take(DAILY)
        val oldest = days.lastOrNull()?.made?.toLocalDate()
        val weeks = daily.filter { oldest != null && it.made.toLocalDate() < oldest }
            .distinctBy { it.made.get(IsoFields.WEEK_BASED_YEAR) to it.made.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) }.take(WEEKLY)
        val kept = (days + weeks + Kind.entries.filter { it != Kind.DAILY }.flatMap { kind -> all.filter { it.kind == kind }.take(OTHERS) })
            .map { it.file }.toSet()
        all.filter { it.file !in kept }.forEach { Files.deleteIfExists(it.file) }
    }
}

internal fun variant(dev: Boolean) = if (dev) "dev" else "prod"
