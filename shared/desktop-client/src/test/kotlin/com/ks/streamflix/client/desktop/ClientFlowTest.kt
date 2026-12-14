package com.ks.streamflix.client.desktop

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.DeviceProfile
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.OpenPairing
import kotlinx.serialization.encodeToString
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.client.PlayRequest
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.plugins.mediainfo.MediaInfoPlugin
import com.ks.streamflix.plugins.qrpairing.QrPairingPlugin
import com.ks.streamflix.plugins.subtitles.SubtitlesPlugin
import com.ks.streamflix.plugins.transcode.TranscodePlugin
import com.ks.streamflix.plugins.watchstate.WatchStatePlugin
import com.ks.streamflix.server.TestServer
import com.ks.utility.playbackengine.player.MediaRef
import com.ks.utility.playbackengine.player.PlaybackState
import com.ks.utility.playbackengine.player.PlaybackStatus
import com.ks.utility.playbackengine.player.PlayerError
import com.ks.utility.playbackengine.player.ServerPin
import com.ks.utility.playbackengine.vlc.VlcLocation
import com.ks.utility.playbackengine.vlc.VlcPlayerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Passes connections on to [target]; changing it puts another server at the same address. */
internal class Forwarder(@Volatile var target: Int) : AutoCloseable {
    private val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val open = CopyOnWriteArrayList<Socket>()
    val base = "https://127.0.0.1:${listener.localPort}"

    init {
        thread(isDaemon = true) {
            while (true) {
                val from = runCatching { listener.accept() }.getOrNull() ?: break
                val to = Socket("127.0.0.1", target)
                open += from; open += to
                for ((a, b) in listOf(from to to, to to from)) thread(isDaemon = true) {
                    runCatching { a.getInputStream().copyTo(b.getOutputStream()) }
                    runCatching { b.close() }
                }
            }
        }
    }

    /** Ends every connection, so the next request makes a new one. */
    fun cut() { open.forEach { runCatching { it.close() } }; open.clear() }
    override fun close() { listener.close(); cut() }
}

