package com.ks.streamflix.server

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.server.domain.localAddresses
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The DEV test server's seed (SF-024, specs/progress.md "DEV test server"): a test owner, a test
 * viewer, a fixed pairing PIN and libraries, so device tests can get past sign-in. Used only with
 * `--seed FILE` in a DEV build (with `--data`); the seed's PIN works nowhere else. The libraries'
 * folders are only read: thumbnails, metadata and the database go into the data folder.
 */
@Serializable
data class DevSeed(
    val owner: SeedUser,
    val viewer: SeedUser,
    /** Further viewing profiles (phase 2, train B); each may have a profile PIN. Without train B they are plain users. */
    val profiles: List<SeedUser> = emptyList(),
    /** Four digits; pairs a device as [viewer] for as long as the server runs. */
    val pin: String,
    val libraries: List<SeedLibrary> = emptyList(),
)

/** [pin]: a profile PIN (4 to 8 digits), set once the server runs and only where profiles exist (train B). */
@Serializable data class SeedUser(val name: String, val password: String, val pin: String? = null)

/** [kind] is movies, shows, photos or songs; relative [folders] are taken from the seed file's folder. */
@Serializable data class SeedLibrary(val name: String, val kind: String, val folders: List<String>)

/** What a device tester needs, written to the headless log and to [DevSeeds.INFO_FILE] in the data folder. */
@Serializable
data class DevServerInfo(
    val addresses: List<String>,
    val localAddress: String,
    val viewer: String,
    val pin: String,
    val owner: String,
    val profiles: List<String> = emptyList(),
    /** Profile name to its profile PIN, where the seed sets one (train B). */
    val profilePins: Map<String, String> = emptyMap(),
    val serverId: String,
    val dataDir: String,
    val libraries: List<String>,
)

object DevSeeds {
    const val INFO_FILE = "dev-test-server.json"

    fun load(file: Path): DevSeed {
        val seed = try {
            ApiV1.json.decodeFromString<DevSeed>(Files.readString(file))
        } catch (e: Exception) {
            throw IllegalArgumentException("The seed file ${file} cannot be read: ${e.message}")
        }
        require(seed.pin.length == 4 && seed.pin.all(Char::isDigit)) { "The seed's pin must be four digits" }
        require(seed.owner.password.length >= 8 && seed.viewer.password.length >= 8) { "Seed passwords need 8 characters or more" }
        require(seed.owner.name.trim().equals(seed.viewer.name.trim(), ignoreCase = true).not()) { "The seed's owner and viewer need different names" }
        seed.libraries.forEach { kind(it.kind) }
        (listOf(seed.viewer) + seed.profiles).forEach { u -> require(u.pin == null || u.pin.length in 4..8 && u.pin.all(Char::isDigit)) { "A profile pin is 4 to 8 digits" } }
        require((listOf(seed.owner, seed.viewer) + seed.profiles).map { it.name.trim().lowercase() }.let { it.size == it.toSet().size }) { "Seed names must differ" }
        val base = file.toAbsolutePath().parent
        // `~/` is the user's home folder; any other relative folder is taken from the seed file's own folder.
        fun resolved(folder: String): String = when {
            folder.startsWith("~/") -> Paths.get(System.getProperty("user.home")).resolve(folder.removePrefix("~/")).toString()
            Paths.get(folder).isAbsolute -> folder
            else -> base.resolve(folder).normalize().toString()
        }
        return seed.copy(libraries = seed.libraries.map { lib -> lib.copy(folders = lib.folders.map(::resolved)) })
    }

    fun kind(name: String) = when (name) {
        "movies" -> LibraryKind.MOVIES
        "shows" -> LibraryKind.SHOWS
        "photos" -> LibraryKind.PHOTOS
        "songs" -> LibraryKind.SONGS
        "musicVideos" -> LibraryKind.MUSIC_VIDEOS
        "documents" -> LibraryKind.DOCUMENTS
        else -> throw IllegalArgumentException("Seed library kind must be movies, shows, photos, songs, musicVideos or documents, not $name")
    }

