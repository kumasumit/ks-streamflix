package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.plugin.SongsPlugin as SongsClient
import com.ks.streamflix.client.plugin.songs.AddToPlaylistPage
import com.ks.streamflix.client.plugin.songs.SongListPage
import com.ks.streamflix.client.plugin.songs.SongTab
import com.ks.streamflix.client.plugin.songs.SongsLibraryPage
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.plugins.songs.SongsPlugin
import com.ks.streamflix.server.TestServer
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

/** The songs screens' behaviour against a real server: the lists, the queue and playlists. */
@OptIn(ExperimentalCoroutinesApi::class)
class SongsFlowTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    private class TestHost(override val settings: SettingsStore) : PlatformHost {
        override val isTv = true
        override val transport: HttpTransport = UrlConnectionTransport()
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = true
        override suspend fun discover() = emptyList<FoundServer>()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, com.ks.streamflix.client.playback.Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = false
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }
            Thread.sleep(20)
        }
    }

    private fun AppViewModel.page() = (state.value.screen as? Screen.Page)?.page
    private fun AppViewModel.playing() = state.value.screen as? Screen.Playing

    /** Without FFmpeg a song is named by its file, so any bytes do. */
    @Test fun anAlbumPlaysInOrderAndPlaylistsAreKept() = TestServer(plugins = listOf(SongsPlugin(Ffmpeg.locate()))).use { s ->
        s.setupOwner()
        val root = Files.createTempDirectory("sf-songs")
        Files.createDirectories(root.resolve("Morning"))
        listOf("01 Wake.mp3", "02 Dawn.mp3", "03 Rain.mp3").forEachIndexed { i, name -> Files.write(root.resolve("Morning/$name"), ByteArray(100 + i)) }
        runBlocking { s.server.ensureLibrary("Music", LibraryKind.SONGS, root.toString()).also { s.server.libraries.scan(it.id) } }
        waitFor("indexed") { s.send("${com.ks.streamflix.api.SongsApi.SONGS}?limit=10").body().split("\"durationMs\"").size == 4 }
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
        val vm = AppViewModel(TestHost(settings), listOf(SongsClient()))
        waitFor("home") { vm.state.value.screen == Screen.Home }

        vm.openLibrary(vm.state.value.rows.single().library)
        val library = vm.page() as SongsLibraryPage
        waitFor("albums") { library.groups?.size == 1 }
        library.groups!!.single().open(vm)
        val album = vm.page() as SongListPage
        waitFor("songs") { album.songs.songs?.size == 3 }
        assertEquals(listOf("Wake", "Dawn", "Rain"), album.songs.queue().map { it.title })

        // The player gets the album: Previous and Next move through it, and a song's end leads on.
        val (wake, dawn, rain) = album.songs.queue()
        album.songs.play(vm, dawn.id)
        waitFor("playing") { vm.playing()?.item?.id == dawn.id }
        assertEquals(wake.id to rain.id, vm.playing()!!.request.previous?.id to vm.playing()!!.request.next?.id)
        vm.playbackStopped(dawn, 60_000, 60_000)
        waitFor("the next song") { vm.playing()?.item?.id == rain.id }
        // The last song's end leaves the player; so does leaving a song half way.
        vm.playbackStopped(rain, 60_000, 60_000)
        waitFor("back on the album") { vm.page() == album }
        album.songs.play(vm, wake.id)
        waitFor("playing again") { vm.playing()?.item?.id == wake.id }
        vm.playbackStopped(wake, 10_000, 60_000)
        assertEquals(album, vm.page())
        vm.back()

        library.choose(vm, SongTab.Playlists)
        waitFor("no playlists") { library.groups?.isEmpty() == true }
        vm.openPage(AddToPlaylistPage(rain.id, rain.title))
        val add = vm.page() as AddToPlaylistPage
        runBlocking { com.ks.streamflix.client.net.StreamflixClient(UrlConnectionTransport(), s.base, s.token).createPlaylist("Road") }
        add.onOpen(vm)
        add.add(vm, 1)
        waitFor("added") { vm.page() == library }
        library.choose(vm, SongTab.Albums)
        library.choose(vm, SongTab.Playlists)
        waitFor("one playlist") { library.groups?.singleOrNull()?.count == 1 }
        library.groups!!.single().open(vm)
        val playlist = vm.page() as SongListPage
        waitFor("its song") { playlist.songs.songs?.map { it.title } == listOf("Rain") }
        vm.back()
        assertEquals(library, vm.page())
    }
}
