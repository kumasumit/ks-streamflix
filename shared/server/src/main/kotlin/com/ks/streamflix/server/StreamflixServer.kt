package com.ks.streamflix.server

import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.ServerInfo
import com.ks.streamflix.api.Trains
import com.ks.streamflix.secrets.ProtectedSecrets
import com.ks.streamflix.secrets.SecureStore
import com.ks.streamflix.server.data.Store
import com.ks.streamflix.server.domain.AuthService
import com.ks.streamflix.server.domain.LibraryService
import com.ks.streamflix.server.domain.Passwords
import com.ks.streamflix.server.domain.StreamKeys
import com.ks.streamflix.server.details.DetailsService
import com.ks.streamflix.server.http.coreModule
import com.ks.streamflix.server.lang.Strings
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import com.ks.streamflix.server.plugin.coreData
import com.ks.streamflix.server.domain.ServerIdentity
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path

data class ServerConfig(
    val dataDir: Path,
    /** The home-network port: TLS only, with the server's own key (paired devices). */
    val port: Int = DEFAULT_PORT,
    /** The address of the TLS listener: `0.0.0.0` serves the home network, `127.0.0.1` only this computer. */
    val host: String = "0.0.0.0",
    /** Plain HTTP on the loopback address only: this computer (setup, administration, the app's own window). */
    val localPort: Int = if (port == 0) 0 else port + 1,
    val name: String = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("KS StreamFlix"),
    val version: String = System.getProperty("streamflix.version") ?: "0.0.0",
    val passwordIterations: Int = Passwords.DEFAULT_ITERATIONS,
    /** A DEV build's server (specs/dev-variant.md). */
    val dev: Boolean = false,
    /** Where keys are moved to (phase 2, train B; specs/secure-storage.md); null: files only. */
    val secureStore: SecureStore? = null,
    /**
     * Phase 2, train D (specs/remote-listener.md): the remote listener a plugin may open, lockouts
     * for guessing, and secrets taken out of the output.
     */
    val trainD: Boolean = Trains.D,
    val remoteLimits: com.ks.streamflix.server.http.RemoteLimits = com.ks.streamflix.server.http.RemoteLimits(),
    /** The time stream keys expire by; tests move it. */
    val streamClock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val DEFAULT_PORT = 8742
    }
}

/** The two listeners' ports: [local] (plain HTTP, loopback only) and [network] (TLS). */
data class ServerPorts(val local: Int, val network: Int)

/** The server: the core plus the [plugins] an app includes. */
class StreamflixServer(private val config: ServerConfig, plugins: List<ServerPlugin>) : AutoCloseable {
    private val store: Store
    val auth: AuthService
    val libraries: LibraryService
    val strings: Strings
    private val engine: EmbeddedServer<*, *>
    private val contexts: List<PluginContext>
    private val core: Core
    /** Whether a stream is being watched (the desktop app keeps the computer awake meanwhile). */
    val streaming: com.ks.streamflix.server.domain.StreamActivity
    /** The server's name, shown by clients. */
    val name: String get() = core.serverName.current

    /** The owner renames the server on its own computer; empty goes back to the computer's name. */
    fun rename(name: String) = core.serverName.set(name)
    private val secrets = config.secureStore?.let { ProtectedSecrets(it) }
    /** True when the system's secure store failed in this run, or a key could not be moved into it. */
    val secureStoreFailed: Boolean get() = secrets?.failed == true
    private fun pluginDir(id: String) = config.dataDir.resolve("plugins").resolve(id)
    /** What the plugins hold open from before the core opened the data folder. */
    private val prepared = mutableListOf<AutoCloseable>()
    /** "Stop remote access" (phase 2, train D); null without the plugin or the train. */
    val remoteAccess: com.ks.streamflix.server.plugin.RemoteSwitch? get() = core.remoteSwitch
    /** The persistent key and certificate; [ServerIdentity.id] is what clients pin. */
    val identity: ServerIdentity

