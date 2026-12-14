package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.api.MarkSource
import com.ks.streamflix.api.PlaybackMark
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.plugins.playbackmarks.PlaybackMarksPlugin
import com.ks.streamflix.plugins.watchstate.WatchStatePlugin
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import com.ks.streamflix.client.plugin.PlaybackMarksPlugin as MarksClient
import com.ks.streamflix.client.plugin.WatchStatePlugin as WatchStateClient

/** Next episode in the apps, against the real server (phase 2, train A switched on for the test). */
@OptIn(ExperimentalCoroutinesApi::class)
class NextEpisodeFlowTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val apps = TestApps()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() = apps.release(main)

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

    private fun withShow(enabled: Boolean, block: (TestServer, AppViewModel, SettingsStore) -> Unit) {
        TestServer(plugins = listOf(WatchStatePlugin(), PlaybackMarksPlugin(enabled = false))).use { s ->
            s.setupOwner()
            val media = mediaFolder(*(1..5).map { "Show/Season 1/Show S01E0$it.mkv" to 1000 + it }.toTypedArray())
            runBlocking { s.server.ensureLibrary("Shows", LibraryKind.SHOWS, media.toString()).also { s.server.libraries.scan(it.id) } }
            val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, s.token) }
            val vm = apps.keep(AppViewModel(Host(settings), listOf(WatchStateClient(), MarksClient(enabled))))
            waitFor("home") { vm.state.value.screen == Screen.Home }
            block(s, vm, settings)
        }
    }

    private fun AppViewModel.playing() = state.value.screen as? Screen.Playing

    private fun AppViewModel.moveOn(viewer: Viewer, to: Int): Screen.Playing {
        playNext(playing()!!.item, 600_000, viewer)
        waitFor("episode $to") { playing()?.item?.episode == to }
        return playing()!!
    }

    private val untouched = Viewer(interacted = false, skippedIntro = false)

    @Test fun episodesFollowOneAnotherAndAskAfterThreeUntouched() = withShow(enabled = true) { s, vm, _ ->
        val first = vm.state.value.rows.single().items.first { it.episode == 1 }
        vm.openItem(first)
        vm.play(first)
        waitFor("player") { vm.playing() != null }
        // A server without marks still has a next episode.
        assertEquals(2, vm.playing()!!.request.guide?.next?.episode)
        assertEquals(emptyList<PlaybackMark>(), vm.playing()!!.request.guide?.marks)

        val second = vm.moveOn(Viewer(interacted = false, skippedIntro = true), 2)
        assertEquals(0L, second.request.startMs)
        assertEquals(true, second.request.guide?.skipIntroOnce)
        assertEquals(false, second.request.guide?.askStillWatching)
        assertEquals(false, vm.moveOn(untouched, 3).request.guide?.askStillWatching)
        assertEquals(false, vm.playing()!!.request.guide?.skipIntroOnce)
        val fourth = vm.moveOn(untouched, 4)
        assertEquals(true, fourth.request.guide?.askStillWatching, "after three episodes without input")
        val fifth = vm.moveOn(Viewer(interacted = true, skippedIntro = false), 5)
        assertEquals(false, fifth.request.guide?.askStillWatching)
        assertNull(fifth.request.guide?.next, "the last episode has no card")

        // Back leads to the page of the episode watched last; the one before counts as watched.
        vm.playbackStopped(fifth.item, 100_000, 600_000)
        waitFor("detail") { (vm.state.value.screen as? Screen.Detail)?.item?.episode == 5 && vm.state.value.resumeMs == 100_000L }
        val saved = runBlocking { vm.client!!.progress(first.libraryId) }.associateBy { it.itemId }
        assertEquals(true, saved[first.id]?.watched)
        assertEquals(true, saved[fourth.item.id]?.watched)
        vm.back()
        waitFor("home") { vm.state.value.screen == Screen.Home }
    }

    @Test fun inputStartsTheCountAgainAndSettingsAreKeptOnTheDevice() = withShow(enabled = true) { _, vm, settings ->
        settings.putString(SettingKeys.AUTO_SKIP_INTRO, "true")
        settings.putString(SettingKeys.AUTO_PLAY_NEXT, "false")
        val first = vm.state.value.rows.single().items.first { it.episode == 1 }
        vm.play(first)
        waitFor("player") { vm.playing() != null }
        assertEquals(true to false, vm.playing()!!.request.guide!!.let { it.autoSkipIntro to it.autoPlayNext })
        vm.moveOn(untouched, 2)
        vm.moveOn(untouched, 3)
        assertEquals(false, vm.moveOn(Viewer(interacted = true, skippedIntro = false), 4).request.guide?.askStillWatching)
    }

    @Test fun withTheFlagOffThereIsNoGuide() = withShow(enabled = false) { _, vm, _ ->
        val first = vm.state.value.rows.single().items.first { it.episode == 1 }
        vm.play(first)
        waitFor("player") { vm.playing() != null }
        assertNull(vm.playing()!!.request.guide)
        assertEquals(0, vm.plugins.settingsSections.size)
        assertEquals(0, vm.plugins.playbackSettings.size)
        vm.playNext(first, 600_000, untouched)
        assertEquals(1, vm.playing()?.item?.episode)
    }
}
