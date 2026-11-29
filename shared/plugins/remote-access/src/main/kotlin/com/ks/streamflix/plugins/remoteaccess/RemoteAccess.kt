package com.ks.streamflix.plugins.remoteaccess

import com.ks.streamflix.server.http.RemoteListener
import com.ks.streamflix.server.http.literalAddress
import com.ks.streamflix.server.plugin.RemoteSwitch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Whether remote access is on, on which port, and behind which reverse proxies
 * (specs/remote-listener.md). Off until the administrator turns it on at the server computer; an
 * unreadable file means off. StreamFlix never opens a router's port.
 */
internal class RemoteAccess(private val file: Path, private val listener: RemoteListener) : RemoteSwitch {
    @Serializable
    private data class Saved(val enabled: Boolean = false, val port: Int? = null, val proxies: List<String> = emptyList())

    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var saved: Saved = runCatching { json.decodeFromString<Saved>(Files.readString(file)) }.getOrDefault(Saved())
    /** Set once the server listens: two above its home-network port. */
    @Volatile var defaultPort = 0

    override val isOn: Boolean get() = saved.enabled
    val port: Int get() = saved.port ?: defaultPort
    val proxies: List<String> get() = saved.proxies
    /** The port really open now, or null. */
    val listeningOn: Int? get() = listener.port

    /** At the server's start: opens the port again when remote access was left on. */
    @Synchronized
    fun resume() {
        listener.trustedProxies = saved.proxies.mapNotNull(::literalAddress).toSet()
        if (!saved.enabled) return
        runCatching { listener.start(port) }.onFailure {
            System.err.println("Remote access is on, but port $port could not be opened (${it.javaClass.simpleName})")
        }
    }

    /** Opens [port] and keeps it on. [proxies]: addresses separated by spaces or commas. Returns an error key, or null. */
    @Synchronized
    fun turnOn(port: Int, proxies: String = this.proxies.joinToString(" ")): String? {
        if (port !in 0..65_535) return "remote.error.port"
        val typed = proxies.split(' ', ',', '\n', '\r', '\t').filter { it.isNotBlank() }
        if (typed.size > MAX_PROXIES || typed.any { literalAddress(it) == null }) return "remote.error.proxies"
        listener.stop()
        listener.trustedProxies = typed.mapNotNull(::literalAddress).toSet()
        val bound = runCatching { listener.start(port) }.getOrElse {
            save(saved.copy(enabled = false))
            return if (it is IllegalStateException) "remote.error.profiles" else "remote.error.open"
        }
        // The port asked for; when any would do (0), the one it got.
        try {
            save(Saved(true, if (port == 0) bound else port, typed))
        } catch (e: java.io.IOException) {
            // Never open without it being kept as on.
            listener.stop()
            return "common.error.generic"
        }
        return null
    }

    /** Closed first, then saved: it closes even when saving fails. */
    @Synchronized
    override fun turnOff() {
        listener.stop()
        saved = saved.copy(enabled = false)
        runCatching { save(saved) }.onFailure { System.err.println("Remote access is stopped, but that could not be saved (${it.javaClass.simpleName})") }
    }

    private fun save(value: Saved) {
        Files.createDirectories(file.parent)
        val tmp = file.resolveSibling("${file.fileName}.tmp")
        Files.deleteIfExists(tmp)
        Files.createFile(tmp)
        runCatching { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")) }
        Files.writeString(tmp, json.encodeToString(Saved.serializer(), value))
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        saved = value
    }

    private companion object {
        const val MAX_PROXIES = 16
    }
}
