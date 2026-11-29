package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.plugin.WatchNextEntry
import com.ks.streamflix.client.plugin.WatchNextPlugin
import com.ks.streamflix.client.plugin.WatchNextRow
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.plugins.watchstate.WatchStatePlugin
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.ks.streamflix.client.plugin.PlaybackMarksPlugin as MarksClient
import com.ks.streamflix.client.plugin.WatchStatePlugin as WatchStateClient

/** The TV's Watch Next row and opening an item from it, against the real server (train A switched on for the test). */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchNextFlowTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    private class Row : WatchNextRow {
        val entries = ConcurrentHashMap<String, WatchNextEntry>()
        override fun put(entry: WatchNextEntry) { entries[entry.key] = entry }
        override fun remove(key: String) { entries.remove(key) }
        override fun clear() = entries.clear()
        override fun clearServer(server: String) = error("one server only")
        override fun adopt(server: String) = error("one server only")
    }

    private class Host(override val settings: SettingsStore) : PlatformHost {
        override val isTv = true
        override val transport: HttpTransport = UrlConnectionTransport()
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = true
        override suspend fun discover() = emptyList<FoundServer>()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = false
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }; Thread.sleep(20) }
    }

    private fun withShow(enabled: Boolean, block: (TestServer, AppViewModel, Row) -> Unit) {
        TestServer(plugins = listOf(WatchStatePlugin())).use { s ->
            s.setupOwner()
            val media = mediaFolder(*(1..2).map { "Show/Season 1/Show S01E0$it.mkv" to 1000 + it }.toTypedArray())
            runBlocking { s.server.ensureLibrary("Shows", LibraryKind.SHOWS, media.toString()).also { s.server.libraries.scan(it.id) } }
            val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
            val row = Row()
            val vm = AppViewModel(Host(settings), listOf(WatchStateClient(), MarksClient(true), WatchNextPlugin(row, enabled)))
            waitFor("home") { vm.state.value.screen == Screen.Home }
            block(s, vm, row)
        }
    }

    private fun AppViewModel.playing() = state.value.screen as? Screen.Playing
    private fun AppViewModel.episode(number: Int) = state.value.rows.single().items.first { it.episode == number }

    @Test fun theRowFollowsWhatIsWatched() = withShow(enabled = true) { s, vm, row ->
        val first = vm.episode(1)
        vm.play(first)
        waitFor("player") { vm.playing() != null }

        vm.playbackProgress(first, 60_000, 600_000)
        waitFor("entry") { row.entries.size == 1 }
        val entry = row.entries.values.single()
        assertEquals(first.id, entry.itemId)
        assertEquals(60_000L to 600_000L, entry.positionMs to entry.durationMs)
        assertEquals(1 to false, entry.episode to entry.upNext)
        // Nothing that leaves the app names the server or the sign-in.
        listOf(s.base, s.base.substringAfter("//"), s.token!!).forEach { assertFalse(it in entry.toString()) }

        vm.playNext(first, 600_000, Viewer(interacted = true, skippedIntro = false))
        waitFor("next episode in the row") { row.entries.values.singleOrNull()?.episode == 2 }
        assertTrue(row.entries.values.single().upNext)

        val second = vm.playing()!!.item
        vm.playbackStopped(second, 590_000, 600_000)
        waitFor("removed when finished") { row.entries.isEmpty() }
    }

    @Test fun signingOutEmptiesTheRow() = withShow(enabled = true) { _, vm, row ->
        val first = vm.episode(1)
        vm.play(first)
        waitFor("player") { vm.playing() != null }
        vm.playbackStopped(first, 60_000, 600_000)
        waitFor("entry") { row.entries.size == 1 }
        vm.signOut()
        waitFor("empty") { row.entries.isEmpty() }
    }

    @Test fun anEntryOpensItsItemAlsoFromAStartingApp() = withShow(enabled = true) { s, vm, _ ->
        val second = vm.episode(2)
        vm.openFromOutside(second.id)
        waitFor("page") { (vm.state.value.screen as? Screen.Detail)?.item?.id == second.id }
        vm.back()
        assertEquals(Screen.Home, vm.state.value.screen)

        val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
        val starting = AppViewModel(Host(settings), listOf(WatchStateClient()))
        starting.openFromOutside(second.id)
        waitFor("page after start") { (starting.state.value.screen as? Screen.Detail)?.item?.id == second.id }
    }

    @Test fun withTheFlagOffTheRowIsLeftAlone() = withShow(enabled = false) { _, vm, row ->
        val first = vm.episode(1)
        vm.play(first)
        waitFor("player") { vm.playing() != null }
        vm.playbackStopped(first, 60_000, 600_000)
        waitFor("detail or home") { vm.playing() == null }
        Thread.sleep(200)
        assertTrue(row.entries.isEmpty())
    }
}
