package com.ks.streamflix.plugins.users

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Device
import com.ks.streamflix.api.DevicePermissions
import com.ks.streamflix.api.Profile
import com.ks.streamflix.api.ProfileSession
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.api.User
import com.ks.streamflix.server.domain.DeviceViewers
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.Passwords
import com.ks.streamflix.server.plugin.Core
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Viewing profiles (phase 2, train B; specs/viewing-profiles.md). The users are the profiles, with
 * the same IDs, so nothing is copied: watch progress, libraries and age limits stay attached. This
 * keeps only what is new, in `profiles.json` (a build without profiles never reads it): PINs, as
 * PBKDF2 hashes, and what the administrator allows a device (specs/device-permissions.md): further
 * profiles, a limit on libraries, remote access. Each entry carries when its user, library or device
 * was added, so an ID used again does not inherit it. Profile sessions are kept in memory.
 */
internal class Profiles(
    private val core: Core,
    private val file: Path,
    private val clock: () -> Long,
    private val iterations: Int,
    private val avatarOf: suspend (Long) -> String? = { null },
    private val namesOf: suspend (Long) -> Map<String, String> = { emptyMap() },
    private val kidsOf: (User) -> Boolean = { false },
) : DeviceViewers {
    companion object {
        /** Set by the seeded DEV test server (`DevSeed.apply`): every device may use every profile. */
        const val SEED_ALL_PROFILES = "streamflix.seed.allProfiles"
        /** A profile session ends after this long without a request, and in any case after [LIFETIME_MILLIS]. */
        const val IDLE_MILLIS = 30L * 60 * 1000
        const val LIFETIME_MILLIS = 24L * 60 * 60 * 1000
        /** Wrong PINs before a profile is locked: for [LOCK_MILLIS], doubling each time up to [LONGEST_LOCK_MILLIS]. */
        const val ATTEMPTS = 5
        const val LOCK_MILLIS = 5L * 60 * 1000
        const val LONGEST_LOCK_MILLIS = 60L * 60 * 1000

        /**
         * `profiles.json` without its PIN hashes, for an unencrypted backup. A profile keeps the
         * fact that it has a PIN, which then opens for no PIN until the administrator sets a new
         * one: a restore never opens a profile that was protected. An unreadable file stays
         * unreadable, so after a restore too no profile opens.
         */
        fun withoutPins(file: ByteArray): ByteArray = runCatching {
            val saved = ApiV1.json.decodeFromString<Saved>(file.decodeToString())
            ApiV1.json.encodeToString(saved.copy(pins = saved.pins.mapValues { (_, pin) -> Pin(pin.created, "") })).toByteArray()
        }.getOrDefault("unreadable".toByteArray())
    }

    @Serializable
    data class Pin(val created: Long, val hash: String, val failures: Int = 0, val lockouts: Int = 0, val lockedUntil: Long = 0)

    /**
     * [profiles]: further user ID to when that user was added. [libraries]: the only libraries the
     * device may see, each ID to when it was added; null: no limit of its own.
     */
    @Serializable
    data class Grant(val created: Long, val profiles: Map<Long, Long> = emptyMap(), val libraries: Map<Long, Long>? = null, val remote: Boolean = false)

    @Serializable
    data class Saved(val pins: Map<Long, Pin> = emptyMap(), val devices: Map<Long, Grant> = emptyMap())

    private class Session(val deviceId: Long, val userId: Long, val userCreated: Long, val started: Long) {
        @Volatile var lastUsed = started
    }

    /** Held for every change, and while a PIN is checked, so guesses cannot run side by side. */
    private val lock = Mutex()
    private val sessions = ConcurrentHashMap<String, Session>()
    @Volatile private var saved = Saved()

    /** The file is there but unreadable: no profile opens (a PIN could be lost) until the administrator saves again. */
    @Volatile var broken = false
        private set

    init {
        if (file.exists()) runCatching { ApiV1.json.decodeFromString<Saved>(file.readText()) }.onSuccess { saved = it }.onFailure { broken = true }
        core.auth.onDevicesRevoked { ids -> sessions.values.removeIf { it.deviceId in ids } }
    }

    // ---- Who is watching ----------------------------------------------------------------------------

    override suspend fun viewer(deviceId: Long, session: String?): User? {
        val found = session?.let { sessions[Passwords.tokenHash(it)] }?.takeIf { it.deviceId == deviceId } ?: return null
        return live(found)
    }

    override suspend fun stillWatching(deviceId: Long, userId: Long): User? =
        sessions.values.filter { it.deviceId == deviceId && it.userId == userId }.firstNotNullOfOrNull { live(it) }

    private suspend fun live(session: Session): User? {
        val now = clock()
        val user = if (now - session.lastUsed > IDLE_MILLIS || now - session.started > LIFETIME_MILLIS ||
            core.auth.userCreatedAt(session.userId) != session.userCreated
        ) null else runCatching { core.auth.user(session.userId) }.getOrNull()
        if (user == null) sessions.values.remove(session) else session.lastUsed = now
        // The device's limit goes with the user into every access check of this request.
        return user?.copy(onlyLibraries = libraryLimit(session.deviceId))
    }

    override suspend fun remoteAllowed(deviceId: Long): Boolean {
        val device = core.auth.devices().firstOrNull { it.id == deviceId } ?: return false
        return grant(device)?.remote == true
    }

    /** What the administrator saved for [device]; nothing saved for an earlier device with its ID counts. */
    private fun grant(device: Device): Grant? = saved.devices[device.id]?.takeIf { it.created == device.createdAt }

    /** The libraries [deviceId] is limited to, as they are now; null: no limit. */
    suspend fun libraryLimit(deviceId: Long): Set<Long>? {
        // Most devices have nothing saved: no look-up for them.
        if (saved.devices[deviceId]?.libraries == null) return null
        val libraries = grant(device(deviceId))?.libraries ?: return null
        return libraries.filter { (id, added) -> core.libraries.libraryCreatedAt(id) == added }.keys
    }

    /** The profiles [deviceId] may use, in the users' order: the one it was paired for, and those allowed since. */
    suspend fun allowed(deviceId: Long): List<User> = allowed(device(deviceId))

    private suspend fun allowed(device: Device): List<User> {
        val grant = grant(device)?.profiles.orEmpty()
        // The seeded DEV test server (--seed, DEV builds only) lets every device use every seeded profile, so a test sees them all (SF-035).
        val all = System.getProperty(SEED_ALL_PROFILES) == "true"
        return core.auth.users().filter { all || it.id == device.userId || grant[it.id]?.let { at -> at == core.auth.userCreatedAt(it.id) } == true }
    }

    suspend fun profile(user: User) = Profile(user.id, user.name, pinOf(user.id) != null, avatarOf(user.id), namesOf(user.id), user.owner, kidsOf(user))

    suspend fun hasPin(userId: Long) = pinOf(userId) != null

    /**
     * [deviceId] chooses to watch as [userId]: it must be allowed to, and know the PIN if there is
     * one. The device's session before this one ends. A profile it may not use is refused before the
     * PIN is looked at, so it can neither guess nor lock that PIN.
     */
    suspend fun select(deviceId: Long, userId: Long, pin: String?): ProfileSession = lock.withLock {
        if (broken) throw DomainException("profiles.error.unavailable", DomainException.Kind.CONFLICT)
        val user = allowed(deviceId).firstOrNull { it.id == userId }
            ?: throw DomainException(NOT_ALLOWED, DomainException.Kind.FORBIDDEN)
        checkPin(userId, pin)
        val created = core.auth.userCreatedAt(userId) ?: throw DomainException(NOT_ALLOWED, DomainException.Kind.FORBIDDEN)
        end { it.deviceId == deviceId }
        val token = Passwords.newToken()
        sessions[Passwords.tokenHash(token)] = Session(deviceId, userId, created, clock())
        ProfileSession(token, profile(user))
    }

    /** The device stops watching as anyone. */
    fun leave(deviceId: Long) {
        sessions.values.removeIf { it.deviceId == deviceId }
        core.openStreams.close(setOf(deviceId))
    }

    private suspend fun checkPin(userId: Long, pin: String?) {
        val stored = pinOf(userId) ?: return
        if (pin.isNullOrEmpty()) throw DomainException("profiles.error.pinNeeded", DomainException.Kind.FORBIDDEN)
        val now = clock()
        if (now < stored.lockedUntil) throw DomainException("profiles.error.locked", DomainException.Kind.TOO_MANY)
        // The try is counted and saved before the PIN is looked at: neither a restart nor a dropped
        // request gives it back.
        val failures = stored.failures + 1
        val locks = failures >= ATTEMPTS
        val counted = if (!locks) stored.copy(failures = failures) else stored.copy(
            failures = 0, lockouts = stored.lockouts + 1,
            lockedUntil = now + (LOCK_MILLIS shl stored.lockouts.coerceAtMost(10)).coerceAtMost(LONGEST_LOCK_MILLIS),
        )
        save(saved.copy(pins = saved.pins + (userId to counted)))
        if (withContext(Dispatchers.Default) { Passwords.verify(pin, stored.hash) }) {
            save(saved.copy(pins = saved.pins + (userId to stored.copy(failures = 0, lockouts = 0, lockedUntil = 0))))
        } else if (locks) {
            throw DomainException("profiles.error.locked", DomainException.Kind.TOO_MANY)
        } else {
            throw DomainException("profiles.error.wrongPin", DomainException.Kind.FORBIDDEN)
        }
    }

    private suspend fun pinOf(userId: Long): Pin? = saved.pins[userId]?.takeIf { it.created == core.auth.userCreatedAt(userId) }

    // ---- The administrator's changes ----------------------------------------------------------------

    /** Sets or (null) removes a profile's PIN, which also ends a lock; whoever watches as it chooses again. */
    suspend fun setPin(userId: Long, pin: String?) {
        if (pin != null) requirePinFormat(pin)
        core.auth.user(userId)
        val created = core.auth.userCreatedAt(userId) ?: return
        val hash = pin?.let { withContext(Dispatchers.Default) { Passwords.hash(it, iterations) } }
        lock.withLock {
            repair()
            save(saved.copy(pins = if (hash == null) saved.pins - userId else saved.pins + (userId to Pin(created, hash))))
            end { it.userId == userId }
        }
    }

    /** The profiles [deviceId] may use besides the one it was paired for, which stays. */
    suspend fun setDevice(deviceId: Long, profiles: List<Long>) = change(deviceId, profiles, null)

    /** The libraries [deviceId] is limited to (null: none of its own) and whether it may connect remotely. */
    suspend fun setPermissions(deviceId: Long, permissions: DevicePermissions) = change(deviceId, null, permissions)

    /**
     * One saved change to what [deviceId] may do; what is not given stays. Taking something away ends
     * what the device is streaming (within 15 seconds), and a profile taken away ends its session.
     */
    suspend fun change(deviceId: Long, profiles: List<Long>?, permissions: DevicePermissions?) = lock.withLock {
        val device = device(deviceId)
        val old = grant(device) ?: Grant(device.createdAt)
        val further = profiles?.distinct()?.filter { it != device.userId }?.associateWith {
            core.auth.userCreatedAt(it) ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND)
        } ?: old.profiles
        val libraries = if (permissions == null) old.libraries else permissions.libraries?.distinct()?.associateWith {
            core.libraries.libraryCreatedAt(it) ?: throw DomainException("library.error.notFound", DomainException.Kind.NOT_FOUND)
        }
        val lost = libraries != null && core.libraries.libraries().any { library ->
            val added = core.libraries.libraryCreatedAt(library.id)
            (old.libraries == null || old.libraries[library.id] == added) && libraries[library.id] != added
        }
        repair()
        val next = Grant(device.createdAt, further, libraries, permissions?.remote ?: old.remote)
        save(saved.copy(devices = saved.devices + (deviceId to next)))
        if (profiles != null) end { it.deviceId == deviceId && it.userId != device.userId && it.userId !in further }
        // The device's open answers are closed; what it may still see, it asks for again.
        if (lost) core.openStreams.close(setOf(deviceId))
    }

    /** What holds for [device] now: its libraries (null: no limit) and remote access. */
    suspend fun permissions(device: Device) = DevicePermissions(libraryLimit(device.id)?.toList(), grant(device)?.remote == true)

    /** A removed profile: its PIN and allowances go, and its sessions end. */
    suspend fun forget(userId: Long) = lock.withLock {
        if (!broken) save(Saved(saved.pins - userId, saved.devices.mapValues { (_, g) -> g.copy(profiles = g.profiles - userId) }))
        end { it.userId == userId }
    }

    /** Ends the sessions that match, and closes what their devices are streaming. */
    private fun end(which: (Session) -> Boolean) {
        val ended = sessions.values.filter(which)
        sessions.values.removeAll(ended.toSet())
        core.openStreams.close(ended.map { it.deviceId }.toSet())
    }

    private suspend fun device(id: Long): Device = core.auth.devices().firstOrNull { it.id == id }
        ?: throw DomainException("devices.error.notFound", DomainException.Kind.NOT_FOUND)

    /** An unreadable file is set aside, never overwritten, before the administrator's change starts a new one. */
    private fun repair() {
        if (!broken) return
        Files.move(file, file.resolveSibling("${file.fileName}.broken-${clock()}"))
        broken = false
    }

    /** Written beside the file and moved over it, so it is never half written; readable by its owner only. */
    private fun save(next: Saved) {
        val part = file.resolveSibling("${file.fileName}.part")
        part.writeText(ApiV1.json.encodeToString(next))
        runCatching { Files.setPosixFilePermissions(part, PosixFilePermissions.fromString("rw-------")) }
        runCatching { Files.move(part, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            .getOrElse { Files.move(part, file, StandardCopyOption.REPLACE_EXISTING) }
        saved = next
    }

    private val NOT_ALLOWED = "profiles.error.notAllowed"
}

/** A profile PIN: 4 to 8 of the digits 0 to 9. */
internal fun requirePinFormat(pin: String) {
    if (pin.length !in ProfilesApi.PIN_MIN..ProfilesApi.PIN_MAX || pin.any { it !in '0'..'9' }) {
        throw DomainException("profiles.error.pinFormat", DomainException.Kind.BAD_REQUEST)
    }
}
