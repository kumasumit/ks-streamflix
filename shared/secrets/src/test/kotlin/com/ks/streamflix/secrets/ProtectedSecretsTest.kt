package com.ks.streamflix.secrets

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtectedSecretsTest {
    private val folder: Path = Files.createTempDirectory("sf-secrets")
    private val file = folder.resolve("secret")
    private val sealed = folder.resolve("secret.sealed")
    private val removePlain = folder.resolve(ProtectedSecrets.REMOVE_PLAIN)
    private val store = FakeStore()
    private val reports = mutableListOf<String>()

    private val plain = object : PlainCopy {
        override fun read() = if (Files.exists(file)) Files.readAllBytes(file) else null
        override fun write(value: ByteArray?) {
            if (value == null) Files.deleteIfExists(file) else Files.write(file, value)
        }
    }

    /** A new run of the app. */
    private fun run(deletable: Boolean = false) = ProtectedSecrets(store, folder) { reports += it }.secret("a secret", sealed, plain, deletable)

    private fun text(deletable: Boolean = false) = run(deletable).read()?.decodeToString()

    @Test fun aPlainSecretIsCopiedAndStaysPlainUntilAskedFor() {
        Files.writeString(file, "first")
        assertEquals("first", text())
        assertEquals("first", Files.readString(file))
        assertEquals(listOf("first"), store.entries.values.map { it.decodeToString() })
        assertFalse("first" in Files.readString(sealed))
        // Again: nothing more is stored.
        text()
        assertEquals(1, store.entries.size)
        // A build without the store changed it: the plain copy counts.
        Files.writeString(file, "second")
        assertEquals("second", text())
        assertEquals(listOf("second"), store.entries.values.map { it.decodeToString() })
    }

    @Test fun thePlainCopyIsRemovedOnlyAfterReadingBackAndComesBack() {
        Files.writeString(file, "key")
        Files.createFile(removePlain)
        store.garbles = true
        assertEquals("key", text())
        assertEquals("key", Files.readString(file), "a copy that does not read back removes nothing")
        assertFalse(Files.exists(sealed))
        store.garbles = false
        assertEquals("key", text())
        assertFalse(Files.exists(file))
        assertEquals("key", text())
        // The step undone: the next read brings the plain copy back.
        Files.delete(removePlain)
        assertEquals("key", text())
        assertEquals("key", Files.readString(file))
    }

    @Test fun aLockedStoreLeavesEverythingAndIsReportedOnce() {
        Files.writeString(file, "key")
        store.locked = true
        val secrets = ProtectedSecrets(store, folder) { reports += it }
        val secret = secrets.secret("a secret", sealed, plain)
        assertEquals("key", secret.read()?.decodeToString())
        assertEquals("key", secret.read()?.decodeToString())
        assertTrue(secrets.unavailable)
        assertEquals(1, reports.size)
        assertFalse("key" in reports.single().substringAfter("Keys"))
        // Unlocked during the same run: still left alone.
        store.locked = false
        secret.read()
        assertTrue(store.entries.isEmpty())
    }

    @Test fun aSecretOnlyInALockedStoreIsNeitherGivenNorLost() {
        Files.writeString(file, "key")
        Files.createFile(removePlain)
        text()
        val before = Files.readString(sealed)
        store.locked = true
        assertFailsWith<SecretUnavailableException> { run().read() }
        run(deletable = true).delete()
        assertEquals(before, Files.readString(sealed))
        store.locked = false
        assertEquals("key", text())
        run(deletable = true).delete()
        assertNull(text())
        assertTrue(store.entries.isEmpty())
    }

    @Test fun aValueWrittenWhileLockedReplacesTheStoredOne() {
        Files.createFile(removePlain)
        run().write("old".toByteArray())
        store.locked = true
        run().write("new".toByteArray())
        assertEquals("new", Files.readString(file))
        store.locked = false
        assertEquals("new", text())
        assertFalse(Files.exists(file))
    }

    @Test fun aDeletableSecretRemovedByAnOlderBuildStaysRemoved() {
        run(deletable = true).write("token".toByteArray())
        Files.delete(file)
        assertNull(text(deletable = true))
        assertFalse(Files.exists(sealed))
        assertTrue(store.entries.isEmpty())
        // One that older builds never remove comes back instead.
        run().write("key".toByteArray())
        Files.delete(file)
        assertEquals("key", text())
        assertEquals("key", Files.readString(file))
    }
}
