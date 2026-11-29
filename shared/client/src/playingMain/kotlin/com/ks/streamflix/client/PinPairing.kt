package com.ks.streamflix.client

import com.ks.streamflix.api.PairFinish
import com.ks.streamflix.api.PairStart
import com.ks.streamflix.api.PairingLink
import com.ks.streamflix.api.QrChallenge
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.pairing.Pairing
import com.ks.streamflix.pairing.PairingException
import com.ks.streamflix.pairing.QrClient
import com.ks.streamflix.pairing.QrPairingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** The server keys an app trusts: its pinned TLS (Android's [PinnedTls], the desktop client's own). */
interface PairingKeys {
    /** Trusts the server whose key hashes to [serverId] from now on. */
    fun pin(serverId: String)

    /** Trusts the server whose key hashes to [serverId] and forgets every other one; null forgets all. */
    fun trustOnly(serverId: String?)

    /** Reads the key [host]:[port] shows and accepts exactly that key, from that address, until [endPairing]. Blocking. */
    fun beginPairing(host: String, port: Int)

    /** The key the server being paired showed, or null when it could not be reached. */
    fun seenDuringPairing(): String?

    /** Stops accepting the unpinned server's key. */
    fun endPairing()
}

/** SHA-256 of the certificate's public key, as hex: the server ID. */
fun keyFingerprint(certificate: X509Certificate): String =
    MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded).joinToString("") { "%02x".format(it) }

/** The key a server shows: only the certificate is read, nothing is sent over this connection. */
fun readServerKey(host: String, port: Int): String? = runCatching {
    var key: String? = null
    val read = object : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            key = keyFingerprint(chain[0])
        }
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("no client certificates")
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
    val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(read), SecureRandom()) }
    java.net.Socket().use { plain ->
        plain.connect(InetSocketAddress(host, port), 5_000)
        (context.socketFactory.createSocket(plain, host, port, true) as SSLSocket).use {
            it.soTimeout = 5_000
            it.startHandshake()
        }
    }
    key
}.getOrNull()

/**
 * Pairing on the phone, TV and desktop client. By PIN (specs/plan-phase1-security.md): J-PAKE with the server over TLS,
 * the key bound to the certificate this device saw, then the server pinned for good.
 */
class PinPairing(override val deviceName: String, private val keys: PairingKeys) : DevicePairing {
    override fun trust(serverId: String) = keys.pin(serverId)
    override fun trustOnly(serverId: String?) = keys.trustOnly(serverId)
    override fun transport(serverId: String) = pinnedTransport(serverId)
    override fun probe(serverId: String, connectMillis: Int, readMillis: Int) = pinnedTransport(serverId, connectMillis, readMillis)

    // By QR code or link: its own connection, which accepts only the key the link names (shared/pairing).
    override suspend fun pairLink(link: PairingLink, name: String, accept: (QrChallenge) -> Unit): LinkedServer = try {
        val result = withContext(Dispatchers.IO) { QrClient.pair(link, name, accept) }
        keys.pin(link.serverId)
        LinkedServer("https://${result.address}", PairedServer(link.serverId, result.serverName, result.credential))
    } catch (e: QrPairingException) {
        // Status 0: a refused code says nothing about the server in use now.
        throw ApiException(0, e.code)
    }

    override suspend fun begin(server: String) = withContext(Dispatchers.IO) {
        val uri = URI(server)
        keys.beginPairing(uri.host, uri.port)
    }

    override suspend fun pair(client: StreamflixClient, pin: String, name: String): PairedServer = try {
        val device = withContext(Dispatchers.Default) { Pairing.Participant(Pairing.CLIENT, pin) }
        val started = client.pairStart(PairStart(name, device.round1))
        // The key of the server that answered; a machine in the middle shows its own, and the key below then differs.
        val seen = keys.seenDuringPairing() ?: throw ApiException(0, "pair.error.wrongPin")
        val (round2, key) = withContext(Dispatchers.Default) {
            device.receive(started.round1)
            val round2 = device.round2()
            device.receive(started.round2)
            round2 to device.key(seen)
        }
        val done = client.pairFinish(PairFinish(started.pairingId, round2, Pairing.confirm(key, Pairing.CLIENT, started.pairingId)))
        if (done.serverId != seen || !Pairing.confirmMatches(key, Pairing.SERVER, started.pairingId, done.confirm)) throw ApiException(0, "pair.error.wrongPin")
        val credential = String(Pairing.open(key, done.credential))
        keys.pin(seen)
        PairedServer(seen, done.serverName, credential)
    } catch (e: PairingException) {
        throw ApiException(0, "pair.error.wrongPin")
    } finally {
        keys.endPairing()
    }
}
