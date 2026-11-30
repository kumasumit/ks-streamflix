package com.ks.streamflix.server

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Credentials
import com.ks.streamflix.api.Session
import com.ks.streamflix.server.plugin.ServerPlugin
import kotlinx.serialization.encodeToString
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random

/**
 * A measured value, reported by the build's `measurements` task and never failing it
 * (specs/quality-budgets.md). Without Gradle it is only printed.
 */
object Measurement {
    fun record(name: String, value: String) {
        println("measured $name: $value")
        val dir = System.getProperty("measurements.dir") ?: return
        Files.createDirectories(Path.of(dir))
        Files.writeString(Path.of(dir, "$name.txt"), value)
    }
}

/** A server on a free local port with fast password hashing, and a small HTTP client for it. */
class TestServer(val dataDir: Path = Files.createTempDirectory("sf-data"), plugins: List<ServerPlugin> = emptyList(), dev: Boolean = false, secureStore: com.ks.streamflix.secrets.SecureStore? = null,
    trainD: Boolean = com.ks.streamflix.api.Trains.D,
    remoteLimits: com.ks.streamflix.server.http.RemoteLimits = com.ks.streamflix.server.http.RemoteLimits(),
    /** The loopback address the TLS listeners bind; the remote tests also use `::1`. */
    host: String = "127.0.0.1",
    /** The time stream keys expire by. */
    streamClock: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    val server = StreamflixServer(
        ServerConfig(dataDir = dataDir, port = 0, host = host, name = "test", passwordIterations = 1_000, dev = dev, secureStore = secureStore, trainD = trainD, remoteLimits = remoteLimits, streamClock = streamClock),
        plugins,
    )
    val ports = server.start()
    /** The loopback listener (this computer: setup, administration, pages). */
    val port = ports.local
    val base = "http://127.0.0.1:$port"
    /** The home-network listener (TLS, paired devices). */
    val networkBase = "https://127.0.0.1:${ports.network}"
    val http: HttpClient get() = sharedClient
    var token: String? = null

    fun request(path: String, method: String = "GET", json: String? = null, headers: Map<String, String> = emptyMap()): HttpRequest {
        val b = HttpRequest.newBuilder(URI("$base$path"))
        token?.let { b.header("Authorization", "Bearer $it") }
        headers.forEach(b::header)
        if (json != null) b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json))
        else b.method(method, HttpRequest.BodyPublishers.noBody())
        return b.build()
    }

    fun send(path: String, method: String = "GET", json: String? = null, headers: Map<String, String> = emptyMap()): HttpResponse<String> =
        http.send(request(path, method, json, headers), HttpResponse.BodyHandlers.ofString())

    fun bytes(path: String, headers: Map<String, String> = emptyMap()): HttpResponse<ByteArray> =
        http.send(request(path, headers = headers), HttpResponse.BodyHandlers.ofByteArray())

    fun setupOwner(name: String = "owner", password: String = "secret-pass") {
        val r = send(ApiV1.SETUP, "POST", ApiV1.json.encodeToString(Credentials(name, password)))
        check(r.statusCode() == 201) { "setup: ${r.statusCode()} ${r.body()}" }
        token = ApiV1.json.decodeFromString<Session>(r.body()).token
    }

    override fun close() = server.close()

    /** An HTTPS client that trusts only the certificate whose public key hashes to [pinnedId] (as a paired device does). */
    fun pinnedClient(pinnedId: String = server.identity.id): HttpClient = HttpClient.newBuilder()
        .sslContext(pinnedContext(pinnedId))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    /** A request to the home-network listener with a device credential. */
    fun networkSend(client: HttpClient, path: String, credential: String? = null, method: String = "GET", json: String? = null): HttpResponse<String> {
        val b = HttpRequest.newBuilder(URI("$networkBase$path"))
        credential?.let { b.header("Authorization", "Bearer $it") }
        if (json != null) b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json))
        else b.method(method, HttpRequest.BodyPublishers.noBody())
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString())
    }

    companion object {
        /** One client for all tests: a JDK 17 HttpClient cannot be closed, and each holds open files. */
        private val sharedClient: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
    }
}

/** A folder of fake videos: files of random bytes with media names. */
fun mediaFolder(vararg files: Pair<String, Int>): Path {
    val root = Files.createTempDirectory("sf-media")
    files.forEach { (name, size) ->
        val file = root.resolve(name)
        Files.createDirectories(file.parent)
        Files.write(file, Random(name.hashCode()).nextBytes(size))
    }
    return root
}

/**
 * A TLS context that accepts exactly the server whose certificate's public key hashes to [pinnedId].
 * An X509ExtendedTrustManager, so the JDK adds no host-name check of its own: the pin replaces it.
 */
fun pinnedContext(pinnedId: String): javax.net.ssl.SSLContext {
    val trust = object : javax.net.ssl.X509ExtendedTrustManager() {
        private fun check(chain: Array<java.security.cert.X509Certificate>) {
            val id = java.security.MessageDigest.getInstance("SHA-256").digest(chain[0].publicKey.encoded).joinToString("") { "%02x".format(it) }
            if (id != pinnedId) throw java.security.cert.CertificateException("not the paired server")
        }
        override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) = check(chain)
        override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String, socket: java.net.Socket?) = check(chain)
        override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String, engine: javax.net.ssl.SSLEngine?) = check(chain)
        override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) = throw java.security.cert.CertificateException("no client certificates")
        override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String, socket: java.net.Socket?) = throw java.security.cert.CertificateException("no client certificates")
        override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String, engine: javax.net.ssl.SSLEngine?) = throw java.security.cert.CertificateException("no client certificates")
        override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
    }
    return javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), java.security.SecureRandom()) }
}
