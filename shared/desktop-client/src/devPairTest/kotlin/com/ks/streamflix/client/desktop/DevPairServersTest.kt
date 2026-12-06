package com.ks.streamflix.client.desktop

import androidx.compose.runtime.Composable
import com.ks.streamflix.client.DevicePairing
import com.ks.streamflix.client.FoundServer
import com.ks.streamflix.client.PinPairing
import com.ks.streamflix.client.PlatformHost
import com.ks.streamflix.client.PlayRequest
import com.ks.streamflix.client.PlaybackProblem
import com.ks.streamflix.client.devAutoPair
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.server.TestServer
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * SF-044, on the real pairing (J-PAKE and the pinned connection) in the desktop client's several-servers mode: `--dev-pair` with a
 * file that names another server than the one in use adds that server, makes it the one in use, and reaches the profile or home screen.
 * No one types the PIN: it is the seeded test server's own, read from the file.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DevPairServersTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    private val pin = "4821"

    private class Host(override val settings: SettingsStore, override val pairing: DevicePairing, private val server: PinnedServer) : PlatformHost {
        override val isDev = true
        override val isTv = false
        override val transport: HttpTransport = server.transport
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = false
        override suspend fun discover() = emptyList<FoundServer>()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = false
    }

    private fun file(t: TestServer) = """{"addresses":["127.0.0.1:${t.ports.network}"],"viewer":"dev-viewer","pin":"$pin","serverId":"${t.server.identity.id}"}"""

    private fun waitFor(what: String, vm: AppViewModel, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what: ${vm.state.value.screen} ${vm.state.value.error} busy=${vm.state.value.busy}" }; Thread.sleep(25) }
    }

    private fun TestServer.ready() = also { setupOwner(); server.seedPairing(1, pin) }

    // issue: SF-044
    @Test fun theFilesServerIsAddedAndUsedWhileAnotherServerWasInUse() = TestServer(dev = true).use { first -> TestServer(dev = true).use { second ->
        first.ready(); second.ready()
        val pinned = PinnedServer()
        val vm = AppViewModel(Host(MemorySettings(), PinPairing("Test computer", pinned), pinned), emptyList(), trainB = true)
        fun landed() = !vm.state.value.busy && (vm.state.value.screen is Screen.Home || vm.state.value.screen is Screen.Profiles)
        vm.devAutoPair(file(first))
        waitFor("the first server", vm) { landed() && vm.state.value.server?.endsWith(":${first.ports.network}") == true }
        second.server.seedPairing(1, pin)
        vm.devAutoPair(file(second))
        waitFor("the second server", vm) { landed() && vm.state.value.server?.endsWith(":${second.ports.network}") == true }
        assertNull(vm.state.value.error, "no message")
        assertTrue(vm.keepsSeveralServers)
    } }
}
