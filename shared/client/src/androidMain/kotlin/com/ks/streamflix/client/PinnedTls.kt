package com.ks.streamflix.client

import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * TLS for this app's process (specs/plan-phase1-security.md, phase 1): a paired server is trusted
 * by its pinned key (the server ID, SHA-256 of its public key), whatever address it has; anything
 * else (GitHub's update check) goes through the system's normal certificate checks.
 *
 * It is installed as Java's default, so every HttpsURLConnection uses it: the app's API calls and
 * Media3's HTTP source inside KS JaiPlayer's playback module, which offers no hook of its own yet
 * (phase 2 moves this into the module's pinned transport).
 *
 * While pairing, the one server being paired is accepted on its own key once; the key it showed is
 * remembered for the J-PAKE binding, which fails if a machine in the middle showed its own.
 */
object PinnedTls {
    private val pins: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** The server being paired: its port and its addresses (the name typed and the IP addresses it resolves to). */
    private class Target(val port: Int, val hosts: Set<String>)
    @Volatile private var pairing: Target? = null
    /** The key the server being paired showed. */
    @Volatile private var seenKey: String? = null
    @Volatile private var installed = false

    private val system: X509TrustManager by lazy {
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    fun fingerprint(certificate: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded).joinToString("") { "%02x".format(it) }

    /** Trusts the server whose key hashes to [serverId] from now on. */
    fun pin(serverId: String) {
        if (serverId.matches(Regex("[0-9a-f]{64}"))) pins += serverId
        install()
    }

    /**
     * Reads the key [host]:[port] shows, with a handshake of its own (a reused connection would show
     * none), and accepts exactly that key until [endPairing]. The key is not trusted yet: pairing
     * binds the PIN exchange to it, which only succeeds when it is the real server's. Blocking.
     */
    fun beginPairing(host: String, port: Int) {
        install()
        val bare = host.removePrefix("[").removeSuffix("]")
        val addresses = runCatching { java.net.InetAddress.getAllByName(bare).map { it.hostAddress } }.getOrDefault(emptyList())
        seenKey = certificateKey(bare, port)
        pairing = Target(port, (addresses + bare).toSet())
    }

    /** The key the server being paired showed, or null when it could not be reached. */
    fun seenDuringPairing(): String? = seenKey

    /** Stops accepting the unpinned server's key. */
    fun endPairing() {
        pairing = null
    }

    /** The key a server shows: only the certificate is read, nothing is sent over this connection. */
    private fun certificateKey(host: String, port: Int): String? = runCatching {
        var key: String? = null
        val read = object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                key = fingerprint(chain[0])
            }
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("no client certificates")
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(read), SecureRandom()) }
        java.net.Socket().use { plain ->
            plain.connect(java.net.InetSocketAddress(host, port), 5_000)
            (context.socketFactory.createSocket(plain, host, port, true) as javax.net.ssl.SSLSocket).use {
                it.soTimeout = 5_000
                it.startHandshake()
            }
        }
        key
    }.getOrNull()

    private fun isPairingTarget(host: String?, port: Int): Boolean {
        val t = pairing ?: return false
        if (port != t.port) return false
        // When the TLS stack does not say which host, the port alone decides (one pairing at a time, for seconds).
        return host == null || host.removePrefix("[").removeSuffix("]") in t.hosts
    }

    @Synchronized
    fun install() {
        if (installed) return
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(Trust), SecureRandom()) }
        HttpsURLConnection.setDefaultSSLSocketFactory(context.socketFactory)
        val defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        // A pinned key stands for the server whatever its address: it has no host name to check.
        HttpsURLConnection.setDefaultHostnameVerifier(HostnameVerifier { host, session ->
            val accepted = runCatching { (session.peerCertificates[0] as X509Certificate).let(::fingerprint) }.getOrNull()
            if (accepted != null && (accepted in pins || pairingKey(host, session) == accepted)) true else defaultVerifier.verify(host, session)
        })
        installed = true
    }

    private fun pairingKey(host: String, session: SSLSession): String? = if (isPairingTarget(host, session.peerPort)) seenKey else null

    private object Trust : X509ExtendedTrustManager() {
        private fun server(chain: Array<X509Certificate>, authType: String, host: String?, port: Int) {
            val key = fingerprint(chain[0])
            if (key in pins) return
            // The server being paired: exactly the key read from it (pairing proves it is the real one).
            if (isPairingTarget(host, port) && key == seenKey) return
            system.checkServerTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = server(chain, authType, null, -1)
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) {
            val session = (socket as? javax.net.ssl.SSLSocket)?.handshakeSession
            val port = session?.peerPort?.takeIf { it > 0 } ?: socket?.port ?: -1
            val hosts = listOfNotNull(socket?.inetAddress?.hostAddress, session?.peerHost)
            server(chain, authType, hosts.firstOrNull { isPairingTarget(it, port) } ?: hosts.firstOrNull(), port)
        }
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
            server(chain, authType, engine?.peerHost, engine?.peerPort ?: -1)
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("no client certificates")
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) = throw CertificateException("no client certificates")
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) = throw CertificateException("no client certificates")
        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }
}
