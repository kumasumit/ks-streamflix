package com.ks.streamflix.server.http

import io.ktor.http.HttpHeaders
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import com.ks.streamflix.server.domain.AttemptLimit
import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelPipeline
import io.netty.handler.timeout.IdleStateEvent
import io.netty.handler.timeout.IdleStateHandler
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
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** The key store a listener starts its TLS with. */
internal class ListenerTls(val keyStore: KeyStore, val alias: String, val password: () -> CharArray)

/**
 * What a listener that the internet may reach does with its connections (specs/remote-listener.md):
 * a server of its own, so [stop] ends everything on it; limits on connections, requests and refused
 * requests; and a check, again and again, that whoever holds a connection may still. A holder [H] is
 * what a connection was admitted for.
 */
abstract class GuardedListener<H : Any> internal constructor(
    private val host: String,
    internal val limits: RemoteLimits,
    private val homePorts: () -> Set<Int>,
    private val clock: () -> Long,
) {
    internal class Connection<H>(val channel: Channel, val peer: InetAddress) {
        @Volatile var admitted = false
        val holders: MutableSet<H> = ConcurrentHashMap.newKeySet()
    }

    private class Window(var start: Long, var count: Int = 0)

    private class Running(val engine: EmbeddedServer<*, *>, val port: Int, val scope: CoroutineScope, val ipv6: Boolean)

    @Volatile private var running: Running? = null
    /** Set while [stop] runs, and until the next start: no connection is taken. */
    @Volatile internal var closed = true
        private set
    private val connections = ConcurrentHashMap<Channel, Connection<H>>()
    /** The holders accepted since the listener started. */
    private val seen: MutableSet<H> = ConcurrentHashMap.newKeySet()
    internal val failures = AttemptLimit(clock, limits.failures, limits.lockMillis, limits.longestLockMillis)
    private val requests = LinkedHashMap<String, Window>()
    private val endListeners = CopyOnWriteArrayList<(Set<H>?) -> Unit>()

    /** Reverse proxies whose `X-Forwarded-For` names the caller. Empty (the default): the header is ignored. */
    @Volatile var trustedProxies: Set<InetAddress> = emptySet()

    /** The port it listens on, or null. */
    val port: Int? get() = running?.port

    /** True while the port is open to IPv6 too. */
    val listensIpv6: Boolean get() = running?.ipv6 == true

    /** Open connections, for tests and the dashboard. */
    val openConnections: Int get() = connections.size

    /** Whether [holder] may still be connected; a check that fails counts as no. */
    internal abstract suspend fun stillAllowed(holder: H): Boolean

    /**
     * Called when connections end: with the holders that lost them, or null for all. What was made
     * for them (a conversion) can go.
     */
    fun onEnded(listener: (Set<H>?) -> Unit) {
        endListeners += listener
    }

    /** Opens the port (0: any free one) with [tls] and [module] and returns it. */
    @Synchronized
    internal fun open(port: Int, tls: ListenerTls, pipeline: ChannelPipeline.() -> Unit, module: Application.() -> Unit): Int {
        require(port == 0 || port !in homePorts()) { "The port of another listener" }
        stop()
        // Every IPv4 address also means every IPv6 one; where IPv6 cannot be opened, IPv4 alone.
        var failure: Throwable? = null
        val (engine, bound, ipv6) = bindHosts(host).firstNotNullOfOrNull { address ->
            runCatching { openOn(address, port, tls, pipeline, module) }.onFailure { failure = it }.getOrNull()
        } ?: throw failure!!
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            while (isActive) {
                delay(limits.checkMillis)
                // A check that fails closes the connection: when in doubt, not allowed.
                val gone = seen.filter { runCatching { stillAllowed(it) }.getOrDefault(false).not() }.toSet()
                if (gone.isNotEmpty()) disconnect(gone)
            }
        }
        running = Running(engine, bound, scope, ipv6)
        return bound
    }

    private data class Opened(val engine: EmbeddedServer<*, *>, val port: Int, val ipv6: Boolean)

    private fun openOn(address: String, port: Int, tls: ListenerTls, pipeline: ChannelPipeline.() -> Unit, module: Application.() -> Unit): Opened {
        val engine = embeddedServer(Netty, configure = {
            sslConnector(tls.keyStore, tls.alias, { tls.password() }, { tls.password() }) {
                host = address
                this.port = port
            }
            enableHttp2 = false
            runningLimit = 4
            maxInitialLineLength = 4096
            maxHeaderSize = 8192
            responseWriteTimeoutSeconds = 30
            channelPipelineConfig = pipeline
            configureBootstrap = { handler(Acceptor()) }
        }) { module() }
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
        java.util.ArrayList(connections.keys).map { it.close() }.forEach { it.awaitUninterruptibly(1, TimeUnit.SECONDS) }
        was.engine.stop(gracePeriodMillis = 0, timeoutMillis = 2_000)
        java.util.ArrayList(connections.keys).forEach { it.close() }
        seen.clear()
        ended(null)
    }

    /** Closes the connections of [holders]; other listeners' are left alone. */
    fun disconnect(holders: Set<H>) {
        val theirs = connections.values.filter { c -> c.holders.any { it in holders } }
        theirs.forEach { it.channel.close() }
        val had = seen.removeAll(holders)
        if (had || theirs.isNotEmpty()) ended(holders)
    }

    private fun ended(holders: Set<H>?) = endListeners.forEach { runCatching { it(holders) } }

    // ---- Connections ---------------------------------------------------------------------------

    private fun admits(peer: InetAddress): Boolean {
        if (closed) return false
        val open = java.util.ArrayList(connections.values)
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
            val connection = Connection<H>(channel, peer)
            connections[channel] = connection
            val idle = limits.idleMillis
            channel.pipeline().addLast(IdleStateHandler(0, 0, idle, TimeUnit.MILLISECONDS), Guard(connection))
            context.fireChannelRead(message)
        }
    }

    private inner class Guard(private val connection: Connection<H>) : ChannelInboundHandlerAdapter() {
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

    /** The connection [call] came on, while the listener is open; otherwise the connection is closed. */
    internal fun connectionOf(call: ApplicationCall): Connection<H>? {
        val channel = call.nettyChannel()
        val connection = channel?.let { connections[it] }
        if (connection == null || closed) {
            channel?.close()
            return null
        }
        return connection
    }

    /** Whether [length] and the way the body is sent fit the limit. */
    internal fun bodyFits(call: ApplicationCall): Boolean {
        val length = call.request.headers[HttpHeaders.ContentLength]
        return call.request.headers[HttpHeaders.TransferEncoding] == null &&
            (length == null || (length.toLongOrNull() ?: -1) in 0..limits.bodyBytes)
    }

    /** [connection] is [holder]'s from now on: it may stay, and is closed when [holder] no longer may. */
    internal fun accept(connection: Connection<H>, holder: Set<H>) {
        connection.holders += holder
        connection.admitted = true
        seen += holder
    }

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

    internal fun tooMany(caller: String): Boolean = synchronized(requests) {
        val now = clock()
        val window = requests[caller]?.takeIf { now - it.start < 60_000 } ?: Window(now).also {
            requests.remove(caller)
            requests[caller] = it
            while (requests.size > 4_096) requests.remove(requests.keys.first())
        }
        ++window.count > limits.requestsPerMinute
    }
}
