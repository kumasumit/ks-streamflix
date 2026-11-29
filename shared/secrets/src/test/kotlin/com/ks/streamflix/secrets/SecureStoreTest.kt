package com.ks.streamflix.secrets

import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecureStoreTest {
    private val secret = ByteArray(32) { (it * 7).toByte() }
    private val encoded = Base64.getEncoder().encodeToString(secret)

    @Test fun noSecretIsEverInAProcessArgument() {
        val calls = mutableListOf<Pair<List<String>, String?>>()
        val mac = KeychainStore("com.ks.streamflix.test", { command, input -> calls += command to input; encoded })
        mac.reveal(mac.protect(secret))
        val windows = DpapiStore { command, input -> calls += command to input; encoded }
        windows.reveal(windows.protect(secret))
        assertTrue(calls.none { (command, _) -> command.any { encoded in it } })
        // It goes in on standard input, once for each store.
        assertEquals(1, calls.count { it.first.contains("-i") && encoded in it.second!! })
        assertTrue(calls.any { it.first.first().endsWith("powershell.exe") && it.second == encoded })
        assertFalse(calls.any { (command, _) -> command.first().endsWith("powershell.exe") && command.any { '"' in it } })
    }

    @Test fun aReferenceThatIsNoKeychainItemRunsNothing() {
        val mac = KeychainStore("com.ks.streamflix.test", { _, _ -> error("not run") })
        assertFailsWith<SecureStoreException> { mac.reveal("-g") }
    }

    @Test fun aSystemWithoutAStoreRefuses() {
        assertFailsWith<SecureStoreException> { SecureStore.system("com.ks.streamflix.test", "Linux").protect(secret) }
    }

    /**
     * This computer's own store, under a service name only tests use, removed afterwards. Windows
     * must work (CI included); a Mac whose Keychain does not answer is skipped, as is any other system.
     */
    @Test fun theSystemStoreGivesBackWhatItKept() {
        val os = System.getProperty("os.name")
        val store = SecureStore.system("com.ks.streamflix.test-${UUID.randomUUID()}")
        val reference = try {
            store.protect(secret)
        } catch (e: SecureStoreException) {
            check(!os.startsWith("Windows")) { "DPAPI refused: ${e.message}" }
            println("skipped: no secure store here (${e.message})")
            return
        }
        try {
            assertFalse(encoded in reference)
            assertContentEquals(secret, store.reveal(reference))
        } finally {
            store.forget(reference)
        }
        if (os.startsWith("Mac")) assertFailsWith<SecureStoreException> { store.reveal(reference) }
    }
}
