package com.ks.streamflix.server

import com.ks.streamflix.secrets.FakeStore
import com.ks.streamflix.secrets.ProtectedSecrets
import com.ks.streamflix.secrets.SecretUnavailableException
import com.ks.streamflix.server.domain.ServerIdentity
import com.ks.streamflix.server.domain.StreamKeys
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The server's keys with and without the secure store on one data folder (specs/secure-storage.md). */
class SecureStorageTest {
    private val dir: Path = Files.createTempDirectory("sf-keys")
    private val folder = dir.resolve("identity")
    private val password = folder.resolve("server.secret")
    private val store = FakeStore()
    private val reports = mutableListOf<String>()

    private fun secrets() = ProtectedSecrets(store) { reports += it }
    private fun protectedId() = ServerIdentity.loadOrCreate(folder, secrets()).id
    /** A build that does not know the secure store. */
    private fun plainId() = ServerIdentity.loadOrCreate(folder).id
    private fun files() = Files.walk(dir).use { all -> all.filter(Files::isRegularFile).toList() }
        .associate { dir.relativize(it).toString() to Files.readAllBytes(it).toList() }

    private fun holds(text: String) = files().values.any { text in it.toByteArray().decodeToString() }

    @Test fun thePasswordIsMovedAndTheIdentityStaysTheSame() {
        val id = plainId()
        val original = Files.readString(password)
        assertEquals(id, protectedId())
        assertFalse(holds(original), "no file holds the password")
        assertEquals(listOf(original), store.entries.values.map { it.decodeToString() })
        assertEquals(id, protectedId())
        assertTrue(reports.isEmpty())
    }

    @Test fun anIdentityMadeWithTheStoreKeepsItsPasswordOnlyThere() {
        val id = protectedId()
        val kept = store.entries.values.single().decodeToString()
        assertFalse(holds(kept))
        assertEquals(id, protectedId())
    }

    @Test fun afterTheMoveNothingCanReplaceTheIdentity() {
        val id = plainId()
        assertEquals(id, protectedId())
        // A build without the store, and a locked store: both stop, and neither changes a file.
        val before = files()
        assertFailsWith<Exception> { plainId() }
        store.locked = true
        assertFailsWith<SecretUnavailableException> { protectedId() }
        assertEquals(before, files())
        store.locked = false
        assertEquals(id, protectedId())
    }

    @Test fun aLockedStoreLeavesTheFileAndSaysSo() {
        val id = plainId()
        val original = Files.readString(password)
        store.locked = true
        assertEquals(id, protectedId())
        assertEquals(original, Files.readString(password))
        assertEquals(1, reports.size)
        assertFalse(original in reports.single())
        assertEquals(id, plainId())
    }

    @Test fun theStreamSecretIsMovedAndANewOneNeverOverwritesAnUnreadableOne() {
        val file = dir.resolve("stream-key")
        val first = StreamKeys(file)
        val (key, _) = first.create(7, StreamKeys.Holder.OfDevice(1))
        fun opens() = StreamKeys(file, secrets = secrets()).holderOf(7, key) != null
        assertTrue(opens())
        assertFalse(Files.exists(file))
        val kept = store.entries.values.single().copyOf()
        store.locked = true
        assertFalse(opens(), "a secret of this run only")
        assertFalse(Files.exists(file))
        store.locked = false
        assertContentEquals(kept, store.entries.values.single())
        assertTrue(opens())
    }

    @Test fun aPairedDeviceStaysPairedThroughTheMove() {
        fun server(secure: Boolean) = StreamflixServer(
            ServerConfig(dataDir = dir, port = 0, host = "127.0.0.1", name = "test", passwordIterations = 1_000, secureStore = store.takeIf { secure }),
            emptyList(),
        )
        val first = server(secure = false)
        val id = first.identity.id
        val credential = kotlinx.coroutines.runBlocking {
            val owner = first.auth.createOwner("owner", "secret-pass")
            first.auth.addDevice(owner.id, "TV").second
        }
        first.close()
        repeat(2) {
            server(secure = true).use {
                assertEquals(id, it.identity.id)
                assertTrue(kotlinx.coroutines.runBlocking { it.auth.principal(credential) } != null)
                assertFalse(it.secureStoreFailed)
            }
        }
        assertEquals(2, store.entries.size, "the key store's password and the stream-link secret")
        assertFalse(Files.exists(dir.resolve("stream-key")))
    }
}
