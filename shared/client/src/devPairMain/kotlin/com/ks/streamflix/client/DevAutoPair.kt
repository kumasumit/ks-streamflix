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
fun AppViewModel.devAutoPair(text: String) {
    if (!host.isDev || host.pairing == null) return
    val file = DevPairFile.parse(text) ?: return _state.update { it.copy(error = "client.error.devPair") }
    devExpectServerId = file.serverId
    viewModelScope.launch {
        suspend fun next(vararg done: (Screen) -> Boolean) = withTimeoutOrNull(40_000) {
            _state.first { s -> s.error != null || done.any { it(s.screen) } }
        }
        connect(file.address)
        var s = next({ it is Screen.Pair }, { it is Screen.Profiles }, { it is Screen.Home }) ?: return@launch
        if (s.error != null) return@launch
        if (s.screen is Screen.Pair) {
            pair(file.pin)
            s = next({ it is Screen.Profiles }, { it is Screen.Home }) ?: return@launch
            if (s.error != null) return@launch
        }
        if (s.screen is Screen.Profiles) s.profiles.firstOrNull { it.name == file.viewer && !it.pin }?.let { chooseProfile(it) }
    }
}
