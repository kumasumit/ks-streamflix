package com.ks.streamflix.client.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.ks.streamflix.client.DevicePairing
import com.ks.streamflix.client.FoundServer
import com.ks.streamflix.client.PairedServer
import com.ks.streamflix.client.PinPairing
import com.ks.streamflix.client.PlatformHost
import com.ks.streamflix.client.PlayRequest
import com.ks.streamflix.client.PlaybackProblem
import com.ks.streamflix.client.ProvideLanguage
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.StreamflixApp
import com.ks.streamflix.client.ui.StreamflixTheme
import com.ks.streamflix.server.TestServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a person types on the connect and PIN screens (owner, 2026-12-06): every case ends with Enter and, separately, with the
 * button. The real screens run on the real pairing (J-PAKE, the pinned connection) against a seeded in-process DEV server,
 * so a right PIN pairs and a wrong one does not. The messages are checked in English and in Hindi. A person never types the
 * PIN into these tests: it is the test server's own.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class PinEntryTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    private val pin = "4821"

    /** The real pairing, which also counts what reaches it: nothing may be sent for an input that is refused on the screen. */
    private class Counting(private val inner: DevicePairing) : DevicePairing by inner {
        val begun = java.util.concurrent.atomic.AtomicInteger()
        val pinsSent = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile var beginGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override suspend fun begin(server: String) {
            begun.incrementAndGet()
            beginGate?.await()
            inner.begin(server)
        }
        override suspend fun pair(client: StreamflixClient, pin: String, name: String): PairedServer { pinsSent += pin; return inner.pair(client, pin, name) }
    }

    private class Host(override val settings: SettingsStore, override val pairing: Counting, private val server: PinnedServer, language: String) : PlatformHost {
        override val isDev = true
        override val focusesFirstField = true
        override val isTv = false
        override val transport: HttpTransport = server.transport
        override val preferredLanguages = listOf(language)
        override val appVersion = "test"
        override val hasPlayer = false
        override suspend fun discover() = emptyList<FoundServer>()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = false
    }

    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shared/client/src/commonMain/lang/en.json").exists() }
    private fun strings(language: String): Map<String, String> = listOf("shared/client/src/commonMain/lang", "shared/api/lang")
        .map { File(root, "$it/$language.json").readText() }
        .flatMap { Json.parseToJsonElement(it).jsonObject.mapNotNull { (k, v) -> (v as? kotlinx.serialization.json.JsonPrimitive)?.let { k to it.content } } }.toMap()
    private val en = strings("en")
    private val hi = strings("hi")

    private inner class Session(val server: TestServer, val ui: ComposeUiTest, language: String) {
        val settings = MemorySettings()
        private val pinned = PinnedServer()
        val pairing = Counting(PinPairing("Test computer", pinned))
        val vm = AppViewModel(Host(settings, pairing, pinned, language), emptyList(), trainB = false)
        val text = if (language == "hi") hi else en
        val address = "127.0.0.1:${server.ports.network}"

        init { ui.setContent { ProvideLanguage(language) { StreamflixTheme(isTv = false) { StreamflixApp(vm) } } } }

        val screen get() = vm.state.value.screen
        fun field(label: String): androidx.compose.ui.test.SemanticsNodeInteraction {
            val match = hasSetTextAction() and hasText(text.getValue(label))
            // Texts of the language files load a moment after the screen is up.
            ui.waitUntil(timeoutMillis = 10_000) { ui.onAllNodes(match).fetchSemanticsNodes().isNotEmpty() }
            return ui.onNode(match)
        }
        fun type(label: String, value: String) { field(label).performTextInput(value) }
        fun submit(viaEnter: Boolean, field: String, button: String) {
            if (viaEnter) field(field).performImeAction() else ui.onNodeWithText(text.getValue(button)).performClick()
        }
        fun settle(what: String, condition: () -> Boolean) {
            val end = System.currentTimeMillis() + 20_000
            while (!condition()) { check(System.currentTimeMillis() < end) { "Timed out waiting for $what: $screen ${vm.state.value.error} busy=${vm.state.value.busy}" }; ui.waitForIdle(); Thread.sleep(25) }
            ui.waitForIdle()
        }
        /** What is on screen is the message for [code], in this language. */
        fun shows(code: String) { ui.onNodeWithText(text.getValue(code), substring = true).assertExists("the message $code is shown") }
        fun idle() = settle("the app to stop working") { !vm.state.value.busy }
    }

    private fun run(language: String = "en", block: Session.() -> Unit) = runDesktopComposeUiTest(900, 1000) {
        TestServer(dev = true).use { server ->
            server.setupOwner()
            server.server.seedPairing(1, pin)
            Session(server, this, language).block()
        }
    }

    // ---- the connect screen: the server address --------------------------------------------------------------------

    private val refusedAddresses = listOf(
        "blank" to "",
        "spaces only" to "   ",
        "wrong format: a scheme with one slash" to "http:/x",
        "wrong format: an address that is not one" to "999.1.1.1:8752",
        "wrong format: a bad port" to "127.0.0.1:99999",
        "wrong format: words" to "not a server",
        "nothing listens there" to "127.0.0.1:1",
        "500 characters" to "a".repeat(500),
        "Devanagari digits" to "१२७.०.०.१:८७५२",
    )

    // issue: SF-040
    @Test fun anAddressThatIsNotAServerIsRefusedWithAMessageAndNeverSpinsForever() {
        for (language in listOf("en", "hi")) for ((name, input) in refusedAddresses) for (viaEnter in listOf(true, false)) run(language) {
            val case = "$language, $name, ${if (viaEnter) "Enter" else "button"}"
            settle("the connect screen") { screen == Screen.Connect }
            if (input.isNotEmpty()) type("client.connect.address", input)
            submit(viaEnter, "client.connect.address", "client.connect.submit")
            idle()
            assertEquals(Screen.Connect, screen, "still on the connect screen: $case")
            val error = assertNotNull(vm.state.value.error, "a message is shown: $case")
            assertTrue(text.containsKey(error) || error.startsWith("auth.") || error.startsWith("client."), "a known message ($error): $case")
            assertTrue(text.getValue(error).isNotBlank(), "$case")
            if (language == "hi") assertTrue(hi.getValue(error) != en.getValue(error), "the message is in Hindi: $error")
            shows(error)
            assertEquals(0, pairing.pinsSent.size, "no PIN was sent: $case")
        }
    }

    @Test fun aRightAddressWithSpacesAroundItGoesOnToThePinScreen() {
        for (viaEnter in listOf(true, false)) run {
            settle("the connect screen") { screen == Screen.Connect }
            type("client.connect.address", "  $address  ")
            submit(viaEnter, "client.connect.address", "client.connect.submit")
            settle("the PIN screen") { screen == Screen.Pair }
        }
    }

    @Test fun aWrongAddressThenTheRightOneRecovers() = run {
        settle("the connect screen") { screen == Screen.Connect }
        type("client.connect.address", "127.0.0.1:1")
        submit(true, "client.connect.address", "client.connect.submit")
        idle()
        assertNotNull(vm.state.value.error)
        field("client.connect.address").performTextReplacement(address)
        submit(false, "client.connect.address", "client.connect.submit")
        settle("the PIN screen") { screen == Screen.Pair }
        assertNull(vm.state.value.error)
    }

    // issue: SF-068
    @Test fun anAddressSentTwiceInARowConnectsOnce() = run {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        pairing.beginGate = gate
        settle("the connect screen") { screen == Screen.Connect }
        type("client.connect.address", address)
        field("client.connect.address").performImeAction()
        field("client.connect.address").performImeAction()
        gate.complete(Unit)
        settle("the PIN screen") { screen == Screen.Pair }
        idle()
        assertEquals(1, pairing.begun.get(), "no more than one connection per consecutive Enter: ${pairing.begun}")
        assertEquals(Screen.Pair, screen)
    }

    // issue: SF-042
    @Test fun theKeyboardFocusIsInAFieldWhenTheScreenOpens() = run {
        // Without a focus owner macOS accessibility (and VoiceOver) finds no focused element and nothing can be typed or read.
        settle("the connect screen") { screen == Screen.Connect }
        ui.waitUntil(timeoutMillis = 10_000) { ui.onAllNodes(hasSetTextAction() and androidx.compose.ui.test.isFocused()).fetchSemanticsNodes().isNotEmpty() }
        toPinScreen()
        ui.waitUntil(timeoutMillis = 10_000) { ui.onAllNodes(hasSetTextAction() and hasText(text.getValue("client.pair.pin")) and androidx.compose.ui.test.isFocused()).fetchSemanticsNodes().isNotEmpty() }
    }

    // ---- the PIN screen -------------------------------------------------------------------------------------------

    private fun Session.toPinScreen() {
        settle("the connect screen") { screen == Screen.Connect }
        type("client.connect.address", address)
        submit(false, "client.connect.address", "client.connect.submit")
        settle("the PIN screen") { screen == Screen.Pair }
    }

    /** Typed into the field: what the field keeps of it is what is sent. */
    private val refusedPins = listOf(
        "blank" to "",
        "spaces only" to "    ",
        "too short" to "482",
        "letters" to "abcd",
        "Devanagari digits" to "४८२१",
        "symbols" to "48-1",
    )

    // issue: SF-043
    @Test fun aPinThatIsNotFourDigitsIsRefusedOnTheScreenAndNeverSent() {
        for (language in listOf("en", "hi")) for ((name, input) in refusedPins) for (viaEnter in listOf(true, false)) run(language) {
            val case = "$language, $name, ${if (viaEnter) "Enter" else "button"}"
            toPinScreen()
            if (input.isNotEmpty()) type("client.pair.pin", input)
            submit(viaEnter, "client.pair.pin", "client.pair.submit")
            idle()
            assertEquals(Screen.Pair, screen, case)
            assertEquals("client.error.pin", vm.state.value.error, case)
            shows("client.error.pin")
            if (language == "hi") assertTrue(hi.getValue("client.error.pin") != en.getValue("client.error.pin"))
            assertTrue(pairing.pinsSent.isEmpty(), "nothing was sent: $case ${pairing.pinsSent}")
            assertNull(settings.getString(SettingKeys.TOKEN))
        }
    }

    @Test fun theRightPinPairsAndOnlyThen() {
        for (language in listOf("en", "hi")) for (viaEnter in listOf(true, false)) run(language) {
            toPinScreen()
            type("client.pair.pin", pin)
            submit(viaEnter, "client.pair.pin", "client.pair.submit")
            settle("home") { screen == Screen.Home && !vm.state.value.busy }
            assertEquals(listOf(pin), pairing.pinsSent)
            assertEquals(server.server.identity.id, settings.getString(SettingKeys.SERVER_ID))
            assertNotNull(settings.getString(SettingKeys.TOKEN))
        }
    }

    @Test fun theRightPinWithSpacesBetweenItsDigitsPairsToo() = run {
        toPinScreen()
        type("client.pair.pin", " 48 21 ")
        submit(true, "client.pair.pin", "client.pair.submit")
        settle("home") { screen == Screen.Home }
        assertEquals(listOf(pin), pairing.pinsSent)
    }

    @Test fun aWrongPinDoesNotPairAndShowsTheMessageInBothLanguages() {
        for (language in listOf("en", "hi")) for (viaEnter in listOf(true, false)) run(language) {
            toPinScreen()
            type("client.pair.pin", "0000")
            submit(viaEnter, "client.pair.pin", "client.pair.submit")
            settle("the refusal") { vm.state.value.error != null && !vm.state.value.busy }
            assertEquals("pair.error.wrongPin", vm.state.value.error)
            shows("pair.error.wrongPin")
            if (language == "hi") assertTrue(hi.getValue("pair.error.wrongPin") != en.getValue("pair.error.wrongPin"))
            assertEquals(Screen.Pair, screen)
            assertNull(settings.getString(SettingKeys.TOKEN), "nothing was paired")
            assertNull(settings.getString(SettingKeys.SERVER_ID))
        }
    }

    @Test fun aWrongPinThenTheRightOnePairs() = run {
        toPinScreen()
        type("client.pair.pin", "0000")
        submit(false, "client.pair.pin", "client.pair.submit")
        settle("the refusal") { vm.state.value.error == "pair.error.wrongPin" && !vm.state.value.busy }
        field("client.pair.pin").performTextReplacement(pin)
        submit(false, "client.pair.pin", "client.pair.submit")
        settle("home") { screen == Screen.Home }
        assertEquals(listOf("0000", pin), pairing.pinsSent)
    }

    @Test fun severalWrongPinsAreAnsweredEachTimeAndNeverPairAnything() = run {
        toPinScreen()
        repeat(6) { n ->
            field("client.pair.pin").performTextReplacement("%04d".format(n + 1))
            submit(false, "client.pair.pin", "client.pair.submit")
            settle("answer $n") { vm.state.value.error != null && !vm.state.value.busy }
            val error = vm.state.value.error!!
            assertTrue(error in listOf("pair.error.wrongPin", "pair.error.tooMany", "pair.error.none"), "attempt ${n + 1}: $error")
            shows(error)
            assertEquals(Screen.Pair, screen)
            assertNull(settings.getString(SettingKeys.TOKEN), "attempt ${n + 1}")
        }
    }

    @Test fun aPinSentTwiceInARowIsSentOnce() = run {
        toPinScreen()
        type("client.pair.pin", pin)
        field("client.pair.pin").performImeAction()
        field("client.pair.pin").performImeAction()
        settle("home") { screen == Screen.Home }
        idle()
        assertEquals(listOf(pin), pairing.pinsSent, "one pairing, not two")
    }

    // ---- every message has its Hindi -----------------------------------------------------------------------------------

    @Test fun everyMessageOfTheseScreensIsInHindi() {
        val keys = listOf(
            "client.error.address", "client.error.unreachable", "client.error.pin", "client.error.devOnly", "client.error.setupNeeded",
            "pair.error.wrongPin", "pair.error.tooMany", "pair.error.none", "pair.error.invalid",
            "profiles.error.wrongPin", "profiles.error.locked", "profiles.error.pinFormat", "profiles.error.pinNeeded", "profiles.error.notAllowed",
        )
        for (key in keys) {
            assertTrue(en.getValue(key).isNotBlank(), key)
            val hindi = hi[key]
            assertNotNull(hindi, "$key has a Hindi text")
            assertTrue(hindi.isNotBlank() && hindi != en.getValue(key), "$key is translated")
            assertTrue(hindi.any { it in 'ऀ'..'ॿ' }, "$key is in Devanagari")
        }
    }
}
