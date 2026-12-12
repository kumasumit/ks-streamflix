package com.ks.streamflix.client

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.HomeScreen
import com.ks.streamflix.client.ui.LibraryRow
import com.ks.streamflix.client.ui.StreamflixTheme
import com.ks.streamflix.client.ui.UiState
import com.ks.streamflix.client.ui.libraryTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** SF-028: a library still called by its kind's plain English name shows in the app's language (Hindi on the Windows client). */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class LibraryTitleTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }
    private fun shown(language: String, name: String, kind: LibraryKind, expected: String) = runDesktopComposeUiTest {
        setContent { ProvideLanguage(language) { Text(libraryTitle(Library(1, name, kind, emptyList(), 0))) } }
        onNodeWithText(expected).assertExists()
    }

    // issue: SF-028
    @Test fun theHomeAndPhotosTitlesFollowTheLanguage() {
        shown("hi", "Movies", LibraryKind.MOVIES, "फ़िल्में")
        shown("hi", "TV Shows", LibraryKind.SHOWS, "टीवी शो")
        shown("hi", "Songs", LibraryKind.SONGS, "गाने")
        shown("hi", "Photos", LibraryKind.PHOTOS, "फ़ोटो")
        shown("en", "Photos", LibraryKind.PHOTOS, "Photos")
        shown("hi", "Music Videos", LibraryKind.MUSIC_VIDEOS, "म्यूज़िक वीडियो")
        shown("en", "Music Videos", LibraryKind.MUSIC_VIDEOS, "Music Videos")
        shown("hi", "Documents", LibraryKind.DOCUMENTS, "दस्तावेज़ और फ़ाइलें")
        shown("en", "Documents & Files", LibraryKind.DOCUMENTS, "Documents & Files")
    }

    // issue: SF-028
    @Test fun aNameTheOwnerTypedIsShownAsTyped() {
        shown("hi", "Family Trips", LibraryKind.PHOTOS, "Family Trips")
        shown("hi", "Mumbai Movies", LibraryKind.MOVIES, "Mumbai Movies")
    }

    @Test fun homeScreenShowsMyMediaWithEachSelectedLibraryNameAndKind() = runDesktopComposeUiTest(1200, 900) {
        val vm = AppViewModel(LocalNetworkHost(), emptyList())
        val state = UiState(
            serverName = "Home",
            rows = listOf(
                LibraryRow(Library(1, "Tv Series", LibraryKind.SHOWS, emptyList(), 0), emptyList()),
                LibraryRow(Library(2, "My Clips", LibraryKind.MUSIC_VIDEOS, emptyList(), 0), emptyList()),
                LibraryRow(Library(3, "Office Files", LibraryKind.DOCUMENTS, emptyList(), 0), emptyList()),
            ),
        )
        setContent {
            ProvideLanguage("en") { StreamflixTheme(isTv = true) { HomeScreen(vm, state) } }
        }
        onNodeWithText("My Media").assertIsDisplayed()
        assertTrue(onAllNodesWithText("Tv Series").fetchSemanticsNodes().size >= 2, "shown in My Media and as library row")
        assertTrue(onAllNodesWithText("My Clips").fetchSemanticsNodes().size >= 2, "shown in My Media and as library row")
        onNodeWithText("Music Videos").assertExists()
        assertTrue(onAllNodesWithText("Office Files").fetchSemanticsNodes().size >= 2, "shown in My Media and as library row")
        onNodeWithText("Documents & Files").assertExists()
    }
}
