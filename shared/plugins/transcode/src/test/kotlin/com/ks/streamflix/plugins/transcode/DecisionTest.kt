package com.ks.streamflix.plugins.transcode

import com.ks.streamflix.api.AudioStream
import com.ks.streamflix.api.DeviceProfile
import com.ks.streamflix.api.MediaInfo
import com.ks.streamflix.api.PlayMethod
import com.ks.streamflix.api.SubtitleStream
import com.ks.streamflix.api.VideoStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DecisionTest {
    private val tv = DeviceProfile(listOf("mp4", "mkv", "webm"), listOf("h264", "hevc"), listOf("aac", "ac3", "eac3"), maxHeight = 1080)
    private val chrome = DeviceProfile(listOf("mp4", "webm"), listOf("h264", "vp9", "av1"), listOf("aac", "mp3", "opus"))
    private fun info(v: String = "h264", h: Int = 1080, a: String = "aac", subs: List<SubtitleStream> = emptyList(), bitrate: Long? = 8_000_000) =
        MediaInfo(1, 60_000, null, bitrate, VideoStream(v, h * 16 / 9, h), listOf(AudioStream(1, a, 2, default = true)), subs)

    @Test fun directWhenEverythingFits() =
        assertEquals(PlayMethod.DIRECT, Decision.plan(info(), "mkv", tv).method)

    @Test fun theViewersAudioIsTheOneUsed() {
        val two = info().copy(audio = listOf(AudioStream(1, "aac", 2, "hin", default = true), AudioStream(2, "dts", 6, "eng")))
        assertEquals(1, Decision.plan(two, "mkv", tv).audioIndex)
        // Chosen, though the client cannot play it: the stream is remuxed with that one, as AAC.
        val chosen = Decision.plan(two, "mkv", tv, audioStreamIndex = 2)
        assertEquals(PlayMethod.REMUX, chosen.method)
        assertEquals(2, chosen.audioIndex)
        assertFalse(chosen.copyAudio)
        // A stream the file does not have: the default.
        assertEquals(1, Decision.plan(two, "mkv", tv, audioStreamIndex = 9).audioIndex)
    }

    // issue: SF-075
    @Test fun mkvWithTracksAfterItsClustersIsRemuxedForAndroidAndPlayedDirectOnDesktop() {
        val late = info().copy(tracksAfterClusters = true)
        // Android / Google TV (Media3), and every client that does not say it can: the streams copied into HLS.
        val android = Decision.plan(late, "mkv", tv)
        assertEquals(PlayMethod.REMUX, android.method)
        assertEquals(listOf("layout"), android.reasons)
        assertTrue(android.copyVideo && android.copyAudio, "no re-encode")
        // The desktop client (libVLC) opens it as it is.
        assertEquals(PlayMethod.DIRECT, Decision.plan(late, "mkv", tv.copy(lateMatroskaTracks = true)).method)
        // A normal file still plays direct on Android.
        assertEquals(PlayMethod.DIRECT, Decision.plan(info(), "mkv", tv).method)
        // A browser that cannot open .mkv at all: remuxed for the container, as before.
        assertEquals(listOf("container"), Decision.plan(late, "mkv", chrome).reasons)
    }

    @Test fun remuxWhenOnlyTheContainerDoesNotFit() {
        val p = Decision.plan(info(), "mkv", chrome)
        assertEquals(PlayMethod.REMUX, p.method)
        assertEquals(listOf("container"), p.reasons)
        assertTrue(p.copyVideo && p.copyAudio)
    }

    @Test fun aSongsCoverIsNotSentAndAlacBecomesAac() {
        // A song: audio only (its cover is not a video stream), ALAC which a browser cannot play.
        val alac = MediaInfo(1, 200_000, "mov,mp4,m4a,3gp,3g2,mj2", 900_000, null, listOf(AudioStream(0, "alac", 2, default = true)), emptyList())
        val p = Decision.plan(alac, "m4a", chrome)
        assertEquals(PlayMethod.REMUX, p.method)
        assertTrue(p.audioOnly)
        assertFalse(p.copyAudio)
        val args = Decision.ffmpegArgs(p, "in.m4a", 0, 0.0, "/tmp/s", "libx264")
        assertTrue("-vn" in args)
        assertFalse(args.any { it.startsWith("0:v") || it == "-c:v" })
        assertEquals("aac", args[args.indexOf("-c:a") + 1])
        // A film is not audio only.
        assertFalse(Decision.plan(info(), "mkv", chrome).audioOnly)
    }

    @Test fun remuxTurnsUnplayableAudioIntoAac() {
        val p = Decision.plan(info(a = "dts"), "mkv", tv)
        assertEquals(PlayMethod.REMUX, p.method)
        assertTrue(p.copyVideo)
        assertFalse(p.copyAudio)
    }

    @Test fun transcodeForCodecHeightOrBitrate() {
        assertEquals(PlayMethod.TRANSCODE, Decision.plan(info(v = "hevc"), "mp4", chrome).method)
        val big = Decision.plan(info(h = 2160), "mkv", tv)
        assertEquals(PlayMethod.TRANSCODE, big.method)
        assertEquals(1080, big.scaleToHeight)
        assertEquals(8_000_000, big.videoBitrate)
        assertEquals(listOf("bitrate"), Decision.plan(info(bitrate = 200_000_000), "mkv", tv).reasons)
    }

    @Test fun pictureSubtitlesAreBurnedIn() {
        val pgs = SubtitleStream(3, "hdmv_pgs_subtitle", "eng")
        val p = Decision.plan(info(subs = listOf(pgs)), "mkv", tv, burnSubtitleIndex = 3)
        assertEquals(PlayMethod.TRANSCODE, p.method)
        assertEquals(3, p.burnSubtitleIndex)
        val args = Decision.ffmpegArgs(p, "in.mkv", 22, 88.0, "/tmp/s", "libx264")
        assertEquals(listOf("-ss", "88.000", "-i", "in.mkv"), args.take(4))
        assertTrue(args.containsAll(listOf("-output_ts_offset", "88.000", "-start_number", "22")))
        assertTrue(args.contains("[0:v:0][0:3]overlay,format=yuv420p[v]"))
        assertTrue(args.containsAll(listOf("-c:v", "libx264", "-hls_segment_type", "fmp4")))
        // A text track index is not burned in.
        assertEquals(PlayMethod.DIRECT, Decision.plan(info(subs = listOf(SubtitleStream(3, "subrip"))), "mkv", tv, burnSubtitleIndex = 3).method)
    }

    @Test fun afterAFailureTheFileIsConverted() {
        val chrome = DeviceProfile(listOf("mp4"), listOf("h264"), listOf("aac"))
        assertEquals(PlayMethod.DIRECT, Decision.plan(info(), "mp4", chrome).method)
        val plan = Decision.plan(info(), "mp4", chrome, convert = true)
        assertEquals(PlayMethod.TRANSCODE, plan.method)
        assertTrue(!plan.copyVideo && !plan.copyAudio)
        assertEquals(listOf("failed"), plan.reasons)
    }

    @Test fun remuxCopiesWithoutReencoding() {
        val args = Decision.ffmpegArgs(Decision.plan(info(), "mkv", chrome), "in.mkv", 0, 0.0, "/tmp/s", "h264_videotoolbox")
        assertTrue(args.containsAll(listOf("-c:v", "copy", "-c:a", "copy")))
        assertFalse("-ss" in args)
    }

    @Test fun segmentsAndThePlaylist() {
        // A transcode cuts every 4 s; the last segment is shorter.
        assertEquals(listOf(0.0, 4.0, 8.0), Decision.segmentStarts(10.0, null))
        // A remux cuts at the first keyframe at least 4 s after the last cut.
        assertEquals(listOf(0.0, 4.2, 9.0), Decision.segmentStarts(12.0, listOf(0.0, 2.0, 4.2, 6.0, 8.1, 9.0, 11.99)))
        val playlist = Decision.playlist(listOf(0.0, 4.0, 8.0), 10.0)
        assertTrue(playlist.contains("#EXT-X-PLAYLIST-TYPE:VOD") && playlist.trimEnd().endsWith("#EXT-X-ENDLIST"))
        assertTrue(playlist.contains("#EXT-X-MAP:URI=\"init.mp4\""))
        assertEquals(listOf("4.000", "4.000", "2.000"), Regex("#EXTINF:([0-9.]+),").findAll(playlist).map { it.groupValues[1] }.toList())
        assertTrue(playlist.contains("seg_00002.m4s"))
    }
}
