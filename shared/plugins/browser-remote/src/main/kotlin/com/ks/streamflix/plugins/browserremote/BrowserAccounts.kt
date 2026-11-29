package com.ks.streamflix.plugins.browserremote

import com.ks.streamflix.secrets.ProtectedSecrets
import com.ks.streamflix.server.domain.AttemptLimit
import com.ks.streamflix.server.domain.AuthService
import com.ks.streamflix.server.domain.Passwords
import com.ks.streamflix.server.http.BrowserGate
import com.ks.streamflix.server.http.BrowserVisitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom

/**
 * The sign-ins for browsers outside the home (specs/browser-remote.md): made by the administrator on
 * the server computer, each for one user, whose libraries and age limit hold. The server makes the
 * password and shows it once; only its PBKDF2 hash is kept. Nothing else opens a browser sign-in
 * (no user password, no profile PIN), and a browser sign-in opens nothing else. Sessions and failed
 * attempts live in memory.
 */
internal class BrowserAccounts(
    private val file: Path,
    private val auth: AuthService,
    private val clock: () -> Long,
    private val iterations: Int,
) : BrowserGate {
    @Serializable
    data class Account(val id: Long, val name: String, val userId: Long, val hash: String)

    @Serializable
    private data class Saved(val next: Long = 1, val accounts: List<Account> = emptyList())

    private class Session(val account: Long, val userId: Long, val csrf: String, val created: Long) {
        @Volatile var lastSeen: Long = created
    }

    sealed interface Made {
        /** [password] is never available again. */
        class Done(val name: String, val password: String) : Made
        class Refused(val error: String) : Made
    }

    sealed interface SignIn {
        class Done(val token: String) : SignIn
        data object Wrong : SignIn
        data object Locked : SignIn
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val random = SecureRandom()
    private val lock = Any()
    /** An unreadable file means no sign-ins. */
    @Volatile private var saved: Saved = runCatching { json.decodeFromString<Saved>(Files.readString(file)) }.getOrDefault(Saved())
    /** By the hash of the session's token. */
    private val sessions = LinkedHashMap<String, Session>()
    private val limit = AttemptLimit(clock, ATTEMPTS, LOCKOUT_MILLIS, LONGEST_LOCKOUT_MILLIS, ALL_ATTEMPTS_PER_HOUR)
    /** One check at a time, so attempts sent together are counted one by one (and hashed one by one). */
    private val signingIn = Mutex()
    private val dummy by lazy { Passwords.hash(newPassword(), iterations) }

    /** Told the sessions that ended at once (a removed sign-in, a new password). */
    @Volatile var onEnded: (Set<String>) -> Unit = {}

    val accounts: List<Account> get() = saved.accounts

    suspend fun add(name: String, userId: Long): Made {
        val clean = name.trim()
        if (!NAME.matches(clean)) return Made.Refused("browser.error.accountName")
        if (auth.users().none { it.id == userId }) return Made.Refused("common.error.notFound")
        val password = newPassword()
        val hash = withContext(Dispatchers.Default) { Passwords.hash(normal(password), iterations) }
        synchronized(lock) {
            if (saved.accounts.any { it.name.equals(clean, ignoreCase = true) }) return Made.Refused("browser.error.accountTaken")
            if (saved.accounts.size >= MAX_ACCOUNTS) return Made.Refused("browser.error.accountLimit")
            save(Saved(saved.next + 1, saved.accounts + Account(saved.next, clean, userId, hash)))
        }
        return Made.Done(clean, password)
    }

    /** Another password for the sign-in [id]; its browsers are signed out. */
    suspend fun newPasswordFor(id: Long): Made {
        val password = newPassword()
        val hash = withContext(Dispatchers.Default) { Passwords.hash(normal(password), iterations) }
        val name = synchronized(lock) {
            val account = saved.accounts.firstOrNull { it.id == id } ?: return Made.Refused("common.error.notFound")
            save(saved.copy(accounts = saved.accounts.map { if (it.id == id) it.copy(hash = hash) else it }))
            account.name
        }
        end { it.account == id }
        return Made.Done(name, password)
    }

    fun remove(id: Long) {
        // Signed out first: that holds even when saving fails.
        end { it.account == id }
        synchronized(lock) { save(saved.copy(accounts = saved.accounts.filter { it.id != id })) }
    }

    /** A removed user's sign-ins go with them: the next user may get the same ID. */
    fun removeUser(userId: Long) {
        end { it.userId == userId }
        synchronized(lock) { save(saved.copy(accounts = saved.accounts.filter { it.userId != userId })) }
    }

    fun endAll() = end { true }

    suspend fun signIn(name: String, password: String, caller: String): SignIn = signingIn.withLock {
        if (limit.locked(caller)) return SignIn.Locked
        val account = saved.accounts.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
        // Hashed even for an unknown name, so the answer takes as long either way.
        val right = password.length <= MAX_TYPED && withContext(Dispatchers.Default) {
            Passwords.verify(normal(password), account?.hash ?: dummy) && account != null
        }
        if (!right || account == null) {
            limit.failed(caller)
            return SignIn.Wrong
        }
        limit.succeeded(caller)
        synchronized(lock) {
            // Removed or given another password while this one was being checked.
            if (saved.accounts.none { it.id == account.id && it.hash == account.hash }) return SignIn.Wrong
            prune()
            val own = sessions.entries.filter { it.value.account == account.id }.map { it.key }
            own.take((own.size - MAX_SESSIONS_EACH + 1).coerceAtLeast(0)).forEach(sessions::remove)
            while (sessions.size >= MAX_SESSIONS) sessions.remove(sessions.keys.first())
            val token = Passwords.newToken()
            sessions[Passwords.tokenHash(token)] = Session(account.id, account.userId, Passwords.newToken(), clock())
            SignIn.Done(token)
        }
    }

    override suspend fun visitor(token: String): BrowserVisitor? {
        val key = Passwords.tokenHash(token)
        val session = synchronized(lock) {
            prune()
            sessions[key]?.also { it.lastSeen = clock() }
        } ?: return null
        val user = runCatching { auth.user(session.userId) }.getOrNull() ?: return null
        return BrowserVisitor(key, user, session.csrf)
    }

    /** Does not count as use: an open stream alone keeps no sign-in alive. */
    override suspend fun stillSignedIn(session: String): Boolean = synchronized(lock) {
        prune()
        session in sessions
    }

    fun signOut(session: String) {
        synchronized(lock) { sessions.remove(session) }
    }

    private fun end(which: (Session) -> Boolean) {
        val gone = synchronized(lock) {
            sessions.filterValues(which).keys.toSet().also { keys -> keys.forEach(sessions::remove) }
        }
        if (gone.isNotEmpty()) onEnded(gone)
    }

    private fun prune() {
        val now = clock()
        sessions.values.removeIf { now - it.lastSeen >= IDLE_MILLIS || now - it.created >= ABSOLUTE_MILLIS }
    }

    /** 20 characters of 31, about 99 bits, without those easily taken for one another. */
    private fun newPassword(): String =
        (1..4).joinToString("-") { (1..5).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("") }

    private fun normal(password: String) = password.lowercase().filter { it != '-' && !it.isWhitespace() }

    private fun save(value: Saved) {
        ProtectedSecrets.replace(file, json.encodeToString(Saved.serializer(), value).toByteArray())
        saved = value
    }

    companion object {
        private const val ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
        private val NAME = Regex("""[\p{L}\p{M}\p{N}._@-]{3,64}""")
        private const val MAX_TYPED = 100
        private const val MAX_ACCOUNTS = 50
        private const val MAX_SESSIONS = 32
        private const val MAX_SESSIONS_EACH = 4

        /** Wrong passwords from one address before it is locked out; each further lockout doubles. */
        const val ATTEMPTS = 5
        const val LOCKOUT_MILLIS = 15L * 60 * 1000
        const val LONGEST_LOCKOUT_MILLIS = 16L * 60 * 60 * 1000
        /** Wrong passwords from all addresses within an hour before every sign-in is refused. */
        const val ALL_ATTEMPTS_PER_HOUR = 50
        const val IDLE_MILLIS = 4L * 60 * 60 * 1000
        const val ABSOLUTE_MILLIS = 12L * 60 * 60 * 1000
    }
}
