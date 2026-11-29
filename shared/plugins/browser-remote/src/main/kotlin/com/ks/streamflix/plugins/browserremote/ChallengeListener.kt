package com.ks.streamflix.plugins.browserremote

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.request.httpMethod
import io.ktor.server.response.respondText
import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The plain-HTTP port the certificate authority checks (the router forwards the internet's port 80
 * to it). Open only while an order runs, and it answers one thing: `GET
 * /.well-known/acme-challenge/<token>` for a token of that order. Everything else is "not found".
 */
internal class ChallengeListener : ChallengeBoard, AutoCloseable {
    private val answers = ConcurrentHashMap<String, String>()
    private var engine: EmbeddedServer<*, *>? = null

    /** The port it listens on, or null. */
    @Volatile var port: Int? = null
        private set

    override fun publish(token: String, answer: String) {
        answers[token] = answer
    }

    /** Opens [port] (0: any free one) on the first of [hosts] that can be, and returns it. */
    @Synchronized
    fun open(hosts: List<String>, port: Int): Int {
        close()
        var failure: Throwable? = null
        for (address in hosts) {
            val candidate = embeddedServer(Netty, configure = {
                connector {
                    host = address
                    this.port = port
                }
                runningLimit = 2
                maxInitialLineLength = 1024
                maxHeaderSize = 8192
                requestReadTimeoutSeconds = 10
                responseWriteTimeoutSeconds = 10
                configureBootstrap = { handler(Limit()) }
            }) {
                intercept(ApplicationCallPipeline.Setup) {
                    val path = context.request.local.uri.substringBefore('?')
                    val answer = if (context.request.httpMethod.value == "GET" && path.startsWith(PREFIX)) answers[path.removePrefix(PREFIX)] else null
                    context.response.headers.append("Connection", "close")
                    if (answer != null) context.respondText(answer, ContentType.Text.Plain) else context.respondText("", status = HttpStatusCode.NotFound)
                    finish()
                }
            }
            try {
                candidate.start(wait = false)
                val bound = runBlocking { candidate.engine.resolvedConnectors() }.first().port
                engine = candidate
                this.port = bound
                return bound
            } catch (e: Throwable) {
                failure = e
                runCatching { candidate.stop(0, 1_000) }
            }
        }
        throw failure ?: IllegalStateException("No address to listen on")
    }

    @Synchronized
    override fun close() {
        port = null
        answers.clear()
        engine?.let { runCatching { it.stop(0, 1_000) } }
        engine = null
    }

    /** At most [CONNECTIONS] at once, none for longer than [SECONDS]. */
    @ChannelHandler.Sharable
    private class Limit : ChannelInboundHandlerAdapter() {
        private val open = AtomicInteger()

        override fun channelRead(context: ChannelHandlerContext, message: Any) {
            val channel = message as? Channel ?: return Unit.also { context.fireChannelRead(message) }
            if (open.incrementAndGet() > CONNECTIONS) {
                open.decrementAndGet()
                channel.unsafe().closeForcibly()
                return
            }
            channel.closeFuture().addListener { open.decrementAndGet() }
            val deadline = context.executor().schedule({ channel.close() }, SECONDS, TimeUnit.SECONDS)
            channel.closeFuture().addListener { deadline.cancel(false) }
            context.fireChannelRead(message)
        }

        private companion object {
            const val CONNECTIONS = 32
            const val SECONDS = 20L
        }
    }

    private companion object {
        const val PREFIX = "/.well-known/acme-challenge/"
    }
}
