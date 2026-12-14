package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.document.DocBlock
import com.ks.streamflix.client.document.DocSheet
import com.ks.streamflix.client.document.DocumentView
import com.ks.streamflix.client.document.PdfOpenResult
import com.ks.streamflix.client.document.PdfProblem
import com.ks.streamflix.client.document.PdfSession
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.ui.DocumentScreen
import com.ks.streamflix.client.ui.PdfViewer
import com.ks.streamflix.client.settings.LayoutMode
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.LibraryScreen
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.StreamflixTheme
import com.ks.streamflix.client.ui.UiState
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertTrue

/** A Google TV for the screens that behave differently with a remote. */
internal class TvHost : PlatformHost {
    override val isTv = true
    override val settings: SettingsStore = MemorySettings()
    override val transport: HttpTransport = UrlConnectionTransport()
    override val preferredLanguages = listOf("en")
    override val appVersion = "test"
    override val hasPlayer = true
    override suspend fun discover() = emptyList<FoundServer>()
    @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, com.ks.streamflix.client.playback.Viewer) -> Unit) = Unit
    override fun openExternally(url: String) = false
}

/** Documents on a TV remote: where the focus is when a list comes back (SF-083), in the PDF toolbar (SF-084) and on a document's screen (SF-085). */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class DocumentsFocusTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    private val library = Library(1, "Documents", LibraryKind.DOCUMENTS, emptyList(), 0)
    private val documents = (1..60).map { Item(it.toLong(), 1, ItemKind.DOCUMENT, "Document %02d".format(it), size = 2_000, container = "pdf") }

    private fun listFocus(layout: LayoutMode) = runDesktopComposeUiTest(1280, 720) {
        val vm = AppViewModel(TvHost(), emptyList())
        // Back from a document: the list is shown again with the item last opened far down it.
        val state = UiState(libraryItems = documents, layout = layout, lastFocused = mapOf("library-1" to 45L))
        setContent { ProvideLanguage("en") { StreamflixTheme(isTv = true) { LibraryScreen(vm, state, Screen.LibraryPage(library)) } } }
        waitForIdle()
        onNodeWithText("Document 45").assertIsFocused()
    }

    // issue: SF-083
    @Test fun theListComesBackWithTheLastOpenDocumentFocusedEvenFarDownTheList() = listFocus(LayoutMode.List)

    // issue: SF-083
    @Test fun theGridComesBackWithTheLastOpenDocumentFocusedEvenFarDownTheGrid() = listFocus(LayoutMode.Grid)

    private fun session(pages: Int) = PdfSession(FakePdf(pages), Long.MAX_VALUE, Dispatchers.Unconfined) { PdfOpenResult.Failed(PdfProblem.BROKEN) }

    /** What the remote's arrow keys do (Android moves the focus on a D-pad key; the test harness has no such key handling, so the same move is asked directly). */
    private class Remote { var focus: FocusManager? = null }

    @Composable private fun Capture(remote: Remote, content: @Composable () -> Unit) { remote.focus = LocalFocusManager.current; content() }

    private fun androidx.compose.ui.test.ComposeUiTest.arrow(remote: Remote, direction: FocusDirection) {
        runOnIdle { remote.focus!!.moveFocus(direction) }
        waitForIdle()
    }

    // issue: SF-084
    @Test fun everyPdfToolbarControlIsReachableWithTheRemoteAndThePageNumberHasNoTypingField() = runDesktopComposeUiTest(1100, 700) {
        val remote = Remote()
        setContent { ProvideLanguage("en") { StreamflixTheme(isTv = true) { Capture(remote) { PdfViewer(session(20), isTv = true, focusPages = false) } } } }
        waitForIdle()
        onNodeWithTag("pdfJump").assertDoesNotExist()
        onNodeWithTag("pdfGo").assertDoesNotExist()
        // Next, Right: "Go to page" (a button the remote can press), Right again: Zoom in (Zoom out is off at 100%).
        onNodeWithTag("pdfNext").requestFocus()
        arrow(remote, FocusDirection.Right)
        onNodeWithTag("pdfGoToPage").assertIsFocused()
        arrow(remote, FocusDirection.Right)
        onNodeWithTag("pdfZoomIn").assertIsFocused()
        onNodeWithTag("pdfZoomIn").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("pdfZoom").assertTextContains("125%")
        arrow(remote, FocusDirection.Left)
        onNodeWithTag("pdfZoomOut").assertIsFocused()
        arrow(remote, FocusDirection.Left)
        onNodeWithTag("pdfGoToPage").assertIsFocused()
        arrow(remote, FocusDirection.Left)
        onNodeWithTag("pdfNext").assertIsFocused()
        // From the pages on page 1, Up reaches the toolbar, on a button.
        onNodeWithTag("pdfPages").requestFocus()
        arrow(remote, FocusDirection.Up)
        val toolbar = listOf("pdfNext", "pdfGoToPage", "pdfZoomOut", "pdfZoomIn")
        assertTrue(toolbar.any { runCatching { onNodeWithTag(it).assertIsFocused() }.isSuccess }, "Up from page 1 lands on a toolbar button")
    }

    // issue: SF-084
    @Test fun goToPageOnATvIsPickedWithButtons() = runDesktopComposeUiTest(1100, 700) {
        val remote = Remote()
        setContent { ProvideLanguage("en") { StreamflixTheme(isTv = true) { Capture(remote) { PdfViewer(session(20), isTv = true, focusPages = false) } } } }
        waitForIdle()
        onNodeWithTag("pdfGoToPage").requestFocus()
        onNodeWithTag("pdfGoToPage").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("pdfPickGo").assertIsFocused()
        onNodeWithTag("pdfPickTarget").assertTextContains("Page 1 of 20")
        // Go, Left: +10, Enter: page 11 chosen; Right: Go, Enter: shown.
        arrow(remote, FocusDirection.Left)
        onNodeWithTag("pdfPickPlus10").assertIsFocused()
        onNodeWithTag("pdfPickPlus10").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("pdfPickTarget").assertTextContains("Page 11 of 20")
        arrow(remote, FocusDirection.Right)
        onNodeWithTag("pdfPickGo").assertIsFocused()
        onNodeWithTag("pdfPickGo").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("pdfPicker").assertDoesNotExist()
        onNodeWithTag("pdfPageIndicator").assertTextContains("Page 11 of 20")
        onNodeWithTag("pdfGoToPage").assertIsFocused()
    }

    // issue: SF-084
    @Test fun aPhoneAndADesktopKeepTheTypingField() = runDesktopComposeUiTest(1100, 700) {
        setContent { ProvideLanguage("en") { StreamflixTheme(isTv = false) { PdfViewer(session(20), isTv = false, focusPages = false) } } }
        waitForIdle()
        onNodeWithTag("pdfJump").assertExists()
        onNodeWithTag("pdfGoToPage").assertDoesNotExist()
    }

    private fun reader(view: DocumentView, check: androidx.compose.ui.test.ComposeUiTest.() -> Unit) = runDesktopComposeUiTest(1100, 700) {
        val vm = AppViewModel(TvHost(), emptyList())
        val item = Item(1, 1, ItemKind.DOCUMENT, "notes", size = 1_000, container = "md")
        setContent { ProvideLanguage("en") { StreamflixTheme(isTv = true) { DocumentScreen(vm, UiState(), Screen.Document(item, view)) } } }
        waitForIdle()
        check()
    }

    // issue: SF-085
    @Test fun aTextDocumentOpensOnItsFirstBlock() =
        reader(DocumentView.Blocks(listOf(DocBlock.Heading(1, "Groceries"), DocBlock.Paragraph("Weekly list.")))) {
            onNodeWithText("Groceries").assertIsFocused()
        }

    // issue: SF-085
    @Test fun aSheetOpensOnItsFirstRow() =
        reader(DocumentView.Sheets(listOf(DocSheet("Stock", listOf("name", "qty"), listOf(listOf("rice", "5"), listOf("dal", "2")))))) {
            onAllNodesWithTag("sheetRow")[0].assertIsFocused()
        }

    // issue: SF-085
    @Test fun aLegacyAndALockedDocumentOpenOnOpenInAnotherApp() {
        reader(DocumentView.Legacy) { onNodeWithTag("documentOpenElsewhere").assertIsFocused() }
        reader(DocumentView.PdfFailed(PdfProblem.PASSWORD)) { onNodeWithTag("documentOpenElsewhere").assertIsFocused() }
    }

    // issue: SF-085
    @Test fun thePdfPagesShowAFocusRingOnlyWhileTheyHaveTheFocus() = runDesktopComposeUiTest(1100, 700) {
        setContent { ProvideLanguage("en") { StreamflixTheme(isTv = true) { PdfViewer(session(5), isTv = true) } } }
        waitForIdle()
        onNodeWithTag("pdfPages").assertIsFocused()
        onNodeWithTag("pdfPagesFocus").assertExists()
        onNodeWithTag("pdfNext").requestFocus()
        waitForIdle()
        onNodeWithTag("pdfPagesFocus").assertDoesNotExist()
    }
}
