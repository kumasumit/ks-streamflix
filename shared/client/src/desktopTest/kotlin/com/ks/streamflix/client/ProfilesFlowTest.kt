package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.plugin.ClientPlugin
import com.ks.streamflix.client.plugin.ClientPluginContext
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.plugins.users.UsersPlugin
import com.ks.streamflix.plugins.watchstate.WatchStatePlugin
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.ks.streamflix.client.plugin.WatchStatePlugin as WatchStateClient

/** The apps' profile picker, as a paired device against the real server (phase 2, train B switched on or off by the test). */
@OptIn(ExperimentalCoroutinesApi::class)
class ProfilesFlowTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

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

    /** Counts how often the app drops what it handed outside (the TV's Watch Next row). */
    private class Outside : ClientPlugin {
        override val id = "outside"
        var cleared = 0
        override fun install(context: ClientPluginContext) = context.addSignOutListener { cleared++ }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }; Thread.sleep(20) }
    }

    private class Setup(val server: TestServer, val settings: SettingsStore, val kid: Long, val device: Long, val setPin: (Long, String?) -> Unit)

    /** A server with the owner and "Kid", and a device paired for Kid that may use the owner's profile, which has a PIN. */
    private fun withServer(profiles: Boolean = true, block: (Setup) -> Unit) {
        TestServer(plugins = listOf(WatchStatePlugin(), UsersPlugin(profiles, pinIterations = 1_000))).use { s ->
            s.setupOwner()
            val media = mediaFolder("One (2001).mkv" to 100)
            runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }
            val kid = runBlocking { s.server.auth.addUser("Kid", "kid-pass-123").id }
            val (device, credential) = runBlocking { s.server.auth.addDevice(kid, "TV") }
            fun put(path: String, json: String) = check(s.send(path, "PUT", json).statusCode() in listOf(204, 404))
            put("/api/v1/plugins/users/profiles/devices/$device", """{"profiles":[1]}""")
            val setPin = { id: Long, pin: String? -> put("/api/v1/plugins/users/profiles/$id/pin", if (pin == null) "{}" else """{"pin":"$pin"}""") }
            setPin(1, "2468")
            val settings = MemorySettings().apply { putString(SettingKeys.SERVER, s.base); putString(SettingKeys.TOKEN, credential) }
            block(Setup(s, settings, kid, device, setPin))
        }
    }

    private fun app(settings: SettingsStore, trainB: Boolean = true, outside: Outside = Outside()) =
        AppViewModel(Host(settings), listOf(WatchStateClient(), outside), trainB = trainB)

    private fun AppViewModel.screen() = state.value.screen
    private fun AppViewModel.choose(name: String) = chooseProfile(state.value.profiles.first { it.name == name })

    @Test fun choosingAProfileWithAndWithoutAPinAndSwitching() = withServer { setup ->
        val outside = Outside()
        val vm = app(setup.settings, outside = outside)
        waitFor("the picker") { vm.screen() == Screen.Profiles && !vm.state.value.busy }
        assertEquals(listOf("owner" to true, "Kid" to false), vm.state.value.profiles.map { it.name to it.pin })
        // An item asked for from outside waits until someone is watching.
        val item = runBlocking { setup.server.server.libraries.items(1) }.single()
        vm.openFromOutside(item.id)

        vm.choose("owner")
        assertEquals("owner", vm.state.value.pinFor?.name)
        // Back from the PIN returns to the profiles, the focus on the one left.
        assertEquals(true, vm.back())
        assertNull(vm.state.value.pinFor)
        assertEquals(1L, vm.state.value.lastFocused["profiles"])
        vm.choose("owner")
        vm.enterPin("0000")
        waitFor("a refusal") { vm.state.value.error == "profiles.error.wrongPin" }
        assertEquals(Screen.Profiles, vm.screen())
        vm.enterPin("2468")
        waitFor("the item") { (vm.screen() as? Screen.Detail)?.item?.id == item.id }
        assertEquals("owner", vm.state.value.profile)
        vm.back()
        waitFor("home") { vm.screen() == Screen.Home && vm.state.value.rows.isNotEmpty() }
        assertEquals(0, outside.cleared)
        // The device's name on the server, which the administrator may change.
        assertEquals("TV", vm.state.value.device)
        runBlocking { setup.server.server.auth.renameDevice(setup.device, "Hall TV") }
        vm.refreshDeviceName()
        waitFor("the new name") { vm.state.value.device == "Hall TV" }

        vm.rememberFocus("home", item.id)
        vm.switchProfile()
        waitFor("the picker") { vm.screen() == Screen.Profiles && !vm.state.value.busy }
        // Back leaves the profile as it was.
        vm.back()
        assertEquals(Screen.Home, vm.screen())
        waitFor("loaded") { !vm.state.value.busy }
        vm.switchProfile()
        waitFor("the picker") { vm.screen() == Screen.Profiles && !vm.state.value.busy }
        vm.choose("Kid")
        waitFor("home as Kid") { vm.screen() == Screen.Home && vm.state.value.profile == "Kid" }
        // Another viewer: nothing of the last one stays.
        assertEquals(1, outside.cleared)
        assertNull(vm.state.value.lastFocused["home"])
        assertEquals(setup.kid, vm.lastProfile)
        assertEquals(false, vm.back(), "the home screen is the first screen")

        // The app started again asks who is watching, the focus on the last profile.
        val again = app(setup.settings)
        waitFor("the picker") { again.screen() == Screen.Profiles }
        assertEquals(setup.kid, again.lastProfile)
    }

    /** The owner's input cases for a profile's PIN: refused before sending, wrong, and too many wrong ones. */
    @Test fun aProfilePinThatIsEmptyShortWrongOrTriedTooOftenOpensNothing() = withServer { setup ->
        val vm = app(setup.settings)
        waitFor("the picker") { vm.screen() == Screen.Profiles && !vm.state.value.busy }
        vm.choose("owner")
        for (input in listOf("", "12", "   ")) {
            vm.enterPin(input)
            assertEquals("profiles.error.pinFormat", vm.state.value.error, "\"$input\" is refused before it is sent")
            assertEquals("owner", vm.state.value.pinFor?.name)
        }
        // Wrong ones: each is answered, none opens the profile; after too many the profile is locked, and then even the right PIN waits.
        var locked = false
        repeat(8) { n ->
            vm.enterPin("%04d".format(n + 1))
            waitFor("answer ${n + 1}") { !vm.state.value.busy && vm.state.value.error != null && vm.state.value.error != "profiles.error.pinFormat" }
            val error = vm.state.value.error!!
            assertTrue(error == "profiles.error.wrongPin" || error == "profiles.error.locked", "attempt ${n + 1}: $error")
            assertNull(vm.state.value.profile, "nothing opened")
            if (error == "profiles.error.locked") locked = true
            // The picker may be shown again after a refusal: ask for the same profile again.
            if (vm.state.value.pinFor == null) vm.choose("owner")
        }
        assertTrue(locked, "the profile is locked after repeated wrong PINs")
        vm.enterPin("2468")
        waitFor("the locked answer") { !vm.state.value.busy && vm.state.value.error == "profiles.error.locked" }
        assertNull(vm.state.value.profile)
    }

    @Test fun anEndedProfileSessionAsksAgainAndARevokedDevicePairsAgain() = withServer { setup ->
        val vm = app(setup.settings)
        waitFor("the picker") { vm.screen() == Screen.Profiles && !vm.state.value.busy }
        vm.choose("Kid")
        waitFor("home") { vm.screen() == Screen.Home && !vm.state.value.busy }
        // The administrator sets a PIN: the session ends, and the next request asks again.
        setup.setPin(setup.kid, "1111")
        vm.refreshHome()
        waitFor("the picker") { vm.screen() == Screen.Profiles && vm.state.value.profiles.any { it.name == "Kid" && it.pin } }
        assertNull(vm.state.value.profile)
        assertEquals(true, setup.settings.getString(SettingKeys.TOKEN) != null, "still paired")
        vm.choose("Kid")
        vm.enterPin("1111")
        waitFor("home") { vm.screen() == Screen.Home && !vm.state.value.busy }
        // While playing, too.
        val item = vm.state.value.rows.single().items.single()
        vm.play(item)
        waitFor("player") { vm.screen() is Screen.Playing && !vm.state.value.busy }
        setup.setPin(setup.kid, null)
        vm.playbackProgress(item, 1_000, 60_000)
        waitFor("the picker") { vm.screen() == Screen.Profiles }
        vm.playbackStopped(item, 1_000, 60_000)
        assertEquals(Screen.Profiles, vm.screen())

        runBlocking { setup.server.server.auth.revokeDevice(setup.device) }
        waitFor("loaded") { !vm.state.value.busy }
        vm.onForeground()
        waitFor("signed out") { setup.settings.getString(SettingKeys.TOKEN) == null }
        assertNull(setup.settings.getString(SettingKeys.PROFILE))
    }

    @Test fun aServerWithoutProfilesGoesStraightHome() = withServer(profiles = false) { setup ->
        val vm = app(setup.settings)
        waitFor("home") { vm.screen() == Screen.Home && !vm.state.value.busy }
        assertNull(vm.state.value.profile)
    }

    @Test fun withTheFlagOffNothingIsAsked() = withServer(profiles = false) { setup ->
        val vm = app(setup.settings, trainB = false)
        waitFor("home") { vm.screen() == Screen.Home && !vm.state.value.busy }
        assertEquals(1, vm.state.value.rows.size)
    }
}
