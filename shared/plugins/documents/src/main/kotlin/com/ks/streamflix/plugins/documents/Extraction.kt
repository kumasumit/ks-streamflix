package com.ks.streamflix.plugins.documents

import com.ks.utility.file.FileEngine
import com.ks.utility.file.FileResult
import com.ks.utility.file.FileType
import com.ks.utility.file.doc.DocumentReadOptions
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** What is known about a document's text after trying to read it (the values of `document.text_state`). */
internal object TextState {
    const val NONE = 0L
    const val INDEXED = 1L
    const val FAILED = 2L
    const val TOO_LARGE = 3L
}

/** A document's file type and, when it has text we search, that text. */
internal class Extracted(val type: FileType, val state: Long, val body: String = "", val head: String = "")

/**
 * Reads the searchable text of one document with ks-utility's file engine. Documents are untrusted:
 * a file over [maxBytes] is not read, and a read that takes over [timeoutMillis] is timed out via
 * a bounded single-worker executor with cooperative cancellation + interrupt so timeouts never leak
 * unbounded threads (`SF-098`).
 */
internal class Extraction(
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val maxChars: Int = DEFAULT_MAX_CHARS,
    private val detect: (Path) -> FileType = { path -> runCatching { FileEngine.detect(path).type }.getOrDefault(FileType.UNKNOWN) },
    private val extract: (Path, DocumentReadOptions, () -> Boolean) -> FileResult<String> = { file, options, _ ->
        FileEngine.extractSearchableText(file, options)
    },
) {
    /** How many reads were given up for time (for tests and the log). */
    @Volatile var timedOut = 0
        private set

    private val executor = ThreadPoolExecutor(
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
        val result = withinTime { cancelled -> extract(file, options, cancelled) } ?: return Extracted(type, TextState.FAILED)
        val raw = (result as? FileResult.Success)?.value ?: return Extracted(type, TextState.FAILED)
        return Extracted(type, TextState.INDEXED, body = tidy(raw), head = firstLines(raw))
    }

    fun close() {
        executor.shutdownNow()
        runCatching { executor.awaitTermination(2, TimeUnit.SECONDS) }
    }

    private fun <T> withinTime(work: (() -> Boolean) -> T): T? {
        if (executor.isShutdown) return null
        val cancelled = AtomicBoolean(false)
        val future = runCatching { executor.submit<T> { work { cancelled.get() || Thread.currentThread().isInterrupted } } }.getOrNull()
            ?: return null
        return try {
            future.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            timedOut++
            cancelled.set(true)
            future.cancel(true)
            null
        } catch (_: Throwable) {
            cancelled.set(true)
            future.cancel(true)
            // A parser that throws (out of memory included) is a document that cannot be read.
            null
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

        /** The most characters of one document's text that are kept. */
        const val DEFAULT_MAX_CHARS = 1_000_000
        const val HEAD_LINES = 16
        const val HEAD_CHARS = 1_200
    }
}
