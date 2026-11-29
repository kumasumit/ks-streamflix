package com.ks.streamflix.server.details

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Where thumbnails and converted pictures are made (specs/plan-songs-photos.md, SP4): on two
 * low-priority threads. While someone is streaming ([busy]) each picture first waits, up to
 * [maxWaitMillis], and then they are made one at a time. The wait is limited because a screen is
 * waiting for the picture.
 */
class PictureWork(private val maxWaitMillis: Long = 2_000) {
    @Volatile var busy: () -> Boolean = { false }
    private val oneAtATime = Mutex()

    suspend fun <T> make(block: suspend () -> T): T {
        var waited = 0L
        while (waited < maxWaitMillis && busy()) {
            delay(STEP)
            waited += STEP
        }
        return if (busy()) oneAtATime.withLock { withContext(low) { block() } } else withContext(low) { block() }
    }

    private companion object {
        const val STEP = 100L
        private val number = AtomicInteger()

        /** One pool for the whole process; daemon threads, so it never keeps the app running. */
        val low = Executors.newFixedThreadPool(2) { task ->
            Thread(task, "streamflix-pictures-${number.incrementAndGet()}").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }.asCoroutineDispatcher()
    }
}

/**
 * A folder of made pictures (`.jpg` files, also in its subfolders) of at most [maxBytes]: when it
 * grows past that, the least recently used are removed until nine tenths remain. "Used" is the
 * file's last access time, set here, so the modification time (part of other cache keys) stays.
 */
class PictureCache(private val dir: Path, private val maxBytes: Long = DEFAULT_BYTES, private val clock: () -> Long = System::currentTimeMillis) {
    /** The folder's size, measured on the first addition. */
    private var size = -1L

    fun used(file: Path) {
        runCatching { Files.setAttribute(file, "lastAccessTime", FileTime.fromMillis(clock())) }
    }

    /** Counts the new [file] and makes room; the new file itself always stays. */
    @Synchronized
    fun added(file: Path) {
        used(file)
        size = if (size < 0) files().sumOf { it.second.size() } else size + runCatching { Files.size(file) }.getOrDefault(0)
        if (size <= maxBytes) return
        val all = files()
        size = all.sumOf { it.second.size() }
        for ((path, attributes) in all.sortedBy { it.second.lastAccessTime() }) {
            if (size <= maxBytes / 10 * 9) break
            if (path == file) continue
            if (runCatching { Files.deleteIfExists(path) }.getOrDefault(false)) size -= attributes.size()
        }
    }

    private fun files(): List<Pair<Path, BasicFileAttributes>> = runCatching {
        Files.walk(dir).use { paths ->
            paths.iterator().asSequence()
                .filter { it.fileName.toString().let { name -> name.endsWith(".jpg") && !name.contains(".tmp") } }
                .mapNotNull { p -> runCatching { p to Files.readAttributes(p, BasicFileAttributes::class.java) }.getOrNull() }
                .filter { it.second.isRegularFile }
                .toList()
        }
    }.getOrDefault(emptyList())

    companion object {
        const val DEFAULT_BYTES = 1L shl 30
    }
}
