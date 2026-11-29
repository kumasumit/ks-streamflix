package com.ks.streamflix.client

import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SavedServers
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.secrets.FakeStore
import com.ks.streamflix.secrets.ProtectedSecrets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The apps' saved servers with their credentials in a secure store (specs/secure-storage.md). */
class ProtectedSettingsTest {
    private val folder = Files.createTempDirectory("sf-prefs")
    private val plain = MemorySettings()
    private val store = FakeStore()

    /** A new start of the app. */
    private fun settings() = ProtectedSettings(plain, ProtectedSecrets(store, folder) {}, folder.resolve("sealed"))

    private fun start() = settings().let { SavedServers(it).apply { sync() } to it }

    private fun twoServers() {
        // Paired by a build without the secure store.
        SavedServers(plain).apply {
            save("id-a", "https://a:8742", "A", "credential-a")
            save("id-b", "https://b:8742", "B", "credential-b")
        }
    }

    private fun SavedServers.credentials() = all().map { credential(it.key) }

    @Test fun pairingsAreCopiedAndAnOlderBuildStillHasThem() {
        twoServers()
        val (servers, _) = start()
        assertEquals(listOf<String?>("credential-a", "credential-b"), servers.credentials())
        assertEquals("credential-b", plain.getString(SettingKeys.TOKEN))
        assertEquals(3, store.entries.size)
    }

    @Test fun pairingsSurviveRemovingThePlainCopiesALockedStoreAndUndoing() {
        twoServers()
        val marker = Files.createFile(folder.resolve(ProtectedSecrets.REMOVE_PLAIN))
        var (servers, settings) = start()
        assertEquals(listOf<String?>("credential-a", "credential-b"), servers.credentials())
        assertNull(plain.getString(SettingKeys.TOKEN))
        assertNull(plain.getString(SettingKeys.credential("1")))
        servers.use("1")
        assertEquals("credential-a", settings.getString(SettingKeys.TOKEN))

        // Locked: no credential is read, and switching loses none.
        store.locked = true
        servers = start().first
        assertEquals(listOf<String?>(null, null), servers.credentials())
        servers.use("2")
        store.locked = false
        servers = start().first
        assertEquals(listOf<String?>("credential-a", "credential-b"), servers.credentials())
        assertEquals("credential-b", start().second.getString(SettingKeys.TOKEN))

        Files.delete(marker)
        assertEquals(listOf<String?>("credential-a", "credential-b"), start().first.credentials())
        assertEquals("credential-a", plain.getString(SettingKeys.credential("1")))
        assertEquals("credential-b", plain.getString(SettingKeys.TOKEN))
    }

    @Test fun signingOutInAnOlderBuildIsNotUndone() {
        twoServers()
        start()
        SavedServers(plain).apply { forgetCredential("2") }
        val (servers, _) = start()
        assertEquals(listOf<String?>("credential-a", null), servers.credentials())
    }
}
