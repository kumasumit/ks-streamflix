package com.ks.streamflix.client

import com.ks.streamflix.client.net.HttpTransport
import java.io.IOException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

private data class Pinned(val serverId: String, val connectMillis: Int, val readMillis: Int)

private val transports = ConcurrentHashMap<Pinned, HttpTransport>()

/**
 * Requests to one server only: HTTPS, and only to the key that hashes to [serverId], checked in the
 * handshake of every connection, before anything (a credential included) is sent. With several
 * servers (phase 2, train B) each has its own, so one server's credential cannot reach another,
 * whatever address it answers on. [connectMillis] and [readMillis] say when it gives up.
 */
fun pinnedTransport(serverId: String, connectMillis: Int = 10_000, readMillis: Int = 10_000): HttpTransport =
    transports.getOrPut(Pinned(serverId, connectMillis, readMillis)) { newTransport(serverId, connectMillis, readMillis) }

private fun newTransport(serverId: String, connectMillis: Int, readMillis: Int): HttpTransport {
    val trust = object : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            if (keyFingerprint(chain[0]) != serverId) throw CertificateException("Not the paired server")
        }
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("no client certificates")
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
    // One factory and verifier per server: a kept connection was checked against exactly that key.
    val factory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
    // The pin stands for the server whatever its address: it has no host name to check.
    val verifier = HostnameVerifier { _, session ->
        runCatching { keyFingerprint(session.peerCertificates.first() as X509Certificate) == serverId }.getOrDefault(false)
    }
    return UrlConnectionTransport(readMillis, connectMillis, prepare = { connection ->
        if (connection !is HttpsURLConnection) throw IOException("Only https goes to a server")
        connection.sslSocketFactory = factory
        connection.hostnameVerifier = verifier
    })
}
