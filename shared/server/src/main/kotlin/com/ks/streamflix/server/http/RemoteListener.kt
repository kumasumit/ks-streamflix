package com.ks.streamflix.server.http

import com.ks.streamflix.api.ApiError
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.server.domain.ServerIdentity
import com.ks.streamflix.server.domain.StreamKeys
import com.ks.streamflix.server.plugin.Core
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/** What the remote port allows (specs/remote-listener.md). */
data class RemoteLimits(
    /** Connections in all, those among them that have not yet shown a good credential, and from one address. */
    val connections: Int = 128,
    val unadmitted: Int = 48,
    val perAddress: Int = 32,
    /** A connection without an accepted request within this time is closed, the TLS handshake included. */
    val admitMillis: Long = 15_000,
    /** A connection on which nothing is read or written for this long is closed. */
    val idleMillis: Long = 5L * 60 * 1000,
    val requestsPerMinute: Int = 1_200,
    /** Refused requests from one address before it is locked out, and for how long (doubling). */
    val failures: Int = 20,
    val lockMillis: Long = 60_000,
    val longestLockMillis: Long = 60L * 60 * 1000,
    /** How often it is asked again whether connected devices may still connect. */
    val checkMillis: Long = 5_000,
    val bodyBytes: Long = 64L * 1024,
)

/**
 * One API route that also answers on the remote listener: `METHOD /path`, with `{id}` for digits,
 * `{name}` for a word and `{file}` for a file name. [device] names the device behind a request that
 * carries a key in its address and no credential.
 */
internal class RemoteRoute(spec: String, val device: (suspend (ApplicationCall, List<String>) -> Long?)? = null) {
    val method: String = spec.substringBefore(' ')
    val template: String = spec.substringAfter(' ')
    private val pattern: Regex = Regex(
        PLACE.split(template).map(Regex::escape).let { fixed ->
            val places = PLACE.findAll(template).map {
                when (it.groupValues[1]) {
                    "id" -> "([0-9]{1,18})"
                    "name" -> "([A-Za-z0-9_-]{1,128})"
                    else -> "([A-Za-z0-9_-]{1,64}(?:\\.[A-Za-z0-9]{1,8})?)"
                }
            }.toList()
            fixed.indices.joinToString("") { fixed[it] + places.getOrElse(it) { "" } }
        },
    )

    /** The values of the path's places, or null when this route is not [path]. */
    fun match(method: String, path: String): List<String>? =
        if (method != this.method) null else pattern.matchEntire(path)?.groupValues?.drop(1)

    private companion object {
        val PLACE = Regex("""\{(id|name|file)\}""")
    }
}

/** The addresses to try for the remote port, given the home listener's [host]. */
internal fun bindHosts(host: String): List<String> = if (host == "0.0.0.0") listOf("::", host) else listOf(host)

/**
 * What the limits count a caller as: an IPv4 address, or the first 64 bits of an IPv6 one, since
 * one caller usually has all the addresses behind them.
 */
fun countedAs(address: InetAddress): String =
    if (address is java.net.Inet6Address) address.address.take(8).joinToString("") { "%02x".format(it) } + "/64" else address.hostAddress

/** An address written as numbers (never a name, so nothing is looked up), or null. */
fun literalAddress(text: String): InetAddress? {
    val t = text.trim().removePrefix("[").removeSuffix("]")
    val numbers = IPV4.matches(t) && t.split('.').all { it.toInt() <= 255 }
    // With a colon, Java reads the text as an IPv6 address or refuses it; it never asks a name server.
    val six = ':' in t && IPV6.matches(t)
    return if (numbers || six) runCatching { InetAddress.getByName(t) }.getOrNull() else null
}

private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
private val IPV6 = Regex("""[0-9A-Fa-f:.]{2,45}""")

/**
 * The remote listener (phase 2, train D; specs/remote-listener.md): a third listener, on its own
 * port, closed until [start]. TLS with the server's own key, and nothing but the listed API routes
 * for paired devices the administrator allows to connect remotely. It is a server of its own, so
 * [stop] ends everything on it while this computer's and the home network's listeners go on.
 */