/**
 * The desktop client against the real server over its network listener: PIN pairing, the pinned
 * key on every API request, and, where FFmpeg and the bundled libVLC are there (else skipped),
 * playback through the engine: direct, remuxed, converted, with subtitles, and refused for another key.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClientFlowTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val apps = TestApps()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() = apps.release(main)

    private fun waitFor(what: String, ms: Long = 15_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }; Thread.sleep(20) }
    }

    private fun TestServer.openPairing(): String {
        // The owner is the first user.
        val answer = send(PairingApi.WINDOW, "POST", ApiV1.json.encodeToString(OpenPairing(1)))
        check(answer.statusCode() in 200..299) { "pairing window: ${answer.statusCode()} ${answer.body()}" }
        return ApiV1.json.parseToJsonElement(answer.body()).jsonObject.getValue("pin").jsonPrimitive.content
    }

    /** Skips the playback test, unless this run must have played (CI on macOS and Windows). */
    private fun skip(why: String) {
        check(System.getenv("STREAMFLIX_REQUIRE_PLAYBACK") == null) { "The playback test must run: $why" }
        println("Skipped: $why")
    }

    private fun engine(): VlcPlayerEngine {
        val vlc = File(System.getProperty("streamflix.test.vlc", ""))
        val locations = listOf(VlcLocation(File(vlc, "lib"), File(vlc, "plugins")), VlcLocation(vlc))
        // No sound from the test; video goes to memory, so no window opens.
        return VlcPlayerEngine.create(locations, listOf("--codec=avcodec,all", "--avcodec-hw=none", "--aout=dummy"))
    }

    private fun pairedClient(vm: AppViewModel, server: TestServer, address: String) {
        waitFor("connect screen") { vm.state.value.screen == Screen.Connect }
        vm.connect(address)
        waitFor("pairing screen (${vm.state.value.error})") { vm.state.value.screen == Screen.Pair }
        vm.pair(server.openPairing())
        waitFor("home (${vm.state.value.error})") { vm.state.value.screen == Screen.Home }
    }

    /** Phase 2, train B: the desktop client pairs from a pasted link, and pins the key the link names. */
    @Test fun pairsByAPastedLinkAndPinsTheServerItNames() {
        val plugin = QrPairingPlugin(true, addresses = { listOf("127.0.0.1") })
        TestServer(plugins = listOf(plugin)).use { server ->
            server.setupOwner()
            val service = plugin.service!!
            val link = service.link(runBlocking { service.open(1) }, server.server.identity.id, listOf("127.0.0.1:${server.ports.network}"))
            val settings = MemorySettings()
            val engine = engine()
            try {
                val vm = apps.keep(AppViewModel(DesktopClientHost("test", settings, engine, "Test computer"), clientPlugins(), trainB = true, qr = true))
                waitFor("connect screen") { vm.state.value.screen == Screen.Connect }
                vm.openPairingLink(link.encode(dev = false))
                assertEquals(Screen.PairLink::class, vm.state.value.screen::class)
                vm.pairByLink()
                // Home: this server has no profiles. Its library list came over the pinned connection.
                waitFor("home (${vm.state.value.error})") { vm.state.value.screen == Screen.Home }
                assertEquals(server.server.identity.id, settings.getString(SettingKeys.SERVER_ID))
                assertEquals("https://127.0.0.1:${server.ports.network}", settings.getString(SettingKeys.SERVER))
                assertTrue(settings.getString(SettingKeys.TOKEN)!!.startsWith(PairingApi.CREDENTIAL_PREFIX))
            } finally {
                engine.release()
            }
        }
    }

    @Test fun pairsByPinAndSendsNoRequestToAServerWithAnotherKey() = TestServer().use { first ->
        TestServer().use { other ->
            first.setupOwner(); other.setupOwner()
            Forwarder(first.ports.network).use { at ->
                val settings = MemorySettings()
                val engine = engine()
                val pinned = PinnedServer()
                val host = DesktopClientHost("test", settings, engine, "Test computer", server = pinned)
                val vm = apps.keep(AppViewModel(host, clientPlugins()))
                pairedClient(vm, first, at.base)
                assertEquals(first.server.identity.id, settings.getString(SettingKeys.SERVER_ID))
                val credential = settings.getString(SettingKeys.TOKEN)!!
                val client = StreamflixClient(host.transport, at.base, credential)
                runBlocking { client.libraries() }
                // Another server takes the address: a new connection is refused, and again later.
                at.target = other.ports.network
                at.cut()
                repeat(3) { runBlocking { assertFailsWith<ApiException> { client.libraries() }.also { assertEquals("client.error.unreachable", it.code) } } }
                // Plain http never leaves the client.
                runBlocking { assertFailsWith<ApiException> { StreamflixClient(host.transport, first.base).info() } }
                // The paired server again.
                at.target = first.ports.network
                at.cut()
                runBlocking { client.libraries() }
                // A client that starts with that pairing refuses the other server from its first request.
                val restarted = PinnedServer().apply { pin(first.server.identity.id) }
                runBlocking { assertFailsWith<ApiException> { StreamflixClient(restarted.transport, other.networkBase, credential).info() } }
                engine.release()
            }
        }
    }

    @Test fun playsDirectRemuxedAndConvertedThroughTheEngineOnThePinnedKeyOnly() {
        val ff = Ffmpeg.locate()
        if (ff.ffmpeg == null || ff.ffprobe == null) return skip("no FFmpeg")
        val engine = engine()
        if (engine.state.value.error == PlayerError.EngineMissing) return skip("no bundled libVLC (run bundleVlc first)")
        val media = Files.createTempDirectory("sf-media")
        runBlocking {
            ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "testsrc2=size=640x360:rate=25", "-f", "lavfi", "-i", "sine=frequency=440",
                "-t", "90", "-c:v", "libx264", "-preset", "ultrafast", "-g", "50", "-pix_fmt", "yuv420p", "-c:a", "ac3",
                "-y", media.resolve("Film (2020).mkv").toString()))
        }
        Files.writeString(media.resolve("Film (2020).en.srt"), (0 until 90).joinToString("") { i ->
            "${i + 1}\n00:%02d:%02d,000 --> 00:%02d:%02d,900\nLine $i\n\n".format(i / 60, i % 60, i / 60, i % 60)
        })
        val plugins = listOf(WatchStatePlugin(), MediaInfoPlugin(ff), SubtitlesPlugin(ff), TranscodePlugin(ff))
        TestServer(plugins = plugins).use { server ->
            TestServer().use { other ->
                server.setupOwner(); other.setupOwner()
                runBlocking { server.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { server.server.libraries.scan(it.id) } }
                var profile: DeviceProfile? = null
                lateinit var host: DesktopClientHost
                host = DesktopClientHost("test", MemorySettings(), engine, "Test computer", profile = { profile ?: desktopProfile(engine) })
                val vm = apps.keep(AppViewModel(host, clientPlugins()))
                pairedClient(vm, server, server.networkBase)
                val film = vm.state.value.rows.single().items.single()

                fun playing(): PlayRequest {
                    waitFor("player (${vm.state.value.error})") { vm.state.value.screen is Screen.Playing }
                    return (vm.state.value.screen as Screen.Playing).request
                }
                fun await(what: String, test: (PlaybackState) -> Boolean) =
                    waitFor("$what; state ${engine.state.value}", 45_000) { test(engine.state.value) }

                /** The player screen's part, without a window. */
                fun run(request: PlayRequest, from: Long, then: (PlayerController, () -> Unit) -> Unit) {
                    val controller = PlayerController(engine, request, host.screen,
                        { p, d -> vm.playbackProgress(film, p, d) }, { p, d -> vm.playbackStopped(film, p, d) },
                        { problem, p -> vm.playbackFailed(film, p, problem) }, { _, _ -> })
                    controller.start()
                    // Long enough for the engine to give up on a stream that never starts (30 s) and the retry.
                    waitFor("playing ${request.url}; state ${engine.state.value}", 90_000) {
                        controller.tick()
                        engine.state.value.let { it.status == PlaybackStatus.Playing && it.positionMs > from + 1_500 && it.durationMs > 80_000 && it.hasVideo }
                    }
                    then(controller) { controller.tick() }
                }
                fun seeks(controller: PlayerController) {
                    controller.seekTo(60_000)
                    await("seek forward") { it.status == PlaybackStatus.Playing && it.positionMs in 59_000..75_000 }
                    controller.seekTo(10_000)
                    await("seek back") { it.status == PlaybackStatus.Playing && it.positionMs in 9_000..25_000 }
                }

                // Direct: the file itself, the sign-in header, AC-3 audio, the server's subtitle.
                vm.openItem(film)
                waitFor("subtitle choice") { vm.state.value.screen is Screen.Detail }
                Thread.sleep(1_000)
                vm.play(film)
                var request = playing()
                assertTrue(request.url.endsWith("/stream"), request.url)
                assertEquals(setOf(server.server.identity.id), request.serverPins)
                assertEquals(1, request.subtitles.size)
                run(request, 0) { controller, tick ->
                    controller.showSubtitle(request.subtitles.single())
                    waitFor("subtitle track; ${engine.state.value}") { tick(); engine.state.value.subtitleTracks.isNotEmpty() }
                    seeks(controller)
                    controller.setSpeed(1.5f)
                    controller.exit()
                }
                waitFor("detail again") { vm.state.value.screen is Screen.Detail }

                // Remux: a device that does not open MKV gets the streams in HLS.
                profile = desktopProfile(engine).let { it.copy(containers = it.containers - "mkv") }
                vm.play(film)
                request = playing()
                assertTrue(request.hls, "remuxed")
                run(request, 0) { controller, _ -> seeks(controller); controller.exit() }
                waitFor("detail again") { vm.state.value.screen is Screen.Detail }

                // Conversion: no H.264 either would not play, so ask as after a failure.
                profile = desktopProfile(engine).let { it.copy(videoCodecs = listOf("vp9")) }
                vm.play(film, 30_000)
                request = playing()
                assertTrue(request.hls, "converted")
                run(request, 30_000) { controller, _ -> controller.exit() }
                waitFor("detail again") { vm.state.value.screen is Screen.Detail }
                profile = null

                // Another key: refused by the engine, for the direct file and at another server's address.
                vm.play(film)
                request = playing()
                val before = engine.state.value
                engine.open(MediaRef(request.url, "wrong key", setOf(ServerPin("0".repeat(64))), request.headers))
                await("refusal (was $before)") { it.media?.title == "wrong key" && it.status == PlaybackStatus.Error }
                assertEquals(PlayerError.Untrusted, engine.state.value.error)
                val elsewhere = request.url.replace(server.networkBase, other.networkBase)
                engine.open(MediaRef(elsewhere, "other server", request.serverPins.map(::ServerPin).toSet(), request.headers))
                await("refusal") { it.media?.title == "other server" && it.status == PlaybackStatus.Error }
                assertEquals(PlayerError.Untrusted, engine.state.value.error)
            }
        }
        engine.release()
    }
}
