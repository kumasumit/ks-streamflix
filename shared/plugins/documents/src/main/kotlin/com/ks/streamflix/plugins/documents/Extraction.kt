package com.ks.streamflix.plugins.documents

import com.ks.utility.file.FileEngine
import com.ks.utility.file.FileResult
import com.ks.utility.file.FileType
import com.ks.utility.file.doc.DocumentReadOptions
import java.nio.file.Path
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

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
 * a file over [maxBytes] is not read, a read that takes over [timeoutMillis] is given up (and its
 * thread left to end by itself: the engine's own size, zip and row limits end it), and whatever
 * goes wrong is only a state in the answer, never an exception.
 */
internal class Extraction(
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val maxChars: Int = DEFAULT_MAX_CHARS,
) {
    /** How many reads were given up for time (for tests and the log). */
    @Volatile var timedOut = 0
        private set

    fun read(file: Path, size: Long): Extracted {
        val type = runCatching { FileEngine.detect(file).type }.getOrDefault(FileType.UNKNOWN)
        if (type !in SEARCHABLE) return Extracted(type, TextState.NONE)
        if (size > maxBytes) return Extracted(type, TextState.TOO_LARGE)
        val options = DocumentReadOptions(maxBytes = maxBytes, maxCompressionRatio = 100.0)
        val result = withinTime { FileEngine.extractSearchableText(file, options) } ?: return Extracted(type, TextState.FAILED)
        val raw = (result as? FileResult.Success)?.value ?: return Extracted(type, TextState.FAILED)
        return Extracted(type, TextState.INDEXED, body = tidy(raw), head = firstLines(raw))
    }

    private fun <T> withinTime(work: () -> T): T? {
        val task = FutureTask(work)
        val thread = Thread(task, "streamflix-documents-read").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        thread.start()
        return try {
            task.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            timedOut++
            task.cancel(true)
            null
        } catch (_: Throwable) {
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
