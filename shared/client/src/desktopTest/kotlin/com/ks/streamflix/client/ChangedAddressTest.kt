package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.net.HttpResponse
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SavedServers
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.ServerLink
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import com.ks.streamflix.server.pinnedContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A paired app whose server answers at another address than the saved one (specs/reconnect.md). */
@OptIn(ExperimentalCoroutinesApi::class)
class ChangedAddressTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    private val apps = TestApps()
    @AfterTest fun tearDown() { apps.stop(); Dispatchers.resetMain(); main.close() }

    /** The apps' pinned connections; every request's address is noted. */
    private class Pairing : DevicePairing {
        val asked = CopyOnWriteArrayList<String>()
        override val deviceName = "Test phone"
        override fun trust(serverId: String) = Unit
        override fun trustOnly(serverId: String?) = Unit
        override suspend fun begin(server: String) = Unit
        override suspend fun pair(client: StreamflixClient, pin: String, name: String): PairedServer = error("not part of this test")
        override fun transport(serverId: String): HttpTransport {
            val factory = pinnedContext(serverId).socketFactory
            val real = UrlConnectionTransport(5_000, 2_000, prepare = { c: HttpURLConnection ->
                (c as HttpsURLConnection).sslSocketFactory = factory
                c.hostnameVerifier = HostnameVerifier { _, _ -> true }
            })
            return object : HttpTransport {
                override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse {
                    asked += url
                    return real.request(method, url, headers, body)
                }
            }
        }
    }

    private class Host(override val settings: MemorySettings, override val pairing: Pairing, private val network: () -> List<FoundServer>) : PlatformHost {
        override val isTv = false
        override val transport: HttpTransport = object : HttpTransport {
            override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?) = throw IOException("an unpinned connection")
        }
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = true
        override suspend fun discover() = network()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = false
    }

    private class World(val server: TestServer, val credential: String, private val apps: TestApps) {
        val id = server.server.identity.id
        val address = "https://127.0.0.1:${server.ports.network}"
        /** Nothing listens here: where the server was before. */
        val old = "https://127.0.0.1:${ServerSocket(0).use { it.localPort }}"
        val settings = MemorySettings().apply {
            putString(SettingKeys.SERVER, old)
            putString(SettingKeys.SERVER_ID, id)
            putString(SettingKeys.SERVER_NAME, "Study")
            putString(SettingKeys.TOKEN, credential)
        }
        val pairing = Pairing()
        val clock = TestClock()
        val network = CopyOnWriteArrayList<FoundServer>()
        var discovering: () -> List<FoundServer> = { network.toList() }
        fun app(trainB: Boolean = false, watch: Boolean = false) = apps.keep(AppViewModel(Host(settings, pairing) { discovering() }, emptyList(), trainB = trainB, clock = clock, watchServer = watch))
    }

    private fun world(block: World.() -> Unit) = TestServer().use { server ->
        server.setupOwner()
        val credential = runBlocking {
            val library = server.server.ensureLibrary("Films", LibraryKind.MOVIES, mediaFolder("Alpha (2001).mkv" to 100).toString())
            server.server.libraries.scan(library.id)
            server.server.auth.addDevice(1, "Phone").second
        }
        World(server, credential, apps).block()
    }

    private fun AppViewModel.seen() = with(state.value) { "$screen busy=$busy error=$error link=$link rows=${rows.size} at ${client?.server}" }

    private fun AppViewModel.waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what ${seen()}" }; Thread.sleep(20) }
    }

    private fun AppViewModel.home() = waitFor("home") { state.value.screen == Screen.Home && !state.value.busy && state.value.rows.isNotEmpty() }

    // issue: SF-018
    @Test fun theServerIsFoundAtItsNewAddressWithoutPairingAgain() = world {
        network += FoundServer("Study", address, id)
        val vm = app()
        vm.home()
        assertEquals(address, vm.client!!.server)
        assertEquals(address, settings.getString(SettingKeys.SERVER))
        assertEquals(credential, settings.getString(SettingKeys.TOKEN))
        assertNull(vm.state.value.error)
    }

    @Test fun aSavedServerAmongSeveralMovesToo() = world {
        network += FoundServer("Study", address, id)
        val vm = app(trainB = true)
        vm.home()
        val saved = SavedServers(settings)
        assertEquals(address, saved.get(saved.current!!)!!.address)
        assertEquals(credential, saved.credential(saved.current!!))
    }

    // issue: SF-018
    @Test fun afterFiveTriesItStopsAndOffersToPairAgain() = world {
        val vm = app()
        vm.waitFor("given up") { vm.state.value.link == ServerLink.LOST && !vm.state.value.busy }
        assertEquals(listOf(2L, 4, 8, 16).map { it * 1_000 }, clock.pauses.toList())
        assertEquals(5, pairing.asked.size)
        assertEquals("Study", vm.state.value.serverName)
        assertEquals(Screen.Home, vm.state.value.screen)
        assertEquals("client.server.unable", vm.state.value.error)
        Thread.sleep(300)
        assertEquals(5, pairing.asked.size)

        // The server answers again by now: the PIN screen is for it, there, with no credential.
        network += FoundServer("Study", address, id)
        vm.pairAgain()
        vm.waitFor("the PIN screen") { vm.state.value.screen == Screen.Pair && !vm.state.value.busy }
        assertEquals(address, vm.client!!.server)
        assertNull(vm.client!!.token)
        assertEquals(ServerLink.OK, vm.state.value.link)
        // The earlier pairing is kept until a new one succeeds.
        assertEquals(credential, settings.getString(SettingKeys.TOKEN))
    }

    // issue: SF-036
    @Test fun aServerWhoseIdentityChangedIsToldAtOnceNotAfterFiftySeconds() = world {
        // The saved server's ID is not the one answering at its address now (a new data folder): the key cannot match.
        settings.putString(SettingKeys.SERVER, address)
        settings.putString(SettingKeys.SERVER_ID, "e".repeat(64))
        network += FoundServer("Study", address, id)
        val vm = app()
        vm.waitFor("told") { vm.state.value.link == ServerLink.LOST && !vm.state.value.busy }
        assertTrue(vm.state.value.identityChanged)
        assertTrue(clock.pauses.isEmpty(), "no waiting between tries: ${clock.pauses}")
        assertTrue(pairing.asked.size <= 1, "one try only: ${pairing.asked}")
    }

    // issue: SF-038
    @Test fun aServerThatStopsAnsweringIsShownOfflineAtOnceAndOnlineAgain() = world {
        settings.putString(SettingKeys.SERVER, address)
        val vm = app(watch = true)
        vm.home()
        assertEquals(false, vm.state.value.offline)
        val client = vm.client!!
        client.server = old // the server is closed: nothing answers
        vm.waitFor("offline") { vm.state.value.offline }
        assertEquals(ServerLink.OK, vm.state.value.link) // no fifty-second search
        client.server = address
        vm.waitFor("online again") { !vm.state.value.offline }
    }

    @Test fun aServerThatAppearsDuringTheTriesIsConnected() = world {
        var asks = 0
        discovering = { if (++asks < 3) emptyList() else listOf(FoundServer("Study", address, id)) }
        val vm = app()
        vm.home()
        assertEquals(address, settings.getString(SettingKeys.SERVER))
        assertEquals(2, clock.pauses.size)
    }

    /** Only the ID counts: a server of the same name and an impostor claiming the ID get no credential. */
    @Test fun anotherServerIsNeverTaken() = world {
        TestServer().use { other ->
            other.setupOwner()
            val there = "https://127.0.0.1:${other.ports.network}"
            network += FoundServer("Study", there, other.server.identity.id)
            network += FoundServer("Study", there, id) // claims the paired ID, shows another key
            val vm = app()
            vm.waitFor("given up") { vm.state.value.link == ServerLink.LOST && !vm.state.value.busy }
            assertTrue(there + "/api/v1/info" in pairing.asked, pairing.asked.toString())
            assertEquals(old, settings.getString(SettingKeys.SERVER))
            assertEquals(credential, settings.getString(SettingKeys.TOKEN))
            // Refused in the TLS handshake (the pinned connection), so the app never moved to it.
            assertEquals(old, vm.client!!.server)
        }
    }

    @Test fun onlyARevokedDeviceIsAskedToPairAgain() = world {
        network += FoundServer("Study", address, id)
        runBlocking { server.server.auth.devices().forEach { server.server.auth.revokeDevice(it.id) } }
        val vm = app()
        vm.waitFor("pairing") { vm.state.value.screen == Screen.Pair && !vm.state.value.busy }
        assertEquals("client.error.unpaired", vm.state.value.error)
        assertNull(settings.getString(SettingKeys.TOKEN))
    }

    @Test fun aFailingRequestFindsAServerThatMovedWhileTheAppWasOpen() = world {
        settings.putString(SettingKeys.SERVER, address)
        val vm = app()
        vm.home()
        vm.client!!.server = old
        network += FoundServer("Study", address, id)
        vm.refreshHome()
        vm.waitFor("the new address") { vm.client!!.server == address && !vm.state.value.busy && vm.state.value.error == null }
        assertNotNull(vm.state.value.rows.firstOrNull())
    }
}
