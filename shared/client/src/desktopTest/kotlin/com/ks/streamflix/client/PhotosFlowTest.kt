package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.plugin.PhotosPlugin as PhotosClient
import com.ks.streamflix.client.plugin.photos.PHOTO_COLUMNS
import com.ks.streamflix.client.plugin.photos.PhotoCell
import com.ks.streamflix.client.plugin.photos.PhotoCollectionPage
import com.ks.streamflix.client.plugin.photos.PhotoLibraryPage
import com.ks.streamflix.client.plugin.photos.PhotoTab
import com.ks.streamflix.client.plugin.photos.PhotoViewerPage
import com.ks.streamflix.client.plugin.photos.groupByMonth
import com.ks.streamflix.client.plugin.photos.panLimit
import com.ks.streamflix.client.plugin.photos.pinchColumns
import com.ks.streamflix.client.plugin.photos.savedColumns
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.plugins.photos.PhotosPlugin
import com.ks.streamflix.server.TestServer
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

/** The photo screens' behaviour against a real server: paging, months, stepping, and an older server. */
@OptIn(ExperimentalCoroutinesApi::class)
class PhotosFlowTest {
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
        // Long for a slow CI runner (a Windows release run once timed out at 5 s); a pass is no slower.
        val end = System.currentTimeMillis() + 30_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }
            Thread.sleep(20)
        }
    }

    /** Five "photos" dated by their files' modified times (the server reads that when a file says nothing). */
    private fun photos() = Files.createTempDirectory("sf-photos").also { root ->
        listOf(
            "Trips & more/e.png" to LocalDateTime.of(2024, 4, 2, 8, 0),
            "Trips & more/d.png" to LocalDateTime.of(2024, 4, 1, 8, 0),
            "c.png" to LocalDateTime.of(2024, 3, 5, 8, 0),
            "b.png" to LocalDateTime.of(2023, 12, 31, 8, 0),
            "a.png" to LocalDateTime.of(2022, 5, 6, 8, 0),
        ).forEachIndexed { i, (name, date) ->
            val file = root.resolve(name)
            Files.createDirectories(file.parent)
            Files.write(file, ByteArray(100 + i))
            Files.setLastModifiedTime(file, FileTime.from(date.atZone(ZoneId.systemDefault()).toInstant()))
        }
    }

    private fun TestServer.app(): AppViewModel {
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, base); putString(SettingKeys.TOKEN, token) }
        return AppViewModel(TestHost(settings), listOf(PhotosClient(pageSize = 2))).also { vm -> waitFor("home") { vm.state.value.screen == Screen.Home } }
    }

    private fun AppViewModel.page() = (state.value.screen as? Screen.Page)?.page

    @Test fun pagingMonthsFoldersAndStepping() = TestServer(plugins = listOf(PhotosPlugin())).use { s ->
        s.setupOwner()
        val root = photos()
        runBlocking { s.server.ensureLibrary("Photos", LibraryKind.PHOTOS, root.toString()).also { s.server.libraries.scan(it.id) } }
        // The server's photo index follows the scan on its own.
        waitFor("photos indexed") { s.send("${com.ks.streamflix.api.PhotosApi.TIMELINE}?limit=10").body().split("\"takenAt\"").size == 6 }
        val vm = s.app()

        vm.openLibrary(vm.state.value.rows.single().library)
        val library = vm.page() as PhotoLibraryPage
        waitFor("first page and months") { library.timeline.entries.size == 2 && library.months.size == 4 }
        assertEquals(listOf("e", "d"), library.timeline.entries.map { it.item.title })
        assertFalse(library.timeline.done)

        library.timeline.more(vm)
        waitFor("second page") { library.timeline.entries.size == 4 }
        assertEquals(
            listOf("2024-04", "e", "d", "2024-03", "c", "2023-12", "b"),
            groupByMonth(library.timeline.entries).map { when (it) { is PhotoCell.Month -> it.month; is PhotoCell.Photo -> it.entry.item.title } },
        )

        // A month not loaded yet starts the list there; the newest brings the top back.
        library.jump(vm, "2022-05")
        waitFor("jumped") { library.timeline.entries.map { it.item.title } == listOf("a") && library.timeline.done }
        library.jump(vm, "2024-04")
        waitFor("top again") { library.timeline.entries.map { it.item.title } == listOf("e", "d") }

        // The viewer steps across pages, goes around at the end, and the grid follows it.
        library.open(vm, 1)
        val viewer = vm.page() as PhotoViewerPage
        for (title in listOf("c", "b", "a", "e")) {
            viewer.step(vm, 1)
            waitFor("step to $title") { viewer.entry?.item?.title == title }
        }
        assertTrue(library.timeline.done)
        viewer.step(vm, -1)
        assertEquals("a", viewer.entry?.item?.title)
        assertEquals(viewer.entry?.item?.id, library.grid.target)

        // Keys: OK zooms and Back undoes it; any key stops a slideshow; then Back leaves.
        viewer.measured(Size(1920f, 1080f), Size(1920f, 1080f))
        viewer.key(vm, Key.DirectionCenter)
        assertEquals(2f, viewer.zoom)
        viewer.key(vm, Key.DirectionRight)
        assertEquals("a", viewer.entry?.item?.title, "arrows move a zoomed picture")
        assertEquals(Offset(-480f, 0f), viewer.offset)
        assertTrue(vm.back())
        assertEquals(1f, viewer.zoom)
        viewer.key(vm, Key.DirectionDown)
        assertTrue(viewer.playing)
        viewer.key(vm, Key.DirectionLeft)
        assertFalse(viewer.playing)
        assertEquals("a", viewer.entry?.item?.title, "the key only stopped the slideshow")
        viewer.key(vm, Key.DirectionUp)
        assertTrue(viewer.details)
        vm.back()
        assertFalse(viewer.details)
        vm.back()
        assertEquals(library, vm.page())

        library.choose(vm, PhotoTab.Folders)
        waitFor("folders") { library.folders?.size == 2 }
        library.openFolder(vm, library.folders!!.single { it.folder == "Trips & more" })
        val folder = vm.page() as PhotoCollectionPage
        waitFor("folder photos") { folder.photos.entries.size == 2 && folder.photos.done }
        vm.back()
        library.choose(vm, PhotoTab.Albums)
        waitFor("albums") { library.albums != null }
        vm.back()
        assertEquals(Screen.Home, vm.state.value.screen)

        // From the home screen's row the viewer steps over that row.
        val item = vm.state.value.rows.single().items.first()
        vm.openItem(item)
        val single = vm.page() as PhotoViewerPage
        assertEquals(5, single.photos.entries.size)
        assertEquals(item.id, single.entry?.item?.id)
    }

    @Test fun videosPlayAndTheSlideshowPassesThem() = TestServer(plugins = listOf(PhotosPlugin())).use { s ->
        s.setupOwner()
        val root = photos()
        // Between "c" and "b" by date.
        Files.write(root.resolve("v.mp4"), ByteArray(300)).also {
            Files.setLastModifiedTime(it, FileTime.from(LocalDateTime.of(2024, 1, 1, 8, 0).atZone(ZoneId.systemDefault()).toInstant()))
        }
        runBlocking { s.server.ensureLibrary("Photos", LibraryKind.PHOTOS, root.toString()).also { s.server.libraries.scan(it.id) } }
        waitFor("indexed") { s.send("${com.ks.streamflix.api.PhotosApi.TIMELINE}?limit=10").body().split("\"takenAt\"").size == 7 }
        val vm = s.app()
        vm.openLibrary(vm.state.value.rows.single().library)
        val library = vm.page() as PhotoLibraryPage
        waitFor("first page") { library.timeline.entries.size == 2 }
        library.timeline.more(vm)
        waitFor("second page") { library.timeline.entries.size == 4 }

        library.open(vm, 2)
        val viewer = vm.page() as PhotoViewerPage
        viewer.step(vm, 1)
        waitFor("on the video") { viewer.entry?.item?.title == "v" }
        // OK plays it in the app's player; Back returns to the viewer, on the video.
        viewer.key(vm, Key.DirectionCenter)
        waitFor("playing") { vm.state.value.screen is Screen.Playing }
        assertEquals(1f, viewer.zoom)
        vm.back()
        assertEquals(viewer, vm.page())
        assertEquals("v", viewer.entry?.item?.title)

        // A slideshow goes over it, forwards.
        viewer.step(vm, -1)
        viewer.startSlideshow(vm)
        viewer.step(vm, 1)
        waitFor("past the video") { viewer.entry?.item?.title == "b" }
        assertTrue(viewer.playing)

        // Opened from the home row, a video plays at once.
        vm.back()
        vm.back()
        vm.back()
        assertEquals(Screen.Home, vm.state.value.screen)
        vm.openItem(vm.state.value.rows.single().items.single { it.title == "v" })
        waitFor("playing from home") { vm.state.value.screen is Screen.Playing }
        vm.back()
        assertEquals("v", (vm.page() as PhotoViewerPage).entry?.item?.title)
    }

    @Test fun aServerWithoutTheTimelineShowsThePlainGrid() = TestServer().use { s ->
        s.setupOwner()
        val root = photos()
        runBlocking { s.server.ensureLibrary("Photos", LibraryKind.PHOTOS, root.toString()).also { s.server.libraries.scan(it.id) } }
        val vm = s.app()
        val library = vm.state.value.rows.single().library
        vm.openLibrary(library)
        waitFor("plain grid") { vm.state.value.screen == Screen.LibraryPage(library) && vm.state.value.libraryItems.size == 5 }
        vm.openItem(vm.state.value.libraryItems[2])
        assertTrue(vm.page() is PhotoViewerPage)
        vm.back()
        vm.back()
        assertEquals(Screen.Home, vm.state.value.screen)
    }

    @Test fun pinchedColumnsAreRememberedAndBounded() {
        val settings = MemorySettings()
        assertEquals(3, savedColumns(settings))
        assertEquals(2, pinchColumns(settings, 1.3f))
        assertEquals(PHOTO_COLUMNS.first, pinchColumns(settings, 1.3f))
        repeat(10) { pinchColumns(settings, 0.7f) }
        assertEquals(PHOTO_COLUMNS.last, savedColumns(settings))
    }

    @Test fun aZoomedPictureStopsAtItsEdges() {
        assertEquals(Offset.Zero, panLimit(Size(1000f, 500f), Size(500f, 500f), 1f))
        // Fitted to 500×500, doubled to 1000×1000: it moves up and down only.
        assertEquals(Offset(0f, 250f), panLimit(Size(1000f, 500f), Size(500f, 500f), 2f))
    }
}
