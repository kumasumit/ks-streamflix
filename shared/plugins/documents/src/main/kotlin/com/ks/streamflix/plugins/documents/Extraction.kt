package com.ks.streamflix.plugins.documents

import com.ks.utility.file.FileEngine
import com.ks.utility.file.FileResult
import com.ks.utility.file.FileType
import com.ks.utility.file.doc.DocumentReadOptions
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** What is known about a document's text after trying to read it (the values of `document.text_state`). */
internal object TextState {
    const val NONE = 0L
    const val INDEXED = 1L
    const val FAILED = 2L
    const val TOO_LARGE = 3L

    /** The read was given up for time, or never began because reading is paused: tried again at the next scan (SF-102). */
    const val TIMED_OUT = 4L
}

/** A document's file type and, when it has text we search, that text. */
internal class Extracted(val type: FileType, val state: Long, val body: String = "", val head: String = "")

/**
 * Reads the searchable text of one document with ks-utility's file engine. Documents are untrusted:
 * a file over [maxBytes] is not read, and a read that takes over [timeoutMillis] is given up with
 * [TextState.TIMED_OUT] (tried again at the next scan, never saved as failed).
 *
 * One worker thread reads at a time. The time limit starts when the read *begins*, never while it
 * waits for the worker (SF-102). A parser that ignores the cancel and the interrupt would keep the
 * worker for ever, so after a short grace the stuck thread is abandoned and a fresh worker takes
 * over; at most [maxAbandoned] threads are abandoned in this process, after which reading is paused
 * (every read answers [TextState.TIMED_OUT] at once) instead of leaking more threads (SF-098).
 */
