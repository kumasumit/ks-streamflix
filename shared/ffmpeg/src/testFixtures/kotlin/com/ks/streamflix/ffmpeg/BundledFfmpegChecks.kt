package com.ks.streamflix.ffmpeg

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Checks an FFmpeg build bundled in a desktop app (gradle/bundled-ffmpeg.gradle.kts) does what the
 * server needs, with nothing but itself: no GPL parts, a working H.264 encoder that is not libx264,
 * probing, keyframes, chapters, audio samples, HLS in fragmented MP4 with AAC (as the transcode plugin makes it), a poster
 * frame as JPEG, and text subtitles to WebVTT. The desktop modules' tests run it on the copy they bundle.
 */
object BundledFfmpegChecks {
    fun run(dir: File, windows: Boolean) {
        val exe = if (windows) ".exe" else ""
        val ff = Ffmpeg.locate(env = mapOf("PATH" to ""), windows = windows, bundled = dir.path)
        assertEquals(File(dir, "ffmpeg$exe"), ff.ffmpeg, "the bundled ffmpeg is found")
        assertEquals(File(dir, "ffprobe$exe"), ff.ffprobe, "the bundled ffprobe is found")
        assertTrue(File(dir, "LICENSE.txt").isFile && File(dir, "SOURCE.txt").isFile, "the licence and the source note travel with it")

        val config = output(listOf(ff.ffmpeg!!.path, "-hide_banner", "-buildconf"))
        assertFalse("--enable-gpl" in config || "--enable-nonfree" in config || "libx264" in config, "LGPL only:\n$config")

        // The software fallback must really be in the bundled build: it encodes without any hardware.
        val os = if (windows) "Windows" else "Mac OS X"
        val listed = output(listOf(ff.ffmpeg!!.path, "-hide_banner", "-encoders"))
        val software = Ffmpeg.chooseEncoder(os, listed) { it.software && encodesRaw(ff.ffmpeg!!, it) }
        assertNotNull(software, "a software H.264 encoder of the bundle works; encoders: ${listed.lines().filter { "h264" in it }}")
        assertTrue("h264_qsv" !in listed && "libx264" !in listed, "no encoder is built that the server does not use")
        val encoder = ff.h264Encoder
        assertTrue(encoder.isNotEmpty(), "an encoder is chosen")

        val work = Files.createTempDirectory("bundled-ffmpeg").toFile()
        // Two seconds of video (raw grey frames on stdin) and of silence, encoded as the server would.
        val pcm = File(work, "silence.pcm").apply { writeBytes(ByteArray(48_000 * 2 * 2 * 2)) }
        val clip = File(work, "clip.mp4")
        val encode = ProcessBuilder(
            ff.ffmpeg.path, "-hide_banner", "-v", "error", "-f", "rawvideo", "-pix_fmt", "yuv420p", "-s", "320x240", "-r", "25", "-i", "-",
            "-f", "s16le", "-ar", "48000", "-ac", "2", "-i", pcm.path, "-c:v", encoder, *ff.videoEncoder!!.options.toTypedArray(), "-c:a", "aac", "-shortest", clip.path,
        ).redirectErrorStream(true).start()
        encode.outputStream.use { out -> repeat(50) { i -> out.write(ByteArray(320 * 240 * 3 / 2) { (i * 4).toByte() }) } }
        val encodeLog = encode.inputStream.readAllBytes().decodeToString()
        assertTrue(encode.waitFor(60, TimeUnit.SECONDS) && encode.exitValue() == 0, "encoding failed: $encodeLog")

        val info = runBlocking { ff.probe(1, clip.toPath()) }
        assertNotNull(info, "ffprobe reads the clip")
        assertEquals("h264", info.video?.codec)
        assertEquals("aac", info.audio.firstOrNull()?.codec)
        assertTrue(runBlocking { ff.keyframes(clip.toPath()) }.orEmpty().isNotEmpty(), "keyframes are listed")

        // HLS with fragmented MP4, as the transcode plugin asks for it.
        val hls = File(work, "hls").apply { mkdirs() }
        val made = runBlocking {
            ff.ffmpegOutput(listOf("-i", clip.path, "-map", "0:v:0", "-map", "0:a:0", "-c:v", encoder, "-c:a", "aac", "-ac", "2",
                "-f", "hls", "-hls_time", "1", "-hls_playlist_type", "event", "-hls_segment_type", "fmp4", "-hls_fmp4_init_filename", "init.mp4",
                "-hls_segment_filename", Ffmpeg.path(File(hls, "seg_%05d.m4s").path), Ffmpeg.path(File(hls, "index.m3u8").path)))
        }
        assertNotNull(made, "HLS failed")
        assertTrue(File(hls, "init.mp4").length() > 0 && (hls.listFiles()?.count { it.name.endsWith(".m4s") } ?: 0) >= 1,
            "init segment and media segments; found: ${hls.listFiles()?.joinToString { "${it.name} (${it.length()})" }}")

        // Chapters, and the sound as plain samples, as the playback-marks plugin reads them.
        val titles = File(work, "chapters.txt").apply { writeText(";FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=1000\ntitle=Intro\n") }
        val chaptered = File(work, "chaptered.mp4")
        assertNotNull(runBlocking {
            ff.ffmpegOutput(listOf("-i", clip.path, "-i", titles.path, "-map_metadata", "1", "-map_chapters", "1", "-c", "copy", "-y", Ffmpeg.path(chaptered.path)))
        }, "chapters are written")
        assertEquals(listOf("Intro"), runBlocking { ff.chapters(chaptered.toPath()) }?.map { it.title })
        val samples = runBlocking {
            ff.ffmpegOutput(listOf("-i", clip.path, "-map", "0:a:0", "-ac", "1", "-ar", "8000", "-c:a", "pcm_s16le", "-f", "s16le", "-"))
        }
        assertTrue((samples?.size ?: 0) > 8_000, "audio as 16-bit samples: ${samples?.size}")

        // One frame as a poster-shaped JPEG, as the frame-posters plugin takes it.
        val still = File(work, "poster.jpg")
        runBlocking {
            ff.ffmpegOutput(listOf("-ss", "1", "-i", clip.path, "-an", "-sn", "-frames:v", "1",
                "-vf", "crop=w='min(iw,ih*2/3)':h='min(ih,iw*3/2)',scale=w='min(780,iw)':h=-2:out_range=pc,format=yuvj420p",
                "-c:v", "mjpeg", "-q:v", "3", "-f", "image2", "-update", "1", "-y", Ffmpeg.path(still.path)))
        }
        assertTrue(still.length() > 0, "a poster frame is written")
        // A HEIC photo (stored in tiles, as phones store them) is read whole; only macOS can make one here.
        if (!windows) {
            val large = File(work, "large.jpg")
            output(listOf(ff.ffmpeg!!.path, "-nostdin", "-v", "error", "-i", Ffmpeg.path(still.path), "-vf", "scale=2048:1536", "-frames:v", "1", "-f", "image2", "-update", "1", "-y", Ffmpeg.path(large.path)))
            val heic = File(work, "large.heic")
            output(listOf("/usr/bin/sips", "-s", "format", "heic", large.path, "--out", heic.path))
            val back = File(work, "back.jpg")
            output(listOf(ff.ffmpeg!!.path, "-nostdin", "-v", "error", "-i", Ffmpeg.path(heic.path), "-frames:v", "1", "-c:v", "mjpeg", "-f", "image2", "-update", "1", "-y", Ffmpeg.path(back.path)))
            assertEquals(2048 to 1536, javax.imageio.ImageIO.read(back).let { it.width to it.height }, "the whole HEIC picture, not one tile")
        }

        // A text subtitle to WebVTT, as the subtitles plugin serves it.
        val srt = File(work, "sub.srt").apply { writeText("1\n00:00:00,500 --> 00:00:01,500\nNamaste\n") }
        val vtt = runBlocking { ff.ffmpegOutput(listOf("-i", srt.path, "-f", "webvtt", "-")) }?.decodeToString().orEmpty()
        assertTrue(vtt.startsWith("WEBVTT") && "Namaste" in vtt, "WebVTT: $vtt")
    }

    private fun output(command: List<String>): String {
        val p = ProcessBuilder(command).redirectErrorStream(true).start()
        val text = p.inputStream.readAllBytes().decodeToString()
        p.waitFor(30, TimeUnit.SECONDS)
        return text
    }

    private fun encodesRaw(exe: File, candidate: Ffmpeg.H264Encoder): Boolean {
        val p = ProcessBuilder(listOf(exe.path, "-hide_banner", "-v", "error", "-f", "rawvideo", "-pix_fmt", "yuv420p", "-s", "256x144", "-r", "25",
            "-i", "-", "-frames:v", "5", "-c:v", candidate.name) + candidate.options + listOf("-f", "null", "-")).redirectErrorStream(true).start()
        runCatching { p.outputStream.use { o -> repeat(5) { o.write(ByteArray(256 * 144 * 3 / 2)) } } }
        val log = p.inputStream.readAllBytes().decodeToString()
        val ok = p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0
        if (!ok) println("${candidate.name} ${candidate.options}: ${log.take(400)}")
        return ok
    }
}
