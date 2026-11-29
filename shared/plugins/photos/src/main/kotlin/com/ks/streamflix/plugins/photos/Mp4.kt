package com.ks.streamflix.plugins.photos

import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The little of MP4 and QuickTime (ISO media) files the plugin reads: the date and size of a video,
 * and which of its bytes say more than picture and sound.
 */
internal object Mp4 {
    /** A box: its type, where it starts, where its content starts and where it ends. */
    data class Box(val type: String, val start: Long, val from: Long, val end: Long)

    /** Bytes [from] until [to] that are not sent as they are: sent as zeros, or as [text]. */
    data class Hidden(val from: Long, val to: Long, val text: ByteArray? = null)

    /** The boxes between [from] and [to]; throws when they do not add up. Under 8 bytes left over are no box. */
    fun boxes(f: RandomAccessFile, from: Long, to: Long): List<Box> = buildList {
        var at = from
        while (to - at >= 8) {
            if (size >= MAX_BOXES) throw IOException("too many boxes")
            f.seek(at)
            var length = f.readInt().toLong() and 0xFFFFFFFFL
            val type = String(ByteArray(4).also(f::readFully), Charsets.ISO_8859_1)
            var header = 8L
            if (length == 1L) {
                length = f.readLong()
                header = 16L
            } else if (length == 0L) {
                // The rest of the file; inside a box, a few zero bytes end the list.
                if (type == "\u0000\u0000\u0000\u0000") break
                length = to - at
            }
            if (length < header || length > to - at) throw IOException("broken box at $at")
            add(Box(type, at, at + header, at + length))
            at += length
        }
    }

    private fun RandomAccessFile.children(box: Box) = boxes(this, box.from, box.end)

    private fun RandomAccessFile.content(box: Box): ByteArray {
        if (box.end - box.from > MAX_TABLE) throw IOException("box too large")
        seek(box.from)
        return ByteArray((box.end - box.from).toInt()).also(::readFully)
    }

    private fun number(b: ByteArray, at: Int, size: Int = 4): Long = (0 until size).fold(0L) { v, i -> (v shl 8) or (b[at + i].toLong() and 255) }

    /** A track's handler: `vide`, `soun`, or something else (metadata, text, timecode). */
    private fun RandomAccessFile.handler(trak: Box): String? {
        val mdia = children(trak).firstOrNull { it.type == "mdia" } ?: return null
        val hdlr = children(mdia).firstOrNull { it.type == "hdlr" } ?: return null
        return content(hdlr).takeIf { it.size >= 12 }?.let { String(it, 8, 4, Charsets.ISO_8859_1) }
    }

    // ---- Date and size -----------------------------------------------------------------------------

    /**
     * When the video was filmed (the camera's local time where Apple writes it, else the creation
     * time, which is UTC) and its size as shown; empty when the file says nothing or cannot be read.
     */
    fun facts(file: Path, zone: ZoneId = ZoneId.systemDefault()): PhotoFacts {
        var facts = PhotoFacts()
        runCatching {
            RandomAccessFile(file.toFile(), "r").use { f ->
                val moov = boxes(f, 0, f.length()).first { it.type == "moov" }
                val children = f.children(moov)
                children.firstOrNull { it.type == "mvhd" }?.let { box ->
                    val b = f.content(box)
                    val seconds = if (b[0].toInt() == 1) number(b, 4, 8) else number(b, 4)
                    // Seconds since 1904; cameras without a clock write 0 or little more.
                    val unix = seconds - EPOCH_1904
                    if (unix > 0) facts = facts.copy(taken = LocalDateTime.ofInstant(Instant.ofEpochSecond(unix), zone))
                }
                runCatching {
                    children.firstOrNull { it.type == "meta" }?.let { appleDate(f, it) }?.let { facts = facts.copy(taken = it) }
                }
                val video = children.firstOrNull { it.type == "trak" && f.handler(it) == "vide" } ?: return@use
                val b = f.content(f.children(video).first { it.type == "tkhd" })
                // The matrix, then width and height as 16.16 numbers, end the box.
                val width = (number(b, b.size - 8) shr 16).toInt()
                val height = (number(b, b.size - 4) shr 16).toInt()
                val sideways = number(b, b.size - 44) == 0L && number(b, b.size - 28) == 0L
                if (width > 0 && height > 0) facts = facts.copy(width = width, height = height, orientation = if (sideways) 6 else 1)
            }
        }
        return facts
    }

    /** `com.apple.quicktime.creationdate`: `2024-03-15T14:22:01+0530`, kept as the local time it names. */
    private fun appleDate(f: RandomAccessFile, meta: Box): LocalDateTime? {
        // QuickTime's `meta` holds boxes at once; ISO's has four bytes of version and flags first.
        val children = runCatching { f.children(meta) }.getOrNull()?.takeIf { list -> list.any { it.type == "hdlr" } }
            ?: boxes(f, meta.from + 4, meta.end)
        val keys = f.content(children.firstOrNull { it.type == "keys" } ?: return null)
        var at = 8
        var index = 0
        for (i in 1..number(keys, 4).toInt()) {
            val size = number(keys, at).toInt()
            if (size < 8) return null
            if (String(keys, at + 8, size - 8) == "com.apple.quicktime.creationdate") index = i
            at += size
        }
        if (index == 0) return null
        val list = children.firstOrNull { it.type == "ilst" } ?: return null
        val item = f.children(list).firstOrNull { number(it.type.toByteArray(Charsets.ISO_8859_1), 0) == index.toLong() } ?: return null
        val data = f.content(f.children(item).first { it.type == "data" })
        return runCatching { LocalDateTime.parse(String(data, 8, 19)) }.getOrNull()?.takeIf { it.year >= 1971 }
    }

