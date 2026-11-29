package com.ks.streamflix.server.http

import io.ktor.server.application.ApplicationCall
import io.ktor.server.netty.NettyApplicationCall
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.RoutingPipelineCall
import io.netty.channel.Channel
import io.netty.handler.ssl.SslHandler
import io.netty.util.AttributeKey

/**
 * One value kept on the TLS connection a request came on: only a later request on that same
 * connection reads it, and it goes when the connection closes.
 */
class ConnectionValue<T : Any>(name: String) {
    private val key: AttributeKey<T> = AttributeKey.valueOf("streamflix.$name")

    /** Keeps [value] on [call]'s connection (replacing one there); false when the request did not come over TLS. */
    fun put(call: ApplicationCall, value: T): Boolean {
        val channel = call.tlsChannel() ?: return false
        channel.attr(key).set(value)
        return true
    }

    /** The value kept on [call]'s connection, removed: it is read once. */
    fun take(call: ApplicationCall): T? = call.tlsChannel()?.attr(key)?.getAndSet(null)
}

private fun ApplicationCall.tlsChannel(): Channel? = nettyChannel()?.takeIf { it.pipeline().get(SslHandler::class.java) != null }

/** The connection [this] request came on. */
internal fun ApplicationCall.nettyChannel(): Channel? {
    var call: Any = this
    while (true) {
        call = when (call) {
            is RoutingCall -> call.pipelineCall
            is RoutingPipelineCall -> call.engineCall
            else -> break
        }
    }
    return (call as? NettyApplicationCall)?.context?.channel()
}