class RemoteListener internal constructor(
    private val core: Core,
    private val identity: ServerIdentity,
    host: String,
    limits: RemoteLimits,
    homePorts: () -> Set<Int>,
    private val pluginRoutes: () -> List<Route.() -> Unit>,
    clock: () -> Long = System::currentTimeMillis,
) : GuardedListener<Long>(host, limits, homePorts, clock) {
    private val acceptListeners = CopyOnWriteArrayList<(InetAddress) -> Unit>()

    private val coreRoutes = listOf(
        RemoteRoute("GET ${ApiV1.INFO}"),
        RemoteRoute("GET ${ApiV1.LIBRARIES}"),
        RemoteRoute("GET ${ApiV1.LIBRARIES}/{id}"),
        RemoteRoute("GET ${ApiV1.ITEMS}"),
        RemoteRoute("GET ${ApiV1.ITEMS}/{id}"),
        RemoteRoute("GET ${ApiV1.ITEMS}/{id}/details"),
        RemoteRoute("GET ${ApiV1.ITEMS}/{id}/image/{name}"),
        RemoteRoute("POST ${ApiV1.ITEMS}/{id}/link"),
        RemoteRoute("GET ${ApiV1.ITEMS}/{id}/stream") { call, values ->
            call.request.queryParameters["key"]?.let { (core.streamKeys.holderOf(values[0].toLong(), it) as? StreamKeys.Holder.OfDevice)?.deviceId }
        },
    )

    init {
        core.auth.onDevicesRevoked { disconnect(it) }
    }

    override suspend fun stillAllowed(holder: Long): Boolean = core.mayConnectRemotely(holder)

    /**
     * Told the caller's address of every accepted request (a device allowed to connect remotely),
     * as the limits see it: behind a trusted proxy, the one the proxy names.
     */
    fun onAccepted(listener: (InetAddress) -> Unit) {
        acceptListeners += listener
    }

    /**
     * Opens the port (0: any free one) and returns it. Fails when it is a port of another listener
     * or in use, or when nothing says which devices may connect (viewing profiles are off).
     */
    fun start(port: Int): Int {
        check(core.deviceViewers != null) { "Nothing says which devices may connect remotely" }
        val routes = pluginRoutes()
        val tls = ListenerTls(identity.keyStore, ServerIdentity.ALIAS) { identity.keyStorePassword.copyOf() }
        return open(port, tls, {}) { coreModule(core, routes, { -1 }, { -1 }, this@RemoteListener) }
    }

    /**
     * Whether [call], on the remote listener, may go on to its route; otherwise it is answered.
     * Everything not listed is refused, and every device it names must be allowed now.
     */
    internal suspend fun admit(call: ApplicationCall, openRoutes: List<RemoteRoute>): Boolean {
        val connection = connectionOf(call)
        if (connection == null) {
            call.respond(HttpStatusCode.NotFound, ApiError("common.error.notFound"))
            return false
        }
        val from = callerOf(connection.peer, call.request.headers.getAll(HttpHeaders.XForwardedFor).orEmpty())
        val caller = countedAs(from)
        suspend fun refuse(status: HttpStatusCode, code: String, counts: Boolean): Boolean {
            if (counts) failures.failed(caller)
            call.response.headers.append(HttpHeaders.Connection, "close")
            call.respond(status, ApiError(code))
            return false
        }
        if (failures.locked(caller) || tooMany(caller)) return refuse(HttpStatusCode.TooManyRequests, "auth.error.tooManyLater", counts = false)
        if (!bodyFits(call)) return refuse(HttpStatusCode.PayloadTooLarge, "api.error.badRequest", counts = true)
        // The path as sent: one written another way (encoded, doubled slashes) matches nothing.
        val method = call.request.local.method.value
        val path = call.request.local.uri.substringBefore('?')
        val token = call.sessionToken()
        val holder = token?.takeIf { it.startsWith(PairingApi.CREDENTIAL_PREFIX) }?.let { core.auth.principal(it)?.deviceId }
        val (route, values) = (coreRoutes + openRoutes).firstNotNullOfOrNull { r -> r.match(method, path)?.let { r to it } }
            // A paired device asking for something that is only at home is not guessing.
            ?: return refuse(HttpStatusCode.NotFound, "common.error.notFound", counts = holder == null)
        // A credential that is not good is refused, whatever else the request carries.
        if (token != null && holder == null) return refuse(HttpStatusCode.Unauthorized, "auth.error.signIn", counts = true)
        val devices = setOfNotNull(holder, route.device?.invoke(call, values))
        if (devices.isEmpty()) return refuse(HttpStatusCode.Unauthorized, "auth.error.signIn", counts = true)
        if (!devices.all { core.mayConnectRemotely(it) }) return refuse(HttpStatusCode.Forbidden, "remote.error.notAllowed", counts = false)
        accept(connection, devices)
        acceptListeners.forEach { runCatching { it(from) } }
        return true
    }
}
