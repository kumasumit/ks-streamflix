package com.ks.streamflix.client

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.DetailScreen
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
import kotlin.test.assertEquals

/** SF-032: a film's page showed its title twice, in the bar and in the body. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class DetailTitleTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    // issue: SF-032
    @Test fun aFilmsTitleIsShownOnce() = runDesktopComposeUiTest(360, 640) {
        val item = Item(1, 1, ItemKind.MOVIE, "Adarsha Kutumbam House No 47-AK47", size = 1_000, container = "mp4")
        val vm = AppViewModel(LocalNetworkHost(), emptyList())
        setContent { StreamflixTheme(isTv = false) { DetailScreen(vm, UiState(), item) } }
        assertEquals(1, onAllNodesWithText("Adarsha Kutumbam House No 47-AK47", substring = true).fetchSemanticsNodes().size)
    }

    // issue: SF-038
    @Test fun playIsOffWithAReasonWhileTheServerIsOffline() = runDesktopComposeUiTest(360, 640) {
        val item = Item(1, 1, ItemKind.MOVIE, "Alpha", size = 1_000, container = "mp4")
        val vm = AppViewModel(LocalNetworkHost(), emptyList())
        setContent { StreamflixTheme(isTv = false) { DetailScreen(vm, UiState(offline = true), item) } }
        onNodeWithText("Play").assertIsNotEnabled()
        onNodeWithText("Play is not available while the server is offline.").assertExists()
    }
}
