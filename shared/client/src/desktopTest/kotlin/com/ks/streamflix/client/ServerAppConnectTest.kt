package com.ks.streamflix.client

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.window.WindowPlacement
import com.ks.streamflix.client.ui.AppViewModel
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** SF-025: the Windows DEV app that was tested was the server app; its failures and window rules. */
@OptIn(ExperimentalCoroutinesApi::class)
class ServerAppConnectTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    // issue: SF-025
    @Test fun theServerAppSaysItReachesOnlyThisComputerInsteadOfCantReach() {
        val host = LocalNetworkHost(allowed = true)
        val vm = AppViewModel(host, emptyList())
        vm.connect("192.168.1.3:8752")
        assertEquals("client.error.serverAppOnly", vm.state.value.error)
        assertFalse(vm.state.value.busy)
        assertEquals(0, host.questions.get(), "nothing was tried on the network")
        vm.connect("https://192.168.1.3:8752")
        assertEquals("client.error.serverAppOnly", vm.state.value.error)
    }

    // issue: SF-025
    @Test fun everyDesktopWindowHasAMinimumSizeInDpAndF11IsFullScreen() {
        assertTrue(WindowRules.MIN_WIDTH_DP in 400..600 && WindowRules.MIN_HEIGHT_DP in 300..480)
        assertEquals(WindowPlacement.Fullscreen, WindowRules.toggled(WindowPlacement.Floating))
        assertEquals(WindowPlacement.Floating, WindowRules.toggled(WindowPlacement.Fullscreen))
        assertEquals(WindowPlacement.Fullscreen, WindowRules.toggled(WindowRules.toggled(WindowRules.toggled(WindowPlacement.Floating))))
        assertTrue(WindowRules.isFullScreenKey(Key.F11, KeyEventType.KeyDown))
        assertFalse(WindowRules.isFullScreenKey(Key.F11, KeyEventType.KeyUp))
        assertFalse(WindowRules.isFullScreenKey(Key.Escape, KeyEventType.KeyDown))
        val frame = java.awt.Frame()
        try {
            WindowRules.applyMinimumSize(frame)
            assertEquals(WindowRules.MIN_WIDTH_DP, frame.minimumSize.width)
            assertEquals(WindowRules.MIN_HEIGHT_DP, frame.minimumSize.height)
        } finally { frame.dispose() }
    }
}
