package com.ks.streamflix.client

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.SettingsScreen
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlin.test.assertTrue
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding

/**
 * Settings at every window size the desktop apps get (specs/responsive-ui.md), maximized included, at 100, 125 and 150% scale:
 * the last section can always be scrolled into view, and the menu's "Check for updates" scrolls to it by itself (SF-047).
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class SettingsScreenSizeTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    private val sizes = listOf(
        Triple(480, 360, 1f), Triple(480, 360, 1.5f),      // the desktop minimum
        Triple(1240, 664, 1.25f),                          // 1550x830 px at 125%: the laptop's maximized window
        Triple(1536, 832, 1f), Triple(1024, 554, 1.5f),    // a 1080p screen maximized at 100% and at 150%
        Triple(1920, 1000, 1f),
    )

    private fun run(widthDp: Int, heightDp: Int, scale: Float, toUpdates: Int = 0, block: androidx.compose.ui.test.ComposeUiTest.() -> Unit) =
        runDesktopComposeUiTest((widthDp * scale).toInt(), (heightDp * scale).toInt()) {
            val vm = AppViewModel(LocalNetworkHost(), emptyList())
            val state = UiState(serverName = "Test server", server = "https://192.168.1.3:8752", settingsToUpdates = toUpdates)
            setContent {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides Density(scale, fontScale = 1f)) {
                    StreamflixTheme(isTv = false) { SettingsScreen(vm, state) }
                }
            }
            block()
        }

    // issue: SF-047
    // issue: SF-054
    @Test fun theLastSectionOfSettingsCanBeScrolledIntoViewAtEverySizeAndScale() {
        for ((w, h, scale) in sizes) run(w, h, scale) {
            for (text in listOf("Settings", "Language", "Theme", "Sign out")) onNodeWithText(text, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
    }

    // issue: SF-049
    // The laptop's maximized and full-screen window at 125% measured its content taller than what was visible, so the end of Settings stayed under
    // the screen edge. At the end of the scroll the last line now stands clear of the bottom edge by the end room.
    @Test fun theEndOfSettingsStandsClearOfTheBottomEdgeWhenScrolledToTheEnd() {
        for ((w, h, scale) in listOf(Triple(1536, 793, 1.25f), Triple(1536, 864, 1.25f), Triple(1240, 664, 1.25f))) run(w, h, scale) {
            repeat(6) { onRoot().performTouchInput { swipeUp() } }
            waitForIdle()
            val rootBottom = onRoot().fetchSemanticsNode().boundsInRoot.bottom
            val last = onNodeWithText("Sign out", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.bottom
            assertTrue(rootBottom - last >= 80 * scale, "${w}x$h at $scale: ${rootBottom - last} px clear")
        }
    }

    // issue: SF-047
    @Test fun theMenusCheckForUpdatesScrollsToTheEndOfSettingsByItself() {
        for ((w, h, scale) in sizes) run(w, h, scale, toUpdates = 1) {
            waitUntil(timeoutMillis = 5_000) { runCatching { onNodeWithText("Sign out", useUnmergedTree = true).assertIsDisplayed() }.isSuccess }
        }
    }

    // issue: SF-049
    // The laptop maximized an open Settings (1382x903 px client, then 1920x991 px at 125%) and could no longer scroll it. Here the window's content
    // area changes while Settings is open: the scroll container must follow, and the wheel and the scroll-to must still reach the end.
    @Test fun settingsStillScrollsAfterTheWindowIsMaximizedWhileItIsOpen() = runDesktopComposeUiTest(1920, 1020) {
        val scale = 1.25f
        val vm = AppViewModel(LocalNetworkHost(), emptyList())
        val state = UiState(serverName = "Test server", server = "https://192.168.1.3:8752")
        var widthPx by androidx.compose.runtime.mutableStateOf(1382)
        var heightPx by androidx.compose.runtime.mutableStateOf(903)
        setContent {
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides Density(scale, fontScale = 1f)) {
                StreamflixTheme(isTv = false) {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size((widthPx / scale).dp, (heightPx / scale).dp)) {
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().padding(16.dp)) { SettingsScreen(vm, state) }
                    }
                }
            }
        }
        onNodeWithText("Sign out", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        // Maximize: the content area becomes 1920x991 px.
        runOnUiThread { widthPx = 1920; heightPx = 991 }
        waitForIdle()
        val before = onNodeWithText("Settings", useUnmergedTree = true).getBoundsInRoot().top
        onNodeWithText("Language", useUnmergedTree = true).performMouseInput { scroll(-400f) }
        waitForIdle()
        onNodeWithText("Sign out", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        onNodeWithText("Theme", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        onNodeWithText("Settings", useUnmergedTree = true).getBoundsInRoot().top.let { after -> assertTrue(after <= before) }
    }
}
