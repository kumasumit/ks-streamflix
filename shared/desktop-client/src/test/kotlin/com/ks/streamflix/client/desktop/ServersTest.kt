package com.ks.streamflix.client.desktop

import androidx.lifecycle.viewModelScope
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.OpenPairing
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.pinnedTransport
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SavedServers
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.ServerLink
import com.ks.streamflix.server.TestServer
import com.ks.utility.playbackengine.vlc.VlcLocation
import com.ks.utility.playbackengine.vlc.VlcPlayerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Several servers in the desktop client (phase 2, train B): real PIN pairing and the real pinned connections. */
@OptIn(ExperimentalCoroutinesApi::class)
class ServersTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    private val apps = mutableListOf<AppViewModel>()
    // An app may still be looking for a server: it is stopped before the main dispatcher is given back.
    @AfterTest fun tearDown() { runBlocking { apps.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }; Dispatchers.resetMain(); main.close() }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }; Thread.sleep(20) }
    }

    private fun TestServer.openPairing(): String {
        val answer = send(PairingApi.WINDOW, "POST", ApiV1.json.encodeToString(OpenPairing(1)))
        check(answer.statusCode() in 200..299) { "pairing window: ${answer.statusCode()} ${answer.body()}" }
        return ApiV1.json.parseToJsonElement(answer.body()).jsonObject.getValue("pin").jsonPrimitive.content
    }

    private fun AppViewModel.home() = waitFor("home (${state.value.screen}, ${state.value.error})") { state.value.screen == Screen.Home && !state.value.busy && state.value.error == null }

    private fun AppViewModel.pairWith(server: TestServer, address: String) {
        waitFor("connect screen") { state.value.screen == Screen.Connect }
        connect(address)
        waitFor("pairing screen (${state.value.error})") { state.value.screen == Screen.Pair }
        pair(server.openPairing())
        home()
    }

    @Test fun twoServersPairedByPinKeepTheirOwnKeysAndCredentials() = TestServer().use { first ->
        TestServer().use { second ->
            first.setupOwner(); second.setupOwner()
            Forwarder(first.ports.network).use { at ->
                val folder = Files.createTempDirectory("sf-client")
                val plain = MemorySettings()
                val settings = ClientSettings(plain, PrivateFile(folder.resolve("credential")))
                val vlc = File(System.getProperty("streamflix.test.vlc", ""))
                val engine = VlcPlayerEngine.create(listOf(VlcLocation(File(vlc, "lib"), File(vlc, "plugins")), VlcLocation(vlc)), listOf("--aout=dummy"))
                try {
                    val host = DesktopClientHost("test", settings, engine, "Test computer")
                    // Train B on its own; train D’s signed addresses are HomeAwayTest’s.
                    val vm = AppViewModel(host, clientPlugins(), trainB = true, trainD = false).also { apps += it }
                    vm.pairWith(first, at.base)
                    vm.changeServer()
                    vm.addServer()
                    vm.pairWith(second, second.networkBase)

                    val saved = SavedServers(settings)
                    val (a, b) = saved.all()
                    assertEquals(listOf(first.server.identity.id, second.server.identity.id), listOf(a.serverId, b.serverId))
                    assertTrue(saved.credential(a.key) != saved.credential(b.key))
                    // Credentials are in private files, never with the plain settings.
                    assertEquals(setOf("credential", "credential-${a.key}", "credential-${b.key}"), folder.toFile().list()!!.toSet())
                    listOf(SettingKeys.TOKEN, SettingKeys.credential(a.key), SettingKeys.credential(b.key)).forEach { assertEquals(null, plain.getString(it)) }

                    // Each server's pinned connection reaches that server and no other.
                    runBlocking {
                        StreamflixClient(pinnedTransport(a.serverId), at.base, saved.credential(a.key)).libraries()
                        assertFailsWith<ApiException> { StreamflixClient(pinnedTransport(a.serverId), second.networkBase, saved.credential(a.key)).libraries() }
                        // The shared connection now trusts only the server shown.
                        assertFailsWith<ApiException> { StreamflixClient(host.transport, at.base).info() }
                    }

                    vm.switchServer(a.key)
                    vm.home()
                    assertEquals(at.base, vm.state.value.server)
                    // The second server takes the first one's address: not taken for it, and nothing is forgotten.
                    at.target = second.ports.network
                    at.cut()
                    vm.refreshHome()
                    waitFor("looking") { vm.state.value.link == ServerLink.SEARCHING }
                    assertEquals(null, vm.state.value.error)
                    assertTrue(saved.credential(a.key) != null)
                    vm.switchServer(b.key)
                    vm.home()

                    // Revoked on the second only.
                    runBlocking { second.server.auth.devices().forEach { second.server.auth.revokeDevice(it.id) } }
                    vm.onForeground()
                    waitFor("pair again") { vm.state.value.screen == Screen.Pair }
                    assertEquals(null, saved.credential(b.key))
                    at.target = first.ports.network
                    at.cut()
                    vm.switchServer(a.key)
                    vm.home()
                    assertEquals(1, runBlocking { first.server.auth.devices() }.size)
                } finally {
                    engine.release()
                }
            }
        }
    }
}