    init {
        val ids = plugins.map { it.id }
        require(ids.size == ids.toSet().size) { "Two plugins have the same id: $ids" }
        if (config.trainD) com.ks.streamflix.server.domain.LogRedaction.install()
        Files.createDirectories(config.dataDir)
        val folder = com.ks.streamflix.server.plugin.DataFolder(config.dataDir, config.version, config.dev) {
            listOf(coreData(config.dataDir)) + plugins.map { it.storedData(pluginDir(it.id), secrets).under("plugins/${it.id}") }
        }
        var opened: Store? = null
        try {
            plugins.forEach { plugin -> plugin.prepare(folder)?.let(prepared::add) }
            identity = ServerIdentity.loadOrCreate(config.dataDir.resolve("identity"), secrets)
            store = Store.open(config.dataDir.resolve("streamflix.db")).also { opened = it }
            auth = AuthService(store, config.passwordIterations, hardened = config.trainD)
            libraries = LibraryService(store)
            strings = Strings(listOf("common", "core") + ids)
            val serverName = com.ks.streamflix.server.domain.ServerName(config.dataDir.resolve("server-name"), config.name)
            val pairing = com.ks.streamflix.server.domain.PairingService(auth, identity.id, { serverName.current }, hardened = config.trainD)
            core = Core(auth, libraries, StreamKeys(config.dataDir.resolve("stream-key"), config.streamClock, secrets), DetailsService(config.dataDir.resolve("cache/images")), pairing, serverName, secrets, identity.certificateSha256, identity, config.trainD) { ServerInfo(serverName.current, config.version, setupNeeded = auth.setupNeeded(), dev = config.dev, serverId = identity.id, port = networkPort) }
            streaming = core.streaming
            if (config.trainD) {
                core.remote = com.ks.streamflix.server.http.RemoteListener(
                    core, identity, config.host, config.remoteLimits, { setOf(localPort, networkPort) }, { contexts.flatMap { it.routes } },
                )
                core.browser = com.ks.streamflix.server.http.BrowserListener(
                    core, config.host, config.remoteLimits, { setOfNotNull(localPort, networkPort, core.remote?.port) }, { contexts.flatMap { it.routes } },
                )
            }
            contexts = plugins.map { plugin ->
                PluginContext(core, strings, pluginDir(plugin.id), plugin.id).also(plugin::install)
            }
            val routes = contexts.flatMap { it.routes }
            engine = embeddedServer(Netty, configure = {
                connector {
                    host = "127.0.0.1"
                    port = config.localPort
                }
                // Copies: the engine wipes the password it is given, and the remote listener needs it again.
                sslConnector(identity.keyStore, ServerIdentity.ALIAS, { identity.keyStorePassword.copyOf() }, { identity.keyStorePassword.copyOf() }) {
                    host = config.host
                    port = config.port
                }
            }) { coreModule(core, routes, { localPort }, { networkPort }) }
        } catch (e: Throwable) {
            runCatching { opened?.close() }
            release()
            throw e
        }
    }

    private fun release() {
        prepared.forEach { runCatching { it.close() } }
        prepared.clear()
    }

    @Volatile private var localPort = -1
    @Volatile private var networkPort = 0

    /** Starts listening and returns both ports (useful when the configured ones are 0). */
    fun start(): ServerPorts {
        engine.start(wait = false)
        val connectors = runBlocking { engine.engine.resolvedConnectors() }
        val ports = ServerPorts(
            local = connectors.first { it.type != io.ktor.server.engine.ConnectorType.HTTPS }.port,
            network = connectors.first { it.type == io.ktor.server.engine.ConnectorType.HTTPS }.port,
        )
        localPort = ports.local
        networkPort = ports.network
        contexts.forEach { c -> c.startListeners.forEach { it(ports.network) } }
        return ports
    }

    /** "Open dashboard": the browser page on this computer with a single-use token (valid 60 s). */
    fun dashboardLink(): String = "http://localhost:$localPort/admin?t=${core.adminTokens.issue()}"

    /** A session for the owner, for the app's own window (it runs on this computer). */
    fun ownerSession(): String? = runBlocking { auth.ownerSession() }

    /** DEV test server (SF-024): a pairing window with a fixed PIN for [userId]. Refused outside a DEV build. */
    fun seedPairing(userId: Long, pin: String) {
        check(config.dev) { "A seeded pairing PIN exists only in a DEV build" }
        core.pairing.openFixed(userId, pin)
    }

    /** The pairing window now open, PIN included: for tests of the seeded DEV server. */
    internal fun pairingWindow() = core.pairing.current()
    internal fun seedPairingClose() = core.pairing.close()

    /** Adds the library [name] unless it exists. For the command line and tests. */
    suspend fun ensureLibrary(name: String, kind: LibraryKind, folder: String) =
        libraries.libraries().firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: libraries.addLibrary(name, kind, listOf(folder))

    override fun close() {
        core.browser?.stop()
        core.remote?.stop()
        contexts.forEach { c -> c.stopListeners.forEach { runCatching(it) } }
        engine.stop(gracePeriodMillis = 200, timeoutMillis = 2_000)
        store.close()
        release()
    }
}
