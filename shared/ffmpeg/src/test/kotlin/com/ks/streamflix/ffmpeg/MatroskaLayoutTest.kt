package com.ks.streamflix.ffmpeg

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Synthetic Matroska files, byte by byte: no real media (SF-075). */
class MatroskaLayoutTest {
    private fun id(v: Long): ByteArray = when {
        v > 0xFFFFFF -> byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        v > 0xFFFF -> byteArrayOf((v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        v > 0xFF -> byteArrayOf((v shr 8).toByte(), v.toByte())
        else -> byteArrayOf(v.toByte())
    }
    private fun size(n: Long): ByteArray = ByteArray(8).also { b -> b[0] = 0x01; for (i in 1..7) b[i] = (n shr (8 * (7 - i))).toByte() }
    private fun el(idv: Long, data: ByteArray) = id(idv) + size(data.size.toLong()) + data
    private fun el(idv: Long, vararg children: ByteArray) = el(idv, children.fold(ByteArray(0)) { a, b -> a + b })

    private val header = el(0x1A45DFA3, el(0x4282, "matroska".toByteArray()))
    private val info = el(0x1549A966, el(0x2AD7B1, byteArrayOf(0x0F, 0x42, 0x40)))
    private val tracks = el(0x1654AE6B, el(0xAE, el(0xD7, byteArrayOf(1))))
    private val cluster = el(0x1F43B675, el(0xE7, byteArrayOf(0)), el(0xA3, ByteArray(64)))
    private val seekHead = el(0x114D9B74, el(0x4DBB, el(0x53AB, id(0x1654AE6B)), el(0x53AC, ByteArray(8))))
    private val void = el(0xEC, ByteArray(32))

    private fun file(vararg segment: ByteArray, unknownSegmentSize: Boolean = false): Path {
        val body = segment.fold(ByteArray(0)) { a, b -> a + b }
        val seg = if (unknownSegmentSize) id(0x18538067) + byteArrayOf(0x01, -1, -1, -1, -1, -1, -1, -1) + body else el(0x18538067, body)
        return Files.createTempFile("layout", ".mkv").also { Files.write(it, header + seg) }
    }

    // issue: SF-075
    @Test fun tracksAfterTheClustersAreFound() {
        // As the owner's file: SeekHead, Void, Info, Void, Clusters..., Tracks.
        assertTrue(MatroskaLayout.tracksAfterClusters(file(seekHead, void, info, void, cluster, cluster, tracks)))
        assertTrue(MatroskaLayout.tracksAfterClusters(file(info, cluster, tracks, unknownSegmentSize = true)))
        // No track list at all before the media.
        assertTrue(MatroskaLayout.tracksAfterClusters(file(info, cluster)))
    }

    // issue: SF-075
    @Test fun normalFilesAndOtherFilesAreNotFlagged() {
        assertFalse(MatroskaLayout.tracksAfterClusters(file(seekHead, void, info, tracks, cluster, cluster)))
        assertFalse(MatroskaLayout.tracksAfterClusters(file(info, tracks, cluster, unknownSegmentSize = true)))
        // Not Matroska, empty, cut short, missing.
        val mp4 = Files.createTempFile("layout", ".mp4").also { Files.write(it, byteArrayOf(0, 0, 0, 0x18) + "ftypisom".toByteArray() + ByteArray(64)) }
        assertFalse(MatroskaLayout.tracksAfterClusters(mp4))
        assertFalse(MatroskaLayout.tracksAfterClusters(Files.createTempFile("layout", ".mkv")))
        val cut = Files.createTempFile("layout", ".mkv").also { Files.write(it, (header + el(0x18538067, info, void)).copyOf(header.size + 20)) }
        assertFalse(MatroskaLayout.tracksAfterClusters(cut))
        assertFalse(MatroskaLayout.tracksAfterClusters(Path.of("/nonexistent/sf-075.mkv")))
    }

    // issue: SF-075
    @Test fun onlyTheHeadersBeforeTheFirstClusterAreRead() {
        // A Cluster said to hold 4 GB, of which the file has none: its header decides, its data is never read.
        val big = Files.createTempFile("layout", ".mkv")
        Files.write(big, header + id(0x18538067) + byteArrayOf(0x01, -1, -1, -1, -1, -1, -1, -1) + info + id(0x1F43B675) + size(4_000_000_000))
        assertTrue(MatroskaLayout.tracksAfterClusters(big))
    }
}
