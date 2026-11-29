package com.ks.streamflix.plugins.playbackmarks

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.api.MarkSource
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.server.domain.LibraryService
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch

/**
 * Finds marks after a scan: one library at a time, one episode at a time, on a low-priority thread,
 * and only while nobody is watching ([busy]). A decode running when someone starts to watch is ended
 * and done again later.
 */
internal class Analyzer(
    private val libraries: LibraryService,
    private val store: MarksStore,
    private val ffmpeg: Ffmpeg,
    private val busy: () -> Boolean,
    private val waitMillis: Long,
    private val headMs: Long,
    private val tailMs: Long,
) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor {
        Thread(it, "streamflix-marks").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val waiting = ConcurrentLinkedQueue<Long>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var closed = false

    /** True while there is nothing left to do. */
    @Volatile var idle = true
        private set

    init {
        scope.launch {
            for (signal in wake) {
                while (true) {
                    val library = waiting.poll() ?: break
                    try {
                        analyse(library)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // A library removed meanwhile, or a file that went away: the next scan tries again.
                        System.err.println("playback-marks: library $library: ${e.javaClass.simpleName}")
                    }
                }
                idle = waiting.isEmpty()
            }
        }
    }

    fun request(libraryId: Long) {
        idle = false
        if (libraryId !in waiting) waiting += libraryId
        wake.trySend(Unit)
    }

    private suspend fun whenQuiet() {
        while (busy()) delay(waitMillis)
        currentCoroutineContext().ensureActive()
    }

    private class Episode(val item: Item, val file: Path, val modified: Long)

    private suspend fun analyse(libraryId: Long) {
        if (ffmpeg.ffprobe == null) return
        val episodes = libraries.items(libraryId).filter { it.kind == ItemKind.EPISODE && it.available }.mapNotNull { item ->
            runCatching { libraries.fileOf(item.id).let { Episode(item, it, Files.getLastModifiedTime(it).toMillis()) } }.getOrNull()
        }
        episodes.forEach { readChapters(it) }
        if (ffmpeg.ffmpeg == null) return
        episodes.groupBy { (it.item.series ?: it.item.title) to (it.item.season ?: 0) }.forEach { (key, season) ->
            compare(libraryId, key.first, key.second, season.sortedWith(compareBy({ it.item.episode ?: 0 }, { it.item.title }, { it.item.id })))
        }
    }

    private suspend fun readChapters(e: Episode) {
        val id = e.item.id
        val done = store.run { chaptersRead(id).executeAsOneOrNull() }
        if (done != null && done.size == e.item.size && done.modified == e.modified) return
        whenQuiet()
        val chapters = ffmpeg.chapters(e.file) ?: return
        val duration = if (chapters.isEmpty()) null else ffmpeg.probe(id, e.file)?.durationMs
        val marks = ChapterMarks.marks(chapters, duration)
        store.run {
            transaction {
                clearDetected(id, MarkSource.CHAPTERS.name)
                marks.forEach { putDetected(id, it.kind.name, it.source.name, e.item.size, it.startMs, it.endMs, it.confidence) }
                putChaptersRead(id, e.item.size, e.modified)
            }
        }
    }

    /** Finds what the episodes of one season share: near the start the intro, near the end the credits. */
    private suspend fun compare(libraryId: Long, series: String, season: Int, episodes: List<Episode>) {
        // Two copies of one episode share everything: they are never compared with each other.
        fun number(e: Episode): Any = e.item.episode ?: e.item.id
        if (episodes.map(::number).toSet().size < 2) return
        val signature = episodes.joinToString(",") { "${it.item.id}:${it.item.size}:${it.modified}" }
        if (store.run { seasonSignature(libraryId, series, season.toLong()).executeAsOneOrNull() } == signature) return

        val durations = HashMap<Long, Long>()
        for (part in listOf(HEAD, TAIL)) {
            val prints = episodes.mapNotNull { e -> print(e, part, durations)?.let { e to it } }
            val found = prints.mapIndexed { i, (e, mine) ->
                val peers = prints.indices.filter { number(prints[it].first) != number(e) }
                    // The nearest episodes are enough, however long the season.
                    .sortedBy { kotlin.math.abs(it - i) }.take(PEERS)
                val spans = peers.mapNotNull { p ->
                    whenQuiet()
                    AudioMatch.shared(mine.values, prints[p].second.values)
                        ?.takeIf { it.length <= if (part == HEAD) MAX_INTRO_MS else MAX_CREDITS_MS }
                }
                e to AudioMatch.agreed(spans)?.let { (span, agreeing) -> Triple(span, agreeing.toDouble() / peers.size, mine.offsetMs) }
            }
            val kind = if (part == HEAD) MarkKind.INTRO else MarkKind.CREDITS
            found.forEach { (e, result) ->
                val id = e.item.id
                val duration = durations[id] ?: ffmpeg.probe(id, e.file)?.durationMs?.also { durations[id] = it }
                store.run {
                    transaction {
                        // Only this kind of this source is replaced.
                        clearDetectedKind(id, MarkSource.SEASON.name, kind.name)
                        if (result == null || duration == null) return@transaction
                        val (span, confidence, offset) = result
                        val start = span.startMs + offset
                        val end = minOf(span.endMs + offset, duration)
                        // An intro lies in the first half, credits in the second.
                        if (if (kind == MarkKind.INTRO) start >= duration / 2 else start < duration / 2) return@transaction
                        putDetected(id, kind.name, MarkSource.SEASON.name, e.item.size, start, end, confidence)
                    }
                }
            }
        }
        store.run { putSeasonCompared(libraryId, series, season.toLong(), signature) }
    }

    private class Print(val offsetMs: Long, val values: IntArray)

    /** The fingerprint of one end of [e]'s audio, kept so that a new episode does not decode the others again. */
    private suspend fun print(e: Episode, part: String, durations: MutableMap<Long, Long>): Print? {
        val id = e.item.id
        val kept = store.run { fingerprintFor(id, part).executeAsOneOrNull() }
        if (kept != null && kept.size == e.item.size && kept.modified == e.modified) return Print(kept.offset_ms, ints(kept.data_))
        var offset = 0L
        if (part == TAIL) {
            val duration = durations[id] ?: ffmpeg.probe(id, e.file)?.durationMs?.also { durations[id] = it } ?: return null
            offset = maxOf(0, duration - tailMs)
        }
        while (true) {
            whenQuiet()
            var stopped = false
            val pcm = ffmpeg.ffmpegOutput(
                listOf(
                    "-threads", "1", "-ss", seconds(offset), "-t", seconds(if (part == HEAD) headMs else tailMs), "-i", Ffmpeg.path(e.file.toString()),
                    "-map", "0:a:0", "-vn", "-sn", "-dn", "-ac", "1", "-ar", AudioMatch.SAMPLE_RATE.toString(), "-c:a", "pcm_s16le", "-f", "s16le", "-",
                ),
                timeoutSeconds = 600, lowPriority = true,
                abort = { (closed || busy()).also { if (it) stopped = true } },
            )
            if (closed) throw CancellationException()
            // Someone started watching: this one again, later.
            if (pcm == null && stopped) continue
            // No audio to read: the episode takes no part.
            val values = AudioMatch.fingerprint(pcm ?: return null)
            store.run { putFingerprint(id, part, e.item.size, e.modified, offset, bytes(values)) }
            return Print(offset, values)
        }
    }

    private fun seconds(ms: Long) = "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}"

    private fun bytes(values: IntArray): ByteArray = ByteBuffer.allocate(values.size * 4).apply { values.forEach(::putInt) }.array()

    private fun ints(bytes: ByteArray): IntArray = ByteBuffer.wrap(bytes).let { b -> IntArray(bytes.size / 4) { b.getInt() } }

    /** Ends the work, the decode in progress included, before the database is closed. */
    override fun close() {
        closed = true
        scope.cancel()
        wake.close()
        dispatcher.close()
        executor.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)
    }

    private companion object {
        const val HEAD = "head"
        const val TAIL = "tail"
        const val PEERS = 4
        const val MAX_INTRO_MS = 4 * 60_000L
        const val MAX_CREDITS_MS = 7 * 60_000L
    }
}
