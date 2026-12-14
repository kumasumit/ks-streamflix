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

/**
 * SF-028: a library shows its kind's default name in the app's language (Hindi on the Windows client). Owner, 2026-12-14: the
 * default name of the `shows` kind is "Series" (सीरीज़), and a name the owner gave the library on the server is shown as typed.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class LibraryTitleTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }
    private fun shown(language: String, kind: LibraryKind, expected: String, displayName: String? = null, name: String = kind.defaultName) = runDesktopComposeUiTest {
        setContent { ProvideLanguage(language) { Text(libraryTitle(Library(1, name, kind, emptyList(), 0, displayName))) } }
        onNodeWithText(expected).assertExists()
    }

    // issue: SF-028
    @Test fun theDefaultNamesFollowTheLanguage() {
        shown("en", LibraryKind.MOVIES, "Movies")
        shown("hi", LibraryKind.MOVIES, "फ़िल्में")
        shown("en", LibraryKind.SHOWS, "Series")
        shown("hi", LibraryKind.SHOWS, "सीरीज़")
        shown("en", LibraryKind.SONGS, "Songs")
        shown("hi", LibraryKind.SONGS, "गाने")
        shown("en", LibraryKind.PHOTOS, "Photos")
        shown("hi", LibraryKind.PHOTOS, "फ़ोटो")
        shown("hi", LibraryKind.MUSIC_VIDEOS, "म्यूज़िक वीडियो")
        shown("en", LibraryKind.MUSIC_VIDEOS, "Music Videos")
        shown("hi", LibraryKind.DOCUMENTS, "दस्तावेज़ और फ़ाइलें")
        shown("en", LibraryKind.DOCUMENTS, "Documents & Files")
    }

    // issue: SF-078
    @Test fun anOlderNameOfTheKindIsNotShownAsTheOwnersName() {
        // "TV Shows" was the kind's old default: the server keeps it as the internal name only.
        shown("en", LibraryKind.SHOWS, "Series", name = "TV Shows")
        shown("hi", LibraryKind.SHOWS, "सीरीज़", name = "TV Shows")
    }

    // issue: SF-078
    @Test fun aNameTheOwnerGaveIsShownAsTypedInEveryLanguage() {
        shown("en", LibraryKind.SHOWS, "TV Shows", displayName = "TV Shows")
        shown("hi", LibraryKind.SHOWS, "TV Shows", displayName = "TV Shows")
        shown("hi", LibraryKind.PHOTOS, "Family Trips", displayName = "Family Trips")
        shown("hi", LibraryKind.MOVIES, "मेरी फ़िल्में", displayName = "मेरी फ़िल्में")
    }

    @Test fun homeScreenShowsMyMediaWithEachSelectedLibraryNameAndKind() = runDesktopComposeUiTest(1200, 900) {
        val vm = AppViewModel(LocalNetworkHost(), emptyList())
        val state = UiState(
            serverName = "Home",
            rows = listOf(
                LibraryRow(Library(1, "Series", LibraryKind.SHOWS, emptyList(), 0, "Tv Series"), emptyList()),
                LibraryRow(Library(2, "Music Videos", LibraryKind.MUSIC_VIDEOS, emptyList(), 0, "My Clips"), emptyList()),
                LibraryRow(Library(3, "Documents", LibraryKind.DOCUMENTS, emptyList(), 0, "Office Files"), emptyList()),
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
