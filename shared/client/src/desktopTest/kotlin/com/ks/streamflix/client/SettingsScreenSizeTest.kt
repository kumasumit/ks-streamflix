package com.ks.streamflix.client

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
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
    @Test fun theLastSectionOfSettingsCanBeScrolledIntoViewAtEverySizeAndScale() {
        for ((w, h, scale) in sizes) run(w, h, scale) {
            for (text in listOf("Settings", "Language", "Theme", "Sign out")) onNodeWithText(text, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
    }

    // issue: SF-047
    @Test fun theMenusCheckForUpdatesScrollsToTheEndOfSettingsByItself() {
        for ((w, h, scale) in sizes) run(w, h, scale, toUpdates = 1) {
            waitUntil(timeoutMillis = 5_000) { runCatching { onNodeWithText("Sign out", useUnmergedTree = true).assertIsDisplayed() }.isSuccess }
        }
    }
}
