package com.ks.streamflix.server.domain

import com.ks.streamflix.api.Device
import com.ks.streamflix.api.PairingApi

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.ScanResult
import com.ks.streamflix.api.cleanLibraryDisplayName
import com.ks.streamflix.api.Trains
import com.ks.streamflix.api.User
import com.ks.streamflix.server.data.Store
import com.ks.streamflix.server.data.StoredItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/** A domain error. [code] is a key of the language files, shown to the user by the clients. */
class DomainException(val code: String, val kind: Kind) : Exception(code) {
    enum class Kind { BAD_REQUEST, UNAUTHORIZED, FORBIDDEN, NOT_FOUND, CONFLICT, TOO_MANY }
}

/** Sign-in, sessions and the owner account. */
/** Who made a request: [user], through a paired device ([deviceId]) or a session on this computer (null). */
data class Principal(val user: User, val deviceId: Long?) {
    /** Administration: the owner, on this computer only (never through a paired device). */
    val admin: Boolean get() = user.owner && deviceId == null
}

class AuthService(
    private val store: Store,
    private val iterations: Int = Passwords.DEFAULT_ITERATIONS,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Phase 2, train D: exponential lockout and an overall cap for password guessing. */
    hardened: Boolean = false,
) {
    companion object {
        /** Train D: wrong passwords before a lockout (doubling), and from all callers in an hour. */
        const val ATTEMPTS = 5
        const val LOCKOUT_MILLIS = 60_000L
        const val LONGEST_LOCKOUT_MILLIS = 60L * 60 * 1000
        const val ALL_ATTEMPTS_PER_HOUR = 20

        const val SESSION_IDLE_MILLIS = 30L * 24 * 60 * 60 * 1000
        private const val MAX_FAILURES = 5
        private const val FAILURE_WINDOW_MILLIS = 60_000L
    }

    private val failures = ConcurrentHashMap<String, MutableList<Long>>()

    private fun limit() = AttemptLimit(clock, ATTEMPTS, LOCKOUT_MILLIS, LONGEST_LOCKOUT_MILLIS, ALL_ATTEMPTS_PER_HOUR)
    /** Sign-ins, and a signed-in user's current password: apart, so one cannot lock the other. */
    private val signIns = if (hardened) limit() else null
    private val passwordChecks = if (hardened) limit() else null
    /** One check at a time under a limit, so guesses sent together are counted one by one. */
    private val guessing = Mutex()

    private suspend fun <T> limited(limit: AttemptLimit, caller: String, wrong: (Result<T>) -> Boolean, check: suspend () -> T): T = guessing.withLock {
        if (limit.locked(caller)) throw DomainException("auth.error.tooManyLater", DomainException.Kind.TOO_MANY)
        val result = runCatching { check() }
        if (wrong(result)) limit.failed(caller) else if (result.isSuccess) limit.succeeded(caller)
        result.getOrThrow()
    }

    suspend fun setupNeeded(): Boolean = store.run { userCount() == 0L }

    /** Creates the owner account; only while there is no user yet. */
    suspend fun createOwner(name: String, password: String): User {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > 64) throw DomainException("auth.error.name", DomainException.Kind.BAD_REQUEST)
        if (password.length < 8) throw DomainException("auth.error.passwordShort", DomainException.Kind.BAD_REQUEST)
        if (!setupNeeded()) throw DomainException("auth.error.setupDone", DomainException.Kind.CONFLICT)
        val hash = cpu { Passwords.hash(password, iterations) }
        // Checked again on the database thread, so two setups at once make one owner.
        return store.run {
            if (userCount() > 0) throw DomainException("auth.error.setupDone", DomainException.Kind.CONFLICT)
            addUser(clean, hash, owner = true)
        }
    }

    /** Signs in and returns a new token. [client] (the remote address) limits repeated failures. */
    suspend fun signIn(name: String, password: String, client: String): Pair<String, User> {
        val limit = signIns ?: return signInOnce(name, password, client)
        return limited(limit, client, { (it.exceptionOrNull() as? DomainException)?.kind == DomainException.Kind.UNAUTHORIZED }) {
            signInOnce(name, password, null)
        }
    }

    /** One try. [client] null: the train D limit counts the failures instead. */
    private suspend fun signInOnce(name: String, password: String, client: String?): Pair<String, User> {
        val now = clock()
        val recent = if (client == null) CopyOnWriteArrayList() else failures.computeIfAbsent(client) { CopyOnWriteArrayList<Long>() }
        recent.removeIf { it < now - FAILURE_WINDOW_MILLIS }
        if (recent.size >= MAX_FAILURES) throw DomainException("auth.error.tooMany", DomainException.Kind.TOO_MANY)
        val stored = store.run { userByName(name.trim()) }
        // Hash even for an unknown name, so the answer takes as long either way.
        val ok = cpu {
            if (stored != null) Passwords.verify(password, stored.passwordHash)
            else Passwords.verify(password, dummyHash).let { false }
        }
        if (!ok || stored == null) {
            recent.add(now)
            throw DomainException("auth.error.wrong", DomainException.Kind.UNAUTHORIZED)
        }
        recent.clear()
        val token = Passwords.newToken()
        store.run { addSession(Passwords.tokenHash(token), stored.user.id) }
        return token to stored.user
    }

    /** Whether [text] is some user's password, so another credential can refuse to be the same. */
    suspend fun isAPassword(text: String): Boolean {
        val hashes = store.run { users().map { it.passwordHash } }
        return cpu { hashes.any { Passwords.verify(text, it) } }
    }

    suspend fun userFor(token: String): User? = principal(token)?.user

    /** Who a token belongs to: a session (this computer) or a paired device's credential (`sfd1.<id>.<secret>`). */
    suspend fun principal(token: String): Principal? {
        if (!token.startsWith(PairingApi.CREDENTIAL_PREFIX)) {
            return store.run { userBySession(Passwords.tokenHash(token), SESSION_IDLE_MILLIS) }?.let { Principal(it, null) }
        }
        val parts = token.removePrefix(PairingApi.CREDENTIAL_PREFIX).split('.')
        val id = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val secret = parts.getOrNull(1) ?: return null
        val now = clock()
        return store.run {
            val device = device(id) ?: return@run null
            if (!java.security.MessageDigest.isEqual(device.secretHash.toByteArray(), Passwords.tokenHash(secret).toByteArray())) return@run null
            // "Last seen" is kept to the minute, so a stream's requests do not each write.
            if (now - device.lastSeen > 60_000) touchDevice(id, now)
            userById(device.userId)?.user?.let { Principal(it, id) }
        }
    }

    /** A session for the owner, for the app's own window on this computer (no password typed). */
    suspend fun ownerSession(): String? {
        val owner = store.run { users().firstOrNull { it.user.owner } } ?: return null
        val token = Passwords.newToken()
        store.run { addSession(Passwords.tokenHash(token), owner.user.id) }
        return token
    }

    // ---- Paired devices (specs/plan-phase1-security.md) -----------------------------------------

    private val revokedListeners = CopyOnWriteArrayList<(Set<Long>) -> Unit>()

    /** Called with the ids of devices just revoked, so open streams and transcodes are stopped. */
    fun onDevicesRevoked(listener: (Set<Long>) -> Unit) {
        revokedListeners += listener
    }

    /** Makes a device for [userId] and returns its id and credential; the server keeps only a hash. */
    suspend fun addDevice(userId: Long, name: String): Pair<Long, String> {
        user(userId)
        val secret = Passwords.newToken()
        val clean = name.trim().take(64).ifEmpty { "Device" }
        val id = store.run { addDevice(userId, clean, Passwords.tokenHash(secret)) }
        return id to "${PairingApi.CREDENTIAL_PREFIX}$id.$secret"
    }

    suspend fun devices(): List<Device> = store.run { devices() }

    /** The user behind device [id], if the device is still paired. */
    suspend fun deviceHolder(id: Long): Principal? = store.run { device(id)?.let { d -> userById(d.userId)?.user?.let { Principal(it, id) } } }

    /** Revokes a device: its next request is refused and its open streams are closed. */
    /** Gives a paired device another name; its credential stays. */
    suspend fun renameDevice(id: Long, name: String) {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > 64) throw DomainException("auth.error.name", DomainException.Kind.BAD_REQUEST)
        store.run {
            if (device(id) == null) throw DomainException("devices.error.notFound", DomainException.Kind.NOT_FOUND)
            renameDevice(id, clean)
        }
    }

    suspend fun revokeDevice(id: Long) {
        store.run { device(id) } ?: throw DomainException("devices.error.notFound", DomainException.Kind.NOT_FOUND)
        store.run { removeDevice(id) }
        revokedListeners.forEach { runCatching { it(setOf(id)) } }
    }

    suspend fun signOut(token: String) = store.run { removeSession(Passwords.tokenHash(token)) }

    // ---- For plugins that manage users (the core itself has only the owner) ----------------------

    private val userRemovedListeners = CopyOnWriteArrayList<suspend (Long) -> Unit>()

    /** Called with the ID of a user just removed, so what plugins keep for them goes too: the ID is used again. */
    fun onUserRemoved(listener: suspend (Long) -> Unit) {
        userRemovedListeners += listener
    }

    suspend fun users(): List<User> = store.run { users().map { it.user } }

    suspend fun user(id: Long): User = store.run { userById(id)?.user } ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND)

    /** Adds a user who is not the owner. */
    suspend fun addUser(name: String, password: String): User {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > 64) throw DomainException("auth.error.name", DomainException.Kind.BAD_REQUEST)
        if (password.length < 8) throw DomainException("auth.error.passwordShort", DomainException.Kind.BAD_REQUEST)
        val hash = cpu { Passwords.hash(password, iterations) }
        return store.run {
            if (userByName(clean) != null) throw DomainException("users.error.exists", DomainException.Kind.CONFLICT)
            addUser(clean, hash, owner = false)
        }
    }

    /** When the user was added, or null without one: tells a user from a removed one whose ID it reuses. */
    suspend fun userCreatedAt(id: Long): Long? = store.run { userCreatedAt(id) }

    /** Gives a user another name. */
    suspend fun renameUser(id: Long, name: String) {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > 64) throw DomainException("auth.error.name", DomainException.Kind.BAD_REQUEST)
        user(id)
        store.run {
            val taken = userByName(clean)
            if (taken != null && taken.user.id != id) throw DomainException("users.error.exists", DomainException.Kind.CONFLICT)
            renameUser(id, clean)
        }
    }

    /** Removes a user; the owner cannot be removed. */
    suspend fun removeUser(id: Long) {
        if (user(id).owner) throw DomainException("users.error.owner", DomainException.Kind.BAD_REQUEST)
        val devices = store.run { deviceIdsOfUser(id) }.toSet()
        // The user's devices go with them (cascade); their open streams are closed.
        store.run { removeUser(id) }
        if (devices.isNotEmpty()) revokedListeners.forEach { runCatching { it(devices) } }
        userRemovedListeners.forEach { runCatching { it(id) } }
    }

    /** Sets a new password and ends the user's sessions. */
    suspend fun setPassword(id: Long, password: String) {
        if (password.length < 8) throw DomainException("auth.error.passwordShort", DomainException.Kind.BAD_REQUEST)
        user(id)
        val hash = cpu { Passwords.hash(password, iterations) }
        store.run { setPassword(id, hash) }
    }

    suspend fun checkPassword(id: Long, password: String): Boolean {
        val limit = passwordChecks ?: return passwordIs(id, password)
        return limited(limit, id.toString(), { it.getOrNull() == false }) { passwordIs(id, password) }
    }

    private suspend fun passwordIs(id: Long, password: String): Boolean {
        val stored = store.run { userById(id) } ?: return false
        return cpu { Passwords.verify(password, stored.passwordHash) }
    }

    private val dummyHash by lazy { Passwords.hash("not a password", iterations) }
}

