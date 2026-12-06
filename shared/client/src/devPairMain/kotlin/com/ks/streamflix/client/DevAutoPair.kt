package com.ks.streamflix.client

import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.lifecycle.viewModelScope

// SF-034. This source set exists only in a DEV build (-PksVariant=dev): a production build has src/prodPairMain's empty function
// instead, so no pairing path without a person is left in a production app (owner rule, 2026-12-06).

/**
 * DEV clients only: pairs with the seeded DEV test server named by [text] (its `dev-test-server.json`), as the
 * PIN screen would, then watches as the file's viewer. A production client ignores this entirely; a server that
 * is not the one named, or not a DEV server, is refused by [connect].
 */
fun AppViewModel.devAutoPair(text: String, profile: String? = null) {
    if (!host.isDev || host.pairing == null) return
    val file = DevPairFile.parse(text) ?: return _state.update { it.copy(error = "client.error.devPair") }
    devExpectServerId = file.serverId
    viewModelScope.launch {
        try {
            devPairSteps(file, profile)
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Throwable) {
            // SF-044: whatever ends the steps leaves a message on the screen and a line in the log.
            devPairLog("stopped by ${e::class.qualifiedName}: ${e.message}")
            _state.update { it.copy(error = "client.error.devPairStuck", busy = false) }
        }
    }
}

/** DEV only: a step log without secrets, in the temp folder, so a run on a machine nobody watches can be read afterwards. */
internal fun devPairLog(line: String) {
    runCatching {
        java.io.File(System.getProperty("java.io.tmpdir"), "ks-streamflix-dev-pair.log")
            .appendText("${java.time.LocalTime.now()} $line\n")
    }
}

private suspend fun AppViewModel.devPairSteps(file: DevPairFile, profile: String?) {
    // SF-044: the step never spins. Every wait has an end, and every failure leaves a message on the screen.
    fun fail(key: String) { devPairLog("fail $key"); _state.update { it.copy(error = key, busy = false) } }
    // Each step (connect, pair, choose the profile) is a piece of work that sets the busy flag at once; the screen is read only after
    // it ends. Reading it sooner took the screen of the server that was in use for the answer of the file's server.
    suspend fun settled() = withTimeoutOrNull(40_000) { _state.first { !it.busy } }
    devPairLog("start ${file.address}")
    withTimeoutOrNull(5_000) { _state.first { it.screen != Screen.Loading && !it.busy } }
    _state.update { it.copy(error = null, identityChanged = false, link = com.ks.streamflix.client.ui.ServerLink.OK) }
    connect(file.address)
    var s = settled() ?: return fail("client.error.devPairStuck")
    devPairLog("connected: ${s.screen::class.simpleName} error=${s.error}")
    if (s.error != null) return
    if (s.screen is Screen.Pair) {
        pair(file.pin)
        s = settled() ?: return fail("client.error.devPairStuck")
        devPairLog("paired: ${s.screen::class.simpleName} error=${s.error}")
        if (s.error != null) return
    }
    if (s.screen is Screen.Profiles) {
        val chosen = s.profiles.firstOrNull { it.name == (profile ?: file.viewer) } ?: return fail("client.error.devPairProfile")
        chooseProfile(chosen)
        if (chosen.pin) {
            // The profile's PIN comes from the same file, entered in code (DEV only).
            val pin = file.profilePins[chosen.name] ?: return fail("client.error.devPairProfile")
            withTimeoutOrNull(10_000) { _state.first { it.pinFor != null } } ?: return fail("client.error.devPairStuck")
            enterPin(pin)
        }
        s = settled() ?: return fail("client.error.devPairStuck")
        devPairLog("profile: ${s.screen::class.simpleName} error=${s.error}")
        if (s.error != null) return
    }
    if (s.screen !is Screen.Home) fail("client.error.devPairStuck") else {
        devPairLog("home")
        devForgetSameNameServers(s.serverName, file.serverId)
    }
}
