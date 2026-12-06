package com.ks.streamflix.android

import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.allStringResources
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onRoot
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * The owner's input cases on the real app on the phone and the TV (2026-12-06): every case of the connect and PIN screens, ended with
 * Enter and, separately, with the button. The right PIN is never typed by a person or written here: it is read from the seeded
 * DEV test server's `dev-test-server.json`, pushed to the device (`adb push dev-test-server.json /data/local/tmp/aiDevTest/`).
 * Run on a fresh install (`adb shell pm clear <package>`) by scripts/android-input-test.sh. DEV build only.
 */
class InputCasesTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    // The app's own texts (Compose resources), in the language the app shows now.
    private fun text(name: String): String = kotlinx.coroutines.runBlocking { org.jetbrains.compose.resources.getString(Res.allStringResources.getValue(name)) }
    private val file = InstrumentationRegistry.getArguments().getString("devServerFile") ?: "/data/local/tmp/aiDevTest/dev-test-server.json"

    private fun seed(): JSONObject? = File(file).takeIf { it.canRead() }?.let { JSONObject(it.readText()) }

    private fun field(label: String) = rule.onNode(hasSetTextAction() and hasText(text(label)))
    private fun button(label: String) = rule.onNode(hasClickAction() and hasText(text(label)))

    private fun submit(viaEnter: Boolean, field: String, button: String) {
        if (viaEnter) field(field).performImeAction() else button(button).performClick()
    }

    private fun idle(label: String) = rule.waitUntil(timeoutMillis = 40_000) { rule.onAllNodes(hasClickAction() and hasText(text(label))).fetchSemanticsNodes().isNotEmpty() }

    private fun shows(vararg keys: String) {
        val found = keys.any { rule.onAllNodes(hasText(text(it), substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("one of ${keys.toList()} is shown; screen:\n" + rule.onRoot(useUnmergedTree = false).printToString(40), found)
    }

    @Test fun addressesThatAreNotAServerAreRefusedWithAMessage() {
        val cases = listOf("", "   ", "http:/x", "999.1.1.1:8752", "127.0.0.1:99999", "not a server", "127.0.0.1:1", "a".repeat(500), "१२७.०.०.१:८७५२")
        for (viaEnter in listOf(true, false)) for (input in cases) {
            idle("client_connect_submit")
            field("client_connect_address").performTextReplacement(input)
            submit(viaEnter, "client_connect_address", "client_connect_submit")
            idle("client_connect_submit")
            shows("client_error_address", "client_error_unreachable", "client_error_dev_only")
            // Still on the connect screen.
            field("client_connect_address")
        }
    }

    // issue: SF-043
    @Test fun pinCasesAgainstTheSeededServer() {
        val seed = seed()
        assumeTrue("no dev-test-server.json on the device ($file)", seed != null)
        val address = seed!!.optJSONArray("addresses")?.optString(0) ?: seed.getString("localAddress")
        val pin = seed.getString("pin")
        idle("client_connect_submit")
        field("client_connect_address").performTextReplacement("  $address  ")
        submit(true, "client_connect_address", "client_connect_submit")
        try { rule.waitUntil(timeoutMillis = 40_000) { rule.onAllNodes(hasSetTextAction() and hasText(text("client_pair_pin"))).fetchSemanticsNodes().isNotEmpty() } }
        catch (e: Throwable) { throw AssertionError("no PIN screen; the screen shows:\n" + rule.onRoot(useUnmergedTree = true).printToString(60), e) }
        for (viaEnter in listOf(true, false)) {
            for (input in listOf("", "   ", "482", "abcd", "४८२१", "48-1")) {
                field("client_pair_pin").performTextReplacement(input)
                submit(viaEnter, "client_pair_pin", "client_pair_submit")
                idle("client_pair_submit")
                shows("client_error_pin")
            }
            // A wrong PIN, several times: each answered, none pairs.
            repeat(2) { n ->
                field("client_pair_pin").performTextReplacement("000$n")
                submit(viaEnter, "client_pair_pin", "client_pair_submit")
                idle("client_pair_submit")
                shows("pair_error_wrong_pin", "pair_error_too_many", "pair_error_none")
            }
        }
        // The right one pairs: the PIN screen goes away.
        field("client_pair_pin").performTextReplacement(pin)
        submit(true, "client_pair_pin", "client_pair_submit")
        rule.waitUntil(timeoutMillis = 40_000) { rule.onAllNodes(hasSetTextAction() and hasText(text("client_pair_pin"))).fetchSemanticsNodes().isEmpty() }
    }
}
