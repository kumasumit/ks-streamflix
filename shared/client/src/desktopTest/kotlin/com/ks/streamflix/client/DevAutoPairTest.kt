package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.client.net.HttpResponse
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.pinnedContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** SF-034: a DEV client pairs by itself from the test server's `dev-test-server.json`; a production client ignores it. */
@OptIn(ExperimentalCoroutinesApi::class)
class DevAutoPairTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    /** Pairing that records the PIN it is given and answers as the server would. */
    private class Pairing : DevicePairing, HttpTransport {
        val pins = mutableListOf<String>()
        var begun = 0
        private val trusted = mutableSetOf<String>()
        override val deviceName = "Test device"
        override fun trust(serverId: String) { trusted += serverId }
        override fun trustOnly(serverId: String?) { trusted.retainAll(setOfNotNull(serverId)); serverId?.let(::trust) }
        override fun transport(serverId: String): HttpTransport = this
        override suspend fun begin(server: String) { begun++ }
        override suspend fun pair(client: StreamflixClient, pin: String, name: String): PairedServer {
            pins += pin
            return PairedServer(client.info().serverId, "Test server", "ksdev-test-credential")
        }
        private val plain = UrlConnectionTransport(prepare = {
            (it as? HttpsURLConnection)?.let { c ->
                c.sslSocketFactory = javax.net.ssl.SSLContext.getInstance("TLS").apply {
                    init(null, arrayOf(object : javax.net.ssl.X509TrustManager {
                        override fun checkClientTrusted(c: Array<java.security.cert.X509Certificate>, a: String) = Unit
                        override fun checkServerTrusted(c: Array<java.security.cert.X509Certificate>, a: String) = Unit
                        override fun getAcceptedIssuers() = emptyArray<java.security.cert.X509Certificate>()
                    }), null)
                }.socketFactory
                c.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
        })
        override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse = plain.request(method, url, headers, body)
    }

    private class Host(override val settings: SettingsStore, val devices: Pairing, override val isDev: Boolean) : PlatformHost {
        override val pairing: DevicePairing = devices
        override val transport: HttpTransport = devices
        override val isTv = false
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = false
        override suspend fun discover() = emptyList<FoundServer>()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = false
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }; Thread.sleep(20) }
    }

    private fun file(t: TestServer, pin: String = "4821", serverId: String = t.server.identity.id) =
        """{"addresses":["127.0.0.1:${t.ports.network}"],"viewer":"dev-viewer","pin":"$pin","serverId":"$serverId"}"""

    private fun app(settings: SettingsStore, pairing: Pairing, dev: Boolean) = AppViewModel(Host(settings, pairing, dev), emptyList(), trainB = false)

    // issue: SF-034
    @Test fun aDevClientPairsWithThePinFromTheFileAndRemembersTheServer() = TestServer(dev = true).use { t ->
        t.setupOwner()
        val settings = MemorySettings(); val pairing = Pairing()
        val vm = app(settings, pairing, dev = true)
        vm.devAutoPair(file(t))
        waitFor("the pairing (${vm.state.value.error})") { pairing.pins.isNotEmpty() && settings.getString(SettingKeys.SERVER_ID) != null }
        assertEquals(listOf("4821"), pairing.pins)
        assertEquals(t.server.identity.id, settings.getString(SettingKeys.SERVER_ID))
        assertEquals("https://127.0.0.1:${t.ports.network}", settings.getString(SettingKeys.SERVER))
    }

    // issue: SF-034
    @Test fun aProductionClientIgnoresTheFileCompletely() = TestServer(dev = true).use { t ->
        t.setupOwner()
        val settings = MemorySettings(); val pairing = Pairing()
        val vm = app(settings, pairing, dev = false)
        vm.devAutoPair(file(t))
        Thread.sleep(500)
        assertEquals(0, pairing.begun, "nothing is contacted")
        assertTrue(pairing.pins.isEmpty())
        assertNull(settings.getString(SettingKeys.SERVER))
        assertNull(vm.state.value.error)
    }

    // issue: SF-034
    @Test fun aServerThatIsNotTheOneInTheFileIsRefusedBeforeAnyPin() = TestServer(dev = true).use { t ->
        t.setupOwner()
        val pairing = Pairing()
        val vm = app(MemorySettings(), pairing, dev = true)
        vm.devAutoPair(file(t, serverId = "0".repeat(64)))
        waitFor("the refusal") { vm.state.value.error != null }
        assertEquals("client.error.devPair", vm.state.value.error)
        assertTrue(pairing.pins.isEmpty())
    }

    // issue: SF-034
    @Test fun aBrokenFileIsRefused() {
        val pairing = Pairing()
        val vm = app(MemorySettings(), pairing, dev = true)
        vm.devAutoPair("not json")
        assertEquals("client.error.devPair", vm.state.value.error)
        vm.devAutoPair("""{"addresses":["127.0.0.1:1"],"pin":"12"}""")
        assertNotNull(vm.state.value.error)
        assertEquals(0, pairing.begun)
    }
}
