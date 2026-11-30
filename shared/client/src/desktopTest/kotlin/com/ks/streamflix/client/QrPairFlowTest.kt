package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.api.PairingLink
import com.ks.streamflix.api.QrChallenge
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.HttpResponse
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.pairing.QrClient
import com.ks.streamflix.pairing.QrPairingException
import com.ks.streamflix.plugins.qrpairing.QrPairingPlugin
import com.ks.streamflix.plugins.qrpairing.QrPairingService
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.pinnedContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The apps' side of pairing by QR code or link, against the real server (phase 2, train B switched on or off by the test). */
@OptIn(ExperimentalCoroutinesApi::class)
class QrPairFlowTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    /** The apps' pairing with its link half on the real client; the pinned transport trusts what was paired. */
    private class Pairing : DevicePairing, HttpTransport {
        val trusted = mutableSetOf<String>()
        var asked = 0
        override val deviceName = "Test phone"
        override fun trust(serverId: String) { trusted += serverId }
        override fun trustOnly(serverId: String?) { trusted.retainAll(setOfNotNull(serverId)); serverId?.let(::trust) }
        override fun transport(serverId: String): HttpTransport = pinnedTo { serverId }
        override suspend fun begin(server: String) = Unit
        override suspend fun pair(client: StreamflixClient, pin: String, name: String): PairedServer = error("PIN pairing is not part of this test")
        override suspend fun pairLink(link: PairingLink, name: String, accept: (QrChallenge) -> Unit): LinkedServer = try {
            asked++
            val result = withContext(Dispatchers.IO) { QrClient.pair(link, name, accept) }
            trust(link.serverId)
            LinkedServer("https://${result.address}", PairedServer(link.serverId, result.serverName, result.credential))
        } catch (e: QrPairingException) {
            throw ApiException(0, e.code)
        }

        private val plain = UrlConnectionTransport()
        override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse {
            if (!url.startsWith("https://")) return plain.request(method, url, headers, body)
            return pinnedTo { trusted.single() }.request(method, url, headers, body)
        }

        private fun pinnedTo(id: () -> String): HttpTransport = object : HttpTransport {
            override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?) =
                UrlConnectionTransport(prepare = {
                    (it as HttpsURLConnection).sslSocketFactory = pinnedContext(id()).socketFactory
                    it.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                }).request(method, url, headers, body)
        }
    }

    private class Host(override val settings: SettingsStore, val devices: Pairing, override val isTv: Boolean, override val isDev: Boolean) : PlatformHost {
        override val pairing: DevicePairing = devices
        override val transport: HttpTransport = devices
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = false
        override suspend fun discover() = emptyList<FoundServer>()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = false
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }; Thread.sleep(20) }
    }

    private class Server(val test: TestServer, val service: QrPairingService) {
        fun link() = service.link(runBlocking { service.open(1) }, test.server.identity.id, listOf("127.0.0.1:${test.ports.network}"))
    }

    private fun withServer(dev: Boolean = false, block: (Server) -> Unit) {
        val plugin = QrPairingPlugin(true, addresses = { listOf("127.0.0.1") })
        TestServer(plugins = listOf(plugin), dev = dev).use { t ->
            t.setupOwner()
            block(Server(t, plugin.service!!))
        }
    }

    private fun app(settings: SettingsStore = MemorySettings(), pairing: Pairing = Pairing(), tv: Boolean = false, dev: Boolean = false, trainB: Boolean = true, qr: Boolean = true) =
        AppViewModel(Host(settings, pairing, tv, dev), emptyList(), trainB = trainB, qr = qr)

    private fun AppViewModel.screen() = state.value.screen

    @Test fun aLinkAsksFirstThenPairsAndIsRemembered() = withServer { server ->
        val settings = MemorySettings()
        val pairing = Pairing()
        val vm = app(settings, pairing)
        assertTrue(vm.pairsByLink)
        vm.openPairingLink(server.link().encode(dev = false))
        waitFor("the question") { vm.screen() is Screen.PairLink }
        Thread.sleep(100)
        assertEquals(0, pairing.asked, "nothing before the owner of the device confirms")
        vm.pairByLink("  Pocket  ")
        waitFor("home (${vm.state.value.error})") { vm.screen() == Screen.Home && !vm.state.value.busy }
        assertEquals(server.test.server.identity.id, settings.getString(SettingKeys.SERVER_ID))
        assertEquals("https://127.0.0.1:${server.test.ports.network}", settings.getString(SettingKeys.SERVER))
        assertTrue(settings.getString(SettingKeys.TOKEN)!!.startsWith(PairingApi.CREDENTIAL_PREFIX))
        assertEquals(listOf("Pocket"), runBlocking { server.test.server.auth.devices() }.map { it.name })
    }

    @Test fun aRefusedLinkLeavesTheServerInUse() = withServer { first ->
        withServer { second ->
            val settings = MemorySettings()
            val vm = app(settings)
            vm.openPairingLink(first.link().encode(dev = false))
            waitFor("the question") { vm.screen() is Screen.PairLink }
            vm.pairByLink()
            waitFor("home") { vm.screen() == Screen.Home && !vm.state.value.busy }
            val token = settings.getString(SettingKeys.TOKEN)
            val spent = second.link()
            second.service.close()
            vm.openPairingLink(spent.encode(dev = false))
            vm.pairByLink()
            waitFor("the refusal") { vm.state.value.error == "qr.error.none" }
            assertEquals(token, settings.getString(SettingKeys.TOKEN))
            assertEquals(first.test.server.identity.id, settings.getString(SettingKeys.SERVER_ID))
            vm.back()
            assertEquals(Screen.Home, vm.screen())
        }
    }

    @Test fun aDevAppRefusesAProductionServerBeforeProvingAndKeepsToItsOwnLinks() = withServer { server ->
        val vm = app(dev = true)
        waitFor("connect") { vm.screen() == Screen.Connect }
        vm.openPairingLink(server.link().encode(dev = false))
        waitFor("not a link of this app") { vm.state.value.error == "client.qr.link" }
        vm.openPairingLink(server.link().encode(dev = true))
        vm.pairByLink()
        waitFor("refused (${vm.state.value.error})") { vm.state.value.error == "client.error.devOnly" }
        assertEquals(0, server.service.current()!!.failures)
        assertTrue(runBlocking { server.test.server.auth.devices() }.isEmpty())
    }

    @Test fun aLinkThatComesWhileTheAppStartsIsAskedAboutAfterwards() = withServer { server ->
        // A saved server that cannot be reached keeps the app starting for a moment.
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, "https://127.0.0.1:1") }
        val pairing = Pairing().apply { trust("0".repeat(64)) }
        val vm = app(settings, pairing)
        vm.openPairingLink(server.link().encode(dev = false))
        waitFor("the question") { vm.screen() is Screen.PairLink }
        vm.back()
        assertEquals(Screen.Pair, vm.screen())
    }

    @Test fun aTvAndABuildWithoutTheTrainOrTheFlagTakeNoLinks() = withServer { server ->
        for (vm in listOf(app(tv = true), app(trainB = false), app(qr = false))) {
            waitFor("connect") { vm.screen() == Screen.Connect }
            assertEquals(false, vm.pairsByLink)
            vm.openPairingLink(server.link().encode(dev = false))
            Thread.sleep(100)
            assertEquals(Screen.Connect, vm.screen())
            assertNull(vm.state.value.error)
        }
    }
}
