package com.ks.streamflix.plugins.playbackmarks

import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.api.MarkSource
import com.ks.streamflix.api.PlaybackMark
import com.ks.streamflix.ffmpeg.Ffmpeg

/** Marks from a file's chapters, by their names in English and Hindi. */
internal object ChapterMarks {
    /** A chapter named so is that part; the whole name must match (a number may follow). */
    private val NAMES: Map<MarkKind, Set<String>> = mapOf(
        MarkKind.INTRO to setOf(
            "intro", "introduction", "opening", "op", "opening credits", "opening titles", "opening theme",
            "title sequence", "titles", "theme", "theme song", "main title", "main titles",
            "इंट्रो", "परिचय", "ओपनिंग", "शुरुआत", "शीर्षक गीत",
        ),
        MarkKind.RECAP to setOf(
            "recap", "previously", "previously on", "last time", "story so far", "the story so far",
            "रीकैप", "पिछली कड़ी", "पिछली कड़ी में", "पिछले एपिसोड में", "अब तक", "अब तक की कहानी", "पिछली कहानी",
        ),
        MarkKind.CREDITS to setOf(
            "credits", "end credits", "closing credits", "closing", "ending", "ending credits", "ed", "outro",
            "end titles", "preview", "next episode", "next episode preview", "next time",
            "क्रेडिट", "क्रेडिट्स", "एंड क्रेडिट", "समापन", "अंत", "झलक", "अगली कड़ी", "अगले एपिसोड की झलक",
        ),
    )

    /** Longer than this is no intro or recap. */
    private const val MAX_PART_MS = 5 * 60_000L

    fun kindOf(title: String): MarkKind? {
        // Letters, their marks (Hindi vowel signs) and digits; a trailing number does not count.
        val words = title.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }
            .dropLastWhile { word -> word.all(Char::isDigit) }
        val name = words.joinToString(" ")
        if (name.startsWith("previously on ")) return MarkKind.RECAP
        return NAMES.entries.firstOrNull { name in it.value }?.key
    }

    /** At most one mark of each kind; [durationMs] (when known) keeps credits in the second half. */
    fun marks(chapters: List<Ffmpeg.Chapter>, durationMs: Long?): List<PlaybackMark> {
        val named = chapters.filter { it.endMs > it.startMs }.mapNotNull { c -> kindOf(c.title)?.let { it to c } }
        val total = durationMs ?: chapters.maxOfOrNull { it.endMs } ?: return emptyList()
        return MarkKind.entries.mapNotNull { kind ->
            val found = named.filter { (k, c) ->
                k == kind && if (kind == MarkKind.CREDITS) c.startMs >= total / 2 else c.startMs < total / 2 && c.endMs - c.startMs <= MAX_PART_MS
            }.map { it.second }.sortedBy { it.startMs }
            if (found.isEmpty()) return@mapNotNull null
            // Credits and a preview after them are one end; otherwise the first of its kind.
            val end = if (kind == MarkKind.CREDITS) found.maxOf { it.endMs } else found.first().endMs
            PlaybackMark(kind, found.first().startMs, end, MarkSource.CHAPTERS)
        }
    }
}
