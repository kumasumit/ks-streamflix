package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.PairingLink
import com.ks.streamflix.api.QrChallenge
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.HttpResponse
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.plugin.WatchNextEntry
import com.ks.streamflix.client.plugin.WatchNextPlugin
import com.ks.streamflix.client.plugin.WatchNextRow
import com.ks.streamflix.client.plugin.watchNextServerPrefix
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SavedServers
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.ADD_SERVER
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.ServerLink
import com.ks.streamflix.pairing.QrClient
import com.ks.streamflix.pairing.QrPairingException
import com.ks.streamflix.plugins.qrpairing.QrPairingPlugin
import com.ks.streamflix.plugins.qrpairing.QrPairingService
import com.ks.streamflix.plugins.users.UsersPlugin
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import com.ks.streamflix.server.pinnedContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The saved servers and the single-server settings they keep in step with. */
class SavedServersTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    private fun single(settings: SettingsStore, id: String, address: String, token: String?, profile: String? = null) {
        settings.putString(SettingKeys.SERVER, address)
        settings.putString(SettingKeys.SERVER_ID, id)
        settings.putString(SettingKeys.TOKEN, token)
        settings.putString(SettingKeys.PROFILE, profile)
    }

    @Test fun theOneSavedServerBecomesTheFirstEntryHoweverOftenAsked() {
        val settings = MemorySettings().apply { single(this, a, "https://a:8742", "token-a", "7") }
        repeat(3) { SavedServers(settings).sync() }
        val servers = SavedServers(settings)
        val one = servers.all().single()
        assertEquals(a, one.serverId)
        assertEquals("https://a:8742", one.address)
        assertEquals(7L, one.profile)
        assertEquals("token-a", servers.credential(one.key))
        assertEquals(one.key, servers.current)
        // The old settings stay as they were.
        assertEquals("token-a", settings.getString(SettingKeys.TOKEN))
        assertEquals("https://a:8742", settings.getString(SettingKeys.SERVER))
    }

    @Test fun nothingPairedMakesNoEntry() {
        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, "https://a:8742") }
        SavedServers(settings).sync()
        assertTrue(SavedServers(settings).all().isEmpty())
    }

    @Test fun theOldSettingsHoldTheServerInUseAndChangesThereAreTakenOver() {
        val settings = MemorySettings()
        val servers = SavedServers(settings)
        val first = servers.save(a, "https://a:8742", "A", "token-a")
        val second = servers.save(b, "https://b:8742", "B", "token-b")
        assertEquals(listOf("token-b", b, "https://b:8742"), listOf(SettingKeys.TOKEN, SettingKeys.SERVER_ID, SettingKeys.SERVER).map(settings::getString))
        servers.use(first.key)
        assertEquals("token-a", settings.getString(SettingKeys.TOKEN))
        // A build without the list signs out, then pairs with the other server anew.
        settings.putString(SettingKeys.TOKEN, null)
        SavedServers(settings).sync()
        assertNull(servers.credential(first.key))
        assertEquals("token-b", servers.credential(second.key))
        single(settings, b, "https://b2:8742", "token-b2")
        SavedServers(settings).sync()
        assertEquals(2, servers.all().size)
        assertEquals(second.key, servers.current)
        assertEquals("token-b2", servers.credential(second.key))
        assertEquals(listOf("https://b2:8742", "https://b:8742"), servers.get(second.key)!!.addresses)
    }

    @Test fun aSwitchCutShortNeverPutsOneServersCredentialWithAnother() {
        val inner = MemorySettings()
        var writes = Int.MAX_VALUE
        val settings = object : SettingsStore {
            override fun getString(key: String) = inner.getString(key)
            override fun putString(key: String, value: String?) {
                if (writes-- <= 0) error("cut")
                inner.putString(key, value)
            }
        }
        val servers = SavedServers(settings)
        val first = servers.save(a, "https://a:8742", "A", "token-a")
        val second = servers.save(b, "https://b:8742", "B", "token-b")
        for (cut in 0..8) {
            writes = Int.MAX_VALUE
            servers.use(first.key)
            writes = cut
            runCatching { servers.use(second.key) }
            writes = Int.MAX_VALUE
            SavedServers(settings).sync()
            assertEquals("token-a", servers.credential(first.key), "after $cut writes")
            assertEquals("token-b", servers.credential(second.key), "after $cut writes")
            val inUse = servers.get(servers.current!!)!!
            assertEquals(inUse.serverId, inner.getString(SettingKeys.SERVER_ID))
            assertEquals(servers.credential(inUse.key), inner.getString(SettingKeys.TOKEN))
        }
        // Another server's credential found beside a new ID is not taken for it.
        servers.use(first.key)
        inner.putString(SettingKeys.SERVER_ID, "c".repeat(64))
        servers.sync()
        assertEquals(2, servers.all().size)
    }

    @Test fun removingTheServerInUsePutsAnotherInItsPlaceAndNumbersAreNotUsedAgain() {
        val settings = MemorySettings()
        val servers = SavedServers(settings)
        val first = servers.save(a, "https://a:8742", "A", "token-a")
        val second = servers.save(b, "https://b:8742", "B", "token-b")
        servers.remove(second.key)
        assertEquals(first.key, servers.current)
        assertEquals("token-a", settings.getString(SettingKeys.TOKEN))
        assertNull(settings.getString(SettingKeys.credential(second.key)))
        servers.remove(first.key)
        servers.sync()
        assertTrue(servers.all().isEmpty())
        assertNull(settings.getString(SettingKeys.TOKEN))
        assertNull(settings.getString(SettingKeys.SERVER))
        assertTrue(servers.save(a, "https://a:8742", "A", "again").key !in listOf(first.key, second.key))
    }
}

