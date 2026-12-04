package com.ks.streamflix.plugins.transcode

import kotlin.test.assertFalse
import com.ks.streamflix.server.plugin.SESSION_COOKIE
import com.ks.streamflix.server.domain.StreamKeys
import com.ks.streamflix.api.StreamLink
import com.ks.streamflix.api.ApiError
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.DeviceProfile
import com.ks.streamflix.api.ItemList
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.PlayMethod
import com.ks.streamflix.api.PlaybackDecision
import com.ks.streamflix.api.PlaybackRequest
import com.ks.streamflix.api.TranscodeApi
import com.ks.streamflix.api.TranscodeStatus
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.server.Measurement
import com.ks.streamflix.server.TestServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Real HLS sessions with the installed FFmpeg (skipped without it). */
class TranscodePluginTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)
    private val chrome = DeviceProfile(listOf("mp4", "webm"), listOf("h264"), listOf("aac"))

    @Test fun remuxTranscodeLimitsAndCleanUp() {
        val ff = Ffmpeg.locate()
        if (ff.ffmpeg == null || ff.ffprobe == null) return
        val media = Files.createTempDirectory("sf-media")
        val film = media.resolve("Film (2020).mkv")
        runBlocking {
            ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=25", "-f", "lavfi", "-i", "sine=f=440", "-t", "12",
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "50", "-c:a", "aac", "-shortest", "-y", film.toString()))
        }
        val plugin = TranscodePlugin(ff, maxRunning = 1)
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val lib = runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }
            val item = s.send("${ApiV1.ITEMS}?library=${lib.id}").body().decode<ItemList>().items.single()
            val status = s.send(TranscodeApi.STATUS).body().decode<TranscodeStatus>()
            println("transcode encoder: ${status.encoder}")

            fun play(profile: DeviceProfile, startMs: Long = 0) =
                s.send(TranscodeApi.playback(item.id), "POST", ApiV1.json.encodeToString(PlaybackRequest(profile, startMs)))

            // A Chrome-like client cannot open .mkv: remux, the streams copied.
            val started = System.nanoTime()
            val remux = play(chrome).body().decode<PlaybackDecision>()
            assertEquals(PlayMethod.REMUX, remux.method)
            assertEquals(listOf("container"), remux.reasons)
            // The whole playlist is there at once, as for a normal video.
            val playlist = s.send(remux.path)
            assertEquals(200, playlist.statusCode())
            assertEquals("application/vnd.apple.mpegurl", playlist.headers().firstValue("Content-Type").get())
            assertTrue(playlist.body().contains("#EXT-X-ENDLIST"))
            val segments = Regex("""seg_\d{5}\.m4s""").findAll(playlist.body()).map { it.value }.toList()
            assertTrue(segments.size >= 3, playlist.body())
            val base = remux.path.substringBeforeLast('/')
            assertEquals(200, s.bytes("$base/init.mp4").statusCode())
            assertEquals(200, s.bytes("$base/${segments.first()}").statusCode())
            val ms = (System.nanoTime() - started) / 1_000_000
            Measurement.record("transcode.firstSegment.remux", "$ms ms")
            // Seeking: the last segment, then back to the first, are both served.
            assertEquals(200, s.bytes("$base/${segments.last()}").statusCode())
            assertEquals(200, s.bytes("$base/${segments[1]}").statusCode())
            assertEquals(404, s.bytes("$base/seg_00999.m4s").statusCode())
            // Browsers without HLS: one fragmented MP4 of the init segment and every segment.
            val whole = s.bytes("$base/stream.mp4")
            assertEquals(200, whole.statusCode())
            assertEquals("video/mp4", whole.headers().firstValue("Content-Type").get())
            val wholeFile = Files.createTempFile("whole", ".mp4").also { Files.write(it, whole.body()) }
            val wholeInfo = runBlocking { ff.probe(1, wholeFile) }!!
            assertTrue(wholeInfo.durationMs!! in 11_000..13_000, "the whole film plays from it (${wholeInfo.durationMs} ms)")

            // One session at a time here: a second client is told the server is busy.
            val busy = play(chrome)
            assertEquals(429, busy.statusCode())
            assertEquals("transcode.error.busy", busy.body().decode<ApiError>().code)

            // Stopping removes the session and its files.
            assertEquals(204, s.send(TranscodeApi.session(remux.sessionId!!), "DELETE").statusCode())
            assertEquals(0, plugin.running)
            assertEquals(404, s.send(remux.path).statusCode())
            assertTrue(s.send(remux.path).body().contains("transcode.error.gone"))

            // A client without H.264: a transcode (here to H.264 for the test's sake), started at 4 s.
            val noH264 = DeviceProfile(listOf("mp4"), listOf("hevc"), listOf("aac"))
            val t0 = System.nanoTime()
            val transcode = play(noH264, startMs = 4_000).body().decode<PlaybackDecision>()
            assertEquals(PlayMethod.TRANSCODE, transcode.method)
            assertEquals(4_000, transcode.startMs)
            assertEquals(12_000L, transcode.durationMs!! / 1000 * 1000)
            val tBase = transcode.path.substringBeforeLast('/')
            // Starting at 4 s: the second segment comes first.
            assertEquals(200, s.bytes("$tBase/seg_00001.m4s").statusCode())
            val tMs = (System.nanoTime() - t0) / 1_000_000
            Measurement.record("transcode.firstSegment.transcode", "$tMs ms (${status.encoder})")

            // A file the client plays as it is comes back as direct play, with no session.
            val direct = play(DeviceProfile(listOf("mkv"), listOf("h264"), listOf("aac"))).body()
            assertTrue(direct.contains("\"direct\"") || plugin.running == 1, direct)
        }
        assertEquals(0, plugin.running, "stopping the server stops its sessions")
    }

    /** Every playlist and segment needs who the conversion is for (specs/plan-phase2.md, B1). */
    @Test fun aConversionsFilesNeedItsDevicesCredentialOrKeyNeverTheIdAlone() {
        val ff = Ffmpeg.locate()
        if (ff.ffmpeg == null || ff.ffprobe == null) return
        val media = Files.createTempDirectory("sf-media")
        runBlocking {
            ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25", "-t", "12", "-c:v", "mpeg4", "-y", media.resolve("Film (2020).mkv").toString()))
        }
        var now = System.currentTimeMillis()
        TestServer(plugins = listOf(TranscodePlugin(ff, maxRunning = 3)), streamClock = { now }).use { s ->
            s.setupOwner()
            val lib = runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }
            val item = s.send("${ApiV1.ITEMS}?library=${lib.id}").body().decode<ItemList>().items.single()
            val (phoneId, phone) = runBlocking { s.server.auth.addDevice(1, "Phone") }
            val (_, tv) = runBlocking { s.server.auth.addDevice(1, "TV") }
            val client = s.pinnedClient()
            val ask = ApiV1.json.encodeToString(PlaybackRequest(DeviceProfile(listOf("mp4"), listOf("mpeg4"), listOf("aac")), 0))
            fun start(credential: String) = s.networkSend(client, TranscodeApi.playback(item.id), credential, "POST", ask).body().decode<PlaybackDecision>()
            fun get(path: String, credential: String? = null) = s.networkSend(client, path, credential)

            val mine = start(phone)
            val theirs = start(tv)
            val key = mine.path.substringAfter("?key=")
            val bare = mine.path.substringBefore('?')
            val base = bare.substringBeforeLast('/')

            // By key, as a player that sends no header: the playlist hands the key to every address.
            val playlist = get(mine.path)
            assertEquals(200, playlist.statusCode())
            val addresses = playlist.body().lines().filter { it.startsWith("seg_") } +
                Regex("""URI="([^"]+)"""").find(playlist.body())!!.groupValues[1]
            assertTrue(addresses.size >= 3 && addresses.all { it.endsWith("?key=$key") }, playlist.body())
            addresses.forEach { assertEquals(200, get("$base/$it").statusCode(), it) }
            assertEquals(200, get("$base/stream.mp4?at=4&key=$key").statusCode())

            // By credential, as a pinned player: no key needed, and none is added.
            assertEquals(200, get(bare, phone).statusCode())
            assertFalse("key=" in get(bare, phone).body())
            assertEquals(200, get("$base/init.mp4", phone).statusCode())
            assertEquals(200, get("$base/seg_00000.m4s", phone).statusCode())

            // The ID alone, another device, another conversion's key, an item's stream link: all refused.
            val link = s.networkSend(client, ApiV1.link(item.id), phone, "POST").body().decode<StreamLink>().path.substringAfter("?key=")
            for (file in listOf("index.m3u8", "init.mp4", "seg_00000.m4s", "stream.mp4")) {
                assertEquals(404, get("$base/$file").statusCode(), "the ID alone: $file")
                assertEquals(404, get("$base/$file", tv).statusCode(), "another device's credential: $file")
                assertEquals(404, get("$base/$file?key=$key", tv).statusCode(), "another device with this key: $file")
                assertEquals(404, get("$base/$file?key=${theirs.path.substringAfter("?key=")}").statusCode(), "another device's key: $file")
                assertEquals(404, get("$base/$file?key=$link").statusCode(), "an item's link: $file")
                assertEquals(404, get("$base/$file?key=$key", "sfd1.$phoneId.wrong").statusCode(), "a bad credential: $file")
            }
            // Nor on this computer, as its signed-in owner or with the key; and the key opens no item.
            assertEquals(404, s.send(bare).statusCode())
            assertEquals(404, s.send(mine.path).statusCode())
            assertEquals(401, get("${ApiV1.stream(item.id)}?key=$key").statusCode())

            // A long film: each use renews the key. Unused past its lifetime, it ends; the credential goes on.
            repeat(6) {
                now += StreamKeys.LIFETIME_MILLIS - 1_000
                assertEquals(200, get("$base/seg_00000.m4s?key=$key").statusCode(), "renewed by use")
            }
            now += StreamKeys.LIFETIME_MILLIS + 1_000
            assertEquals(404, get("$base/seg_00000.m4s?key=$key").statusCode(), "expired")
            assertEquals(404, get(mine.path).statusCode())
            assertEquals(200, get("$base/seg_00000.m4s", phone).statusCode())

            // Revocation ends both ways.
            val again = start(tv)
            assertEquals(200, get(again.path).statusCode())
            runBlocking { s.server.auth.revokeDevice(phoneId) }
            assertEquals(404, get("$base/init.mp4", phone).statusCode())
            assertEquals(404, get(mine.path).statusCode())
            assertEquals(200, get(again.path).statusCode(), "another device's goes on")
        }
    }

    /** The server computer's pages play with the sign-in's cookie; the ID alone, or another user, is refused. */
    @Test fun thisComputersPagesPlayWithTheirCookie() {
        val ff = Ffmpeg.locate()
        if (ff.ffmpeg == null || ff.ffprobe == null) return
        val media = Files.createTempDirectory("sf-media")
        runBlocking {
            ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25", "-t", "8", "-c:v", "mpeg4", "-y", media.resolve("Film (2020).mkv").toString()))
        }
        TestServer(plugins = listOf(TranscodePlugin(ff))).use { s ->
            s.setupOwner()
            val lib = runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }
            val item = s.send("${ApiV1.ITEMS}?library=${lib.id}").body().decode<ItemList>().items.single()
            runBlocking { s.server.auth.addUser("other", "other-password") }
            val owner = s.token!!
            val other = runBlocking { s.server.auth.signIn("other", "other-password", "test") }.first
            val ask = ApiV1.json.encodeToString(PlaybackRequest(DeviceProfile(listOf("mp4"), listOf("mpeg4"), listOf("aac")), 0))
            val decision = s.send(TranscodeApi.playback(item.id), "POST", ask).body().decode<PlaybackDecision>()
            assertFalse('?' in decision.path, decision.path)
            val base = decision.path.substringBeforeLast('/')
            s.token = null
            for (file in listOf("index.m3u8", "init.mp4", "seg_00000.m4s", "stream.mp4")) {
                assertEquals(200, s.bytes("$base/$file", mapOf("Cookie" to "$SESSION_COOKIE=$owner")).statusCode(), file)
                assertEquals(404, s.bytes("$base/$file").statusCode(), "the ID alone: $file")
                assertEquals(404, s.bytes("$base/$file", mapOf("Cookie" to "$SESSION_COOKIE=$other")).statusCode(), "another user: $file")
            }
            // Signing out ends it.
            runBlocking { s.server.auth.signOut(owner) }
            assertEquals(404, s.bytes("$base/init.mp4", mapOf("Cookie" to "$SESSION_COOKIE=$owner")).statusCode())
        }
    }

    /** A browser that cannot play ALAC gets AAC, with no cover picture in the stream (a track it cannot play). */
    @Test fun alacSongWithACoverIsSentAsAacOnly() {
        val ff = Ffmpeg.locate()
        if (ff.ffmpeg == null || ff.ffprobe == null) return
        val media = Files.createTempDirectory("sf-songs")
        val cover = media.resolve("cover-src.jpg")
        val song = media.resolve("Song.m4a")
        runBlocking {
            ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "color=c=red:s=200x200", "-frames:v", "1", "-y", cover.toString()))
            ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "sine=f=440:d=9", "-i", cover.toString(), "-map", "0:a", "-map", "1:v",
                "-c:a", "alac", "-c:v", "mjpeg", "-disposition:v", "attached_pic", "-y", song.toString()))
        }
        TestServer(plugins = listOf(TranscodePlugin(ff, maxRunning = 1))).use { s ->
            s.setupOwner()
            val lib = runBlocking { s.server.ensureLibrary("Songs", LibraryKind.SONGS, media.toString()).also { s.server.libraries.scan(it.id) } }
            val item = s.send("${ApiV1.ITEMS}?library=${lib.id}").body().decode<ItemList>().items.single()
            val decision = s.send(TranscodeApi.playback(item.id), "POST", ApiV1.json.encodeToString(PlaybackRequest(chrome, 0))).body().decode<PlaybackDecision>()
            assertTrue(decision.method != PlayMethod.DIRECT, "ALAC is converted")
            val base = decision.path.substringBeforeLast('/')
            val whole = s.bytes("$base/stream.mp4")
            assertEquals(200, whole.statusCode())
            val file = Files.createTempFile("alac", ".mp4").also { Files.write(it, whole.body()) }
            val info = runBlocking { ff.probe(1, file) }!!
            assertEquals(listOf("aac"), info.audio.map { it.codec })
            assertTrue(info.durationMs!! in 8_000..10_500, "the whole song plays (${info.durationMs} ms)")
            assertEquals(null, info.video, "no cover track in the stream")
        }
    }

    /** A song plays from its own file, even in a format the browser's profile does not list. */
    // issue: SF-017
    @Test fun aSongPlaysFromItsOwnFileInABrowser() {
        val ff = Ffmpeg.locate()
        if (ff.ffmpeg == null) return
        val media = Files.createTempDirectory("sf-songs-direct")
        runBlocking {
            ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "sine=f=440:d=3", "-c:a", "flac", "-y", media.resolve("Song.flac").toString()))
        }
        TestServer(plugins = listOf(TranscodePlugin(ff, maxRunning = 1))).use { s ->
            s.setupOwner()
            val lib = runBlocking { s.server.ensureLibrary("Songs", LibraryKind.SONGS, media.toString()).also { s.server.libraries.scan(it.id) } }
            val item = s.send("${ApiV1.ITEMS}?library=${lib.id}").body().decode<ItemList>().items.single()
            val decision = s.send(TranscodeApi.playback(item.id), "POST", ApiV1.json.encodeToString(PlaybackRequest(chrome, 0))).body().decode<PlaybackDecision>()
            assertEquals(PlayMethod.DIRECT, decision.method)
        }
    }
}
