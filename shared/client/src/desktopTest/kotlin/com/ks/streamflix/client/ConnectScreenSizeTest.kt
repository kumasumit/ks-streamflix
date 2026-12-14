package com.ks.streamflix.client

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.ConnectScreen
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

/**
 * Size tests (specs/responsive-ui.md): the Connect screen, with the explanation of the local network
 * question, at a compact, a medium and an expanded size and at 200% scale; the address field and
 * Connect stay reachable and nothing sticks out of the window sideways.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class ConnectScreenSizeTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    private fun check(widthDp: Int, heightDp: Int, scale: Float, needsAsking: Boolean, error: String? = null) = runDesktopComposeUiTest((widthDp * scale).toInt(), (heightDp * scale).toInt()) {
        val vm = AppViewModel(LocalNetworkHost(), emptyList())
        val state = UiState(searchNeedsAsking = needsAsking, error = error)
        setContent {
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides Density(scale, fontScale = 1f)) {
                StreamflixTheme(isTv = false) { ConnectScreen(vm, state) }
            }
        }
        val root = widthDp * scale
        for (text in listOf("Connect to a server", "Server address", "Connect", if (needsAsking) "Find servers" else "Search again")) {
            val node = onNodeWithText(text, useUnmergedTree = true)
            node.performScrollTo().assertIsDisplayed()
            val bounds = node.getBoundsInRoot()
            assertTrue(bounds.left.value >= 0f && bounds.right.value <= widthDp.toFloat() + 0.5f, "$text sticks out sideways at ${widthDp}x$heightDp dp, scale $scale: $bounds (root $root)")
        }
    }

    // issue: SF-023
    @Test fun compactMediumAndExpandedSizesKeepEverythingReachable() {
        for (needs in listOf(false, true)) {
            check(360, 640, 1f, needs)   // a phone
            check(320, 480, 2f, needs)   // a small phone at 200% scale
            check(700, 900, 1f, needs)   // a tablet or a small window
            check(1280, 720, 1f, needs)  // a TV, a window
            check(1280, 360, 1f, needs)  // a phone held sideways
            check(480, 360, 1f, needs, error = "client.error.serverAppOnly")  // the desktop minimum, with the longest error
            check(480, 360, 1.5f, needs, error = "client.error.serverAppOnly")  // Windows at 150%
        }
    }

    // issue: SF-065
    @Test fun connectButtonFitsWithoutScrollingAt125And150PercentInSmallWindows() {
        for (scale in listOf(1f, 1.25f, 1.5f)) runDesktopComposeUiTest((480 * scale).toInt(), (360 * scale).toInt()) {
            val vm = AppViewModel(LocalNetworkHost(), emptyList())
            val state = UiState(searchNeedsAsking = false)
            setContent {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides Density(scale, fontScale = 1f)) {
                    StreamflixTheme(isTv = false) { ConnectScreen(vm, state) }
                }
            }
            val connect = onNodeWithText("Connect", useUnmergedTree = true)
            connect.assertIsDisplayed()
            val bounds = connect.getBoundsInRoot()
            assertTrue(bounds.bottom.value <= 360f + 0.5f, "Connect clipped at scale $scale: bottom=${bounds.bottom}")
        }
    }
}
