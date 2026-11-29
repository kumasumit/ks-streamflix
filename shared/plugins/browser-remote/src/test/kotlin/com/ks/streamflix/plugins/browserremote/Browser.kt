package com.ks.streamflix.plugins.browserremote

import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * What a browser outside the home does: it connects to [port] (here on loopback) for [host], trusts
 * only [tls]'s authority, checks the certificate's name, keeps cookies and sends Host and Origin.
 */
class Browser(private val tls: SSLContext, private val port: () -> Int, val host: String = "films.example.org") {
    class Answer(val status: Int, val headers: List<Pair<String, String>>, val bytes: ByteArray) {
        val body get() = bytes.decodeToString()
        fun header(name: String) = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
        fun all(name: String) = headers.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }
    }

    val cookies = LinkedHashMap<String, String>()

    fun connect(): SSLSocket {
        val plain = Socket().apply { connect(InetSocketAddress("127.0.0.1", port()), 3_000) }
        val socket = tls.socketFactory.createSocket(plain, host, port(), true) as SSLSocket
        socket.soTimeout = 20_000
        socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        socket.startHandshake()
        return socket
    }

    fun certificate(): X509Certificate = connect().use { it.session.peerCertificates[0] as X509Certificate }

    fun write(socket: Socket, method: String, path: String, headers: Map<String, String?>, body: ByteArray?, close: Boolean) {
        val all = LinkedHashMap<String, String?>()
        all["Host"] = host
        if (cookies.isNotEmpty()) all["Cookie"] = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        if (method != "GET") all["Origin"] = "https://$host"
        if (body != null || method != "GET") all["Content-Length"] = (body?.size ?: 0).toString()
        if (close) all["Connection"] = "close"
        all.putAll(headers)
        val head = "$method $path HTTP/1.1\r\n" + all.entries.filter { it.value != null }.joinToString("") { "${it.key}: ${it.value}\r\n" } + "\r\n"
        socket.getOutputStream().apply { write(head.toByteArray()); body?.let(::write); flush() }
    }

    fun read(input: InputStream): Answer {
        fun line(): String {
            val text = StringBuilder()
            while (true) {
                val b = input.read()
                check(b >= 0) { "Closed" }
                if (b == '\n'.code) return text.toString().trimEnd('\r')
                text.append(b.toChar())
            }
        }
        val status = line().split(' ')[1].toInt()
        val headers = generateSequence { line().ifEmpty { null } }.map { it.substringBefore(':') to it.substringAfter(':').trim() }.toList()
        val length = headers.firstOrNull { it.first.equals("Content-Length", true) }?.second?.toInt()
        val chunked = headers.any { it.first.equals("Transfer-Encoding", true) }
        val body = when {
            length != null -> input.readNBytes(length)
            chunked -> {
                val out = java.io.ByteArrayOutputStream()
                while (true) {
                    val size = line().substringBefore(';').toInt(16)
                    if (size == 0) break
                    out.write(input.readNBytes(size))
                    line()
                }
                out.toByteArray()
            }
            else -> ByteArray(0)
        }
        return Answer(status, headers, body)
    }

    /** One request on a connection of its own; a header given as null is left out. */
    fun send(path: String, method: String = "GET", headers: Map<String, String?> = emptyMap(), body: ByteArray? = null): Answer =
        connect().use { socket ->
            write(socket, method, path, headers, body, close = true)
            read(socket.getInputStream()).also { answer ->
                answer.all("Set-Cookie").forEach { set ->
                    val name = set.substringBefore('=')
                    val value = set.substringAfter('=').substringBefore(';')
                    if (value.isEmpty() || "Max-Age=0" in set) cookies.remove(name) else cookies[name] = value
                }
            }
        }

    fun post(path: String, form: Map<String, String>, headers: Map<String, String?> = emptyMap()): Answer = send(
        path, "POST", mapOf("Content-Type" to "application/x-www-form-urlencoded") + headers,
        form.entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }.toByteArray(),
    )

    /** Opens the sign-in page and sends the form. */
    fun signIn(name: String, password: String): Answer {
        val page = send("/browser/sign-in")
        val csrf = field(page.body, "csrf") ?: return page
        return post("/browser/sign-in", mapOf("csrf" to csrf, "name" to name, "password" to password))
    }

    /** The CSRF token of the signed-in pages. */
    fun csrf(): String = field(send("/browser").body, "csrf")!!

    private fun field(html: String, name: String) = Regex("name=$name value=\"([^\"]*)\"").find(html)?.groupValues?.get(1)
}
