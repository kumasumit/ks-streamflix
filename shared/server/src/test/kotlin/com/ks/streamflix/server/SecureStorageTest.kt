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

    private fun secrets() = ProtectedSecrets(store, dir) { reports += it }
    private fun protectedId() = ServerIdentity.loadOrCreate(folder, secrets()).id
    /** A build that does not know the secure store. */
    private fun plainId() = ServerIdentity.loadOrCreate(folder).id
    private fun files() = Files.walk(dir).use { all -> all.filter(Files::isRegularFile).toList() }
        .associate { dir.relativize(it).toString() to Files.readAllBytes(it).toList() }

    @Test fun theIdentityStaysTheSameBeforeWithAndAfterTheStore() {
        val id = plainId()
        val original = Files.readString(password)
        assertEquals(id, protectedId())
        assertEquals(original, Files.readString(password))
        assertEquals(listOf(original), store.entries.values.map { it.decodeToString() })
        assertEquals(id, plainId())
    }

    @Test fun anIdentityMadeWithTheStoreOpensWithoutIt() {
        val id = protectedId()
        assertEquals(1, store.entries.size)
        assertEquals(id, plainId())
    }

    @Test fun afterRemovingThePlainPasswordNothingCanReplaceTheIdentity() {
        val id = plainId()
        val original = Files.readString(password)
        val marker = Files.createFile(dir.resolve(ProtectedSecrets.REMOVE_PLAIN))
        assertEquals(id, protectedId())
        assertTrue(files().values.none { original in it.toByteArray().decodeToString() }, "no file holds the password")
        assertEquals(id, protectedId())

        // A build without the store, and a locked store: both stop, and neither changes a file.
        val before = files()
        assertFailsWith<Exception> { plainId() }
        store.locked = true
        assertFailsWith<SecretUnavailableException> { protectedId() }
        assertEquals(before, files())

        // Undone: the password is back and the older build starts with the same identity.
        store.locked = false
        Files.delete(marker)
        assertEquals(id, protectedId())
        assertEquals(original, Files.readString(password))
        assertEquals(id, plainId())
    }

    @Test fun aLockedStoreLeavesAServerWorkingAndSaysSo() {
        val id = plainId()
        store.locked = true
        assertEquals(id, protectedId())
        assertEquals(1, reports.size)
        assertFalse(Files.readString(password) in reports.single())
    }

    @Test fun theStreamSecretIsKeptAndANewOneNeverOverwritesAnUnreadableOne() {
        val file = dir.resolve("stream-key")
        val first = StreamKeys(file)
        val (key, _) = first.create(7, StreamKeys.Holder.OfDevice(1))
        fun opens() = StreamKeys(file, secrets = secrets()).holderOf(7, key) != null
        assertTrue(opens())
        val marker = Files.createFile(dir.resolve(ProtectedSecrets.REMOVE_PLAIN))
        assertTrue(opens())
        assertFalse(Files.exists(file))
        val kept = store.entries.values.single().copyOf()
        store.locked = true
        assertFalse(opens(), "a secret of this run only")
        assertFalse(Files.exists(file))
        store.locked = false
        assertContentEquals(kept, store.entries.values.single())
        Files.delete(marker)
        assertTrue(opens())
        assertTrue(StreamKeys(file).holderOf(7, key) != null)
    }

    @Test fun aPairedDeviceStaysPairedAcrossBothBuilds() {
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
        for (secure in listOf(true, false, true)) {
            server(secure).use {
                assertEquals(id, it.identity.id)
                assertTrue(kotlinx.coroutines.runBlocking { it.auth.principal(credential) } != null)
                assertFalse(it.secureStoreUnavailable)
            }
        }
        assertEquals(2, store.entries.size, "the key store's password and the stream-link secret")
    }
}
