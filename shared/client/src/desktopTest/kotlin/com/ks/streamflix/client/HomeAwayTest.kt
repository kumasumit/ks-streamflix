package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.DevicePermissions
import com.ks.streamflix.api.EndpointList
import com.ks.streamflix.api.EndpointsApi
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.api.SignedEndpoints
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.HttpResponse
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SavedServers
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.ServerLink
import com.ks.streamflix.plugins.remoteaccess.RemoteAccessPlugin
import com.ks.streamflix.plugins.users.UsersPlugin
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.domain.ServerIdentity
import com.ks.streamflix.server.mediaFolder
import com.ks.streamflix.server.pinnedContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpRequest
import java.nio.file.Files
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A clock a test moves: a pause takes no real time. */
internal class TestClock : AppClock {
    @Volatile var wall = System.currentTimeMillis()
    @Volatile private var passed = 0L
    val pauses = CopyOnWriteArrayList<Long>()
    override fun now() = wall
    override fun elapsed() = passed
    override suspend fun pause(millis: Long) {
        pauses += millis
        passed += millis
        delay(1)
    }
    fun pass(millis: Long) { passed += millis }
}

/** The signed address lists as an app takes them (specs/endpoints.md). */
class SignedEndpointsTest {
    private val identity = ServerIdentity.loadOrCreate(Files.createTempDirectory("sf-id"))
    private val other = ServerIdentity.loadOrCreate(Files.createTempDirectory("sf-id"))
    private val clock = TestClock()
    private val settings = MemorySettings()
    private val servers = SavedServers(settings)
    private val server = servers.save(identity.id, "https://192.168.1.2:8742", "Home", "credential")
    private val endpoints = ServerEndpoints(servers, clock)

    private fun list(sequence: Long = 10, remote: List<String> = listOf("home.example.org:8744")) = EndpointList(
        identity.id, sequence, clock.wall, clock.wall + EndpointsApi.LIFETIME_MILLIS, listOf("192.168.1.3:8742"), remote,
    )

    private fun sign(list: EndpointList, by: ServerIdentity = identity, shown: ServerIdentity = by, prefix: String = EndpointsApi.SIGNED_PREFIX): SignedEndpoints {
        val payload = ApiV1.json.encodeToString(list)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(by.privateKey as PrivateKey)
            update((prefix + payload).toByteArray())
            sign()
        }
        val base64 = Base64.getEncoder()
        return SignedEndpoints(payload, base64.encodeToString(shown.certificate.publicKey.encoded), base64.encodeToString(signature))
    }

    private fun refused(signed: SignedEndpoints, why: String) {
        val before = servers.endpoints(server.key)
        assertFalse(endpoints.accept(server, signed), why)
        assertEquals(before, servers.endpoints(server.key), why)
    }

    @Test fun onlyAListSignedByThePinnedKeyIsKeptAndTried() {
        val good = sign(list())
        refused(sign(list(), by = other), "another server's key")
        refused(sign(list(), by = other, shown = identity), "the pinned key shown, another one signing")
        refused(sign(list(), prefix = ""), "signed for something else")
        refused(good.copy(payload = good.payload.replace("home.example.org", "evil.example.org")), "changed after signing")
        refused(good.copy(signature = "AAAA"), "no signature")
        refused(good.copy(publicKey = "not a key"), "no key")
        refused(sign(list().copy(serverId = other.id)), "for another server")
        refused(sign(list().copy(expiresAt = clock.wall)), "expired")
        refused(sign(list().copy(expiresAt = clock.wall + EndpointsApi.LIFETIME_MILLIS + 1)), "good for too long")
        for (address in listOf("home.example.org", "https://home.example.org:1", "home.example.org:70000", "a b:1", "user@host:1", "host:1/path")) {
            refused(sign(list(remote = listOf(address))), address)
        }
        assertNull(endpoints.kept(server))
        assertEquals(listOf(Candidate("https://192.168.1.2:8742", true)), endpoints.candidates(server))

        assertTrue(endpoints.accept(server, good))
        assertEquals(
            listOf(Candidate("https://192.168.1.2:8742", true), Candidate("https://192.168.1.3:8742", true), Candidate("https://home.example.org:8744", false)),
            endpoints.candidates(server),
        )
        // Checked again when read: what is changed where it is kept counts for nothing.
        settings.putString("server.${server.key}.endpoints", servers.endpoints(server.key)!!.replace("home.example.org", "evil.example.org"))
        assertNull(endpoints.kept(server))
    }

    @Test fun anEarlierListNeverReplacesALaterOneUntilThatHasExpired() {
        assertTrue(endpoints.accept(server, sign(list(sequence = 10))))
        refused(sign(list(sequence = 9, remote = listOf("old.example.org:1"))), "an earlier list")
        assertTrue(endpoints.accept(server, sign(list(sequence = 11, remote = emptyList()))))
        assertEquals(emptyList(), endpoints.kept(server)!!.remote)
        clock.wall += EndpointsApi.LIFETIME_MILLIS + 1
        assertNull(endpoints.kept(server), "expired")
        assertEquals(listOf(Candidate("https://192.168.1.2:8742", true)), endpoints.candidates(server))
        assertTrue(endpoints.accept(server, sign(list(sequence = 1))))
    }

    @Test fun pairingAgainOrRemovingTheServerForgetsItsList() {
        assertTrue(endpoints.accept(server, sign(list())))
        servers.save(identity.id, server.address, "Home", "another")
        assertNull(servers.endpoints(server.key))
        assertTrue(endpoints.accept(server, sign(list())))
        servers.remove(server.key)
        assertNull(settings.getString("server.${server.key}.endpoints"))
    }
}

