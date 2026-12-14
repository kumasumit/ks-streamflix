package com.ks.streamflix.plugins.transcode

import com.ks.streamflix.api.ApiError
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.DeviceProfile
import com.ks.streamflix.api.ItemList
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.PlayMethod
import com.ks.streamflix.api.PlaybackDecision
import com.ks.streamflix.api.PlaybackRequest
import com.ks.streamflix.api.TranscodeApi
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.ffmpeg.MatroskaLayout
import com.ks.streamflix.server.TestServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A Matroska file whose Tracks element comes after all its Clusters (SF-075): Media3 (Android,
 * Google TV) never finds its tracks, so the server remuxes it for them; libVLC (desktop) plays it
 * as it is. The files are made here (synthetic picture and tone), never real media.
 */
class LateTracksTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)
    /** As the Android and Google TV apps send it: .mkv is listed, late tracks are not. */
    private val android = DeviceProfile(listOf("mp4", "mkv", "webm"), listOf("h264", "hevc"), listOf("aac", "ac3", "eac3"), maxHeight = 1080)
    /** As the desktop client (libVLC) sends it. */
    private val desktop = android.copy(lateMatroskaTracks = true)

    // ---- A small EBML writer ---------------------------------------------------------------------

    private fun idBytes(v: Long): ByteArray = when {
        v > 0xFFFFFF -> byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        v > 0xFFFF -> byteArrayOf((v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        v > 0xFF -> byteArrayOf((v shr 8).toByte(), v.toByte())
        else -> byteArrayOf(v.toByte())
    }
    private fun size8(n: Long) = ByteArray(8).also { b -> b[0] = 0x01; for (i in 1..7) b[i] = (n shr (8 * (7 - i))).toByte() }
    private fun el(id: Long, data: ByteArray) = idBytes(id) + size8(data.size.toLong()) + data
    private fun uint8(n: Long) = ByteArray(8) { i -> (n shr (8 * (7 - i))).toByte() }

    /** A top-level element of a file: its ID and all its bytes, header included. */
    private class Element(val id: Long, val bytes: ByteArray)

    /** [file]'s EBML header bytes and the Segment's children. */
    private fun read(file: Path): Pair<ByteArray, List<Element>> {
        val b = Files.readAllBytes(file)
        var p = 0
        fun vint(keepMarker: Boolean): Long {
            val first = b[p].toInt() and 0xFF
            val len = Integer.numberOfLeadingZeros(first) - 23
            var v = (if (keepMarker) first else first and (0xFF shr len)).toLong()
            for (i in 1 until len) v = (v shl 8) or (b[p + i].toLong() and 0xFF)
            p += len
            return v
        }
        vint(true); val headerSize = vint(false); p += headerSize.toInt()
        val header = b.copyOf(p)
        check(vint(true) == 0x18538067L)
        val segSize = vint(false)
        val end = if (segSize == (1L shl 56) - 1 || p + segSize > b.size) b.size else (p + segSize).toInt()
        val out = mutableListOf<Element>()
        while (p < end) {
            val start = p
            val id = vint(true)
            val size = vint(false)
            p += size.toInt()
            out += Element(id, b.copyOfRange(start, p))
        }
        return header to out
    }

    /**
     * Rewrites [src] as the owner's file is laid out: SeekHead, Info, every Cluster, then Tracks,
     * which only the SeekHead points to (no Cues, so FFmpeg's seeking reads the Clusters).
     */
    private fun withTracksAtTheEnd(src: Path, dst: Path) {
        val (header, elements) = read(src)
        val info = elements.single { it.id == 0x1549A966L }.bytes
        val tracks = elements.single { it.id == 0x1654AE6BL }.bytes
        val clusters = elements.filter { it.id == 0x1F43B675L }.map { it.bytes }
        val media = ByteArrayOutputStream().apply { write(info); clusters.forEach { write(it) } }.toByteArray()
        fun seekHead(pos: Long) = el(0x114D9B74, el(0x4DBB, el(0x53AB, idBytes(0x1654AE6B)) + el(0x53AC, uint8(pos))))
        val head = seekHead(0)
        val body = seekHead(head.size.toLong() + media.size) + media + tracks
        Files.write(dst, header + el(0x18538067, body))
    }

    /** A file that only looks like Matroska with late tracks (headers, no real media). */
    private fun fakeLateMkv(dst: Path) {
        val info = el(0x1549A966, el(0x2AD7B1, byteArrayOf(0x0F, 0x42, 0x40)))
        val cluster = el(0x1F43B675, el(0xE7, byteArrayOf(0)))
        val tracks = el(0x1654AE6B, el(0xAE, el(0xD7, byteArrayOf(1))))
        Files.write(dst, el(0x1A45DFA3, el(0x4282, "matroska".toByteArray())) + el(0x18538067, info + cluster + tracks))
    }

    private fun TestServer.onlyItem(media: Path): Long {
        setupOwner()
        val lib = runBlocking { server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { server.libraries.scan(it.id) } }
        return send("${ApiV1.ITEMS}?library=${lib.id}").body().decode<ItemList>().items.single().id
    }

    private fun TestServer.play(id: Long, profile: DeviceProfile, startMs: Long = 0) =
        send(TranscodeApi.playback(id), "POST", ApiV1.json.encodeToString(PlaybackRequest(profile, startMs)))

    // issue: SF-075
    @Test fun withFfmpegAndroidGetsARemuxThatSeeksAndDesktopPlaysTheFile() {
        val ff = Ffmpeg.locate()
        if (ff.ffmpeg == null || ff.ffprobe == null) return
        val work = Files.createTempDirectory("sf-075-src")
        val media = Files.createTempDirectory("sf-075")
        val normal = work.resolve("normal.mkv")
        runBlocking {
            ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "testsrc2=size=640x320:rate=25", "-f", "lavfi", "-i", "sine=f=440", "-t", "12",
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "50", "-c:a", "aac", "-shortest", "-y", normal.toString()))
        }
        if (!Files.exists(normal) || Files.size(normal) == 0L) return // an FFmpeg without libx264 (the bundled LGPL build)
        val late = media.resolve("Film (2020).mkv")
        withTracksAtTheEnd(normal, late)
        assertTrue(!MatroskaLayout.tracksAfterClusters(normal))
        assertTrue(MatroskaLayout.tracksAfterClusters(late))
        val info = runBlocking { ff.probe(1, late) }!!
        assertTrue(info.tracksAfterClusters, "probe stores the layout with the media info")
        assertEquals("h264", info.video?.codec, "FFmpeg follows the SeekHead to the tracks")

        TestServer(plugins = listOf(TranscodePlugin(ff, maxRunning = 2))).use { s ->
            val id = s.onlyItem(media)
            // Desktop (libVLC): the file itself.
            assertEquals(PlayMethod.DIRECT, s.play(id, desktop).body().decode<PlaybackDecision>().method)
            // Android / Google TV: the streams copied into HLS, every segment there; seeking and resume work.
            val remux = s.play(id, android, startMs = 6_000).body().decode<PlaybackDecision>()
            assertEquals(PlayMethod.REMUX, remux.method)
            assertEquals(listOf("layout"), remux.reasons)
            assertTrue(remux.startMs in 0..6_000, "resume starts at a segment holding 6 s (${remux.startMs})")
            val playlist = s.send(remux.path).body()
            val segments = Regex("""seg_\d{5}\.m4s""").findAll(playlist).map { it.value }.toList()
            assertTrue(segments.size >= 2, playlist)
            val base = remux.path.substringBeforeLast('/')
            assertEquals(200, s.bytes("$base/init.mp4").statusCode())
            assertEquals(200, s.bytes("$base/${segments.last()}").statusCode())
            assertEquals(200, s.bytes("$base/${segments.first()}").statusCode())
            val whole = s.bytes("$base/stream.mp4")
            assertEquals(200, whole.statusCode())
            val out = Files.createTempFile("sf-075", ".mp4").also { Files.write(it, whole.body()) }
            val got = runBlocking { ff.probe(2, out) }!!
            assertEquals("h264", got.video?.codec, "copied, not re-encoded")
            assertEquals(listOf("aac"), got.audio.map { it.codec })
            assertTrue(got.durationMs!! in 11_000..13_000, "the whole film (${got.durationMs} ms)")
        }
    }

    // issue: SF-075
    @Test fun withoutFfmpegAndroidIsToldItCannotPlayInsteadOfHanging() {
        val media = Files.createTempDirectory("sf-075-noff")
        fakeLateMkv(media.resolve("Film (2020).mkv"))
        TestServer(plugins = listOf(TranscodePlugin(Ffmpeg(null, null)))).use { s ->
            val id = s.onlyItem(media)
            val refused = s.play(id, android)
            assertEquals(409, refused.statusCode())
            assertEquals("transcode.error.noFfmpeg", refused.body().decode<ApiError>().code)
            // The desktop client still gets the file; nothing crashed.
            assertEquals(PlayMethod.DIRECT, s.play(id, desktop).body().decode<PlaybackDecision>().method)
        }
    }

    // issue: SF-075
    @Test fun withoutFfmpegANormalMkvStillPlaysDirectOnAndroid() {
        val media = Files.createTempDirectory("sf-075-normal")
        val info = el(0x1549A966, el(0x2AD7B1, byteArrayOf(0x0F, 0x42, 0x40)))
        val tracks = el(0x1654AE6B, el(0xAE, el(0xD7, byteArrayOf(1))))
        val cluster = el(0x1F43B675, el(0xE7, byteArrayOf(0)))
        Files.write(media.resolve("Film (2020).mkv"), el(0x1A45DFA3, el(0x4282, "matroska".toByteArray())) + el(0x18538067, info + tracks + cluster))
        TestServer(plugins = listOf(TranscodePlugin(Ffmpeg(null, null)))).use { s ->
            assertEquals(PlayMethod.DIRECT, s.play(s.onlyItem(media), android).body().decode<PlaybackDecision>().method)
        }
    }
}
