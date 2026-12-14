package com.ks.streamflix.server

import com.ks.streamflix.api.DiscoveryApi
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.Trains
import com.ks.streamflix.secrets.SecureStore
import com.ks.streamflix.server.plugin.ServerPlugin
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess

/**
 * The command line shared by the macOS and Windows apps:
 * `[--headless] [--port N] [--local-port N] [--bind HOST] [--data DIR] [--name NAME] [--seed FILE] [--library Name=movies|shows:FOLDER]...`
 */
object ServerMain {
    class Options(val config: ServerConfig, val libraries: List<Triple<String, LibraryKind, String>>, val headless: Boolean, val seed: DevSeed? = null)

    fun parse(args: Array<String>, defaultDataDir: Path, dev: Boolean = false): Options {
        var config = ServerConfig(dataDir = defaultDataDir)
        if (dev) config = config.copy(dev = true, port = DiscoveryApi.DEV_PORT, localPort = DiscoveryApi.DEV_PORT + 1, name = "${config.name} DEV")
        var headless = false
        var seedFile: String? = null
        var dataGiven = false
        val libraries = mutableListOf<Triple<String, LibraryKind, String>>()
        val it = args.iterator()
        fun value(flag: String) = if (it.hasNext()) it.next() else usage("$flag needs a value")
        while (it.hasNext()) {
            when (val arg = it.next()) {
                "--headless" -> headless = true
                "--port" -> config = (value(arg).toIntOrNull() ?: usage("--port needs a number")).let { p -> config.copy(port = p, localPort = p + 1) }
                "--local-port" -> config = config.copy(localPort = value(arg).toIntOrNull() ?: usage("--local-port needs a number"))
                "--bind" -> config = config.copy(host = value(arg))
                "--data" -> { config = config.copy(dataDir = Paths.get(value(arg))); dataGiven = true }
                "--seed" -> seedFile = value(arg)
                "--name" -> config = config.copy(name = value(arg))
                "--library" -> {
                    val spec = value(arg)
                    val name = spec.substringBefore('=', "")
                    val kind = when (spec.substringAfter('=').substringBefore(':')) {
                        "movies" -> LibraryKind.MOVIES
                        "shows" -> LibraryKind.SHOWS
                        "photos" -> LibraryKind.PHOTOS
                        "songs" -> LibraryKind.SONGS
                        "musicVideos", "music-videos" -> LibraryKind.MUSIC_VIDEOS
                        "documents", "files" -> LibraryKind.DOCUMENTS
                        else -> usage("--library needs Name=KIND:FOLDER, KIND being movies, shows, photos, songs, musicVideos or documents")
                    }
                    val folder = spec.substringAfter('=').substringAfter(':', "")
                    if (name.isEmpty() || folder.isEmpty()) usage("--library needs Name=movies:FOLDER")
                    libraries += Triple(name, kind, folder)
                }
                "--help", "-h" -> usage(null)
                // macOS adds -psn_... when an app is opened from Finder.
                else -> if (!arg.startsWith("-psn_")) usage("Unknown option $arg")
            }
        }
        val seed = seedFile?.let { file ->
            if (!dev) usage("--seed is for DEV builds only: a production server never takes a seed")
            if (!dataGiven) usage("--seed needs --data with a throwaway folder")
            try { DevSeeds.load(Paths.get(file)) } catch (e: IllegalArgumentException) { usage(e.message) }
        }
        if (Trains.B) config = config.copy(secureStore = SecureStore.system(if (config.dev) "com.ks.streamflix.dev.keys" else "com.ks.streamflix.keys"))
        return Options(config, libraries, headless, seed)
    }

    /** Starts the server, adds the command line's libraries, and scans every library in the background. */
    fun start(options: Options, plugins: List<ServerPlugin>, log: (String) -> Unit = ::println): Pair<StreamflixServer, ServerPorts> {
        val server = StreamflixServer(options.config, plugins)
        runBlocking { options.libraries.forEach { (name, kind, folder) -> server.ensureLibrary(name, kind, folder) } }
        options.seed?.let { DevSeeds.apply(server, it, log) }
        val ports = server.start()
        options.seed?.let { DevSeeds.applyProfilePins(server, it, ports, log) }
        options.seed?.let { DevSeeds.announce(server, it, ports, options.config, log) }
            ?: DevSeeds.refreshAddresses(server, ports, options.config, log)
        log("KS StreamFlix ${options.config.version} is running: http://localhost:${ports.local}/ on this computer, https on port ${ports.network} for paired devices (server ID ${server.identity.id.take(16)}…, data: ${options.config.dataDir})")
        Thread({
            runBlocking {
                server.libraries.libraries().forEach { library ->
                    runCatching { server.libraries.scan(library.id) }.onSuccess {
                        log("Scanned ${library.name}: ${it.added} added, ${it.updated} updated, ${it.removed} removed")
                    }
                }
            }
        }, "streamflix-startup-scan").apply { isDaemon = true }.start()
        return server to ports
    }

    /** Runs the server without a window until the process is stopped. */
    fun runHeadless(options: Options, plugins: List<ServerPlugin>) {
        val (server, _) = start(options, plugins)
        Runtime.getRuntime().addShutdownHook(Thread { server.close() })
        Thread.currentThread().join()
    }

    /** Leaves the program; a test replaces it to see a refusal. */
    internal var exit: (Int) -> Nothing = { code -> exitProcess(code) }

    private fun usage(problem: String?): Nothing {
        problem?.let { System.err.println(it) }
        System.err.println(
            "Usage: [--headless] [--port N] [--local-port N] [--bind HOST] [--data DIR] [--name NAME] [--seed FILE (DEV only, needs --data)] [--library Name=movies|shows:FOLDER]...",
        )
        exit(if (problem == null) 0 else 2)
    }
}
