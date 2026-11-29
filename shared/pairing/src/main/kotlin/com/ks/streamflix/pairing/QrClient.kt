package com.ks.streamflix.pairing

import com.ks.streamflix.api.ApiError
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.PairingLink
import com.ks.streamflix.api.QrChallenge
import com.ks.streamflix.api.QrPaired
import com.ks.streamflix.api.QrPairingApi
import com.ks.streamflix.api.QrProve
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Why pairing by link failed: [code] is a key of the language files. */
class QrPairingException(val code: String) : Exception(code)

/** The server at that address holds another key than the link names. Nothing was sent to it. */
class OtherServerException : IOException("not the server in the code")

/**
 * One TLS connection to the server a pairing link names, with its own HTTP/1.1 requests: both steps
 * of pairing have to travel on the same connection, which the platform's HTTP client does not
 * promise. The handshake accepts only a certificate whose public key hashes to the server ID, so
 * nothing is sent to anyone else; system certificate authorities count for nothing here.
 */
class QrConnection private constructor(private val socket: SSLSocket, private val host: String) : Closeable {
    private val input: InputStream = socket.inputStream.buffered()

    /** `POST` [path] with [json] (or no body): the status and the answer. */
    fun post(path: String, json: String? = null): Pair<Int, String> {
        val body = json?.toByteArray() ?: ByteArray(0)
        val head = "POST $path HTTP/1.1\r\nHost: $host\r\nAccept: application/json\r\n" +
            (if (json != null) "Content-Type: application/json\r\n" else "") +
            "Content-Length: ${body.size}\r\n\r\n"
        socket.outputStream.apply {
            write(head.toByteArray() + body)
            flush()
        }
        val status = line().split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("not an HTTP answer")
        var length: Int? = null
        var headers = 0
        while (true) {
            val line = line()
            if (line.isEmpty()) break
            if (++headers > 64) throw IOException("too many headers")
            if (line.substringBefore(':').equals("content-length", ignoreCase = true)) length = line.substringAfter(':').trim().toIntOrNull()
        }
        val size = length?.takeIf { it in 0..MAX_BODY } ?: throw IOException("no usable length")
        val answer = ByteArray(size)
        var read = 0
        while (read < size) {
            val n = input.read(answer, read, size - read)
            if (n < 0) throw IOException("the answer ended early")
            read += n
        }
        return status to answer.decodeToString()
    }

    private fun line(): String {
        val line = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("the connection closed")
            if (b == '\n'.code) return line.toString(Charsets.ISO_8859_1.name()).removeSuffix("\r")
            if (line.size() >= MAX_LINE) throw IOException("header too long")
            line.write(b)
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        private const val MAX_BODY = 64 * 1024
        private const val MAX_LINE = 8 * 1024

        /**
         * Connects to [address] (`IPv4:port`) and finishes the handshake.
         * @throws OtherServerException when the key there is not [serverId]'s.
         */
        fun open(address: String, serverId: String, connectMillis: Int = 3_000, readMillis: Int = 10_000): QrConnection {
            if (!PairingLink.isLocalAddress(address)) throw IOException("not a local address")
            val host = address.substringBefore(':')
            val port = address.substringAfter(':').toInt()
            var other = false
            val trust = object : X509TrustManager {
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    val key = MessageDigest.getInstance("SHA-256").digest(chain[0].publicKey.encoded).hex()
                    if (key != serverId) {
                        other = true
                        throw CertificateException("not the server in the code")
                    }
                }
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("no client certificates")
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
            val plain = Socket()
            try {
                plain.connect(InetSocketAddress(host, port), connectMillis)
                plain.soTimeout = readMillis
                val tls = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
                tls.startHandshake()
                return QrConnection(tls, address)
            } catch (e: IOException) {
                runCatching { plain.close() }
                if (other) throw OtherServerException()
                throw e
            }
        }
    }
}

/** The device's side of pairing by QR code or pasted link. */
object QrClient {
    class Result(val address: String, val serverName: String, val credential: String)

    /**
     * Pairs with the server [link] names, listed there as [deviceName]. The link's addresses are
     * tried in turn until one shows the right key; the secret is proved to that one only. [accept]
     * sees the server before the proof is sent and refuses it by throwing. Blocking.
     * @throws QrPairingException with a language-file key.
     */
    fun pair(link: PairingLink, deviceName: String, accept: (QrChallenge) -> Unit = {}): Result {
        var other = false
        for (address in link.addresses) {
            val connection = try {
                QrConnection.open(address, link.serverId)
            } catch (e: OtherServerException) {
                other = true
                continue
            } catch (e: IOException) {
                continue
            }
            return connection.use {
                try {
                    exchange(it, address, link, deviceName, accept)
                } catch (e: IOException) {
                    throw QrPairingException("client.qr.failed")
                } catch (e: SerializationException) {
                    throw QrPairingException("client.qr.failed")
                } catch (e: PairingException) {
                    throw QrPairingException("client.qr.failed")
                }
            }
        }
        throw QrPairingException(if (other) "client.qr.otherServer" else "client.qr.unreachable")
    }

    private fun exchange(connection: QrConnection, address: String, link: PairingLink, deviceName: String, accept: (QrChallenge) -> Unit): Result {
        val challenge = ApiV1.json.decodeFromString<QrChallenge>(connection.post(QrPairingApi.CHALLENGE).orRefused())
        accept(challenge)
        val proof = QrPairing.deviceProof(link.secret, link.serverId, challenge.nonce, deviceName)
        val paired = ApiV1.json.decodeFromString<QrPaired>(connection.post(QrPairingApi.PROVE, ApiV1.json.encodeToString(QrProve(deviceName, proof))).orRefused())
        val expected = QrPairing.serverProof(link.secret, link.serverId, challenge.nonce, deviceName, paired.deviceId, paired.credential)
        if (!QrPairing.matches(expected, paired.proof)) throw QrPairingException("client.qr.failed")
        return Result(address, paired.serverName, paired.credential)
    }

    /** The answer, or the server's error code. A server without QR pairing answers 404 without one of ours. */
    private fun Pair<Int, String>.orRefused(): String {
        if (first in 200..299) return second
        val code = runCatching { ApiV1.json.decodeFromString<ApiError>(second).code }.getOrNull()
        throw QrPairingException(code?.takeIf { it.startsWith("qr.error.") } ?: if (first == 404) "client.qr.unsupported" else "client.qr.failed")
    }
}
