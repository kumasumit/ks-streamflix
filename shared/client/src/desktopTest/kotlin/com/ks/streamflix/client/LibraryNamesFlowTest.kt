package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The apps against a real server: a library with no file is not shown, and the owner's name for a library reaches the home screen (owner, 2026-12-14). */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryNamesFlowTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    private class Host(override val settings: SettingsStore, override val isTv: Boolean = false) : PlatformHost {
        override val transport: HttpTransport = UrlConnectionTransport()
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = true
        override suspend fun discover() = emptyList<FoundServer>()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, com.ks.streamflix.client.playback.Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = true
    }

    private fun home(s: TestServer): AppViewModel {
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
        val vm = AppViewModel(Host(settings), emptyList())
        val end = System.currentTimeMillis() + 5_000
        while (vm.state.value.screen != Screen.Home || vm.state.value.rows.isEmpty()) {
            check(System.currentTimeMillis() < end) { "Timed out waiting for the home screen" }
            Thread.sleep(20)
        }
        return vm
    }

    // issue: SF-078
    @Test fun aLibraryWithNoFileIsHiddenAndTheOwnersNameIsCarried() = TestServer().use { s ->
        s.setupOwner()
        val series = mediaFolder("Show/Season 01/Show S01E01.mp4" to 1000)
        val empty = mediaFolder("notes.txt" to 10)
        val libraries = s.server.libraries
        runBlocking {
            libraries.scan(libraries.addFolder(LibraryKind.SHOWS, series.toString()).id)
            libraries.scan(libraries.addFolder(LibraryKind.MOVIES, empty.toString()).id)
        }
        val first = home(s).state.value.rows
        assertEquals(listOf(LibraryKind.SHOWS), first.map { it.library.kind }, "the Movies library has no file, so it is not shown")
        assertNull(first.single().library.displayName, "no name of the owner's own: the app shows Series")

        runBlocking { libraries.renameLibrary(first.single().library.id, "TV Shows") }
        val renamed = home(s).state.value.rows.single().library
        assertEquals("TV Shows", renamed.displayName)
        assertEquals(LibraryKind.SHOWS, renamed.kind)
    }
}
