package com.ks.streamflix.plugins.remoteaccess

import com.ks.streamflix.api.EndpointsApi
import com.ks.streamflix.server.domain.globalIpv6Addresses
import com.ks.streamflix.server.domain.internetAddress
import com.ks.streamflix.server.http.RemoteListener
import com.ks.streamflix.server.http.literalAddress
import com.ks.streamflix.server.plugin.RemoteSwitch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Whether remote access is on, on which port, behind which reverse proxies and under which public
 * address, and when a device last came in from the internet (specs/remote-listener.md,
 * specs/endpoints.md). Off until the administrator turns it on at the server computer; an
 * unreadable file means off. StreamFlix never opens a router's port.
 */
internal class RemoteAccess(
    private val file: Path,
    private val listener: RemoteListener,
    /** This computer's internet IPv6 addresses. */
    val ipv6: () -> List<InetAddress> = ::globalIpv6Addresses,
    private val clock: () -> Long = System::currentTimeMillis,
) : RemoteSwitch {
    @Serializable
    private data class Saved(
        val enabled: Boolean = false,
        val port: Int? = null,
        val proxies: List<String> = emptyList(),
        val publicAddress: String? = null,
        /** The internet address the router's page shows, typed by the owner, for the checks. */
        val routerAddress: String? = null,
        /** When a device allowed to connect remotely last came in from the internet, with this port and address. */
        val verifiedAt: Long? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var saved: Saved = runCatching { json.decodeFromString<Saved>(Files.readString(file)) }.getOrDefault(Saved())
    /** Set once the server listens: two above its home-network port. */
    @Volatile var defaultPort = 0

    override val isOn: Boolean get() = saved.enabled
    val port: Int get() = saved.port ?: defaultPort
    val proxies: List<String> get() = saved.proxies
    /** The port really open now, or null. */
    val listeningOn: Int? get() = listener.port
    val listensIpv6: Boolean get() = listener.listensIpv6
    val publicAddress: PublicAddress? get() = saved.publicAddress?.let(PublicAddress::parse)
    val routerAddress: String? get() = saved.routerAddress
    val verifiedAt: Long? get() = saved.verifiedAt

    init {
        listener.onAccepted(::accepted)
    }

    /** Keeps what the owner typed (empty: nothing). Another public address has to be verified again. Returns an error key, or null. */
    @Synchronized
    fun setAddresses(public: String, router: String): String? {
        val address = if (public.isBlank()) null else PublicAddress.parse(public)?.toString() ?: return "remote.error.address"
        val routers = if (router.isBlank()) null else literalAddress(router)?.hostAddress ?: return "remote.error.router"
        return try {
            save(saved.copy(publicAddress = address, routerAddress = routers, verifiedAt = saved.verifiedAt.takeIf { address == saved.publicAddress }))
            null
        } catch (_: java.io.IOException) {
            "common.error.generic"
        }
    }

    /** Where the server can be tried from outside while it is on: the typed address, then IPv6. */
    fun remoteEndpoints(): List<String> {
        val port = listeningOn?.takeIf { saved.enabled } ?: return emptyList()
        val typed = listOfNotNull(publicAddress?.endpoint(port))
        val six = if (listensIpv6) ipv6().take(2).map { "[${it.hostAddress}]:$port" } else emptyList()
        return (typed + six).distinct().take(EndpointsApi.MAX_REMOTE)
    }

    private fun accepted(caller: InetAddress) {
        val now = clock()
        // Once an hour is enough to keep the date; most requests end here.
        if (saved.verifiedAt?.let { now - it in 0 until HOUR } == true || !internetAddress(caller)) return
        val own = listOfNotNull(publicAddress?.literal, saved.routerAddress?.let(::literalAddress))
        if (!fromInternet(caller, own, ipv6())) return
        synchronized(this) {
            if (!saved.enabled) return
            runCatching { save(saved.copy(verifiedAt = now)) }
                .onFailure { System.err.println("Remote access was used, but that could not be saved (${it.javaClass.simpleName})") }
        }
    }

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
            val kept = if (port == 0) bound else port
            // Another port has to be verified again.
            save(saved.copy(enabled = true, port = kept, proxies = typed, verifiedAt = saved.verifiedAt.takeIf { kept == saved.port }))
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
        const val HOUR = 3_600_000L
    }
}
