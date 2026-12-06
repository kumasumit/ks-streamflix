package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A phone before the user has allowed the local network: it counts the questions asked and the searches run. */
internal class LocalNetworkHost(private val allowed: Boolean = false) : PlatformHost {
    val questions = AtomicInteger()
    val searches = AtomicInteger()
    override val settings: SettingsStore = MemorySettings()
    override val transport: HttpTransport = UrlConnectionTransport()
    override val preferredLanguages = listOf("en")
    override val appVersion = "test"
    override val hasPlayer = true
    override val isTv = false
    override suspend fun allowLocalNetwork(): Boolean { questions.incrementAndGet(); return allowed }
    override fun localNetworkAllowed() = false
    override suspend fun discover(): List<FoundServer> { searches.incrementAndGet(); return emptyList() }
    @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, com.ks.streamflix.client.playback.Viewer) -> Unit) = Unit
    override fun openExternally(url: String) = false
}

/**
 * The system's "Nearby devices" question (Android 17) must not cover the Connect screen at the first
 * launch: it is asked only when the user taps "Find servers", and a refusal leaves "enter address" usable.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LocalNetworkQuestionTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) { check(System.currentTimeMillis() < end) { what }; Thread.sleep(20) }
    }

    // issue: SF-023
    @Test fun theQuestionIsNotAskedAtFirstLaunchAndAddressEntryStaysUsable() {
        val host = LocalNetworkHost(allowed = false)
        val vm = AppViewModel(host, emptyList())
        waitFor("Connect screen") { vm.state.value.screen == Screen.Connect }
        // Nothing asked, nothing searched; the screen explains and offers the tap.
        assertEquals(0, host.questions.get())
        assertEquals(0, host.searches.get())
        assertTrue(vm.state.value.searchNeedsAsking)
        assertFalse(vm.state.value.searching)

        // The tap asks; "Don't allow" shows the reason and leaves the screen as it was.
        vm.discover(userAsked = true)
        waitFor("question") { host.questions.get() == 1 }
        waitFor("answer") { vm.state.value.error == "client.error.localNetwork" }
        assertEquals(Screen.Connect, vm.state.value.screen)
        assertFalse(vm.state.value.searching)
        assertEquals(0, host.searches.get())

        // Typing an address still works: it is tried (and, refused, says why) instead of freezing the screen.
        vm.connect("192.168.1.20:8742")
        waitFor("address tried") { !vm.state.value.busy && host.questions.get() >= 2 }
        assertEquals(Screen.Connect, vm.state.value.screen)
    }
}
