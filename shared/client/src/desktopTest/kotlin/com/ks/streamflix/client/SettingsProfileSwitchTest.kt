package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.Profile
import com.ks.streamflix.api.ProfileNames
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.avatarInitials
import com.ks.streamflix.plugins.users.UsersPlugin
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
import com.ks.streamflix.client.plugin.WatchStatePlugin as WatchStateClient

/**
 * Settings' profile drop-down against the real server (specs/settings-page.md): a profile with a PIN switches only once the PIN is right,
 * Back from its PIN returns to Settings with nothing changed; and the shown name falls back to the main one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsProfileSwitchTest {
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

    private fun AppViewModel.screen() = state.value.screen
    private fun AppViewModel.profileNamed(name: String) = state.value.profiles.first { it.name == name }

    // issue: SF-096
    @Test fun aPinProfileFromSettingsSwitchesOnlyWithTheRightPinAndBackLeavesSettingsUnchanged() {
        TestServer(plugins = listOf(WatchStatePlugin(), UsersPlugin(true, pinIterations = 1_000))).use { s ->
            s.setupOwner()
            val media = mediaFolder("One (2001).mkv" to 100)
            runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }
            val kid = runBlocking { s.server.auth.addUser("Kid", "kid-pass-123").id }
            val (device, credential) = runBlocking { s.server.auth.addDevice(kid, "TV") }
            check(s.send("/api/v1/plugins/users/profiles/devices/$device", "PUT", """{"profiles":[1]}""").statusCode() == 204)
            check(s.send("/api/v1/plugins/users/profiles/1/pin", "PUT", """{"pin":"2468"}""").statusCode() == 204)
            check(s.send(com.ks.streamflix.api.UsersApi.user(1), "PUT", """{"displayNames":{"hi":"मालिक"}}""").statusCode() == 200)
            val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, credential) }
            val vm = apps.keep(AppViewModel(Host(settings), listOf(WatchStateClient()), trainB = true))
            waitFor("the picker") { vm.screen() == Screen.Profiles && !vm.state.value.busy }
            vm.chooseProfile(vm.profileNamed("Kid"))
            waitFor("home as Kid") { vm.screen() == Screen.Home && vm.state.value.profile == "Kid" && !vm.state.value.busy }

            vm.openSettings()
            vm.refreshDeviceName()
            waitFor("the profiles for the drop-down") { vm.state.value.profiles.size == 2 }
            val owner = vm.profileNamed("owner")
            assertEquals(true to true, owner.pin to owner.owner)
            assertEquals("मालिक", owner.shownName("hi"))
            // The active profile changes nothing.
            vm.chooseProfileInSettings(vm.profileNamed("Kid"))
            assertEquals(Screen.Settings, vm.screen())

            // A PIN profile asks for its PIN; Back returns to Settings, still watching as Kid.
            vm.chooseProfileInSettings(owner)
            assertEquals(Screen.Profiles, vm.screen())
            assertEquals("owner", vm.state.value.pinFor?.name)
            assertEquals(true, vm.back())
            assertEquals(Screen.Settings, vm.screen())
            assertNull(vm.state.value.pinFor)
            assertEquals("Kid", vm.state.value.profile)

            // A wrong PIN does not switch.
            vm.chooseProfileInSettings(owner)
            vm.enterPin("0000")
            waitFor("a refusal") { vm.state.value.error == "profiles.error.wrongPin" && !vm.state.value.busy }
            assertEquals(Screen.Profiles, vm.screen())
            assertEquals("Kid", vm.state.value.profile)
            assertEquals(kid, vm.state.value.activeProfile?.id)
            // The right one does: home as the owner.
            vm.enterPin("2468")
            waitFor("home as the owner") { vm.screen() == Screen.Home && vm.state.value.profile == "owner" }
            assertEquals(mapOf("hi" to "मालिक"), vm.state.value.activeProfile?.displayNames)
            assertEquals(false, vm.back(), "home is the first screen again")

            // A profile without a PIN switches at once.
            vm.openSettings()
            vm.refreshDeviceName()
            waitFor("the profiles") { vm.state.value.profiles.size == 2 && !vm.state.value.busy }
            vm.chooseProfileInSettings(vm.profileNamed("Kid"))
            waitFor("home as Kid") { vm.screen() == Screen.Home && vm.state.value.profile == "Kid" }
        }
    }

    // issue: SF-096
    @Test fun theShownNameFallsBackToTheMainName() {
        val p = Profile(1, "Aarav Shah", displayNames = mapOf("hi" to "आरव शाह"))
        assertEquals("आरव शाह", p.shownName("hi"))
        assertEquals("आरव शाह", p.shownName("hi-IN"), "a region is ignored")
        assertEquals("Aarav Shah", p.shownName("en"))
        assertEquals("Aarav Shah", p.shownName("fr"), "a language without a name")
        assertEquals("Aarav Shah", p.copy(displayNames = mapOf("hi" to "  ")).shownName("hi"), "a blank name")
        assertEquals("Aarav Shah", p.copy(displayNames = emptyMap()).shownName("hi"))
        assertEquals("आरव", Profile(2, "Aarav", displayNames = mapOf("hi" to " आरव ")).shownName("hi"), "trimmed")
        // Kids: another than the owner with an age limit of 12 or less.
        assertEquals(listOf(true, true, false, false, false), listOf(0, 12, 14, null, 7).mapIndexed { i, age -> ProfileNames.isKids(i == 4, age) })
        // Initials follow the shown name; a Devanagari letter keeps its vowel sign.
        assertEquals("AS", avatarInitials(p.shownName("en")))
        assertEquals("आ", avatarInitials(p.shownName("hi")))
        assertEquals("कि", avatarInitials("किरण"))
        assertEquals("?", avatarInitials(" "))
    }
}
