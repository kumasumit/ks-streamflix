package com.ks.streamflix.client

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.ui.libraryTitle
import kotlin.test.Test

/** SF-028: a library still called by its kind's plain English name shows in the app's language (Hindi on the Windows client). */
@OptIn(ExperimentalTestApi::class)
class LibraryTitleTest {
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
    }

    // issue: SF-028
    @Test fun aNameTheOwnerTypedIsShownAsTyped() {
        shown("hi", "Family Trips", LibraryKind.PHOTOS, "Family Trips")
        shown("hi", "Mumbai Movies", LibraryKind.MOVIES, "Mumbai Movies")
    }
}
