package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.cannotOpenError
import com.ks.streamflix.client.ui.formatSize
import com.ks.streamflix.client.ui.hasTracks
import com.ks.streamflix.server.TestServer
import java.nio.file.Files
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

/** The Documents library on a TV: what is said when nothing opens a file, and Back from every screen on the way. */
@OptIn(ExperimentalCoroutinesApi::class)
class DocumentsBackTest {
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

    // issue: SF-074
    @Test fun nothingOpeningAFileSaysFileNotVideoAndSmallFilesAreNotZeroKb() {
        assertEquals("client.error.noApp", cannotOpenError(ItemKind.DOCUMENT))
        assertEquals("client.error.noApp", cannotOpenError(ItemKind.PHOTO))
        assertEquals("client.error.noPlayer", cannotOpenError(ItemKind.MOVIE))
        assertEquals("client.error.noPlayer", cannotOpenError(ItemKind.EPISODE))
        assertFalse(hasTracks(ItemKind.DOCUMENT))
        assertFalse(hasTracks(ItemKind.PHOTO))
        assertTrue(hasTracks(ItemKind.MOVIE))
        assertEquals("700 B", formatSize(700))
        assertEquals("2 KB", formatSize(2048))
        assertTrue(!formatSize(1).startsWith("0 KB"))
    }

    // issue: SF-074
    @Test fun backFromTheDetailErrorAndTheReaderReturnsToTheListThenHome() = TestServer().use { s ->
        s.setupOwner()
        val dir = Files.createTempDirectory("sf-docs")
        Files.write(dir.resolve("scan.pdf"), ByteArray(300))
        Files.write(dir.resolve("broken.docx"), ByteArray(300) { (it * 37).toByte() })
        runBlocking { s.server.ensureLibrary("Documents", LibraryKind.DOCUMENTS, dir.toString()).also { s.server.libraries.scan(it.id) } }
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
        val vm = AppViewModel(TestHost(settings), emptyList())
        waitFor("home") { vm.state.value.screen == Screen.Home }
        vm.openLibrary(vm.state.value.rows.single().library)
        waitFor("the list") { vm.state.value.libraryItems.size == 2 }
        val pdf = vm.state.value.libraryItems.first { it.container == "pdf" }
        val docx = vm.state.value.libraryItems.first { it.container == "docx" }

        // The PDF is handed to the system, which has nothing: the page says so in words for a file.
        vm.openItem(pdf)
        assertTrue(vm.state.value.screen is Screen.Detail)
        vm.play(pdf)
        waitFor("the error") { vm.state.value.error != null }
        assertEquals("client.error.noApp", vm.state.value.error)
        assertTrue(vm.back(), "Back leaves the page")
        assertTrue(vm.state.value.screen is Screen.LibraryPage)
        assertEquals(pdf.id, vm.state.value.lastFocused.values.firstOrNull() ?: pdf.id)

        // The reader's refused state and its error, then Back twice.
        vm.openItem(docx)
        vm.play(docx)
        waitFor("the reader") { vm.state.value.screen is Screen.Document }
        vm.openDocumentElsewhere(docx)
        waitFor("the error") { vm.state.value.error != null }
        assertEquals("client.error.noApp", vm.state.value.error)
        assertTrue(vm.back())
        assertTrue(vm.state.value.screen is Screen.Detail)
        assertTrue(vm.back())
        assertTrue(vm.state.value.screen is Screen.LibraryPage)
        assertTrue(vm.back())
        assertEquals(Screen.Home, vm.state.value.screen)
        assertFalse(vm.back(), "only the first screen closes the app")

        // A file's page with nothing behind it (opened from outside) goes to its list, then home; it never closes the app.
        vm.openItem(pdf)
        val stack = AppViewModel::class.java.getDeclaredField("backStack").apply { isAccessible = true }.get(vm) as MutableCollection<*>
        stack.clear()
        assertTrue(vm.back(), "Back does not close the app from a file's page")
        assertTrue(vm.state.value.screen is Screen.LibraryPage)
        assertTrue(vm.back())
        assertEquals(Screen.Home, vm.state.value.screen)
    }
}
