package com.ks.streamflix.plugins.backup

import com.ks.streamflix.api.Trains
import com.ks.streamflix.server.plugin.DataFolder
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.Clock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Plugin `backup` (phase 2, train C; specs/backup-restore.md): daily backups and one before every
 * update of a database, restore from the dashboard on the server computer, and the encrypted export
 * that moves a server to another computer. Without the train it does nothing: no file is read or
 * written, and it adds no route, page or link.
 */
class BackupPlugin(
    private val enabled: Boolean = Trains.C,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val iterations: Int = Archive.ITERATIONS,
    /** How long after the start the first daily backup is looked at. */
    private val firstCheckSeconds: Long = 60,
) : ServerPlugin {
    override val id = "backup"

    /** Set while this server holds its data folder's backups. */
    internal var service: BackupService? = null
        private set

    /** For tests: [Restores.afterMove] of the service made at the next start. */
    internal var onMove: ((String) -> Unit)? = null

    override fun prepare(folder: DataFolder): AutoCloseable? {
        if (!enabled) return null
        // One running server per data folder: a second start must not swap files under the first.
        val channel = FileChannel.open(folder.dir.resolve("backup.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        val lock = try {
            channel.tryLock()
        } catch (_: OverlappingFileLockException) {
            null
        }
        if (lock == null) {
            channel.close()
            System.err.println("Backups are off: another server is using this data folder")
            return null
        }
        val own = BackupService(folder, clock, iterations)
        onMove?.let { own.restores.afterMove = it }
        try {
            own.prepare()
        } catch (e: Throwable) {
            channel.close()
            throw e
        }
        service = own
        return AutoCloseable {
            service = null
            channel.close()
        }
    }

    override fun install(context: PluginContext) {
        val own = service ?: return
        own.instance().takeIf { it > 0 }?.let(context::setServerInstance)
        val pages = BackupPages(context.core, context.strings, own)
        context.addAdminPage("backup.title", BackupPages.HOME)
        context.routes { pages.routes(this) }
        var timer: ScheduledExecutorService? = null
        context.onStarted {
            runCatching { own.restores.startedCleanly() }.onFailure { System.err.println("Clearing up after the restore failed (${it.javaClass.simpleName})") }
            timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "streamflix-backup").apply { isDaemon = true } }.also {
                it.scheduleWithFixedDelay({ runCatching { own.backUpIfDue() } }, firstCheckSeconds, TimeUnit.HOURS.toSeconds(1), TimeUnit.SECONDS)
            }
        }
        context.onStopped {
            timer?.shutdown()
            // A backup under way is finished before the databases are closed under it.
            timer?.awaitTermination(30, TimeUnit.SECONDS)
        }
    }
}
