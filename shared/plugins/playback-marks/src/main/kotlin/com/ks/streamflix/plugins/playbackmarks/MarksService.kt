package com.ks.streamflix.plugins.playbackmarks

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.api.MarkSource
import com.ks.streamflix.api.PlaybackMark
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.LibraryService

/** One season of a series, where the owner can mark every episode at once. */
internal data class Season(val libraryId: Long, val series: String, val season: Int)

internal fun seasonOf(item: Item) = Season(item.libraryId, item.series ?: item.title, item.season ?: 0)

/** The marks to show for an episode, and the owner's own. */
internal class MarksService(private val libraries: LibraryService, private val store: MarksStore) {

    /**
     * At most one mark of each kind: the owner's for the episode, else the owner's for its season,
     * else from the file's chapters, else from the season comparison. Films have none.
     */
    suspend fun marks(item: Item): List<PlaybackMark> {
        if (item.kind != ItemKind.EPISODE) return emptyList()
        val season = seasonOf(item)
        return store.run {
            val episode = ownerForItem(item.id, item.size).executeAsList()
                .map { PlaybackMark(MarkKind.valueOf(it.kind), it.start_ms, it.end_ms, MarkSource.OWNER) }
            val whole = ownerForSeason(season.libraryId, season.series, season.season.toLong()).executeAsList()
                .map { PlaybackMark(MarkKind.valueOf(it.kind), it.start_ms, it.end_ms, MarkSource.OWNER) }
            val found = detectedFor(item.id, item.size).executeAsList()
                .map { PlaybackMark(MarkKind.valueOf(it.kind), it.start_ms, it.end_ms, MarkSource.valueOf(it.source), it.confidence) }
            val all = episode + whole + found.filter { it.source == MarkSource.CHAPTERS } + found.filter { it.source == MarkSource.SEASON }
            MarkKind.entries.mapNotNull { kind -> all.firstOrNull { it.kind == kind } }
        }
    }

    suspend fun seasonMarks(season: Season): List<PlaybackMark> = store.run {
        ownerForSeason(season.libraryId, season.series, season.season.toLong()).executeAsList()
            .map { PlaybackMark(MarkKind.valueOf(it.kind), it.start_ms, it.end_ms, MarkSource.OWNER) }
            .sortedBy { it.kind }
    }

    suspend fun episodes(season: Season): List<Item> = libraries.items(season.libraryId)
        .filter { it.kind == ItemKind.EPISODE && seasonOf(it) == season }
        .sortedWith(compareBy({ it.episode ?: 0 }, { it.title }, { it.id }))

    suspend fun markItem(item: Item, kind: MarkKind, startMs: Long, endMs: Long) {
        check(startMs, endMs)
        if (item.kind != ItemKind.EPISODE) throw DomainException("item.error.notFound", DomainException.Kind.NOT_FOUND)
        store.run { putOwnerItem(item.id, kind.name, item.size, startMs, endMs) }
    }

    suspend fun markSeason(season: Season, kind: MarkKind, startMs: Long, endMs: Long) {
        check(startMs, endMs)
        if (episodes(season).isEmpty()) throw DomainException("item.error.notFound", DomainException.Kind.NOT_FOUND)
        store.run { putOwnerSeason(season.libraryId, season.series, season.season.toLong(), kind.name, startMs, endMs) }
    }

    suspend fun unmarkItem(itemId: Long, kind: MarkKind) = store.run { removeOwnerItem(itemId, kind.name); Unit }

    suspend fun unmarkSeason(season: Season, kind: MarkKind) =
        store.run { removeOwnerSeason(season.libraryId, season.series, season.season.toLong(), kind.name); Unit }

    private fun check(startMs: Long, endMs: Long) {
        if (startMs < 0 || endMs <= startMs) throw DomainException(BAD_TIMES, DomainException.Kind.BAD_REQUEST)
    }

    companion object {
        const val BAD_TIMES = "marks.error.times"

        /** `58`, `0:58`, `1:02:03` in milliseconds; null for anything else. */
        fun parseTime(text: String): Long? {
            val parts = text.trim().split(':')
            if (parts.size > 3 || parts.any { p -> p.isEmpty() || p.length > 6 || !p.all { it in '0'..'9' } }) return null
            if (parts.drop(1).any { it.toInt() > 59 }) return null
            return parts.fold(0L) { total, p -> total * 60 + p.toLong() } * 1000
        }

        fun formatTime(ms: Long): String {
            val s = ms / 1000
            val minutes = if (s >= 3600) "${s / 3600}:${(s / 60 % 60).toString().padStart(2, '0')}" else (s / 60).toString()
            return "$minutes:${(s % 60).toString().padStart(2, '0')}"
        }
    }
}
