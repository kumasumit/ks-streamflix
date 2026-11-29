package com.ks.streamflix.server.http

import com.ks.streamflix.api.ApiError
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.server.domain.AttemptLimit
import com.ks.streamflix.server.domain.ServerIdentity
import com.ks.streamflix.server.domain.StreamKeys
import com.ks.streamflix.server.plugin.Core
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.handler.timeout.IdleStateEvent
import io.netty.handler.timeout.IdleStateHandler
import io.netty.util.AttributeKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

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
internal fun countedAs(address: InetAddress): String =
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
    private val host: String,
    private val limits: RemoteLimits,
    private val homePorts: () -> Set<Int>,
    private val pluginRoutes: () -> List<Route.() -> Unit>,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Connection(val channel: Channel, val peer: InetAddress) {
        @Volatile var admitted = false
        val devices: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    }

    private class Window(var start: Long, var count: Int = 0)

    private class Running(val engine: EmbeddedServer<*, *>, val port: Int, val scope: CoroutineScope, val ipv6: Boolean)

    @Volatile private var running: Running? = null
    /** Set while [stop] runs, and until the next [start]: no connection is taken. */
    @Volatile private var closed = true
    private val connections = ConcurrentHashMap<Channel, Connection>()
    /** The devices accepted since the listener started. */
    private val seen: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val failures = AttemptLimit(clock, limits.failures, limits.lockMillis, limits.longestLockMillis)
    private val requests = LinkedHashMap<String, Window>()
    private val endListeners = CopyOnWriteArrayList<(Set<Long>?) -> Unit>()
    private val acceptListeners = CopyOnWriteArrayList<(InetAddress) -> Unit>()

    /** Reverse proxies whose `X-Forwarded-For` names the caller. Empty (the default): the header is ignored. */
    @Volatile var trustedProxies: Set<InetAddress> = emptySet()

    /** The port it listens on, or null. */
    val port: Int? get() = running?.port

    /** True while the port is open to IPv6 too. */
    val listensIpv6: Boolean get() = running?.ipv6 == true

    /** Open connections, for tests and the dashboard. */
    val openConnections: Int get() = connections.size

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

    /**
     * Called when remote connections end: with the devices that lost them, or null for all. What
     * was made for them (a conversion) can go.
     */
    fun onEnded(listener: (Set<Long>?) -> Unit) {
        endListeners += listener
    }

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
    @Synchronized
    fun start(port: Int): Int {
        check(core.deviceViewers != null) { "Nothing says which devices may connect remotely" }
        require(port == 0 || port !in homePorts()) { "The port of another listener" }
        stop()
        val routes = pluginRoutes()
        // Every IPv4 address also means every IPv6 one; where IPv6 cannot be opened, IPv4 alone.
        var failure: Throwable? = null
        val (engine, bound, ipv6) = bindHosts(host).firstNotNullOfOrNull { address ->
            runCatching { open(address, port, routes) }.onFailure { failure = it }.getOrNull()
        } ?: throw failure!!
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            while (isActive) {
                delay(limits.checkMillis)
                // A check that fails closes the connection: when in doubt, not allowed.
                val gone = seen.filter { runCatching { core.mayConnectRemotely(it) }.getOrDefault(false).not() }.toSet()
                if (gone.isNotEmpty()) disconnect(gone)
            }
        }
        running = Running(engine, bound, scope, ipv6)
        return bound
    }

    private data class Opened(val engine: EmbeddedServer<*, *>, val port: Int, val ipv6: Boolean)

    private fun open(address: String, port: Int, routes: List<Route.() -> Unit>): Opened {
        val engine = embeddedServer(Netty, configure = {
            sslConnector(identity.keyStore, ServerIdentity.ALIAS, { identity.keyStorePassword.copyOf() }, { identity.keyStorePassword.copyOf() }) {
                host = address
                this.port = port
            }
            enableHttp2 = false
            runningLimit = 4
            maxInitialLineLength = 4096
            maxHeaderSize = 8192
            responseWriteTimeoutSeconds = 30
            configureBootstrap = { handler(Acceptor()) }
        }) { coreModule(core, routes, { -1 }, { -1 }, this@RemoteListener) }
        closed = false
        val bound = try {
            engine.start(wait = false)
            runBlocking { engine.engine.resolvedConnectors() }.first().port
        } catch (e: Throwable) {
            closed = true
            runCatching { engine.stop(0, 1_000) }
            throw e
        }
        return Opened(engine, bound, ':' in address)
    }

    /** Closes the port and every connection on it at once. */
    @Synchronized
    fun stop() {
        closed = true
        val was = running ?: return
        running = null
        was.scope.cancel()
        connections.keys.toList().map { it.close() }.forEach { it.awaitUninterruptibly(1, TimeUnit.SECONDS) }
        was.engine.stop(gracePeriodMillis = 0, timeoutMillis = 2_000)
        connections.keys.toList().forEach { it.close() }
        seen.clear()
        ended(null)
    }

    /** Closes the remote connections of [devices]; the home network's are left alone. */
    fun disconnect(devices: Set<Long>) {
        val theirs = connections.values.filter { c -> c.devices.any { it in devices } }
        theirs.forEach { it.channel.close() }
        val had = seen.removeAll(devices)
        if (had || theirs.isNotEmpty()) ended(devices)
    }

    private fun ended(devices: Set<Long>?) = endListeners.forEach { runCatching { it(devices) } }

    // ---- Connections ---------------------------------------------------------------------------

    private fun admits(peer: InetAddress): Boolean {
        if (closed) return false
        val open = connections.values.toList()
        if (open.size >= limits.connections || open.count { !it.admitted } >= limits.unadmitted) return false
        // A trusted proxy carries many callers on its connections; they are limited by their requests.
        if (peer in trustedProxies) return true
        return !failures.locked(countedAs(peer)) && open.count { countedAs(it.peer) == countedAs(peer) } < limits.perAddress
    }

    /** Sees each connection as it is accepted, before TLS: a refused one is closed there and then. */
    @ChannelHandler.Sharable
    private inner class Acceptor : ChannelInboundHandlerAdapter() {
        override fun channelRead(context: ChannelHandlerContext, message: Any) {
            val channel = message as? Channel ?: return Unit.also { context.fireChannelRead(message) }
            val peer = (channel.remoteAddress() as? InetSocketAddress)?.address
            // One acceptor thread: the counts are not passed meanwhile.
            if (peer == null || !admits(peer)) {
                channel.unsafe().closeForcibly()
                return
            }
            val connection = Connection(channel, peer)
            connections[channel] = connection
            val idle = limits.idleMillis
            channel.pipeline().addLast(IdleStateHandler(0, 0, idle, TimeUnit.MILLISECONDS), Guard(connection))
            context.fireChannelRead(message)
        }
    }

    private inner class Guard(private val connection: Connection) : ChannelInboundHandlerAdapter() {
        override fun handlerAdded(context: ChannelHandlerContext) {
            val deadline = context.executor().schedule({ if (!connection.admitted) context.channel().close() }, limits.admitMillis, TimeUnit.MILLISECONDS)
            context.channel().closeFuture().addListener {
                deadline.cancel(false)
                connections.remove(connection.channel)
            }
            // Accepted just as the listener was closed.
            if (closed) context.channel().close()
        }

        override fun userEventTriggered(context: ChannelHandlerContext, event: Any) {
            if (event is IdleStateEvent) context.channel().close() else context.fireUserEventTriggered(event)
        }
    }

    // ---- Requests ------------------------------------------------------------------------------

    /**
     * Who is calling, for the limits only: the connection's address or, when that is a trusted
     * proxy, the last address in `X-Forwarded-For` that is not one. It never allows anything.
     */
    internal fun callerOf(peer: InetAddress, forwarded: List<String>): InetAddress {
        val trusted = trustedProxies
        if (peer !in trusted) return peer
        var caller = peer
        for (entry in forwarded.flatMap { it.split(',') }.asReversed()) {
            caller = literalAddress(entry) ?: return caller
            if (caller !in trusted) return caller
        }
        return caller
    }

    private fun tooMany(caller: String): Boolean = synchronized(requests) {
        val now = clock()
        val window = requests[caller]?.takeIf { now - it.start < 60_000 } ?: Window(now).also {
            requests.remove(caller)
            requests[caller] = it
            while (requests.size > 4_096) requests.remove(requests.keys.first())
        }
        ++window.count > limits.requestsPerMinute
    }

    /**
     * Whether [call], on the remote listener, may go on to its route; otherwise it is answered.
     * Everything not listed is refused, and every device it names must be allowed now.
     */
    internal suspend fun admit(call: ApplicationCall, openRoutes: List<RemoteRoute>): Boolean {
        val channel = call.nettyChannel()
        val connection = channel?.let { connections[it] }
        if (connection == null || closed) {
            channel?.close()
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
        val length = call.request.headers[HttpHeaders.ContentLength]
        if (call.request.headers[HttpHeaders.TransferEncoding] != null || length != null && (length.toLongOrNull() ?: -1) !in 0..limits.bodyBytes) {
            return refuse(HttpStatusCode.PayloadTooLarge, "api.error.badRequest", counts = true)
        }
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
        connection.devices += devices
        connection.admitted = true
        seen += devices
        acceptListeners.forEach { runCatching { it(from) } }
        return true
    }
}
