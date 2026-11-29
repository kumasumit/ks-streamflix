package com.ks.streamflix.plugins.photos

import com.ks.streamflix.server.domain.DomainException
import io.ktor.http.ContentType
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import java.io.RandomAccessFile
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A photo library's videos as they are played: the file's own bytes, with everything but picture and
 * sound blanked on the way ([Mp4.hidden]), whatever the location setting says, as the pictures sent
 * for photos never carry a location either (specs/plan-songs-photos.md, SP6 and SP9). Nothing is
 * written to disk, the length stays, and seeking works as with the file itself.
 */
internal class CleanVideos {
    private data class Plan(val size: Long, val modified: Long, val hidden: List<Mp4.Hidden>)

    private val plans = ConcurrentHashMap<Path, Plan>()

    /** [file] ready to send; refused when it cannot be cleaned for sure. */
    suspend fun content(file: Path, type: ContentType): OutgoingContent = withContext(Dispatchers.IO) {
        val size = file.fileSize()
        val modified = file.getLastModifiedTime().toMillis()
        val plan = plans[file]?.takeIf { it.size == size && it.modified == modified } ?: run {
            val hidden = runCatching { merged(Mp4.hidden(file)) }
                .getOrElse { throw DomainException("photos.error.videoNotClean", DomainException.Kind.FORBIDDEN) }
            if (plans.size >= MAX_PLANS) plans.clear()
            Plan(size, modified, hidden).also { plans[file] = it }
        }
        CleanContent(file, type, plan.size, plan.hidden)
    }

    /** In order, runs of zeros joined, and the new box names last so they win over zeros. */
    private fun merged(hidden: List<Mp4.Hidden>): List<Mp4.Hidden> {
        val zeros = ArrayList<Mp4.Hidden>()
        for (next in hidden.filter { it.text == null && it.to > it.from }.sortedBy { it.from }) {
            val last = zeros.lastOrNull()
            if (last != null && next.from <= last.to) zeros[zeros.lastIndex] = Mp4.Hidden(last.from, maxOf(last.to, next.to))
            else zeros += next
        }
        return zeros + hidden.filter { it.text != null }.sortedBy { it.from }
    }

    private class CleanContent(
        private val file: Path,
        override val contentType: ContentType,
        override val contentLength: Long,
        private val hidden: List<Mp4.Hidden>,
    ) : OutgoingContent.ReadChannelContent() {
        override fun readFrom(): ByteReadChannel = read(0, contentLength - 1)

        override fun readFrom(range: LongRange): ByteReadChannel = read(range.first, range.last)

        private fun read(first: Long, last: Long): ByteReadChannel = CoroutineScope(Dispatchers.IO).writer {
            // The runs of zeros do not overlap, so their ends are in order too.
            val names = hidden.indexOfFirst { it.text != null }.let { if (it < 0) hidden.size else it }
            RandomAccessFile(file.toFile(), "r").use { f ->
                f.seek(first)
                val buffer = ByteArray(BUFFER)
                var at = first
                while (at <= last) {
                    val count = f.read(buffer, 0, minOf(BUFFER.toLong(), last - at + 1).toInt())
                    if (count <= 0) break
                    val end = at + count
                    var low = 0
                    var high = names
                    while (low < high) {
                        val middle = (low + high) / 2
                        if (hidden[middle].to <= at) low = middle + 1 else high = middle
                    }
                    var i = low
                    while (i < names && hidden[i].from < end) {
                        buffer.fill(0, (maxOf(at, hidden[i].from) - at).toInt(), (minOf(end, hidden[i].to) - at).toInt())
                        i++
                    }
                    for (n in names until hidden.size) {
                        val patch = hidden[n]
                        for (b in maxOf(at, patch.from) until minOf(end, patch.to)) buffer[(b - at).toInt()] = patch.text!![(b - patch.from).toInt()]
                    }
                    channel.writeFully(buffer, 0, count)
                    at = end
                }
            }
        }.channel
    }

    private companion object {
        const val BUFFER = 64 * 1024
        const val MAX_PLANS = 64
    }
}
