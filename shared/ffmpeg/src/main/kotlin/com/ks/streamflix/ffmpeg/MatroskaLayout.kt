package com.ks.streamflix.ffmpeg

import java.io.RandomAccessFile
import java.nio.file.Path

/**
 * Where a Matroska / WebM file keeps its track list. Some muxers write the Tracks element after
 * all the Clusters (found through a SeekHead at the end); libVLC and FFmpeg follow the SeekHead,
 * Media3 (the Android and Google TV player) does not and never creates decoders (SF-075).
 *
 * Only element headers before the first Cluster are read: a few reads, never the whole file.
 */
object MatroskaLayout {
    private const val EBML = 0x1A45DFA3L
    private const val SEGMENT = 0x18538067L
    private const val TRACKS = 0x1654AE6BL
    private const val CLUSTER = 0x1F43B675L

    /** Top-level elements read before giving up (a normal file has fewer than ten before its first Cluster). */
    private const val MAX_ELEMENTS = 4096

    /**
     * True when [file] is Matroska or WebM and its first Cluster comes before any Tracks element.
     * False for every other file, a normal Matroska file, and anything that cannot be read.
     */
    fun tracksAfterClusters(file: Path): Boolean = runCatching {
        RandomAccessFile(file.toFile(), "r").use { f -> check(f) }
    }.getOrDefault(false)

    private fun check(f: RandomAccessFile): Boolean {
        val length = f.length()
        if (length < 4) return false
        f.seek(0)
        if (readId(f) != EBML) return false
        val headerSize = readSize(f) ?: return false
        f.seek(f.filePointer + headerSize)
        if (readId(f) != SEGMENT) return false
        val segmentSize = readSize(f)
        val end = if (segmentSize == null) length else minOf(length, f.filePointer + segmentSize)
        repeat(MAX_ELEMENTS) {
            if (f.filePointer >= end) return false
            when (readId(f)) {
                TRACKS -> return false
                CLUSTER -> return true
                null -> return false
            }
            // Another element before the media: skip it. An unknown size there cannot be skipped.
            val size = readSize(f) ?: return false
            f.seek(f.filePointer + size)
        }
        return false
    }

    /** An element ID (1 to 4 bytes, marker kept), or null when it is not one. */
    private fun readId(f: RandomAccessFile): Long? {
        val first = f.read()
        if (first <= 0) return null
        val len = Integer.numberOfLeadingZeros(first) - 23
        if (len !in 1..4) return null
        var id = first.toLong()
        repeat(len - 1) { val b = f.read(); if (b < 0) return null; id = (id shl 8) or b.toLong() }
        return id
    }

    /** An element's data size (1 to 8 bytes, marker removed), or null when unknown or not one. */
    private fun readSize(f: RandomAccessFile): Long? {
        val first = f.read()
        if (first <= 0) return null
        val len = Integer.numberOfLeadingZeros(first) - 23
        if (len !in 1..8) return null
        var value = (first and (0xFF shr len)).toLong()
        var allOnes = value == (0xFF shr len).toLong()
        repeat(len - 1) {
            val b = f.read(); if (b < 0) return null
            if (b != 0xFF) allOnes = false
            value = (value shl 8) or b.toLong()
        }
        return if (allOnes) null else value
    }
}