internal class Extraction(
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val maxChars: Int = DEFAULT_MAX_CHARS,
    private val detect: (Path) -> FileType = { path -> runCatching { FileEngine.detect(path).type }.getOrDefault(FileType.UNKNOWN) },
    private val extract: (Path, DocumentReadOptions, () -> Boolean) -> FileResult<String> = { file, options, _ ->
        FileEngine.extractSearchableText(file, options)
    },
    /** How long a timed-out read is given to stop by itself before its thread is abandoned. */
    private val graceMillis: Long = minOf(timeoutMillis, DEFAULT_GRACE_MILLIS),
    private val maxAbandoned: Int = DEFAULT_MAX_ABANDONED,
) {
    /** How many reads were given up for time (for tests and the log). */
    @Volatile var timedOut = 0
        private set

    /** How many worker threads were left behind by parsers that would not stop. */
    @Volatile var abandoned = 0
        private set

    /** True once [maxAbandoned] threads were abandoned: no more reads are started. */
    val paused get() = abandoned >= maxAbandoned

    private val log = System.getLogger("streamflix.documents")
    private val lock = Any()
    @Volatile private var closed = false
    private var executor: ExecutorService = newExecutor()

    private fun newExecutor() = ThreadPoolExecutor(
        1,
        1,
        5L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
        ThreadFactory { runnable ->
            Thread(runnable, "streamflix-documents-read").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        },
    ).apply { allowCoreThreadTimeOut(true) }

    fun read(file: Path, size: Long): Extracted {
        val type = detect(file)
        if (type !in SEARCHABLE) return Extracted(type, TextState.NONE)
        if (size > maxBytes) return Extracted(type, TextState.TOO_LARGE)
        val options = DocumentReadOptions(maxBytes = maxBytes, maxCompressionRatio = 100.0)
        val outcome = withinTime { cancelled -> extract(file, options, cancelled) }
        if (outcome.timedOut) return Extracted(type, TextState.TIMED_OUT)
        val raw = ((outcome.value as? FileResult.Success)?.value) ?: return Extracted(type, TextState.FAILED)
        return Extracted(type, TextState.INDEXED, body = tidy(raw), head = firstLines(raw))
    }

    fun close() {
        closed = true
        synchronized(lock) { executor.shutdownNow() }
        runCatching { synchronized(lock) { executor }.awaitTermination(2, TimeUnit.SECONDS) }
    }

    private class Outcome<T>(val value: T?, val timedOut: Boolean)

    private fun <T> withinTime(work: (() -> Boolean) -> T): Outcome<T> {
        if (closed || paused) return Outcome(null, true)
        val cancelled = AtomicBoolean(false)
        val began = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val running = synchronized(lock) { executor }
        val future = runCatching {
            running.submit<T> {
                began.countDown()
                try {
                    work { cancelled.get() || Thread.currentThread().isInterrupted }
                } finally {
                    ended.countDown()
                }
            }
        }.getOrNull() ?: return Outcome(null, true)
        // The limit counts from the start of the read. A worker that never frees up is a stuck one: give up on the read, never fail it.
        if (!began.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
            future.cancel(true)
            timedOut++
            return Outcome(null, true)
        }
        return try {
            Outcome(future.get(timeoutMillis, TimeUnit.MILLISECONDS), false)
        } catch (_: java.util.concurrent.TimeoutException) {
            timedOut++
            cancelled.set(true)
            future.cancel(true)
            if (!ended.await(graceMillis, TimeUnit.MILLISECONDS)) abandon(running)
            Outcome(null, true)
        } catch (_: Throwable) {
            cancelled.set(true)
            future.cancel(true)
            // A parser that throws (out of memory included) is a document that cannot be read.
            Outcome(null, false)
        }
    }

    /** The worker of [stuck] would not stop: leave it behind (a daemon thread) and read on with a fresh one. */
    private fun abandon(stuck: ExecutorService) {
        synchronized(lock) {
            if (executor !== stuck) return
            stuck.shutdownNow()
            abandoned++
            if (closed) return
            if (paused) {
                log.log(System.Logger.Level.WARNING, "Document reading is paused: $abandoned parsers did not stop after their time limit")
            } else {
                executor = newExecutor()
            }
        }
    }

    /** One line of single spaces: no control characters (the search marks are among them), capped. */
    private fun tidy(text: String): String {
        val out = StringBuilder(minOf(text.length, maxChars))
        var space = true
        for (c in text) {
            if (out.length >= maxChars) break
            if (c.isWhitespace() || c.isISOControl()) {
                if (!space) out.append(' ')
                space = true
            } else {
                out.append(c)
                space = false
            }
        }
        if (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1)
        if (out.isNotEmpty() && out.last().isHighSurrogate()) out.setLength(out.length - 1)
        return out.toString()
    }

    /** The first non-empty lines, for the text thumbnail: [HEAD_LINES] lines of at most [HEAD_CHARS] characters in all. */
    private fun firstLines(text: String): String {
        val lines = ArrayList<String>()
        var chars = 0
        for (line in text.lineSequence()) {
            val clean = line.replace('\t', ' ').filterNot { it.isISOControl() }.trim()
            if (clean.isEmpty()) continue
            lines += clean.take(HEAD_CHARS - chars)
            chars += lines.last().length
            if (lines.size >= HEAD_LINES || chars >= HEAD_CHARS) break
        }
        return lines.joinToString("\n")
    }

    companion object {
        /** Types whose text is searched: the owner's list (specs/plan-homehub.md) and spreadsheets. */
        val SEARCHABLE = setOf(FileType.TXT, FileType.MD, FileType.CSV, FileType.DOCX, FileType.XLSX)

        /** Larger documents are listed and searched by name, but their text is not read at scan time. */
        const val DEFAULT_MAX_BYTES = 32L * 1024 * 1024
        const val DEFAULT_TIMEOUT_MILLIS = 20_000L

        /** How long a timed-out parser is given to stop by itself, and how many threads may be left behind in all. */
        const val DEFAULT_GRACE_MILLIS = 2_000L
        const val DEFAULT_MAX_ABANDONED = 2

        /** The most characters of one document's text that are kept. */
        const val DEFAULT_MAX_CHARS = 1_000_000
        const val HEAD_LINES = 16
        const val HEAD_CHARS = 1_200
    }
}