/** The app leaving home and coming back (phase 2, train D), with a real server on loopback only. */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeAwayTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    private val apps = TestApps()
    @AfterTest fun tearDown() { apps.stop(); Dispatchers.resetMain(); main.close() }

    private data class Probe(val port: Int, val connectMillis: Int, val readMillis: Int)

    /** The apps' pinned connections, where some ports can be out of reach, as from another network. */
    private class Pairing : DevicePairing {
        val unreachable: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        val probes = CopyOnWriteArrayList<Probe>()
        private val active = AtomicInteger()
        @Volatile private var lastRequest = 0L

        /** No request on its way, and none for [millis]: nothing late can change what the app has stored. */
        fun quietFor(millis: Long) = active.get() == 0 && System.currentTimeMillis() - lastRequest >= millis
        override val deviceName = "Test phone"
        override fun trust(serverId: String) = Unit
        override fun trustOnly(serverId: String?) = Unit
        override suspend fun begin(server: String) = Unit
        override suspend fun pair(client: StreamflixClient, pin: String, name: String): PairedServer = error("not part of this test")

        override fun transport(serverId: String): HttpTransport = pinned(serverId, 10_000, 10_000)

        override fun probe(serverId: String, connectMillis: Int, readMillis: Int): HttpTransport {
            val real = pinned(serverId, connectMillis, readMillis)
            return object : HttpTransport {
                override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse {
                    probes += Probe(URI(url).port, connectMillis, readMillis)
                    return real.request(method, url, headers, body)
                }
            }
        }

        private fun pinned(serverId: String, connectMillis: Int, readMillis: Int): HttpTransport {
            val factory = pinnedContext(serverId).socketFactory
            val real = UrlConnectionTransport(readMillis, connectMillis, prepare = { c: HttpURLConnection ->
                (c as HttpsURLConnection).sslSocketFactory = factory
                c.hostnameVerifier = HostnameVerifier { _, _ -> true }
            })
            return object : HttpTransport {
                override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse {
                    if (URI(url).port in unreachable) throw IOException("no route")
                    active.incrementAndGet()
                    try {
                        return real.request(method, url, headers, body)
                    } finally {
                        lastRequest = System.currentTimeMillis()
                        active.decrementAndGet()
                    }
                }
            }
        }
    }

    private class Host(override val settings: SettingsStore, override val pairing: Pairing) : PlatformHost {
        override val isTv = false
        override val transport: HttpTransport = object : HttpTransport {
            override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?) = throw IOException("not used")
        }
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = true
        override val pinnedPlayback = true
        override suspend fun discover() = emptyList<FoundServer>()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = false
    }

    /** A paired app and its server, remote access on and this device allowed. */
    private inner class World(val server: TestServer, val device: Long, val settings: MemorySettings, val remotePort: Int) {
        val pairing = Pairing()
        val clock = TestClock()
        val homePort = server.ports.network
        val home = "https://127.0.0.1:$homePort"
        val away = "https://127.0.0.1:$remotePort"
        fun app(trainD: Boolean = true) = apps.keep(AppViewModel(Host(settings, pairing), emptyList(), trainB = true, trainD = trainD, clock = clock))
        val saved get() = SavedServers(settings)
        val key get() = saved.current!!
        val credential get() = saved.credential(key)
        fun allow(allowed: Boolean) = assertEquals(204, server.send(ProfilesApi.devicePermissions(device), "PUT", ApiV1.json.encodeToString(DevicePermissions(null, allowed))).statusCode())
        /** At home, until the signed addresses are kept. */
        fun startedAtHome(): AppViewModel = app().also { vm ->
            vm.shows("home")
            waitFor("the addresses") { saved.current != null && saved.endpoints(key) != null }
            // The start asks for the list more than once: a late answer must not land after the test changes the server.
            waitFor("the start to end", { vm.seen() }) { pairing.quietFor(750) }
        }
    }

    private fun TestServer.form(path: String, form: Map<String, String>) {
        val csrf = "abcdefghijklmnopqrstuvwx"
        val body = (form + ("csrf" to csrf)).entries.joinToString("&") { (k, v) -> "$k=${java.net.URLEncoder.encode(v, Charsets.UTF_8)}" }
        val request = HttpRequest.newBuilder(URI("$base$path"))
            .header("Cookie", "sf_session=$token; sf_csrf=$csrf").header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build()
        assertEquals(302, http.send(request, java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode(), path)
    }

    private fun freePort() = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

    private fun world(block: World.() -> Unit) {
        val plugins = listOf(UsersPlugin(true, pinIterations = 1_000), RemoteAccessPlugin(true, true, addresses = { listOf("127.0.0.1") }, ipv6 = { emptyList() }))
        TestServer(plugins = plugins, trainD = true).use { server ->
            server.setupOwner()
            runBlocking {
                val library = server.server.ensureLibrary("Films", LibraryKind.MOVIES, mediaFolder("Alpha (2001).mkv" to 100).toString())
                server.server.libraries.scan(library.id)
            }
            val (device, credential) = runBlocking { server.server.auth.addDevice(1, "Phone") }
            val remotePort = freePort()
            server.form("/plugins/remote-access/on", mapOf("port" to "$remotePort"))
            server.form("/plugins/remote-access/address", mapOf("address" to "127.0.0.1"))
            val settings = MemorySettings().apply {
                putString(SettingKeys.SERVER, "https://127.0.0.1:${server.ports.network}")
                putString(SettingKeys.SERVER_ID, server.server.identity.id)
                putString(SettingKeys.TOKEN, credential)
            }
            val world = World(server, device, settings, remotePort)
            world.allow(true)
            world.block()
        }
    }

    private fun waitFor(what: String, state: () -> Any? = { "" }, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what ${state()}" }; Thread.sleep(20) }
    }

    private fun AppViewModel.seen() = with(state.value) { "$screen busy=$busy error=$error link=$link rows=${rows.size} at ${client?.server}" }

    /** On the profiles or the home screen, choosing the first profile when asked, with the film there. */
    private fun AppViewModel.shows(what: String) {
        waitFor(what, { seen() }) { !state.value.busy && (state.value.screen == Screen.Home && state.value.rows.isNotEmpty() || state.value.screen == Screen.Profiles && state.value.profiles.isNotEmpty()) }
        if (state.value.screen == Screen.Profiles) {
            chooseProfile(state.value.profiles.first())
            shows(what)
        }
    }

    private fun AppViewModel.at(address: String) = waitFor("the server at $address", { seen() }) {
        client?.server == address && !state.value.busy && state.value.error == null && state.value.link == ServerLink.OK
    }

    @Test fun theAppFollowsTheServerAwayAndBackHomeFirst() = world {
        val vm = startedAtHome()
        assertEquals(home, vm.client!!.server)

        pairing.unreachable += homePort
        pairing.probes.clear()
        vm.onForeground()
        vm.at(away)
        // Home first, briefly; then from outside.
        assertEquals(listOf(Probe(homePort, 500, 2_000), Probe(remotePort, 5_000, 10_000)), pairing.probes.toList())
        assertEquals(listOf("Alpha"), vm.state.value.rows.single().items.map { it.title })
        // The remote address is never taken for a home one.
        assertEquals(listOf(home), saved.get(key)!!.addresses)
        assertEquals(home, settings.getString(SettingKeys.SERVER))
        // Playback goes to the same address, with the same pinned key.
        val item = vm.state.value.rows.single().items.single()
        vm.play(item)
        waitFor("player", { vm.seen() }) { vm.state.value.screen is Screen.Playing }
        val request = (vm.state.value.screen as Screen.Playing).request
        assertTrue(request.url.startsWith("$away/"), request.url)
        assertEquals(setOf(server.server.identity.id), request.serverPins)
        vm.playbackStopped(item, 0, 0)
        vm.at(away)

        pairing.unreachable.clear()
        pairing.probes.clear()
        vm.onForeground()
        vm.at(home)
        assertEquals(listOf(Probe(homePort, 500, 2_000)), pairing.probes.toList())
        assertTrue(clock.pauses.isEmpty())
    }

    @Test fun theAppStartsAwayFromHomeAndARequestThatFailsLooksAgain() = world {
        startedAtHome()
        pairing.unreachable += homePort
        // Opened again, away from home.
        val vm = app()
        vm.shows("home from outside")
        assertEquals(away, vm.client!!.server)
        // Home again, and the way from outside gone: the failing request finds the server.
        pairing.unreachable.clear()
        pairing.unreachable += remotePort
        vm.refreshHome()
        vm.at(home)
        waitFor("rows", { vm.seen() }) { vm.state.value.rows.isNotEmpty() }
    }

    @Test fun playbackThatLosesTheServerGoesOnAtTheAddressThatAnswers() = world {
        val vm = startedAtHome()
        val item = vm.state.value.rows.single().items.single()
        vm.play(item)
        waitFor("player", { vm.seen() }) { vm.state.value.screen is Screen.Playing }
        pairing.unreachable += homePort
        assertTrue(vm.playbackFailed(item, 30_000, PlaybackProblem.NETWORK))
        waitFor("playing from outside", { vm.seen() }) { (vm.state.value.screen as? Screen.Playing)?.request?.url?.startsWith("$away/") == true }
        val request = (vm.state.value.screen as Screen.Playing).request
        assertEquals(30_000, request.startMs)
        assertEquals(1, request.attempt)
        assertEquals(setOf(server.server.identity.id), request.serverPins)
        // Failing again where it started is not tried once more.
        assertFalse(vm.playbackFailed(item, 30_000, PlaybackProblem.NETWORK))
    }

    @Test fun theSearchGivesUpAfterFiveTriesAndLooksAgainOnReturn() = world {
        val vm = startedAtHome()
        pairing.unreachable += listOf(homePort, remotePort)
        vm.onForeground()
        waitFor("given up", { vm.seen() }) { vm.state.value.link == ServerLink.LOST && !vm.state.value.busy }
        assertEquals(listOf(2L, 4, 8, 16).map { it * 1_000 }, clock.pauses.toList())
        assertEquals("client.server.unable", vm.state.value.error)
        // Nothing goes on by itself, and the pairing stays.
        val tried = pairing.probes.size
        Thread.sleep(300)
        assertEquals(tried, pairing.probes.size)
        assertNotNull(credential)

        pairing.unreachable -= remotePort
        vm.onForeground()
        vm.at(away)
    }

    @Test fun aDeviceNoLongerAllowedFromOutsideIsToldAtOnce() = world {
        val vm = startedAtHome()
        pairing.unreachable += homePort
        allow(false)
        vm.onForeground()
        waitFor("refused", { vm.seen() }) { vm.state.value.error == "remote.error.notAllowed" && !vm.state.value.busy }
        assertTrue(clock.pauses.isEmpty())
        assertEquals(ServerLink.OK, vm.state.value.link)
        assertNotNull(credential)
    }

    /** A TLS server of another key: counts the connections and keeps whatever it is told. */
    private class Impostor(port: Int) : AutoCloseable {
        val connections = AtomicInteger()
        val heard = CopyOnWriteArrayList<String>()
        private val socket: SSLServerSocket

        init {
            val identity = ServerIdentity.loadOrCreate(Files.createTempDirectory("sf-impostor"))
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(identity.keyStore, identity.keyStorePassword) }
            val context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
            socket = context.serverSocketFactory.createServerSocket(port, 16, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    runCatching {
                        socket.accept().use { connection ->
                            connections.incrementAndGet()
                            connection.soTimeout = 2_000
                            val buffer = ByteArray(4096)
                            val read = connection.getInputStream().read(buffer)
                            if (read > 0) heard += String(buffer, 0, read)
                        }
                    }
                }
            }
        }

        override fun close() = socket.close()
    }

    @Test fun aServerWithAnotherKeyAtAStoredAddressGetsNoCredential() = world {
        val vm = startedAtHome()
        pairing.unreachable += homePort
        // Remote access stops; something else takes its address, which the app has stored.
        server.form("/plugins/remote-access/off", emptyMap())
        Impostor(remotePort).use { impostor ->
            vm.onForeground()
            waitFor("given up", { vm.seen() }) { vm.state.value.link == ServerLink.LOST && !vm.state.value.busy }
            // The accept thread counts on its own time.
            val end = System.currentTimeMillis() + 5_000
            while (impostor.connections.get() == 0 && System.currentTimeMillis() < end) Thread.sleep(20)
            assertTrue(impostor.connections.get() > 0, "it was tried: probes=${pairing.probes.toList()} impostor=$remotePort ${vm.seen()}")
            assertEquals(emptyList(), impostor.heard.toList(), "it was told nothing")
            assertNotNull(credential)
            assertNotNull(saved.endpoints(key))
        }
    }

    @Test fun changingServerStopsTheSearchOfTheStart() = world {
        startedAtHome()
        pairing.unreachable += listOf(homePort, remotePort)
        // A clock that waits for good: the search is still going.
        val still = object : AppClock by clock { override suspend fun pause(millis: Long) = kotlinx.coroutines.awaitCancellation() }
        val vm = apps.keep(AppViewModel(Host(settings, pairing), emptyList(), trainB = true, trainD = true, clock = still))
        waitFor("searching", { vm.seen() }) { vm.state.value.link == ServerLink.SEARCHING && vm.state.value.screen == Screen.Loading }
        vm.changeServer()
        waitFor("the servers", { vm.seen() }) { vm.state.value.screen == Screen.Servers && !vm.state.value.busy && vm.state.value.link == ServerLink.OK }
        assertFalse(vm.back())
    }

    @Test fun withoutTrainDNoSignedListIsAskedOrKept() = world {
        val vm = app(trainD = false)
        vm.shows("home")
        pairing.unreachable += homePort
        vm.onForeground()
        // Only the addresses the app met are tried: the one from outside is not known to it.
        waitFor("given up", { vm.seen() }) { vm.state.value.link == ServerLink.LOST && !vm.state.value.busy }
        assertNull(saved.endpoints(key))
        assertTrue(pairing.probes.all { it.port == homePort }, pairing.probes.toString())
        pairing.unreachable.clear()
        vm.onForeground()
        vm.at(home)
    }

}
