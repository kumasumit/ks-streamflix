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
    private val store = FakeStore()
    private val reports = mutableListOf<String>()

    private val plain = object : PlainCopy {
        override fun read() = if (Files.exists(file)) Files.readAllBytes(file) else null
        override fun write(value: ByteArray?) {
            if (value == null) Files.deleteIfExists(file) else Files.write(file, value)
        }
    }

    /** A new run of the app. */
    private fun run(deletable: Boolean = false) = ProtectedSecrets(store) { reports += it }.secret("a secret", sealed, plain, deletable)

    private fun text(deletable: Boolean = false) = run(deletable).read()?.decodeToString()

    @Test fun aPlainSecretIsMovedAndTheFileRemoved() {
        Files.writeString(file, "first")
        assertEquals("first", text())
        assertFalse(Files.exists(file), "moved")
        assertEquals(listOf("first"), store.entries.values.map { it.decodeToString() })
        assertFalse("first" in Files.readString(sealed))
        // Again: the stored one is the answer, and nothing more is stored or written.
        assertEquals("first", text())
        assertEquals(1, store.entries.size)
        assertFalse(Files.exists(file))
        // A build without the store, or a restore, wrote a new one: it counts and is moved too.
        Files.writeString(file, "second")
        assertEquals("second", text())
        assertEquals(listOf("second"), store.entries.values.map { it.decodeToString() })
        assertFalse(Files.exists(file))
        assertTrue(reports.isEmpty())
    }

    @Test fun theFileGoesOnlyOnceTheStoredCopyReadsBack() {
        Files.writeString(file, "key")
        store.garbles = true
        val secrets = ProtectedSecrets(store) { reports += it }
        assertEquals("key", secrets.secret("a secret", sealed, plain).read()?.decodeToString())
        assertEquals("key", Files.readString(file), "a copy that does not read back removes nothing")
        assertFalse(Files.exists(sealed))
        assertTrue(secrets.failed)
        assertEquals(1, reports.size)
        store.garbles = false
        assertEquals("key", text())
        assertFalse(Files.exists(file))
    }

    @Test fun aFileThatCannotBeRemovedStaysCountsAndIsReported() {
        Files.writeString(file, "key")
        val stuck = object : PlainCopy {
            override fun read() = plain.read()
            override fun write(value: ByteArray?) = if (value == null) throw java.io.IOException("in use") else plain.write(value)
        }
        val secrets = ProtectedSecrets(store) { reports += it }
        val secret = secrets.secret("a secret", sealed, stuck, plainDeletable = true)
        assertEquals("key", secret.read()?.decodeToString())
        assertEquals("key", secret.read()?.decodeToString())
        assertTrue(secrets.failed)
        assertFalse(secrets.unavailable)
        assertEquals(1, reports.size)
        assertEquals("key", Files.readString(file))
        // A build without the store removes it (signing out): it stays removed.
        Files.delete(file)
        assertNull(text(deletable = true))
    }

    @Test fun aLockedStoreLeavesEverythingAndIsReportedOnce() {
        Files.writeString(file, "key")
        store.locked = true
        val secrets = ProtectedSecrets(store) { reports += it }
        val secret = secrets.secret("a secret", sealed, plain)
        assertEquals("key", secret.read()?.decodeToString())
        assertEquals("key", secret.read()?.decodeToString())
        assertEquals("key", Files.readString(file))
        assertTrue(secrets.unavailable && secrets.failed)
        assertEquals(1, reports.size)
        assertFalse("key" in reports.single().substringAfter("Keys"))
        // Unlocked during the same run: still left alone.
        store.locked = false
        secret.read()
        assertTrue(store.entries.isEmpty())
    }

    @Test fun aSecretOnlyInALockedStoreIsNeitherGivenNorLost() {
        Files.writeString(file, "key")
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
        run().write("old".toByteArray())
        assertFalse(Files.exists(file))
        store.locked = true
        run().write("new".toByteArray())
        assertEquals("new", Files.readString(file))
        store.locked = false
        assertEquals("new", text())
        assertFalse(Files.exists(file))
    }

    /** What a version before the move kept: a reference marked as beside its plain copy. */
    @Test fun aDeletableSecretRemovedByAnOlderBuildStaysRemoved() {
        fun keptBeside(value: String) = Files.writeString(sealed, "kept\n${store.protect(value.toByteArray())}\n")
        keptBeside("token")
        assertNull(text(deletable = true))
        assertFalse(Files.exists(sealed))
        assertTrue(store.entries.isEmpty())
        // One that older builds never remove is taken from the store.
        keptBeside("key")
        assertEquals("key", text())
        assertFalse(Files.exists(file))
        assertTrue(Files.readString(sealed).startsWith("only"))
    }
}