    // ---- What a played video leaves out ------------------------------------------------------------

    /**
     * Everything in [file] that is not needed to play its picture and sound, which is where a phone or
     * camera writes the place: user data, metadata and unknown boxes (renamed `free` and emptied),
     * every other track with its samples (location over time), spare space and bytes after the last
     * box. The file keeps its length and its picture and sound stay where they are. Throws when the
     * file cannot be understood well enough to be sure.
     */
    fun hidden(file: Path): List<Hidden> = RandomAccessFile(file.toFile(), "r").use { f ->
        val out = ArrayList<Hidden>()
        fun blank(box: Box) {
            out += Hidden(box.start + 4, box.start + 8, "free".toByteArray())
            out += Hidden(box.from, box.end)
        }
        var otherTracks = false
        fun clean(box: Box, depth: Int) {
            for (child in f.children(box)) {
                val kept = KEPT.getValue(box.type)
                when {
                    child.type == "trak" && box.type == "moov" && f.handler(child).let { it != "vide" && it != "soun" } -> {
                        otherTracks = true
                        out += samples(f, child)
                        blank(child)
                    }
                    child.type !in kept -> blank(child)
                    child.type in KEPT && depth < MAX_DEPTH -> clean(child, depth + 1)
                }
            }
        }
        val top = boxes(f, 0, f.length())
        // A compressed header ("cmov") would have to be emptied, leaving nothing to play.
        val moov = top.singleOrNull { it.type == "moov" } ?: throw IOException("no moov")
        if (f.children(moov).none { box -> box.type == "trak" }) throw IOException("no tracks")
        if (top.none { it.type == "ftyp" || it.type == "mdat" }) throw IOException("not a video")
        for (box in top) {
            when (box.type) {
                "ftyp", "mdat", "sidx", "styp", "mfra" -> Unit
                "moov", "moof" -> clean(box, 0)
                else -> blank(box)
            }
        }
        // In a fragmented file another track's samples lie in the fragments, which are not followed.
        if (otherTracks && top.any { it.type == "moof" }) throw IOException("metadata track in a fragmented file")
        val end = top.last().end
        if (end < f.length()) out += Hidden(end, f.length())
        out
    }

    /** Where [trak]'s samples lie, from its tables. */
    private fun samples(f: RandomAccessFile, trak: Box): List<Hidden> {
        fun child(of: Box, type: String) = f.children(of).firstOrNull { it.type == type }
        val stbl = child(trak, "mdia")?.let { child(it, "minf") }?.let { child(it, "stbl") } ?: throw IOException("track without tables")
        val tables = f.children(stbl).associateBy { it.type }
        fun table(type: String) = tables[type]?.let { f.content(it) }
        val offsets = table("stco")?.let { b -> List(number(b, 4).toInt()) { number(b, 8 + it * 4) } }
            ?: table("co64")?.let { b -> List(number(b, 4).toInt()) { number(b, 8 + it * 8, 8) } }
            ?: throw IOException("track without chunk places")
        if (offsets.isEmpty()) return emptyList()
        val sizes = table("stsz") ?: throw IOException("track without sample sizes")
        val each = number(sizes, 4)
        val count = number(sizes, 8)
        val runs = table("stsc") ?: throw IOException("track without sample runs")
        // (first chunk, samples in each chunk from there on)
        val starts = List(number(runs, 4).toInt()) { number(runs, 8 + it * 12) to number(runs, 12 + it * 12) }
        var sample = 0L
        var run = -1
        return offsets.mapIndexed { chunk, offset ->
            while (run + 1 < starts.size && starts[run + 1].first <= chunk + 1) run++
            val inChunk = if (run < 0) throw IOException("chunk without a run") else minOf(starts[run].second, count - sample)
            var length = each * inChunk
            if (each == 0L) for (i in 0 until inChunk) length += number(sizes, (12 + (sample + i) * 4).toInt())
            sample += inChunk
            if (offset < 0 || length < 0 || offset + length > f.length()) throw IOException("samples outside the file")
            Hidden(offset, offset + length)
        }
    }

    /** The boxes kept inside each box that is looked into; every other box there is emptied. */
    private val KEPT = mapOf(
        "moov" to setOf("mvhd", "trak", "mvex", "iods"),
        "trak" to setOf("tkhd", "tref", "edts", "mdia", "tapt", "load", "clip", "matt"),
        "mdia" to setOf("mdhd", "hdlr", "elng", "minf"),
        "minf" to setOf("vmhd", "smhd", "hdlr", "dinf", "stbl"),
        "moof" to setOf("mfhd", "traf"),
        "traf" to setOf("tfhd", "tfdt", "trun", "sbgp", "sgpd", "subs", "saiz", "saio", "senc"),
    )
    private const val EPOCH_1904 = 2_082_844_800L
    private const val MAX_DEPTH = 4
    private const val MAX_BOXES = 100_000
    private const val MAX_TABLE = 32L shl 20
}