/** The apps with two real servers (phase 2, train B switched on or off by the test). */
@OptIn(ExperimentalCoroutinesApi::class)
class SeveralServersTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    private val apps = TestApps()
    @AfterTest fun tearDown() { apps.stop(); Dispatchers.resetMain(); main.close() }

    /** The key of the server on each port. */
    private val keys = ConcurrentHashMap<Int, String>()

    /** Where each request went and the credential it carried. */
    private val sent = CopyOnWriteArrayList<Pair<Int, String>>()

    private inner class Pairing : DevicePairing, HttpTransport {
        @Volatile var trusted = setOf<String>()
        var asked = 0
        override val deviceName = "Test phone"
        override fun trust(serverId: String) { trusted = trusted + serverId }
        override fun trustOnly(serverId: String?) { trusted = setOfNotNull(serverId) }
        override fun transport(serverId: String): HttpTransport = pinnedTo { serverId }
        /** The key the server being paired showed: the shared connection takes it too, as the real one does. */
        @Volatile private var showing: String? = null
        override suspend fun begin(server: String) { showing = keys[URI(server).port] }
        override suspend fun pair(client: StreamflixClient, pin: String, name: String): PairedServer = error("PIN pairing is not part of this test")
        override suspend fun pairLink(link: PairingLink, name: String, accept: (QrChallenge) -> Unit): LinkedServer = try {
            asked++
            val result = withContext(Dispatchers.IO) { QrClient.pair(link, name, accept) }
            trust(link.serverId)
            LinkedServer("https://${result.address}", PairedServer(link.serverId, result.serverName, result.credential))
        } catch (e: QrPairingException) {
            throw ApiException(0, e.code)
        }

        override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?) =
            pinnedTo { showing?.takeIf { it == keys[URI(url).port] } ?: trusted.single() }.request(method, url, headers, body)

        private fun pinnedTo(id: () -> String): HttpTransport = object : HttpTransport {
            override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse =
                UrlConnectionTransport(prepare = {
                    (it as HttpsURLConnection).sslSocketFactory = pinnedContext(id()).socketFactory
                    it.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                    // Past the handshake's rules: this is what would be sent to that port.
                    headers["Authorization"]?.let { auth -> sent += URI(url).port to auth.removePrefix("Bearer ") }
                }).request(method, url, headers, body)
        }
    }

    private class Host(override val settings: SettingsStore, override val pairing: Pairing, override val isTv: Boolean) : PlatformHost {
        override val transport: HttpTransport = pairing
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = true
        override val pinnedPlayback = true
        override suspend fun discover() = emptyList<FoundServer>()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = false
    }

    private class Row : WatchNextRow {
        val entries = LinkedHashMap<String, WatchNextEntry>()
        val adopted = mutableListOf<String>()
        override fun put(entry: WatchNextEntry) { entries[entry.key] = entry }
        override fun remove(key: String) { entries.remove(key) }
        override fun clear() = entries.clear()
        override fun clearServer(server: String) { entries.keys.removeAll { it.startsWith(watchNextServerPrefix(server)) } }
        override fun adopt(server: String) { adopted += server }
    }

    private class Server(val test: TestServer, val service: QrPairingService) {
        val id get() = test.server.identity.id
        val address get() = "https://127.0.0.1:${test.ports.network}"
        fun link() = service.link(runBlocking { service.open(1) }, id, listOf("127.0.0.1:${test.ports.network}"))
        fun devices() = runBlocking { test.server.auth.devices() }
    }

    /** A server with one film; both servers number it the same. */
    private fun withServer(film: String, profiles: Boolean = false, block: (Server) -> Unit) {
        val plugin = QrPairingPlugin(true, addresses = { listOf("127.0.0.1") })
        TestServer(plugins = listOfNotNull(plugin, if (profiles) UsersPlugin(true, pinIterations = 1_000) else null)).use { t ->
            t.setupOwner()
            val media = mediaFolder(film to 100)
            runBlocking { t.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { t.server.libraries.scan(it.id) } }
            keys[t.ports.network] = t.server.identity.id
            block(Server(t, plugin.service!!))
        }
    }

    private fun withTwo(block: (Server, Server) -> Unit) = withServer("Alpha (2001).mkv") { a -> withServer("Beta (2002).mkv") { b -> block(a, b) } }

    private fun waitFor(what: String, state: () -> Any? = { "" }, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what ${state()}" }; Thread.sleep(20) }
    }

    private fun app(settings: SettingsStore, row: Row = Row(), trainB: Boolean = true, tv: Boolean = false) =
        // Train B on its own: finding a server at home or away (train D) is HomeAwayTest's.
        apps.keep(AppViewModel(Host(settings, Pairing(), tv), listOf(WatchNextPlugin(row, enabled = true)), trainB = trainB, trainD = false, qr = true))

    private fun AppViewModel.home(film: String) = waitFor("home with $film", { "${state.value.screen}, ${state.value.error}" }) {
        state.value.screen == Screen.Home && !state.value.busy && state.value.rows.singleOrNull()?.items?.singleOrNull()?.title == film
    }

    private fun AppViewModel.pairWith(server: Server) {
        openPairingLink(server.link().encode(dev = false))
        waitFor("the question") { state.value.screen is Screen.PairLink }
        pairByLink()
    }

    /** The settings of an app as released: one server, paired. */
    private fun released(server: Server): MemorySettings {
        val (_, credential) = runBlocking { server.test.server.auth.addDevice(1, "Old phone") }
        return MemorySettings().apply {
            putString(SettingKeys.SERVER, server.address)
            putString(SettingKeys.SERVER_ID, server.id)
            putString(SettingKeys.TOKEN, credential)
        }
    }

    private fun assertEachCredentialWentToItsOwnServer(settings: SettingsStore, vararg servers: Server) {
        val saved = SavedServers(settings)
        val owner = saved.all().associate { saved.credential(it.key) to servers.first { s -> s.id == it.serverId }.test.ports.network }
        assertTrue(sent.isNotEmpty())
        sent.forEach { (port, credential) -> owner[credential]?.let { assertEquals(it, port, "a credential went to another server") } }
    }

    @Test fun twoServersSwitchWithoutPairingAgainEachWithItsOwnFocusAndWatchNext() = withTwo { a, b ->
        val settings = released(a)
        val row = Row()
        val vm = app(settings, row)
        vm.home("Alpha")
        val first = SavedServers(settings).current!!
        assertEquals(listOf(first), row.adopted)
        val alpha = vm.state.value.rows.single().items.single()
        vm.rememberFocus("home", alpha.id)
        vm.play(alpha)
        waitFor("player") { vm.state.value.screen is Screen.Playing }
        assertEquals(setOf(a.id), (vm.state.value.screen as Screen.Playing).request.serverPins)
        vm.playbackStopped(alpha, 30_000, 100_000)
        waitFor("saved") { row.entries.values.singleOrNull()?.server == first }

        vm.changeServer()
        assertEquals(Screen.Servers, vm.state.value.screen)
        assertEquals(first, vm.state.value.serverFocus)
        vm.addServer()
        assertEquals(Screen.Connect, vm.state.value.screen)
        vm.back()
        assertEquals(Screen.Servers, vm.state.value.screen)
        assertEquals(ADD_SERVER, vm.state.value.serverFocus)
        vm.addServer()
        vm.pairWith(b)
        vm.home("Beta")
        val second = SavedServers(settings).current!!
        assertEquals(listOf("Alpha", "Beta"), listOf(a, b).map { s -> runBlocking { s.test.server.libraries.items(1) }.single().title })
        assertNull(vm.state.value.lastFocused["home"], "the focus of one server is not another's")
        // Adding one leaves the other's entry.
        assertEquals(setOf(first), row.entries.values.map { it.server }.toSet())
        val beta = vm.state.value.rows.single().items.single()
        assertEquals(alpha.id, beta.id)
        vm.play(beta)
        waitFor("player") { vm.state.value.screen is Screen.Playing }
        (vm.state.value.screen as Screen.Playing).request.let { assertEquals(setOf(b.id), it.serverPins); assertTrue(it.url.startsWith(b.address)) }
        vm.playbackStopped(beta, 40_000, 100_000)
        waitFor("two entries") { row.entries.size == 2 }

        val asked = vm.state.value
        assertTrue(asked.error == null)
        val devices = a.devices().size to b.devices().size
        vm.switchServer(first)
        vm.home("Alpha")
        assertEquals(alpha.id, vm.state.value.lastFocused["home"])
        vm.switchServer(second)
        vm.home("Beta")
        // The server's address typed again opens it, with no new pairing.
        vm.changeServer()
        vm.addServer()
        vm.connect(a.address)
        vm.home("Alpha")
        assertEquals(devices, a.devices().size to b.devices().size)
        assertEquals(2, SavedServers(settings).all().size)

        // A Watch Next entry opens on its own server.
        vm.openFromOutside(beta.id, second)
        waitFor("its page (${vm.state.value.screen})") { (vm.state.value.screen as? Screen.Detail)?.item?.title == "Beta" }
        assertEquals(b.address, vm.state.value.server)
        // One of a server that is not there is ignored.
        vm.openFromOutside(beta.id, "99")
        assertEquals(b.address, vm.state.value.server)

        // Started again, it opens the server used last.
        app(settings).home("Beta")
        assertEachCredentialWentToItsOwnServer(settings, a, b)
    }

    @Test fun eachServerKeepsItsOwnProfileChoice() = withServer("Alpha (2001).mkv", profiles = true) { a ->
        withServer("Beta (2002).mkv", profiles = true) { b ->
            val kid = runBlocking { b.test.server.auth.addUser("Kid", "kid-pass-123").id }
            val settings = released(a)
            val vm = app(settings)
            fun choose(name: String) {
                waitFor("the picker", { "${vm.state.value.screen}, ${vm.state.value.error}" }) {
                    vm.state.value.screen == Screen.Profiles && !vm.state.value.busy && vm.state.value.profiles.any { it.name == name }
                }
                vm.chooseProfile(vm.state.value.profiles.single { it.name == name })
            }
            choose("owner")
            vm.home("Alpha")
            val first = SavedServers(settings).current!!
            vm.openPairingLink(b.service.link(runBlocking { b.service.open(kid) }, b.id, listOf("127.0.0.1:${b.test.ports.network}")).encode(dev = false))
            waitFor("the question") { vm.state.value.screen is Screen.PairLink }
            vm.pairByLink()
            choose("Kid")
            waitFor("home as Kid", { "${vm.state.value.screen}, ${vm.state.value.error}" }) { vm.state.value.screen == Screen.Home && vm.state.value.profile == "Kid" }
            val second = SavedServers(settings).current!!
            assertEquals(1L to kid, SavedServers(settings).let { it.get(first)!!.profile to it.get(second)!!.profile })
            vm.switchServer(first)
            waitFor("the first server's picker") { vm.state.value.screen == Screen.Profiles && !vm.state.value.busy }
            assertNull(vm.state.value.profile)
            assertEquals(1L, vm.lastProfile)
            assertEquals(listOf("owner"), vm.state.value.profiles.map { it.name })
            choose("owner")
            vm.home("Alpha")
            vm.switchServer(second)
            waitFor("the second server's picker") { vm.state.value.screen == Screen.Profiles && !vm.state.value.busy }
            assertEquals(kid, vm.lastProfile)
        }
    }

    @Test fun revokingOrRemovingAServerLeavesTheOther() = withTwo { a, b ->
        val settings = released(a)
        val row = Row()
        val vm = app(settings, row, tv = false)
        vm.home("Alpha")
        vm.pairWith(b)
        vm.home("Beta")
        val saved = SavedServers(settings)
        val (first, second) = saved.all().map { it.key }
        val tokenA = saved.credential(first)
        for (key in listOf(first, second)) row.put(WatchNextEntry("${watchNextServerPrefix(key)}item:1", 1, "x", null, null, null, 1, 2, false, key))

        runBlocking { b.devices().forEach { b.test.server.auth.revokeDevice(it.id) } }
        vm.onForeground()
        waitFor("pair again") { vm.state.value.screen == Screen.Pair }
        assertEquals("client.error.unpaired", vm.state.value.error)
        assertNull(saved.credential(second))
        assertEquals(tokenA, saved.credential(first))
        assertEquals(listOf(first), row.entries.values.map { it.server })
        vm.changeServer()
        assertEquals(listOf(true, false), vm.state.value.servers.map { it.signedIn })
        vm.switchServer(first)
        vm.home("Alpha")

        // The revoked one removed: the one in use is untouched.
        vm.changeServer()
        vm.askRemoveServer(second)
        assertEquals(true, vm.back(), "Back answers the question")
        assertNull(vm.state.value.removing)
        assertEquals(2, saved.all().size)
        vm.askRemoveServer(second)
        vm.removeServer()
        assertEquals(Screen.Servers, vm.state.value.screen)
        assertEquals(listOf(first), saved.all().map { it.key })
        assertEquals(tokenA, saved.credential(first))
        assertNull(settings.getString(SettingKeys.credential(second)))
        assertEquals(1, row.entries.size)
        vm.back()
        vm.onForeground()
        vm.home("Alpha")

        // The last one removed: nothing is left, and the app asks for a server.
        vm.changeServer()
        vm.askRemoveServer(first)
        vm.removeServer()
        assertEquals(Screen.Connect, vm.state.value.screen)
        assertTrue(saved.all().isEmpty())
        assertTrue(row.entries.isEmpty())
        assertNull(settings.getString(SettingKeys.TOKEN))
        assertNull(settings.getString(SettingKeys.SERVER_ID))
    }

    @Test fun removingTheServerInUseOffersTheOthers() = withTwo { a, b ->
        val settings = released(a)
        val vm = app(settings)
        vm.home("Alpha")
        vm.pairWith(b)
        vm.home("Beta")
        vm.changeServer()
        vm.askRemoveServer(SavedServers(settings).current!!)
        vm.removeServer()
        assertEquals(Screen.Servers, vm.state.value.screen)
        assertNull(vm.state.value.server)
        assertEquals(a.id, settings.getString(SettingKeys.SERVER_ID))
        vm.switchServer(vm.state.value.servers.single().key)
        vm.home("Alpha")
    }

    @Test fun anotherServerAtASavedAddressGetsNothing() = withTwo { a, b ->
        val settings = released(a)
        app(settings).home("Alpha")
        val saved = SavedServers(settings)
        val first = saved.current!!
        // The first server's saved address now leads to the second.
        saved.reached(first, b.address)
        settings.putString("server.$first.addresses", b.address)
        val vm = app(settings)
        // Not found is not an error: the app goes on looking, by the first server's name.
        waitFor("looking (${vm.state.value.screen})") { vm.state.value.link == ServerLink.SEARCHING }
        assertNull(vm.state.value.error)
        assertNotNull(saved.credential(first), "unreachable is not revoked")
        assertEquals(b.address, saved.get(first)!!.address)
        vm.changeServer()
        waitFor("the search to stop") { vm.state.value.link == ServerLink.OK }
        // Its other address still leads to it.
        settings.putString("server.$first.addresses", "${b.address} ${a.address}")
        saved.reached(first, b.address)
        val again = app(settings)
        again.home("Alpha")
        assertEquals(a.address, saved.get(first)!!.address)
    }

    @Test fun aBuildWithoutTheTrainKeepsAWorkingServerAndLosesNothing() = withTwo { a, b ->
        val settings = released(a)
        app(settings).home("Alpha")
        app(settings).home("Alpha")
        assertEquals(1, SavedServers(settings).all().size)
        app(settings).also { it.home("Alpha"); it.pairWith(b); it.home("Beta") }
        val saved = SavedServers(settings)
        val (first, second) = saved.all().map { it.key }
        val tokens = listOf(first, second).map(saved::credential)

        // Without the train: the server in use, as one server.
        val off = app(settings, trainB = false)
        off.home("Beta")
        assertEquals(false, off.keepsSeveralServers)
        // And with it again: both, as they were.
        app(settings).home("Beta")
        assertEquals(tokens, listOf(first, second).map(saved::credential))
        app(settings).also { it.home("Beta"); it.switchServer(first); it.home("Alpha") }
        app(settings, trainB = false).home("Alpha")

        // Signed out there, that server alone has to be paired again.
        val leaving = app(settings, trainB = false)
        leaving.home("Alpha")
        leaving.signOut()
        val back = app(settings)
        waitFor("pairing") { back.state.value.screen == Screen.Pair }
        assertNull(saved.credential(first))
        assertEquals(tokens[1], saved.credential(second))
        back.changeServer()
        back.switchServer(second)
        back.home("Beta")
    }

    // issue: SF-063
    @Test fun onPinScreenChangeServerOpensServersAndBackReturnsHome() = withTwo { a, b ->
        val settings = released(a)
        val vm = app(settings)
        vm.home("Alpha")
        vm.changeServer()
        assertEquals(Screen.Servers, vm.state.value.screen)
        vm.addServer()
        assertEquals(Screen.Connect, vm.state.value.screen)
        vm.connect(b.address)
        waitFor("PIN screen (${vm.state.value.error})") { vm.state.value.screen == Screen.Pair }
        vm.changeServer()
        assertEquals(Screen.Servers, vm.state.value.screen)
        assertTrue(vm.back(), "Back from Servers returns Home")
        assertEquals(Screen.Home, vm.state.value.screen)
        assertEquals(a.address, vm.state.value.server)
    }

    // issue: SF-064
    @Test fun savedServerAddressRefreshesFromDiscovery() = withTwo { a, b ->
        val settings = released(a)
        val saved = SavedServers(settings).apply { sync() }
        val key = saved.all().single().key
        // Simulate server moving IP (stored .3 stale address, discovery answers with real address).
        saved.reached(key, "https://127.0.0.1:1")
        val discovered = CopyOnWriteArrayList<FoundServer>()
        val pairing = Pairing()
        val customHost = object : PlatformHost {
            override val settings: SettingsStore = settings
            override val pairing: DevicePairing = pairing
            override val transport: HttpTransport = pairing
            override val isTv = false
            override val preferredLanguages = listOf("en")
            override val appVersion = "test"
            override val hasPlayer = true
            override suspend fun allowLocalNetwork() = true
            override fun localNetworkAllowed() = true
            override suspend fun discover(): List<FoundServer> = discovered.toList()
            @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) = Unit
            override fun openExternally(url: String) = false
        }
        discovered += FoundServer("Server A", a.address, a.id)
        val vm = apps.keep(AppViewModel(customHost, emptyList(), trainB = true, trainD = false))
        vm.openSettings()
        vm.changeServer()
        waitFor("saved address refreshed (${saved.get(key)?.address})") { saved.get(key)?.address == a.address }
        // The store changes first and the screen state follows from it: wait for both (SF-082, a race in this test).
        // issue: SF-082
        waitFor("servers list shows the refreshed address") { vm.state.value.servers.singleOrNull { it.key == key }?.address == a.address }
        assertEquals(a.address, vm.state.value.servers.single { it.key == key }.address)
    }
}
