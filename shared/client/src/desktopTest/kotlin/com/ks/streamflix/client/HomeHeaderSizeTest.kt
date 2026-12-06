package com.ks.streamflix.client

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import com.ks.streamflix.client.plugin.SearchPlugin
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.HomeScreen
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
import kotlin.test.assertTrue

/** SF-030: on a phone the server name at the top of Home was squeezed to one letter per line by the buttons beside it. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class HomeHeaderSizeTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    private fun check(language: String, profile: String, search: String, settings: String, widthDp: Int, fontScale: Float) =
        runDesktopComposeUiTest(widthDp * 2, 1600) {
            val vm = AppViewModel(LocalNetworkHost(), listOf(SearchPlugin()))
            val state = UiState(serverName = "Kumars-Air DEV", profile = "dev-viewer")
            setContent {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides Density(2f, fontScale = fontScale)) {
                    ProvideLanguage(language) { StreamflixTheme(isTv = false) { HomeScreen(vm, state) } }
                }
            }
            val where = "$language, ${widthDp}dp wide, font scale $fontScale"
            val name = onNodeWithText("Kumars-Air DEV", useUnmergedTree = true).getBoundsInRoot()
            // One line: no taller than two line heights of the text at this scale (a column of letters is far taller), and far wider than a letter.
            assertTrue((name.bottom - name.top).value < 36f * fontScale, "the server name is on one line at $where: $name")
            assertTrue((name.right - name.left).value > 60f, "the server name is wider than its first letter at $where: $name")
            for (label in listOf(profile, search, settings)) {
                val button = onNodeWithText(label, substring = true, useUnmergedTree = true)
                button.assertIsDisplayed()
                val box = button.getBoundsInRoot()
                assertTrue(box.left.value >= -0.5f && box.right.value <= widthDp + 0.5f, "\"$label\" sticks out sideways at $where: $box")
                onNodeWithText(label, substring = true).assertHasClickAction()
            }
        }

    // issue: SF-030
    @Test fun theServerNameAndTheThreeButtonsFitAtPhoneAndLargerWidths() {
        for (width in listOf(360, 412, 600, 720, 900)) for (scale in listOf(1f, 2f)) {
            check("en", "Profile: dev-viewer", "Search", "Settings", width, scale)
            check("hi", "प्रोफ़ाइल: dev-viewer", "खोजें", "सेटिंग्स", width, scale)
        }
    }
}
