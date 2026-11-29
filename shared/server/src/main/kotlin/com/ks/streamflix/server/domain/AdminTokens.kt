package com.ks.streamflix.server.domain

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Single-use administration tokens (specs/plan-phase1-security.md). The app's menu bar or tray
 * item "Open dashboard" opens the browser with one; the loopback-only page exchanges it, within
 * [LIFETIME_MILLIS], for the owner's browser session. Nobody types or remembers an admin password.
 */
class AdminTokens(private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        const val LIFETIME_MILLIS = 60_000L
    }

    private val random = SecureRandom()
    private val tokens = ConcurrentHashMap<String, Long>()

    fun issue(): String {
        val now = clock()
        tokens.entries.removeIf { it.value < now }
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        tokens[token] = now + LIFETIME_MILLIS
        return token
    }

    /** True once for a token issued less than a minute ago; it is spent either way. */
    fun use(token: String): Boolean {
        val expires = tokens.remove(token) ?: return false
        return expires >= clock()
    }
}