    /**
     * Creates the owner, the viewer and the libraries that are missing, and holds the pairing window
     * open on the fixed PIN. Safe to run again on the same data folder. A library whose folder is not
     * there is skipped with a line in [log] instead of stopping the server.
     */
    fun apply(server: StreamflixServer, seed: DevSeed, log: (String) -> Unit) = runBlocking {
        val auth = server.auth
        // The viewing profiles of a seeded server are all offered to every test device (SF-035).
        if (seed.profiles.isNotEmpty()) System.setProperty("streamflix.seed.allProfiles", "true")
        if (auth.setupNeeded()) auth.createOwner(seed.owner.name, seed.owner.password)
        val viewer = auth.users().firstOrNull { it.name.equals(seed.viewer.name.trim(), ignoreCase = true) } ?: auth.addUser(seed.viewer.name, seed.viewer.password)
        for (p in seed.profiles) if (auth.users().none { it.name.equals(p.name.trim(), ignoreCase = true) }) auth.addUser(p.name, p.password)
        for (lib in seed.libraries) {
            if (server.libraries.libraries().any { it.name.equals(lib.name, ignoreCase = true) }) continue
            val there = lib.folders.filter { Files.isDirectory(Paths.get(it)) }
            if (there.isEmpty()) { log("Seed library ${lib.name}: no folder found (${lib.folders.joinToString()}), skipped"); continue }
            runCatching { server.libraries.addLibrary(lib.name, kind(lib.kind), there) }.onFailure { log("Seed library ${lib.name} not added: ${it.message}") }
        }
        server.seedPairing(viewer.id, seed.pin)
        viewer
    }

    /**
     * Profile PINs, once the server runs: through the administrator's own route on this computer
     * (the users plugin with profiles, train B). Without it the route is not there and the PINs are skipped.
     */
    fun applyProfilePins(server: StreamflixServer, seed: DevSeed, ports: ServerPorts, log: (String) -> Unit) {
        val wanted = (listOf(seed.viewer) + seed.profiles).filter { it.pin != null }
        if (wanted.isEmpty()) return
        val token = runBlocking { server.ownerSession() } ?: return
        val client = java.net.http.HttpClient.newHttpClient()
        val users = runBlocking { server.auth.users() }
        for (u in wanted) {
            val id = users.firstOrNull { it.name.equals(u.name.trim(), ignoreCase = true) }?.id ?: continue
            val request = java.net.http.HttpRequest.newBuilder(java.net.URI("http://127.0.0.1:${ports.local}${com.ks.streamflix.api.ProfilesApi.BASE}/$id/pin"))
                .header("Authorization", "Bearer $token").header("Content-Type", "application/json")
                .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(ApiV1.json.encodeToString(com.ks.streamflix.api.ProfilePin(u.pin)))).build()
            val code = runCatching { client.send(request, java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode() }.getOrDefault(-1)
            if (code !in 200..299) log("Seed profile ${u.name}: PIN not set (answer $code; profiles need train B)")
        }
    }

    /** The address and PIN for the log and the JSON file in the data folder. */
    fun announce(server: StreamflixServer, seed: DevSeed, ports: ServerPorts, config: ServerConfig, log: (String) -> Unit) {
        val addresses = localAddresses().map { "$it:${ports.network}" }
        val info = DevServerInfo(
            addresses = addresses, localAddress = "localhost:${ports.network}", viewer = seed.viewer.name, pin = seed.pin,
            owner = seed.owner.name, profiles = seed.profiles.map { it.name }, profilePins = (listOf(seed.viewer) + seed.profiles).mapNotNull { u -> u.pin?.let { u.name to it } }.toMap(), serverId = server.identity.id, dataDir = config.dataDir.toString(),
            libraries = runBlocking { server.libraries.libraries().map { it.name } },
        )
        Files.writeString(config.dataDir.resolve(INFO_FILE), ApiV1.json.encodeToString(info))
        log("DEV TEST SERVER: enter address ${addresses.firstOrNull() ?: info.localAddress}; test viewer \"${info.viewer}\"; PIN ${info.pin}; owner \"${info.owner}\"; details in ${config.dataDir.resolve(INFO_FILE)}")
    }

    /**
     * SF-066: when a seeded DEV server starts again on its data folder (e.g. after DHCP gave this computer a new LAN IP),
     * refresh [DevServerInfo.addresses], [DevServerInfo.localAddress], and [DevServerInfo.serverId] in [INFO_FILE].
     */
    fun refreshAddresses(server: StreamflixServer, ports: ServerPorts, config: ServerConfig, log: (String) -> Unit = {}) {
        if (!config.dev) return
        val file = config.dataDir.resolve(INFO_FILE)
        if (!Files.isRegularFile(file)) return
        val existing = runCatching { ApiV1.json.decodeFromString<DevServerInfo>(Files.readString(file)) }.getOrNull() ?: return
        val addresses = localAddresses().map { "$it:${ports.network}" }
        val updated = existing.copy(
            addresses = addresses,
            localAddress = "localhost:${ports.network}",
            serverId = server.identity.id,
        )
        if (updated != existing) {
            Files.writeString(file, ApiV1.json.encodeToString(updated))
            log("DEV TEST SERVER: updated addresses ${addresses.joinToString()} in $file")
        }
    }
}
