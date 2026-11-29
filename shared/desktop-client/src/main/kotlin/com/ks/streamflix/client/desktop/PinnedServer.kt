package com.ks.streamflix.client.desktop

import com.ks.streamflix.client.PairingKeys
import com.ks.streamflix.client.UrlConnectionTransport
import com.ks.streamflix.client.keyFingerprint
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.readServerKey
import java.io.IOException
import java.net.HttpURLConnection
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * The client's API connections (specs/desktop-client.md): HTTPS only, and only to a server holding a
 * paired key, checked in the TLS handshake before a request is sent, on every connection. The
 * certificate authorities of the system count for nothing here. While pairing, the key read from the
 * server being paired is accepted at its address only; the J-PAKE exchange then proves it.
 * (The player has the same rule of its own: the playback engine's pinned transport. Update checks go
 * to GitHub with the system's normal certificate checks.)
 */
class PinnedServer : PairingKeys {
    private data class Target(val host: String, val port: Int, val key: String)

    @Volatile private var paired: Set<String> = emptySet()
    @Volatile private var pairing: Target? = null
    /** One socket factory per set of keys: a kept connection was checked against exactly those. */
    private val factories = HashMap<Set<String>, SSLSocketFactory>()

    val transport: HttpTransport = UrlConnectionTransport(prepare = ::prepare)

    @Synchronized
    override fun pin(serverId: String) {
        if (serverId.matches(Regex("[0-9a-f]{64}"))) paired = paired + serverId
    }

    @Synchronized
    override fun trustOnly(serverId: String?) {
        pairing = null
        paired = emptySet()
        serverId?.let(::pin)
    }

    override fun beginPairing(host: String, port: Int) {
        val bare = host.removePrefix("[").removeSuffix("]")
        pairing = readServerKey(bare, port)?.let { Target(bare, port, it) }
    }

    override fun seenDuringPairing(): String? = pairing?.key

    override fun endPairing() {
        pairing = null
    }

    private fun prepare(connection: HttpURLConnection) {
        if (connection !is HttpsURLConnection) throw IOException("Only https goes to a server")
        val url = connection.url
        val extra = pairing?.takeIf { it.host == url.host.removePrefix("[").removeSuffix("]") && it.port == url.port }?.key
        val accepted = paired + listOfNotNull(extra)
        if (accepted.isEmpty()) throw IOException("No paired server")
        connection.sslSocketFactory = factory(accepted)
        // The pin stands for the server whatever its address: it has no host name to check.
        connection.hostnameVerifier = HostnameVerifier { _, session ->
            runCatching { keyFingerprint(session.peerCertificates.first() as X509Certificate) in accepted }.getOrDefault(false)
        }
    }

    @Synchronized
    private fun factory(accepted: Set<String>): SSLSocketFactory = factories.getOrPut(accepted) {
        val trust = object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (keyFingerprint(chain[0]) !in accepted) throw CertificateException("Not the paired server")
            }
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("no client certificates")
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
    }
}
