package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.ServerInfo
import com.ks.streamflix.client.net.HttpResponse
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.plugin.SearchPage
import com.ks.streamflix.client.plugin.SearchPlugin
import com.ks.streamflix.client.plugin.WatchStatePlugin as WatchStateClient
import com.ks.streamflix.client.plugin.searchItems
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.plugins.watchstate.WatchStatePlugin
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The apps' whole flow against a real server: connect, sign in, browse, play, resume. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppFlowTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private val apps = TestApps()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() = apps.release(main)

    private class TestHost(override val settings: SettingsStore, var played: String? = null, override val isTv: Boolean = false) : PlatformHost {
        override val transport: HttpTransport = UrlConnectionTransport()
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = true
        override suspend fun discover() = emptyList<FoundServer>()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, com.ks.streamflix.client.playback.Viewer) -> Unit) = Unit
        override fun openExternally(url: String): Boolean { played = url; return true }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }
            Thread.sleep(20)
        }
    }

    @Test fun aServerOfAnotherApiVersionSaysWhichSideToUpdate() {
        for ((version, trainA, expected) in listOf(
            Triple(ApiV1.VERSION + 1, true, "client.error.updateApp"),
            Triple(ApiV1.VERSION - 1, true, "client.error.updateServer"),
            Triple(ApiV1.VERSION + 1, false, "client.error.version"),
        )) {
            // A server that answers only its information, with another API version.
            val other = object : HttpTransport {
                override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?) = HttpResponse(
                    200, ApiV1.json.encodeToString(ServerInfo.serializer(), ServerInfo("test", "9.9.9", version, setupNeeded = false)).encodeToByteArray(),
                )
            }
            fun app(settings: SettingsStore) =
                apps.keep(AppViewModel(object : PlatformHost by TestHost(settings) { override val transport = other }, emptyList(), trainA = trainA))

            // Choosing the server.
            val vm = app(MemorySettings())
            waitFor("connect screen") { vm.state.value.screen == Screen.Connect }
            vm.connect("http://127.0.0.1:9")
            waitFor(expected) { vm.state.value.error == expected }
            assertEquals(Screen.Connect, vm.state.value.screen)

            // A server updated after this app signed in: said at the next start, still signed in.
            if (!trainA) continue
            val saved = MemorySettings().apply { putString(SettingKeys.SERVER, "http://127.0.0.1:9"); putString(SettingKeys.TOKEN, "kept") }
            val again = app(saved)
            waitFor("$expected at start") { again.state.value.error == expected && again.state.value.screen == Screen.Home }
            assertEquals("kept", saved.getString(SettingKeys.TOKEN))
        }
    }

    @Test fun anEpisodesPageStepsToItsNeighboursAndTicksWatched() = TestServer(plugins = listOf(WatchStatePlugin())).use { s ->
        s.setupOwner()
        val media = mediaFolder("Show/Season 01/Show S01E01.mp4" to 1000, "Show/Season 01/Show S01E02.mp4" to 1001)
        runBlocking { s.server.ensureLibrary("Series", LibraryKind.SHOWS, media.toString()).also { s.server.libraries.scan(it.id) } }
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
        val vm = apps.keep(AppViewModel(TestHost(settings), listOf(WatchStateClient())))
        waitFor("home") { vm.state.value.screen == Screen.Home }
        val (one, two) = vm.state.value.rows.single().items.sortedBy { it.episode }
        vm.openItem(one)
        waitFor("the first episode's page") { vm.state.value.nextEpisode?.id == two.id && vm.state.value.watched == false }
        assertEquals(null, vm.state.value.previousEpisode)

        vm.setWatched(one, true)
        waitFor("ticked") { vm.state.value.watched == true }
        vm.setWatched(one, false)
        waitFor("cleared") { vm.state.value.watched == false }

        vm.openEpisode(two)
        waitFor("the second episode's page") { vm.state.value.previousEpisode?.id == one.id && vm.state.value.nextEpisode == null }
        assertEquals(two.id, (vm.state.value.screen as Screen.Detail).item.id)
        // Back goes where it went before the step, not to the episode before.
        vm.back()
        assertEquals(Screen.Home, vm.state.value.screen)
    }

    // issue: SF-010
    @Test fun thePlayersEpisodesAndSearch() = TestServer(plugins = listOf(WatchStatePlugin())).use { s ->
        s.setupOwner()
        val media = mediaFolder("Show/Season 01/Show S01E01.mp4" to 1000, "Show/Season 01/Show S01E02.mp4" to 1001)
        runBlocking { s.server.ensureLibrary("Series", LibraryKind.SHOWS, media.toString()).also { s.server.libraries.scan(it.id) } }
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
        val vm = apps.keep(AppViewModel(TestHost(settings), listOf(WatchStateClient(), SearchPlugin())))
        waitFor("home") { vm.state.value.screen == Screen.Home }
        val (one, two) = vm.state.value.rows.single().items.sortedBy { it.episode }

        vm.openItem(one)
        vm.play(one, 0)
        waitFor("the first episode playing") { (vm.state.value.screen as? Screen.Playing)?.request?.next?.id == two.id }
        vm.skipTo(one, two, 5_000, 100_000)
        waitFor("the second episode playing") { (vm.state.value.screen as? Screen.Playing)?.item?.id == two.id }
        assertEquals(null, (vm.state.value.screen as Screen.Playing).request.next)
        // And back again, to where the first one was left.
        assertEquals(one.id, (vm.state.value.screen as Screen.Playing).request.previous?.id)
        vm.skipTo(two, one, 2_000, 100_000)
        // An episode the player moves to starts at its beginning.
        waitFor("the first episode again") { (vm.state.value.screen as? Screen.Playing)?.let { it.item.id == one.id && it.request.startMs == 0L } == true }
        vm.skipTo(one, two, 5_000, 100_000)
        waitFor("the second episode again") { (vm.state.value.screen as? Screen.Playing)?.item?.id == two.id }

        // Back from the player, then search from the page it was played from.
        vm.playbackStopped(two, 6_000, 100_000)
        // The page under the player followed it, with its neighbours.
        waitFor("the second episode's page") { vm.state.value.screen is Screen.Detail && vm.state.value.previousEpisode?.id == one.id }
        vm.openSearch()
        val page = (vm.state.value.screen as Screen.Page).page as SearchPage
        waitFor("the lists") { page.items?.size == 2 }
        assertEquals(listOf(one.id, two.id), searchItems(page.items!!, " show ").map { it.id })
        assertEquals(emptyList(), searchItems(page.items!!, "nothing here"))
        assertEquals(emptyList(), searchItems(page.items!!, "  "))
        vm.back()
        assertEquals(two.id, (vm.state.value.screen as Screen.Detail).item.id)

    }

    @Test fun connectSignInBrowsePlayResume() = TestServer(plugins = listOf(WatchStatePlugin())).use { s ->
        s.setupOwner()
        val media = mediaFolder("The Long Road (2019).mp4" to 1000, "Quiet Hills (2008).mkv" to 1000)
        runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }

        val settings = MemorySettings()
        val host = TestHost(settings)
        val vm = apps.keep(AppViewModel(host, listOf(WatchStateClient())))
        waitFor("connect screen") { vm.state.value.screen == Screen.Connect }

        vm.connect("127.0.0.1:1") // nothing listens there
        waitFor("unreachable error") { vm.state.value.error == "client.error.unreachable" }

        vm.connect(s.base)
        waitFor("sign-in screen") { vm.state.value.screen == Screen.SignIn }
        assertEquals("test", vm.state.value.serverName)

        vm.signIn("owner", "wrong-pass")
        waitFor("wrong password") { vm.state.value.error == "auth.error.wrong" }
        vm.signIn("owner", "secret-pass")
        waitFor("home") { vm.state.value.screen == Screen.Home }
        assertEquals(listOf("Quiet Hills", "The Long Road"), vm.state.value.rows.single().items.map { it.title })
        assertTrue(settings.getString(SettingKeys.TOKEN) != null, "the session is remembered")

        val film = vm.state.value.rows.single().items.last()
        vm.openItem(film)
        waitFor("detail") { vm.state.value.screen is Screen.Detail }
        vm.play(film)
        waitFor("player") { vm.state.value.screen is Screen.Playing }
        val playing = vm.state.value.screen as Screen.Playing
        assertEquals("${s.base}/api/v1/items/${film.id}/stream", playing.request.url)
        assertTrue(playing.request.headers["Authorization"]!!.startsWith("Bearer "))

        // The player stops at 1:40 of 10:00: the watch-state plugin saves it, and Resume offers it.
        vm.playbackStopped(film, 100_000, 600_000)
        waitFor("Resume on the detail page") { vm.state.value.screen is Screen.Detail && vm.state.value.resumeMs == 100_000L }
        vm.back()
        waitFor("home again") { vm.state.value.screen == Screen.Home }
        vm.openItem(film)
        waitFor("resume position") { vm.state.value.resumeMs == 100_000L }

        // A new start of the app goes straight to the home screen with the saved session.
        val again = apps.keep(AppViewModel(TestHost(settings), listOf(WatchStateClient())))
        waitFor("home on restart") { again.state.value.screen == Screen.Home }

        // A server that cannot be reached at start: still signed in, on the home screen, to try again.
        val away = MemorySettings().apply {
            putString(SettingKeys.SERVER, "http://127.0.0.1:1"); putString(SettingKeys.TOKEN, "kept")
        }
        val offline = apps.keep(AppViewModel(TestHost(away), emptyList()))
        waitFor("home with the error") { offline.state.value.screen == Screen.Home && offline.state.value.error == "client.error.unreachable" }
        assertEquals("kept", away.getString(SettingKeys.TOKEN))

        vm.signOut()
        waitFor("signed out") { vm.state.value.screen == Screen.SignIn && settings.getString(SettingKeys.TOKEN) == null }
    }

    @Test fun postersDetailsAndChosenSubtitles() = TestServer(plugins = listOf(com.ks.streamflix.plugins.localmetadata.LocalMetadataPlugin(), com.ks.streamflix.plugins.subtitles.SubtitlesPlugin())).use { s ->
        s.setupOwner()
        val media = java.nio.file.Files.createTempDirectory("sf-media")
        val own = media.resolve("Quiet Hills (2008)").also { java.nio.file.Files.createDirectories(it) }
        java.nio.file.Files.write(own.resolve("qh.mp4"), ByteArray(1000))
        javax.imageio.ImageIO.write(java.awt.image.BufferedImage(400, 600, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpg", own.resolve("poster.jpg").toFile())
        java.nio.file.Files.writeString(own.resolve("movie.nfo"), "<movie><plot>Hills, quietly.</plot></movie>")
        java.nio.file.Files.writeString(own.resolve("qh.hi.forced.srt"), "1\n00:00:00,000 --> 00:00:01,000\nनमस्ते\n")
        runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }

        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
        val metadata = com.ks.streamflix.client.plugin.MetadataPlugin()
        val subtitles = com.ks.streamflix.client.plugin.SubtitlesPlugin()
        val vm = apps.keep(AppViewModel(TestHost(settings), listOf(metadata, subtitles)))
        waitFor("home") { vm.state.value.screen == Screen.Home }
        val film = vm.state.value.rows.single().items.single()

        val image = runBlocking { vm.plugins.cardImages.single()(vm.client!!, film, 300) }
        assertEquals(320, image!!.width, "the poster arrives at the card's size step")

        vm.openItem(film)
        waitFor("details loaded") { runBlocking { vm.client!!.details(film.id).plot } == "Hills, quietly." }
        // A forced track is chosen by itself, and the player gets it with the video.
        // The tracks load on their own: wait until the plugin would hand one to the player.
        val client = vm.client!!
        waitFor("subtitle track chosen") {
            val request = PlayRequest(client.streamUrl(film.id), client.authHeaders, film.title, 0)
            runBlocking { vm.plugins.playDecorators.single()(client, film, request) }.subtitle != null
        }
        vm.play(film)
        waitFor("player") { vm.state.value.screen is Screen.Playing }
        val sub = (vm.state.value.screen as Screen.Playing).request.subtitle!!
        assertEquals("Hindi (forced)", sub.label)
        assertTrue(sub.url.startsWith(s.base) && sub.url.endsWith("/tracks/file-0.vtt"), sub.url)
    }

    @Test fun withoutAPlayerVideosOpenThroughAStreamLink() = TestServer().use { s ->
        s.setupOwner()
        val media = mediaFolder("Film (2020).mp4" to 1000)
        runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
        val host = object : PlatformHost by TestHost(settings) { override val hasPlayer = false; var url: String? = null
            override fun openExternally(url: String): Boolean { this.url = url; return true } }
        val vm = apps.keep(AppViewModel(host, emptyList()))
        waitFor("home") { vm.state.value.screen == Screen.Home }
        vm.play(vm.state.value.rows.single().items.single())
        waitFor("stream link opened") { host.url != null }
        assertTrue(host.url!!.contains("/stream?key="), host.url)
        val status = (java.net.URI(host.url!!).toURL().openConnection() as java.net.HttpURLConnection).responseCode
        assertEquals(200, status, "the link works without the sign-in header")
    }

    @Test fun changingServerKeepsTheOneInUseUntilTheNewOneIsUsed() = TestServer().use { first -> TestServer().use { second ->
        first.setupOwner(); second.setupOwner()
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, first.base); putString(SettingKeys.TOKEN, first.token) }
        val vm = apps.keep(AppViewModel(TestHost(settings), emptyList()))
        waitFor("home") { vm.state.value.screen == Screen.Home }

        vm.changeServer()
        assertEquals(Screen.Connect, vm.state.value.screen)
        assertTrue(vm.back(), "Back returns instead of leaving the app")
        assertEquals(Screen.Home, vm.state.value.screen)

        // Another server is chosen but not signed in to: the first one stays, also after Back twice.
        vm.changeServer()
        vm.connect(second.base)
        waitFor("sign-in to the second") { vm.state.value.screen == Screen.SignIn }
        assertEquals(first.base, settings.getString(SettingKeys.SERVER))
        vm.back(); vm.back()
        assertEquals(Screen.Home, vm.state.value.screen)
        assertEquals(first.base, vm.client!!.server)
        assertEquals(first.token, settings.getString(SettingKeys.TOKEN))

        // Signed in to the second: it is now the one in use, with nothing to go back to.
        vm.changeServer()
        vm.connect(second.base)
        waitFor("sign-in again") { vm.state.value.screen == Screen.SignIn }
        vm.signIn("owner", "secret-pass")
        waitFor("home on the second") { vm.state.value.screen == Screen.Home && settings.getString(SettingKeys.SERVER) == second.base }
        assertEquals(false, vm.back())
    } }

    // A PIN sent as soon as the Pair screen shows was dropped while the connection's busy flag settled.
    // issue: SF-059
    @Test fun pairingUsesTheNameTypedForTheDevice() = TestServer().use { s ->
        s.setupOwner()
        // Each pairing gets its own credential: signing out ends the one before.
        val credentials = java.util.ArrayDeque(listOf(s.token!!, runBlocking { s.server.auth.signIn("owner", "secret-pass", "test").first }))
        val settings = MemorySettings()
        val names = java.util.concurrent.CopyOnWriteArrayList<String>()
        val pairing = object : DevicePairing {
            override val deviceName = "Pixel 11"
            override fun trust(serverId: String) = Unit
            override fun trustOnly(serverId: String?) = Unit
            override fun transport(serverId: String): HttpTransport = UrlConnectionTransport()
            override suspend fun begin(server: String) = Unit
            override suspend fun pair(client: com.ks.streamflix.client.net.StreamflixClient, pin: String, name: String): PairedServer {
                names += name
                return PairedServer("id", "test", credentials.removeFirst())
            }
        }
        val host = object : PlatformHost by TestHost(settings) { override val pairing: DevicePairing = pairing }
        val vm = apps.keep(AppViewModel(host, emptyList()))
        waitFor("connect") { vm.state.value.screen == Screen.Connect }
        vm.connect(s.base)
        waitFor("pairing screen") { vm.state.value.screen == Screen.Pair }
        assertEquals("Pixel 11", vm.deviceName)
        vm.pair("1234", "  My phone ")
        waitFor("paired") { vm.state.value.screen == Screen.Home }
        assertEquals("My phone", vm.deviceName, "remembered for the next pairing")
        vm.signOut()
        waitFor("signed out of the server") { vm.client!!.token == null }
        vm.pair("1234", "   ")
        waitFor("paired again") { names.size == 2 && vm.state.value.screen == Screen.Home }
        assertEquals(listOf("My phone", "Pixel 11"), names.toList())
        assertEquals("Pixel 11", vm.deviceName)
    }

    @Test fun seriesAreGroupedAndTheHomeScreenFollowsTheLibrary() = TestServer().use { s ->
        s.setupOwner()
        val media = mediaFolder("Show A/Show A S01E02.mkv" to 1000, "Show A/Show A S01E01.mkv" to 1000, "Show A/Show A S02E01.mkv" to 1000, "Show B/Show B S01E01.mkv" to 1000)
        val library = runBlocking { s.server.ensureLibrary("Series", LibraryKind.SHOWS, media.toString()).also { s.server.libraries.scan(it.id) } }
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
        val vm = apps.keep(AppViewModel(TestHost(settings), emptyList()))
        waitFor("home") { vm.state.value.screen == Screen.Home && vm.state.value.rows.isNotEmpty() }
        val groups = com.ks.streamflix.client.ui.groupSeries(vm.state.value.rows.single().items)
        assertEquals(listOf("Show A" to 3, "Show B" to 1), groups.map { it.name to it.episodes.size })
        assertEquals(listOf(1 to 1, 1 to 2, 2 to 1), groups.first().episodes.map { it.season!! to it.episode!! })

        vm.openSeries(library, "Show A")
        waitFor("the series") { vm.state.value.screen is Screen.Series && vm.state.value.libraryItems.size == 4 }
        vm.back()
        waitFor("home again") { vm.state.value.screen == Screen.Home && !vm.state.value.busy }

        // A file added while the app was away shows when it comes back to the front.
        java.nio.file.Files.write(media.resolve("Show B/Show B S01E02.mkv"), ByteArray(1000))
        runBlocking { s.server.libraries.scan(library.id) }
        vm.onForeground()
        waitFor("the new episode") { vm.state.value.rows.single().items.size == 5 }
    }

    @Test fun refusedWhilePlayingGoesBackToSignInAtOnce() = TestServer(plugins = listOf(WatchStatePlugin())).use { s ->
        s.setupOwner()
        val media = mediaFolder("Film (2020).mp4" to 1000)
        runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
        val vm = apps.keep(AppViewModel(TestHost(settings), listOf(WatchStateClient())))
        waitFor("home") { vm.state.value.screen == Screen.Home && vm.state.value.rows.isNotEmpty() }
        val film = vm.state.value.rows.single().items.single()
        vm.play(film)
        waitFor("player") { vm.state.value.screen is Screen.Playing }
        runBlocking { s.server.auth.signOut(s.token!!) } // what revoking does to a device: its credential stops working
        vm.playbackProgress(film, 5_000, 600_000)
        waitFor("back to sign-in") { vm.state.value.screen == Screen.SignIn }
        assertEquals(null, settings.getString(SettingKeys.TOKEN))
    }

    @Test fun aRefusedSavedTokenIsForgottenAtStartAndExplained() = TestServer().use { s ->
        s.setupOwner()
        runBlocking { s.server.auth.signOut(s.token!!) } // revoked while the app was closed
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
        val vm = apps.keep(AppViewModel(TestHost(settings), emptyList()))
        waitFor("sign-in with the reason") { vm.state.value.screen == Screen.SignIn && vm.state.value.error != null }
        assertEquals(null, settings.getString(SettingKeys.TOKEN))
    }
}