/**
 * How a new place for a library folder matched ([LibraryService.locateFolder]): [files] items were
 * found, [renamed] of them under another name. With any in [notFound] (paths inside the folder)
 * the folder was refused and nothing changed.
 */
data class FolderMatch(val files: Int, val renamed: Int, val notFound: List<String>, val scan: ScanResult? = null) {
    val accepted: Boolean get() = notFound.isEmpty()
}

/** Libraries, their items, and scanning. [movedServers] (phase 2, train C): folders written by another system are understood. */
class LibraryService(
    private val store: Store,
    private val volumes: Volumes = Volumes.system(),
    private val movedServers: Boolean = Trains.C,
    private val windows: Boolean = System.getProperty("os.name").startsWith("Windows"),
) {
    private val scanLock = Mutex()
    private val scanListeners = CopyOnWriteArrayList<suspend (Library, ScanResult) -> Unit>()

    /** Called after every scan; plugins use it (for example to read metadata of new items). */
    fun onScanned(listener: suspend (Library, ScanResult) -> Unit) {
        scanListeners += listener
    }

    /** Every library, in the fixed order of the kinds (Movies, Series, Songs, Music Videos, Photos, Documents), then oldest first (SF-090). */
    suspend fun libraries(): List<Library> = store.run { libraries() }.sortedWith(compareBy({ it.kind.listOrder }, { it.id }))

    suspend fun library(id: Long): Library =
        store.run { library(id) } ?: throw DomainException("library.error.notFound", DomainException.Kind.NOT_FOUND)

    /** When the library was added, or null without one: tells a library from a removed one whose ID it reuses. */
    suspend fun libraryCreatedAt(id: Long): Long? = store.run { libraryCreatedAt(id) }

    suspend fun addLibrary(name: String, kind: LibraryKind, folders: List<String>): Library {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > 100) throw DomainException("library.error.name", DomainException.Kind.BAD_REQUEST)
        if (folders.isEmpty()) throw DomainException("library.error.noFolder", DomainException.Kind.BAD_REQUEST)
        val paths = io { folders.map(::checkedFolder) }
        return store.run {
            if (libraryByName(clean) != null) throw DomainException("library.error.exists", DomainException.Kind.CONFLICT)
            // A video belongs to one library, so folders of two libraries never overlap.
            refuseOverlap(paths, libraries().flatMap { it.folders })
            // A name that is only the kind's plain name is no name of the owner's own: the apps show the default in their language.
            addLibrary(clean, kind, paths, clean.takeUnless { kind.isPlainName(it) }?.let(::cleanLibraryDisplayName))
        }
    }

    /**
     * Sets the display name the owner gives the library (trimmed, 1 to 40 characters, no control characters),
     * or with null goes back to the kind's default name. Only the name changes: the kind, ID, folders and items do not.
     */
    suspend fun renameLibrary(id: Long, displayName: String?): Library {
        val clean = displayName?.let { cleanLibraryDisplayName(it) ?: throw DomainException("library.error.displayName", DomainException.Kind.BAD_REQUEST) }
        library(id)
        return store.run { setDisplayName(id, clean); library(id)!! }
    }

    /**
     * Adds [folder] to the library of [kind] (the one with the lowest ID when an older server has several), creating the
     * kind's library, named by its default name, when there is none yet. The six kinds' libraries are never removed.
     */
    suspend fun addFolder(kind: LibraryKind, folder: String): Library {
        val path = io { checkedFolder(folder) }
        val id = store.run {
            refuseOverlap(listOf(path), libraries().flatMap { it.folders })
            val existing = libraries().filter { it.kind == kind }.minByOrNull { it.id }
            if (existing != null) {
                addFolderTo(existing.id, path)
                existing.id
            } else {
                var name = kind.defaultName
                var n = 2
                while (libraryByName(name) != null) name = "${kind.defaultName} ${n++}"
                addLibrary(name, kind, listOf(path)).id
            }
        }
        return library(id)
    }

    /** Takes [folder] out of the library and forgets its items there; the files stay where they are. The library stays, even without a folder. */
    suspend fun removeFolder(libraryId: Long, folder: String): ScanResult {
        val library = library(libraryId)
        if (folder !in library.folders) throw DomainException("library.error.notFound", DomainException.Kind.NOT_FOUND)
        store.run { removeFolderFrom(libraryId, folder) }
        return scan(libraryId)
    }

    /** The real path of a folder typed for a library, if it is one the server can open. */
    private fun checkedFolder(typed: String): String {
        val path = runCatching { Paths.get(typed.trim()).toAbsolutePath().normalize() }.getOrNull()
        if (path == null || !path.isDirectory()) throw DomainException("library.error.folder", DomainException.Kind.BAD_REQUEST)
        // Opening it now also makes macOS ask for its permission, the first time.
        if (!readable(path)) throw DomainException("library.error.noAccess", DomainException.Kind.BAD_REQUEST)
        return path.toRealPath().toString()
    }

    private fun refuseOverlap(new: List<String>, used: List<String>) {
        val taken = used.map { Paths.get(it) }
        if (new.map { Paths.get(it) }.any { path -> taken.any { path.startsWith(it) || it.startsWith(path) } }) {
            throw DomainException("library.error.folderUsed", DomainException.Kind.CONFLICT)
        }
    }

    // ---- A folder in a new place (phase 2, train C; specs/drives.md) -------------------------------

    private fun there(folder: String): Boolean = !(isWindowsPath(folder) && !windows) && Paths.get(folder).isDirectory()

    /** The folders of [library] that cannot be found now: those [locateFolder] can point elsewhere. */
    suspend fun missingFolders(library: Library): List<String> = io { library.folders.filterNot(::there) }

    /** Folders on the mounted volumes at the same path inside the volume as [folder] had on its own. */
    suspend fun suggestedFolders(libraryId: Long, folder: String): List<String> {
        val inside = store.run { foldersWithVolume() }.firstOrNull { it.libraryId == libraryId && it.path == folder }?.volumePath ?: return emptyList()
        return io {
            val names = inside.split(*if (isWindowsPath(folder)) charArrayOf('\\', '/') else charArrayOf('/')).filter { it.isNotEmpty() }
            volumes.mounts().mapNotNull { mount -> runCatching { names.fold(mount) { path, name -> path.resolve(name) }.takeIf { it.isDirectory() }?.toString() }.getOrNull() }
        }
    }

    /**
     * Points the missing folder [from] of a library at [to]. Every item of the folder must be there:
     * at the same path inside it with the same size and first and last megabyte, or the same size and
     * contents under another name. Then the items keep their IDs (and so history and marks) and the
     * library is scanned; otherwise nothing changes. Nothing is ever removed, and files are only read.
     */
    suspend fun locateFolder(libraryId: Long, from: String, to: String): FolderMatch {
        val match = scanLock.withLock {
            val library = library(libraryId)
            if (from !in library.folders) throw DomainException("library.error.notFound", DomainException.Kind.NOT_FOUND)
            if (io { there(from) }) throw DomainException("library.error.folderPresent", DomainException.Kind.CONFLICT)
            val new = io { checkedFolder(to) }
            val others = libraries().flatMap { l -> l.folders.filter { l.id != libraryId || it != from } }
            refuseOverlap(listOf(new), others)
            // A folder of this library inside the missing one keeps its own items.
            val nested = library.folders.filter { it != from && it.length > from.length }
            val items = store.run { items(libraryId) }.mapNotNull { item ->
                namesInside(item.path, from)?.takeIf { nested.none { namesInside(item.path, it) != null } }?.let { item to relativeKey(it) }
            }
            val (match, paths) = io { match(items, new, walk(library.copy(folders = listOf(new))).found) }
            if (match.accepted) {
                val volume = io { volumes.identify(Paths.get(new)) }
                store.run { relocateFolder(libraryId, from, new, paths, volume) }
            }
            match
        }
        return if (match.accepted) match.copy(scan = scan(libraryId)) else match
    }

    private fun match(items: List<Pair<StoredItem, String>>, folder: String, found: Map<String, Found>): Pair<FolderMatch, Map<Long, String>> {
        val byPlace = found.values.associateBy { relativeKey(namesInside(it.path, folder).orEmpty()) }
        val prints = HashMap<String, String?>()
        fun print(path: String) = prints.getOrPut(path) { fingerprintOf(Paths.get(path)) }
        // An item never fingerprinted is known by its place and size only.
        fun same(item: StoredItem, file: Found) = file.size == item.item.size && (item.fingerprint == null || print(file.path) == item.fingerprint)
        val paths = LinkedHashMap<Long, String>()
        val taken = HashSet<String>()
        for ((item, place) in items) {
            val file = byPlace[place]?.takeIf { it.path !in taken && same(item, it) } ?: continue
            paths[item.item.id] = file.path
            taken += file.path
        }
        var renamed = 0
        val bySize = found.values.groupBy { it.size }
        val notFound = mutableListOf<String>()
        for ((item, place) in items) {
            if (item.item.id in paths) continue
            val file = item.fingerprint?.let { bySize[item.item.size]?.firstOrNull { it.path !in taken && same(item, it) } }
            if (file == null) {
                notFound += place
                continue
            }
            paths[item.item.id] = file.path
            taken += file.path
            renamed++
        }
        return FolderMatch(paths.size, renamed, notFound) to paths
    }

    /** Removes a library and what the server knows about its items; the files stay where they are. */
    suspend fun removeLibrary(id: Long) {
        library(id)
        store.run { removeLibrary(id) }
        unreadable.remove(id)
    }

    /** What each library's last scan could not open. */
    private val unreadable = java.util.concurrent.ConcurrentHashMap<Long, List<String>>()

    /** The folders (or files) of [library] that the server may not open now: nothing in them is listed. */
    suspend fun unreadableFolders(library: Library): List<String> = io {
        (library.folders + unreadable[library.id].orEmpty()).distinct().filter { val p = Paths.get(it); Files.exists(p) && !readable(p) }
    }

    /** Whether [path] can really be opened: macOS privacy refuses that even when its permissions allow it. */
    private fun readable(path: Path): Boolean = runCatching {
        if (path.isDirectory()) Files.newDirectoryStream(path).use { it.iterator().hasNext() } else Files.newByteChannel(path).close()
    }.isSuccess

    suspend fun items(libraryId: Long): List<Item> {
        library(libraryId)
        return store.run { items(libraryId).map { it.item } }
    }

    suspend fun item(id: Long): Item = storedItem(id).item

    /**
     * The file of item [id], only if it still exists inside one of its library's folders (after
     * resolving links), so a changed database or a link can never serve another file.
     */
    suspend fun fileOf(id: Long): Path {
        val (stored, library) = store.run {
            val stored = item(id) ?: throw DomainException("item.error.notFound", DomainException.Kind.NOT_FOUND)
            stored to (library(stored.item.libraryId) ?: throw DomainException("item.error.notFound", DomainException.Kind.NOT_FOUND))
        }
        return promptly { checkedFile(stored.path, library.folders).also { Files.newByteChannel(it).close() } }
    }

    private fun checkedFile(storedPath: String, folders: List<String>): Path {
        val real = runCatching { Paths.get(storedPath).toRealPath() }.getOrNull()
            ?: throw DomainException("item.error.missing", DomainException.Kind.NOT_FOUND)
        val inside = folders.any { real.startsWith(Paths.get(it)) }
        if (!inside || !real.isRegularFile()) throw DomainException("item.error.missing", DomainException.Kind.NOT_FOUND)
        return real
    }

    private suspend fun storedItem(id: Long) =
        store.run { item(id) } ?: throw DomainException("item.error.notFound", DomainException.Kind.NOT_FOUND)

    /** Scans [libraryId]: adds new files, updates changed ones, removes missing ones. One scan at a time. */
    suspend fun scan(libraryId: Long): ScanResult {
        val (library, result) = scanLock.withLock {
            val library = relink(library(libraryId))
            val (found, missing, denied) = io { walk(library) }
            unreadable[library.id] = denied
            val existing = store.run { items(library.id) }
            // Where nothing could be looked at, nothing is known: those items are kept.
            val moves = io { findMoves(library, existing, found, missing + denied) }
            val result = store.run { write(library, found, missing, denied, moves) }
            fingerprint(library.id)
            library to result
        }
        scanListeners.forEach { it(library, result) }
        return result
    }

    /** Remembers each present folder's volume, and moves a missing folder to where its volume is now mounted. */
    private suspend fun relink(library: Library): Library {
        val stored = store.run { foldersWithVolume() }.filter { it.libraryId == library.id }
        for (folder in stored) {
            val path = Paths.get(folder.path)
            if (io { path.isDirectory() }) {
                if (folder.volumeId == null) io { volumes.identify(path) }?.let { (id, inside) -> store.run { setFolderVolume(library.id, folder.path, id, inside) } }
            } else if (folder.volumeId != null && folder.volumePath != null) {
                val moved = io { volumes.mountOf(folder.volumeId)?.resolve(folder.volumePath)?.takeIf { it.isDirectory() }?.toRealPath() } ?: continue
                store.run { moveFolder(library.id, folder.path, moved.toString(), moved.fileSystem.separator) }
            }
        }
        return library(library.id)
    }

    private fun under(path: String, folder: String): Boolean =
        // On macOS a Windows path is one long name: without this, a moved server's items would be removed.
        if (movedServers && !windows && isWindowsPath(folder)) namesInside(path, folder) != null
        else Paths.get(path).startsWith(Paths.get(folder))

    /**
     * Items whose file vanished from a present folder, matched to where the same file is now: same
     * size and the same first and last megabyte. The match is a new file, or one added after the
     * vanished item (a copy that finished before the original was deleted). Item id → new path.
     */
    private fun findMoves(library: Library, existing: List<StoredItem>, found: Map<String, Found>, missing: List<String>): Map<Long, String> {
        val gone = existing.filter { it.path !in found && it.fingerprint != null && missing.none { m -> under(it.path, m) } }
        if (gone.isEmpty()) return emptyMap()
        val known = existing.associateBy { it.path }
        val moves = LinkedHashMap<Long, String>()
        val taken = HashSet<String>()
        for (old in gone) {
            val candidates = found.values.filter { f -> f.size == old.item.size && f.path !in taken && (known[f.path]?.let { it.addedAt > old.addedAt } ?: true) }
            val match = candidates.firstOrNull { (known[it.path]?.fingerprint ?: fingerprintOf(Paths.get(it.path))) == old.fingerprint } ?: continue
            moves[old.item.id] = match.path
            taken += match.path
        }
        return moves
    }

    /** Fingerprints the items that have none yet (each reads at most 2 MB). */
    private suspend fun fingerprint(libraryId: Long) {
        val todo = store.run { items(libraryId) }.filter { it.fingerprint == null && it.item.available }
        for (item in todo) {
            val print = io { fingerprintOf(Paths.get(item.path)) } ?: continue
            store.run { setFingerprint(item.item.id, print) }
        }
    }

    private data class Found(val path: String, val size: Long, val modified: Long, val name: ParsedName)

    private data class Walked(val found: Map<String, Found>, val missing: List<String>, val denied: List<String>)

    /** The video files (photos, in a photo library) in [library]'s folders, the folders that are missing, and what could not be opened. */
    private fun walk(library: Library): Walked {
        val found = LinkedHashMap<String, Found>()
        val missing = mutableListOf<String>()
        val denied = mutableListOf<String>()
        for (folder in library.folders) {
            val root = Paths.get(folder)
            if (!root.isDirectory()) {
                missing += folder
                continue
            }
            // One walk that gets each file's size and time with its directory entry (one call per
            // file on Windows, where asking for them separately is slow). Links are not followed.
            Files.walkFileTree(root, object : java.nio.file.SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: java.nio.file.attribute.BasicFileAttributes) =
                    if (dir != root && dir.name.startsWith(".")) java.nio.file.FileVisitResult.SKIP_SUBTREE else java.nio.file.FileVisitResult.CONTINUE

                override fun visitFile(file: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                    if (!attrs.isRegularFile) return java.nio.file.FileVisitResult.CONTINUE
                    val segments = root.relativize(file).map { it.toString() }
                    if (segments.any { it.startsWith(".") } || !NameParser.belongs(segments, library.kind)) return java.nio.file.FileVisitResult.CONTINUE
                    val path = file.toString()
                    found[path] = Found(path, attrs.size(), attrs.lastModifiedTime().toMillis(), NameParser.parse(segments, library.kind))
                    return java.nio.file.FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: java.io.IOException): java.nio.file.FileVisitResult {
                    // Gone meanwhile is not an error; Windows and macOS keep folders of their own that nobody may open.
                    val name = file.fileName?.toString().orEmpty()
                    val system = file != root && (name.startsWith(".") || name.startsWith("$") || name == "System Volume Information")
                    if (exc !is java.nio.file.NoSuchFileException && !system) denied += file.toString()
                    return java.nio.file.FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): java.nio.file.FileVisitResult {
                    if (exc != null) denied += dir.toString()
                    return java.nio.file.FileVisitResult.CONTINUE
                }
            })
        }
        return Walked(found, missing, denied)
    }

    private fun Store.write(library: Library, found: Map<String, Found>, missing: List<String>, denied: List<String>, moves: Map<Long, String>): ScanResult {
        var added = 0
        var updated = 0
        var removed = 0
        transaction {
            var existing = items(library.id)
            // Moved or renamed files keep their items (and watch progress).
            for ((id, path) in moves) {
                val f = found.getValue(path)
                existing.firstOrNull { it.path == path }?.let { removeItem(it.item.id) }
                moveItem(id, path, f.size, f.modified, f.name)
                updated++
            }
            if (moves.isNotEmpty()) existing = items(library.id)
            val byPath = existing.associateBy { it.path }
            for (f in found.values) {
                val old = byPath[f.path]
                when {
                    old == null -> { insertItem(library.id, f.path, f.size, f.modified, f.name); added++ }
                    // Changed files, and items whose name a newer version of the parser reads differently.
                    old.item.size != f.size || old.modified != f.modified || !sameName(old.item, f.name) -> {
                        updateItem(old.item.id, f.size, f.modified, f.name); updated++
                        if (!old.item.available) setAvailable(old.item.id, true)
                    }
                    !old.item.available -> setAvailable(old.item.id, true)
                }
            }
            for ((path, old) in byPath) {
                if (path in found) continue
                // A missing folder (an unplugged drive) or one that may not be opened never removes its
                // items: they are unavailable until it can be looked at again.
                if ((missing + denied).any { under(path, it) }) {
                    if (old.item.available) setAvailable(old.item.id, false)
                } else {
                    removeItem(old.item.id); removed++
                }
            }
        }
        return ScanResult(added, updated, removed, missing, denied)
    }
}

private fun sameName(item: Item, name: ParsedName) =
    item.kind == name.kind && item.title == name.title && item.year == name.year &&
        item.series == name.series && item.season == name.season && item.episode == name.episode

/** A file's fingerprint: its size and a SHA-256 of its first and last megabyte; null when it cannot be read. */
fun fingerprintOf(file: Path): String? = runCatching {
    java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.READ).use { channel ->
        val size = channel.size()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val chunk = 1L shl 20
        for ((start, length) in listOf(0L to minOf(chunk, size), maxOf(0L, size - chunk) to minOf(chunk, size))) {
            val buffer = java.nio.ByteBuffer.allocate(length.toInt())
            while (buffer.hasRemaining() && channel.read(buffer, start + buffer.position()) >= 0) { /* read on */ }
            buffer.flip()
            digest.update(buffer)
        }
        "$size:" + digest.digest().joinToString("") { "%02x".format(it) }
    }
}.getOrNull()

private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

private suspend fun <T> cpu(block: () -> T): T = withContext(Dispatchers.Default) { block() }
