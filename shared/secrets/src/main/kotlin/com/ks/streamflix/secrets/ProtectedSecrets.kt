package com.ks.streamflix.secrets

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/** Where a secret is without the secure store: where builds without it keep it and look for it. */
interface PlainCopy {
    fun read(): ByteArray?

    /** Replaces the plain copy; null removes it. */
    fun write(value: ByteArray?)
}

/** The secret is only in the secure store, and the store does not give it. Nothing was changed. */
class SecretUnavailableException(name: String) : Exception("The secure store does not give $name; nothing was changed")

/**
 * The app's secrets in the system's secure store (specs/secure-storage.md). Each is moved there:
 * put into [store], read back, and only then is the plain copy removed. A plain copy that is there
 * (an older version's, a restore's, a newly written one) is the one that counts and is moved at the
 * next read. A move that fails keeps the plain copy.
 *
 * Once the store fails, it is left alone until the app starts again, so one run never sees some
 * secrets and not others. [report] is told once, with a text holding no secret.
 */
class ProtectedSecrets(
    private val store: SecureStore,
    private val report: (String) -> Unit = { System.err.println(it) },
) {
    /** True once the store has failed in this run. */
    @Volatile var unavailable = false
        private set

    @Volatile private var plainLeft = false

    /** True when the store failed, or a plain copy could not be removed, in this run: the apps say so. */
    val failed: Boolean get() = unavailable || plainLeft

    /** What the store has given in this run, by reference: it is asked once. */
    private val known = HashMap<String, ByteArray>()

    /**
     * The secret whose reference is kept in [sealed]. [plainDeletable]: builds without the store
     * remove the plain copy on purpose (signing out), so a missing one that a version before the
     * move kept beside the stored one means gone.
     */
    fun secret(name: String, sealed: Path, plain: PlainCopy, plainDeletable: Boolean = false) = Secret(name, sealed, plain, plainDeletable)

    inner class Secret internal constructor(
        private val name: String,
        private val sealed: Path,
        private val plain: PlainCopy,
        private val plainDeletable: Boolean,
    ) {
        /**
         * The secret, or null when there is none. A plain copy [accept] takes is the answer, and is
         * moved into the store.
         */
        fun read(accept: (ByteArray) -> Boolean = { true }): ByteArray? = synchronized(this@ProtectedSecrets) {
            val open = plain.read()?.takeIf(accept)
            val entry = entry()
            if (open != null) {
                keep(open, entry)
                return open
            }
            if (entry == null) return null
            if (plainDeletable && !entry.only) {
                drop(entry)
                return null
            }
            val value = reveal(entry.reference)?.takeIf(accept)?.copyOf() ?: run {
                fail()
                throw SecretUnavailableException(name)
            }
            if (!entry.only) record(Entry(entry.reference, only = true))
            value
        }

        fun write(value: ByteArray) = synchronized(this@ProtectedSecrets) {
            // Plain first: whatever happens next, the new value is not lost.
            plain.write(value)
            read()
            Unit
        }

        /** Removes both copies. A secret that cannot be read just now is left as it is. */
        fun delete() = synchronized(this@ProtectedSecrets) {
            val entry = entry()
            if (entry != null) {
                if (entry.only && plain.read() == null && reveal(entry.reference) == null) {
                    fail()
                    return
                }
                drop(entry)
            }
            plain.write(null)
        }

        /** Moves [value], the plain copy, into the store. */
        private fun keep(value: ByteArray, entry: Entry?) {
            val stored = entry?.let { reveal(it.reference) }
            // A failure is reported by [protect]; the plain copy stays.
            val reference = if (stored != null && stored.contentEquals(value)) entry.reference else protect(value) ?: return
            val moved = Entry(reference, only = true)
            if (moved != entry) record(moved)
            try {
                plain.write(null)
            } catch (_: Exception) {
                record(Entry(reference, only = false))
                if (!plainLeft) report("A key was put into the secure store, but its plain copy could not be removed. It stays.")
                plainLeft = true
            }
            // The entry for an earlier value.
            if (stored != null && entry.reference != reference) forget(entry.reference)
        }

        private fun drop(entry: Entry) {
            Files.deleteIfExists(sealed)
            forget(entry.reference)
        }

        private fun entry(): Entry? {
            if (!Files.exists(sealed)) return null
            val lines = Files.readAllLines(sealed)
            if (lines.size < 2 || lines[0] !in listOf(KEPT, ONLY) || lines[1].isEmpty()) return null
            return Entry(lines[1], only = lines[0] == ONLY)
        }

        private fun record(entry: Entry) = replace(sealed, "${if (entry.only) ONLY else KEPT}\n${entry.reference}\n".toByteArray())
    }

    private data class Entry(val reference: String, val only: Boolean)

    /** Puts [value] away and reads it back; null if the store did not keep it. */
    private fun protect(value: ByteArray): String? {
        if (unavailable) return null
        return try {
            val reference = store.protect(value)
            val back = store.reveal(reference)
            if (!back.contentEquals(value)) throw SecureStoreException("The value read back differs")
            known[reference] = back
            reference
        } catch (e: SecureStoreException) {
            fail(e.message)
            null
        }
    }

    /** Null when the store does not give it; the caller decides whether that is a failure. */
    private fun reveal(reference: String): ByteArray? {
        if (unavailable) return null
        known[reference]?.let { return it }
        return try {
            store.reveal(reference).also { known[reference] = it }
        } catch (_: SecureStoreException) {
            null
        }
    }

    private fun forget(reference: String) {
        known.remove(reference)
        if (!unavailable) try {
            store.forget(reference)
        } catch (_: SecureStoreException) {
            // An entry nothing points to stays behind.
        }
    }

    private fun fail(why: String? = null) {
        if (unavailable) return
        unavailable = true
        known.clear()
        report("The system's secure store is not available${why?.let { " ($it)" } ?: ""}. Keys stay where they are.")
    }

    companion object {
        private const val KEPT = "kept"
        private const val ONLY = "only"

        /** Replaces [file] at once with [bytes], readable by this user only (Windows: the user's profile folder). */
        fun replace(file: Path, bytes: ByteArray) {
            val parent = file.toAbsolutePath().parent
            Files.createDirectories(parent)
            val posix = "posix" in file.fileSystem.supportedFileAttributeViews()
            val temp = if (posix) {
                Files.createTempFile(parent, "secret", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            } else {
                Files.createTempFile(parent, "secret", ".tmp")
            }
            try {
                Files.write(temp, bytes)
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(temp)
            }
        }
    }
}
