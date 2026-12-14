package com.ks.streamflix.client

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.runtime.Composable
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.plugin.ImageCache
import com.ks.streamflix.client.settings.LayoutMode
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.LibraryScreen
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.StreamflixTheme
import com.ks.streamflix.client.ui.UiState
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A desktop window: no remote, so the list place is the scroll place alone. */
private class DesktopHost : PlatformHost {
    override val isTv = false
    override val settings: SettingsStore = MemorySettings()
    override val transport: HttpTransport = UrlConnectionTransport()
    override val preferredLanguages = listOf("en")
    override val appVersion = "test"
    override val hasPlayer = false
    override suspend fun discover() = emptyList<FoundServer>()
    @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, com.ks.streamflix.client.playback.Viewer) -> Unit) = Unit
    override fun openExternally(url: String) = false
}

/** SF-095: a library list that comes back (Back from a document) keeps its place, and its pictures are not lost for good. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class LibraryPlaceTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val apps = TestApps()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { apps.release(main); ImageCache.clear() }

    private val library = Library(1, "Documents", LibraryKind.DOCUMENTS, emptyList(), 0)
    private val documents = (1..120).map { Item(it.toLong(), 1, ItemKind.DOCUMENT, "Document %03d".format(it), size = 2_000, container = "pdf") }

    private fun comesBack(layout: LayoutMode, tag: String) = runDesktopComposeUiTest(1280, 720) {
        val vm = apps.keep(AppViewModel(DesktopHost(), emptyList()))
        var shown by mutableStateOf(true)
        val state = UiState(libraryItems = documents, layout = layout)
        setContent { ProvideLanguage("en") { StreamflixTheme(isTv = false) { if (shown) LibraryScreen(vm, state, Screen.LibraryPage(library)) } } }
        waitForIdle()
        // Scrolled down, and part of a row further.
        onNodeWithTag(tag).performScrollToIndex(60)
        waitForIdle()
        onNodeWithTag(tag).performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.65f, durationMillis = 200) }
        waitForIdle()
        fun top(title: String) = runCatching { onNodeWithText(title).assertIsDisplayed(); onNodeWithText(title).getBoundsInRoot().top }.getOrNull()
        val seen = documents.map { it.title }.filter { top(it) != null }
        assertTrue(seen.isNotEmpty() && "Document 001" !in seen, "scrolled away from the top: $seen")
        val before = seen.associateWith { top(it) }

        // A document is opened (the list leaves the screen) and Back shows it again.
        shown = false
        waitForIdle()
        shown = true
        waitForIdle()
        val after = documents.map { it.title }.filter { top(it) != null }.associateWith { top(it) }
        assertEquals(before, after, "the same items at the same places")
    }

    // issue: SF-095
    @Test fun theGridComesBackWhereItWasLeft() = comesBack(LayoutMode.Grid, "libraryGrid")

    // issue: SF-095
    @Test fun theListComesBackWhereItWasLeft() = comesBack(LayoutMode.List, "libraryList")

    // issue: SF-095
    @Test fun noPictureIsAskedAgainAfterAWhileAndAPictureIsKept() = runBlocking {
        ImageCache.clear()
        var clock = 0L
        ImageCache.now = { clock }
        try {
            val picture = ImageBitmap(2, 2)
            var calls = 0
            // The thumbnail was not there once: the card shows its letter ...
            assertNull(ImageCache.get("k") { calls++; null })
            assertNull(ImageCache.get("k") { calls++; null }, "not asked again at once")
            assertEquals(1, calls)
            // ... and the picture shows when asked again later (it stayed a letter until the app was restarted).
            clock += ImageCache.MISSING_MILLIS + 1
            assertSame(picture, ImageCache.get("k") { calls++; picture })
            assertEquals(2, calls)
            // A picture stays, however long.
            clock += 3_600_000
            assertSame(picture, ImageCache.get("k") { calls++; null })
            assertEquals(2, calls)
        } finally {
            ImageCache.now = { com.ks.streamflix.client.SystemClock.elapsed() }
        }
    }
}
