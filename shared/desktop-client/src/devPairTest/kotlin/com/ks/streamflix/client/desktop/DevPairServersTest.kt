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
    private val apps = TestApps()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() = apps.release(main)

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
        val vm = apps.keep(AppViewModel(Host(MemorySettings(), PinPairing("Test computer", pinned), pinned), emptyList(), trainB = true))
        fun landed() = !vm.state.value.busy && (vm.state.value.screen is Screen.Home || vm.state.value.screen is Screen.Profiles)
        vm.devAutoPair(file(first))
        waitFor("the first server", vm) { landed() && vm.state.value.server?.endsWith(":${first.ports.network}") == true }
        second.server.seedPairing(1, pin)
        vm.devAutoPair(file(second))
        waitFor("the second server", vm) { landed() && vm.state.value.server?.endsWith(":${second.ports.network}") == true }
        assertNull(vm.state.value.error, "no message")
        assertTrue(vm.keepsSeveralServers)
    } }

    // issue: SF-044
    // The laptop's second case: the client had paired with an earlier server (another serverId) that stood at the very address of the new one,
    // so at the start the saved server in use answers with another identity. --dev-pair must still pair with the new server and reach a screen.
    @Test fun aSavedServerOfAnotherIdAtTheSameAddressIsReplacedAndThePairingGoesThrough() = TestServer(dev = true).use { old -> TestServer(dev = true).use { fresh ->
        old.ready(); fresh.ready()
        val settings = MemorySettings()
        val pinned = PinnedServer()
        // The first run pairs with the old server.
        val first = apps.keep(AppViewModel(Host(settings, PinPairing("Test computer", pinned), pinned), emptyList(), trainB = true))
        first.devAutoPair(file(old))
        waitFor("the old server", first) { !first.state.value.busy && (first.state.value.screen is Screen.Home || first.state.value.screen is Screen.Profiles) }
        // The old entry now stands at the new server's address (a new data folder on the same computer).
        val list = com.ks.streamflix.client.settings.SavedServers(settings)
        list.save(old.server.identity.id, "https://127.0.0.1:${fresh.ports.network}", "old", "credential-of-the-old-server")
        // The next launch: the start opens the saved server and finds another identity; then the file's pairing runs.
        val pinned2 = PinnedServer()
        val vm = apps.keep(AppViewModel(Host(settings, PinPairing("Test computer", pinned2), pinned2), emptyList(), trainB = true, watchServer = true))
        vm.devAutoPair(file(fresh))
        waitFor("the new server", vm) { !vm.state.value.busy && (vm.state.value.screen is Screen.Home || vm.state.value.screen is Screen.Profiles) && vm.state.value.error == null }
        assertTrue(list.all().any { it.serverId == fresh.server.identity.id }, "the new server is saved")
    } }

    // issue: SF-053
    // The laptop's case: the Mac server is saved, in use, and not answering (its address stays searched at the start). --dev-pair for the
    // Windows server (another id, its own address) must save THAT address under the new entry, make it the one in use, and a restart open it.
    @Test fun aServerPairedWhileTheOneInUseIsSearchedForIsSavedWithItsOwnAddressAndOpensAtTheNextStart() = TestServer(dev = true).use { fresh ->
        fresh.ready()
        val settings = MemorySettings()
        val list = com.ks.streamflix.client.settings.SavedServers(settings)
        val deadAddress = "https://127.0.0.1:1"
        list.save("mac-server-id", deadAddress, "Kumars-Air DEV", "credential-of-the-mac")
        val pinned = PinnedServer()
        val vm = apps.keep(AppViewModel(Host(settings, PinPairing("Test computer", pinned), pinned), emptyList(), trainB = true, watchServer = true))
        vm.devAutoPair(file(fresh))
        waitFor("the new server", vm) { !vm.state.value.busy && (vm.state.value.screen is Screen.Home || vm.state.value.screen is Screen.Profiles) && vm.state.value.error == null }
        val own = "https://127.0.0.1:${fresh.ports.network}"
        val saved = list.byServerId(fresh.server.identity.id)
        assertEquals(own, saved?.address, "the new entry holds its own address")
        assertEquals(saved?.key, list.current, "and is the one in use")
        assertEquals(listOf(deadAddress), list.byServerId("mac-server-id")?.addresses, "the other entry keeps its own address")
        // A restart opens the server from the file, at its own address.
        val pinned2 = PinnedServer()
        val again = apps.keep(AppViewModel(Host(settings, PinPairing("Test computer", pinned2), pinned2), emptyList(), trainB = true))
        waitFor("the restart", again) { !again.state.value.busy && again.state.value.server == own && again.state.value.screen !is Screen.Loading }
    }

    // issue: SF-056
    // An earlier (wrong) pairing of the same test server stays in the list under its name: --dev-pair drops it once the file's server is in use.
    @Test fun anOldEntryWithTheNameOfTheFilesServerAndAnotherIdIsDropped() = TestServer(dev = true).use { fresh ->
        fresh.ready()
        val settings = MemorySettings()
        val list = com.ks.streamflix.client.settings.SavedServers(settings)
        val pinned = PinnedServer()
        val vm = apps.keep(AppViewModel(Host(settings, PinPairing("Test computer", pinned), pinned), emptyList(), trainB = true))
        vm.devAutoPair(file(fresh))
        waitFor("the server", vm) { !vm.state.value.busy && (vm.state.value.screen is Screen.Home || vm.state.value.screen is Screen.Profiles) }
        val name = list.byServerId(fresh.server.identity.id)?.name
        list.save("old-id-of-the-same-name", "https://127.0.0.1:1", name, "credential-of-the-old-one")
        list.use(list.byServerId(fresh.server.identity.id)!!.key)
        val pinned2 = PinnedServer()
        val again = apps.keep(AppViewModel(Host(settings, PinPairing("Test computer", pinned2), pinned2), emptyList(), trainB = true))
        again.devAutoPair(file(fresh))
        waitFor("the pairing", again) { !again.state.value.busy && again.state.value.screen !is Screen.Loading && list.byServerId("old-id-of-the-same-name") == null }
        assertEquals(listOf(fresh.server.identity.id), list.all().map { it.serverId })
    }

    // issue: SF-062
    @Test fun devPairAppliesOnlyToTheNamedServerAndNotToAnotherServerChosenLater() = TestServer(dev = true).use { first ->
        first.ready()
        TestServer(dev = true).use { second ->
            second.ready()
            val settings = MemorySettings()
            val pinned = PinnedServer()
            val vm = apps.keep(AppViewModel(Host(settings, PinPairing("Test computer", pinned), pinned), emptyList(), trainB = true))
            vm.devAutoPair(file(first))
            waitFor("first server", vm) { !vm.state.value.busy && (vm.state.value.screen is Screen.Home || vm.state.value.screen is Screen.Profiles) && vm.state.value.error == null }
            vm.changeServer()
            vm.addServer()
            vm.connect("127.0.0.1:${second.ports.network}")
            waitFor("second server PIN screen (${vm.state.value.error})", vm) { vm.state.value.screen == Screen.Pair && !vm.state.value.busy }
            assertNull(vm.state.value.error)
        }
    }
}
