package com.ks.streamflix.client

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.client.document.DocumentView
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.DocumentScreen
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.StreamflixTheme
import com.ks.streamflix.client.ui.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

/**
 * SF-079: on a document the app does not read (an old .doc), "Open in another app" with nothing on the device to open it set
 * the error "No app on this device can open this file.", but the reader screen never showed it: a press looked like nothing.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class DocumentOpenErrorTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    private val doc = Item(1, 1, ItemKind.DOCUMENT, "old", size = 1_000, container = "doc")

    private fun reader(language: String, error: String, expected: String) = runDesktopComposeUiTest(360, 640) {
        val vm = AppViewModel(LocalNetworkHost(), emptyList())
        setContent {
            ProvideLanguage(language) {
                StreamflixTheme(isTv = false) { DocumentScreen(vm, UiState(error = error), Screen.Document(doc, DocumentView.Legacy)) }
            }
        }
        onNodeWithText(expected).assertExists()
    }

    // issue: SF-079
    @Test fun theReaderSaysNoAppCanOpenTheFileInEnglish() =
        reader("en", "client.error.noApp", "No app on this device can open this file.")

    // issue: SF-079
    @Test fun theReaderSaysNoAppCanOpenTheFileInHindi() =
        reader("hi", "client.error.noApp", "इस डिवाइस पर कोई ऐप इस फ़ाइल को नहीं खोल सकता।")
}
