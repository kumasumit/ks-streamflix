package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.plugins.backup.BackupPlugin
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import com.ks.streamflix.server.pinnedContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A server moved to another computer (phase 2, train C) while the old one still runs, as an app meets it. */
@OptIn(ExperimentalCoroutinesApi::class)
class MovedServerTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    /** The paired app's side: it accepts only the pinned key. */
    private class Pairing(private val id: String) : DevicePairing, HttpTransport {
        override val deviceName = "Test phone"
        override fun trust(serverId: String) = Unit
        override fun trustOnly(serverId: String?) = Unit
        override fun transport(serverId: String): HttpTransport = UrlConnectionTransport(prepare = {
            (it as HttpsURLConnection).sslSocketFactory = pinnedContext(serverId).socketFactory
            it.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
        })
        override suspend fun begin(server: String) = Unit
        override suspend fun pair(client: StreamflixClient, pin: String, name: String): PairedServer = error("not part of this test")
        override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?) = transport(id).request(method, url, headers, body)
    }

    private class Host(override val settings: MemorySettings, override val pairing: Pairing, private val network: () -> List<FoundServer>) : PlatformHost {
        override val isTv = false
        override val transport: HttpTransport = pairing
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = true
        override suspend fun discover() = network()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = false
    }

    private fun server(dir: Path) = TestServer(dir, listOf(BackupPlugin(true, iterations = 1_000, firstCheckSeconds = 3_600)))

    private fun copy(from: Path, to: Path) = Files.walk(from).use { files ->
        files.forEach { val target = to.resolve(from.relativize(it).toString()); if (Files.isDirectory(it)) Files.createDirectories(target) else Files.copy(it, target) }
    }

    /** The old server, the copy it was moved to (as a restore leaves it: the same data, a later number) and an app paired before the move. */
    private fun moved(block: (old: Site, new: Site, settings: MemorySettings) -> Unit) {
        val oldDir = Files.createTempDirectory("sf-old")
        var credential = ""
        server(oldDir).use { t ->
            t.setupOwner()
            val media = mediaFolder("Alpha (2001).mkv" to 100)
            runBlocking {
                t.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { t.server.libraries.scan(it.id) }
                credential = t.server.auth.addDevice(1, "Phone").second
            }
        }
        val newDir = Files.createTempDirectory("sf-new").also { copy(oldDir, it) }
        Files.writeString(newDir.resolve("identity/instance"), "5000")
        val old = Site(oldDir)
        val new = Site(newDir)
        try {
            assertEquals(old.id, new.id)
            val settings = MemorySettings().apply {
                putString(SettingKeys.SERVER, old.address)
                putString(SettingKeys.SERVER_ID, old.id)
                putString(SettingKeys.TOKEN, credential)
            }
            block(old, new, settings)
        } finally {
            old.stop()
            new.stop()
        }
    }

    private inner class Site(private val dir: Path) {
        private var running: TestServer? = server(dir)
        val id = running!!.server.identity.id
        val address = "https://127.0.0.1:${running!!.ports.network}"
        val instance: Long? = if (Files.exists(dir.resolve("identity/instance"))) 5000 else null
        val up get() = running != null
        fun found() = FoundServer("test", address, id, instance)
        fun stop() { running?.close(); running = null }
    }

    private fun app(settings: MemorySettings, id: String, trainB: Boolean, vararg sites: Site, trainC: Boolean = true) =
        AppViewModel(Host(settings, Pairing(id)) { sites.filter { it.up }.map { it.found() } }, emptyList(), trainB = trainB, trainC = trainC)

    private fun AppViewModel.waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what: ${state.value.screen}, ${state.value.error}" }; Thread.sleep(20) }
    }

    private fun AppViewModel.home() = waitFor("home") { state.value.screen == Screen.Home && !state.value.busy && state.value.rows.isNotEmpty() }

    private fun AppViewModel.refused(error: String, screen: Screen) = waitFor(error) { state.value.error == error && state.value.screen == screen && client == null && state.value.rows.isEmpty() }

    @Test fun twoRunningCopiesAreRefusedUntilTheOldOneIsShutDown() = moved { old, new, settings ->
        for (trainB in listOf(false, true)) {
            val own = MemorySettings().apply { listOf(SettingKeys.SERVER, SettingKeys.SERVER_ID, SettingKeys.TOKEN).forEach { putString(it, settings.getString(it)) } }
            val refusedAt = if (trainB) Screen.Servers else Screen.Connect
            app(own, old.id, trainB, old, new).refused("client.error.twoCopies", refusedAt)
            // The pairing stays, and the old copy is from now on refused even alone.
            assertEquals(settings.getString(SettingKeys.TOKEN), own.getString(SettingKeys.TOKEN))
            app(own, old.id, trainB, old).refused("client.error.oldCopy", refusedAt)
        }
        // The moved one, reached while the old one still runs, is refused too.
        val own = MemorySettings().apply { listOf(SettingKeys.SERVER_ID, SettingKeys.TOKEN).forEach { putString(it, settings.getString(it)) }; putString(SettingKeys.SERVER, new.address) }
        app(own, old.id, false, old, new).refused("client.error.twoCopies", Screen.Connect)
        old.stop()
        app(own, old.id, false, old, new).home()
    }

    @Test fun anAppThatKnowsTheMovedServerFindsNothingWrongWithItAlone() = moved { old, new, settings ->
        old.stop()
        val vm = app(settings.apply { putString(SettingKeys.SERVER, new.address) }, old.id, true, old, new)
        vm.home()
        Thread.sleep(300)
        assertEquals(Screen.Home, vm.state.value.screen)
        assertEquals("5000", settings.getString("instance.${old.id}"))
    }

    @Test fun withoutTheTrainTheAppAsksNothing() = moved { old, new, settings ->
        val vm = app(settings, old.id, false, old, new, trainC = false)
        vm.home()
        Thread.sleep(300)
        assertEquals(Screen.Home, vm.state.value.screen)
        assertEquals(null, settings.getString("instance.${old.id}"))
    }
}
