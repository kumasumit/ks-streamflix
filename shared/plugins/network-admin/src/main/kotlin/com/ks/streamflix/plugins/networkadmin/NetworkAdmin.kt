package com.ks.streamflix.plugins.networkadmin

import com.ks.streamflix.server.domain.AuthService
import com.ks.streamflix.server.domain.Passwords
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Whether administration from the home network is on, its passphrase, and who is signed in
 * (specs/network-admin.md). The passphrase is its own: no user's password and no profile PIN opens
 * anything here. Only its PBKDF2 hash is kept. Sessions and failed attempts live in memory.
 */
internal class NetworkAdmin(
    private val file: Path,
    private val auth: AuthService,
    private val clock: () -> Long,
    private val iterations: Int,
) {
    companion object {
        const val MIN_LENGTH = 15
        const val MAX_LENGTH = 200
        private const val MIN_DIFFERENT = 5
        const val IDLE_MILLIS = 15L * 60 * 1000
        const val ABSOLUTE_MILLIS = 8L * 60 * 60 * 1000
        private const val MAX_SESSIONS = 8

        /** Wrong passphrases from one address before it is locked out. */
        const val ATTEMPTS = 5
        /** The first lockout; each further one of the same address doubles it. */
        const val LOCKOUT_MILLIS = 15L * 60 * 1000
        private const val MAX_DOUBLINGS = 6
        /** Wrong passphrases from all addresses within an hour before every sign-in is refused. */
        const val ALL_ATTEMPTS_PER_HOUR = 20
        private const val HOUR_MILLIS = 60L * 60 * 1000
    }

    @Serializable
    private data class Saved(val enabled: Boolean = false, val passphrase: String? = null)

    /** A signed-in browser. [csrf] is repeated in each of its forms. */
    class Session(val csrf: String, val created: Long) {
        @Volatile var lastSeen: Long = created
    }

    sealed interface SignIn {
        class Done(val token: String) : SignIn
        data object Wrong : SignIn
        data object Locked : SignIn
        data object Off : SignIn
    }

    private class Failures(var count: Int = 0, var lockouts: Int = 0, var lockedUntil: Long = 0)

    private val json = Json { ignoreUnknownKeys = true }

    /** Guards [saved] and [sessions]. */
    private val lock = Any()
    /** An unreadable file means off, with no passphrase. */
    @Volatile private var saved: Saved = runCatching { json.decodeFromString<Saved>(Files.readString(file)) }.getOrDefault(Saved())
    /** By the hash of the session's token. */
    private val sessions = LinkedHashMap<String, Session>()

    /** One sign-in at a time, so attempts sent at once are counted one by one (and hashed one by one). */
    private val signingIn = Mutex()
    private val failures = LinkedHashMap<String, Failures>()
    private val recent = ArrayList<Long>()

    val hasPassphrase: Boolean get() = saved.passphrase != null
    val isOn: Boolean get() = saved.let { it.enabled && it.passphrase != null }

    /** Sets the passphrase (on the server computer only) and signs every network session out. Returns an error key, or null. */
    suspend fun setPassphrase(passphrase: String): String? {
        if (passphrase.length < MIN_LENGTH || passphrase.length > MAX_LENGTH) return "netadmin.error.length"
        if (passphrase.toSet().size < MIN_DIFFERENT) return "netadmin.error.simple"
        if (auth.isAPassword(passphrase)) return "netadmin.error.reused"
        val hash = withContext(Dispatchers.Default) { Passwords.hash(passphrase, iterations) }
        synchronized(lock) {
            sessions.clear()
            val next = saved.copy(passphrase = hash)
            save(next)
            saved = next
        }
        forgetFailures()
        return null
    }

    /** Returns an error key without a passphrase, or null. */
    suspend fun turnOn(): String? {
        synchronized(lock) {
            if (saved.passphrase == null) return "netadmin.error.first"
            val next = saved.copy(enabled = true)
            save(next)
            saved = next
        }
        forgetFailures()
        return null
    }

    /** Off at once: every network session ends, even if saving fails. */
    fun turnOff() = synchronized(lock) {
        sessions.clear()
        saved = saved.copy(enabled = false)
        save(saved)
    }

    suspend fun signIn(passphrase: String, address: String): SignIn = signingIn.withLock {
        val now = clock()
        recent.removeAll { it <= now - HOUR_MILLIS }
        val mine = failures[address]
        if (recent.size >= ALL_ATTEMPTS_PER_HOUR || mine != null && mine.lockedUntil > now) return SignIn.Locked
        val stored = saved.takeIf { isOn }?.passphrase ?: return SignIn.Off
        val right = passphrase.length <= MAX_LENGTH && withContext(Dispatchers.Default) { Passwords.verify(passphrase, stored) }
        if (!right) {
            recent += now
            val f = failures.getOrPut(address) { Failures() }
            if (++f.count >= ATTEMPTS) {
                f.count = 0
                f.lockedUntil = now + (LOCKOUT_MILLIS shl minOf(f.lockouts++, MAX_DOUBLINGS))
            }
            return SignIn.Wrong
        }
        failures.remove(address)
        synchronized(lock) {
            // Turned off or given another passphrase while this one was being checked.
            if (!isOn || saved.passphrase != stored) return SignIn.Off
            prune()
            while (sessions.size >= MAX_SESSIONS) sessions.remove(sessions.keys.first())
            val token = Passwords.newToken()
            sessions[Passwords.tokenHash(token)] = Session(Passwords.newToken(), clock())
            SignIn.Done(token)
        }
    }

    /** The session of [token], if it is still good; asking keeps it from idling out. */
    fun session(token: String): Session? = synchronized(lock) {
        if (!isOn) return null
        prune()
        sessions[Passwords.tokenHash(token)]?.also { it.lastSeen = clock() }
    }

    fun signOut(token: String) {
        synchronized(lock) { sessions.remove(Passwords.tokenHash(token)) }
    }

    private fun prune() {
        val now = clock()
        sessions.values.removeIf { now - it.lastSeen >= IDLE_MILLIS || now - it.created >= ABSOLUTE_MILLIS }
    }

    /** Only the server computer's actions start the counting afresh. */
    private suspend fun forgetFailures() = signingIn.withLock {
        failures.clear()
        recent.clear()
    }

    private fun save(value: Saved) {
        Files.createDirectories(file.parent)
        val tmp = file.resolveSibling("${file.fileName}.tmp")
        Files.deleteIfExists(tmp)
        Files.createFile(tmp)
        runCatching { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")) }
        Files.writeString(tmp, json.encodeToString(Saved.serializer(), value))
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
