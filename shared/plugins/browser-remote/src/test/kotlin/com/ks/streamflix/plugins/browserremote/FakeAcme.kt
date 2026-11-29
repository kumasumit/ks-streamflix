package com.ks.streamflix.plugins.browserremote

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.Extensions
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequest
import org.jose4j.jwk.JsonWebKey
import org.jose4j.jwk.PublicJsonWebKey
import org.jose4j.jws.JsonWebSignature
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyPair
import java.security.PublicKey
import java.security.SecureRandom
import java.security.cert.CertPathValidator
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** A certificate authority of the test's own, trusted by nothing but the test's clients. */
class TestCa(private val clock: () -> Long) {
    private val keys: KeyPair = KeyStorage.newKey()
    private val random = SecureRandom()
    private val name = X500Name("CN=StreamFlix test authority")

    val certificate: X509Certificate = sign(
        JcaX509v3CertificateBuilder(name, serial(), Date(clock() - 10 * DAY), Date(clock() + 400 * DAY), name, keys.public)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(true)),
    )

    private fun serial() = BigInteger(96, random)

    private fun sign(builder: org.bouncycastle.cert.X509v3CertificateBuilder): X509Certificate =
        JcaX509CertificateConverter().getCertificate(builder.build(JcaContentSignerBuilder("SHA256withECDSA").build(keys.private)))

    fun issue(host: String, key: PublicKey, lifetime: Long): X509Certificate {
        val kind = if (host.all { it.isDigit() || it == '.' } || ':' in host) GeneralName.iPAddress else GeneralName.dNSName
        val now = clock()
        return sign(
            JcaX509v3CertificateBuilder(name, serial(), Date(now - 60_000), Date(now + lifetime), X500Name("CN=test"), key)
                .addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(kind, host))),
        )
    }

    /**
     * What a browser that trusts this authority uses: the chain must lead here and be valid at the
     * test's time. The host name is checked by the TLS layer ([Browser.connect]).
     */
    fun trustingContext(): SSLContext {
        val trust = object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val path = CertificateFactory.getInstance("X.509").generateCertPath(chain.filter { it != certificate })
                val parameters = PKIXParameters(setOf(TrustAnchor(certificate, null))).apply {
                    isRevocationEnabled = false
                    date = Date(clock())
                }
                CertPathValidator.getInstance("PKIX").validate(path, parameters)
            }
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("no client certificates")
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf(certificate)
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
    }

    companion object {
        const val DAY = 24 * 3_600_000L
    }
}

/**
 * A small ACME server (RFC 8555) on loopback: it checks every request's signature, validates the
 * HTTP-01 answer by asking [challengePort] on this computer, and issues from [ca].
 */
class FakeAcme(private val ca: TestCa, private val challengePort: () -> Int, var lifetime: Long = 160 * 3_600_000L) : AutoCloseable {
    class Order(val host: String, val type: String, val profile: String?, val token: String) {
        var status = "pending"
        var authorization = "pending"
        var certificate: X509Certificate? = null
    }

    val orders = CopyOnWriteArrayList<Order>()
    /** Every request that arrived. */
    val requests = CopyOnWriteArrayList<String>()
    /** What a signup said about the terms, and any contact it sent. */
    val accounts = CopyOnWriteArrayList<JsonObject>()
    /** What the challenge port answered to something else than the token, while the order ran. */
    val strayStatuses = CopyOnWriteArrayList<Int>()
    /** Every check fails. */
    @Volatile var refuses = false

    private var accountKey: PublicJsonWebKey? = null
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
    private val base get() = "http://127.0.0.1:${server.address.port}"
    val directory get() = "$base/directory"
    private val http = HttpClient.newHttpClient()
    private var nonce = 0

    init {
        server.createContext("/") { exchange ->
            try {
                handle(exchange)
            } catch (e: Throwable) {
                e.printStackTrace()
                reply(exchange, 500, """{"type":"urn:ietf:params:acme:error:serverInternal"}""", "application/problem+json")
            }
        }
        server.start()
    }

    override fun close() = server.stop(0)

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        requests += "${exchange.requestMethod} $path"
        if (path == "/directory") {
            return reply(
                exchange, 200,
                """{"newNonce":"$base/nonce","newAccount":"$base/account","newOrder":"$base/order","meta":{"termsOfService":"$base/terms",""" +
                    """"profiles":{"classic":"90 days","shortlived":"160 hours"}}}""",
            )
        }
        if (path == "/nonce") return reply(exchange, 200, null)
        val body = Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
        fun part(name: String) = body.getValue(name).jsonPrimitive.content
        val jws = JsonWebSignature().apply { compactSerialization = "${part("protected")}.${part("payload")}.${part("signature")}" }
        val header = Json.parseToJsonElement(Base64.getUrlDecoder().decode(part("protected")).decodeToString()).jsonObject
        header["jwk"]?.let { accountKey = JsonWebKey.Factory.newJwk(it.toString()) as PublicJsonWebKey }
        jws.key = accountKey!!.publicKey
        check(jws.verifySignature()) { "A bad signature" }
        val payload = jws.unverifiedPayload
        val sent = if (payload.isEmpty()) null else Json.parseToJsonElement(payload).jsonObject
        val id = path.substringAfterLast('/').toIntOrNull()
        when {
            path == "/account" -> {
                accounts += sent!!
                exchange.responseHeaders.add("Location", "$base/account/1")
                reply(exchange, 201, """{"status":"valid"}""")
            }
            path == "/order" -> {
                val identifier = sent!!.getValue("identifiers").jsonArray.single().jsonObject
                orders += Order(
                    identifier.getValue("value").jsonPrimitive.content, identifier.getValue("type").jsonPrimitive.content,
                    sent["profile"]?.jsonPrimitive?.content, "token-${orders.size}-abcdefghij",
                )
                exchange.responseHeaders.add("Location", "$base/order/${orders.size - 1}")
                reply(exchange, 201, order(orders.size - 1))
            }
            path.startsWith("/order/") -> reply(exchange, 200, order(id!!))
            path.startsWith("/authz/") -> {
                val o = orders[id!!]
                reply(exchange, 200, """{"status":"${o.authorization}","identifier":{"type":"${o.type}","value":"${o.host}"},"challenges":[${challenge(id)}]}""")
            }
            path.startsWith("/challenge/") -> {
                if (sent != null) validate(orders[id!!])
                reply(exchange, 200, challenge(id!!))
            }
            path.startsWith("/finalize/") -> {
                val o = orders[id!!]
                check(o.authorization == "valid") { "Not authorised" }
                val csr = JcaPKCS10CertificationRequest(Base64.getUrlDecoder().decode(sent!!.getValue("csr").jsonPrimitive.content))
                val extensions = Extensions.getInstance(csr.getAttributes(PKCSObjectIdentifiers.pkcs_9_at_extensionRequest).single().attrValues.getObjectAt(0))
                val names = GeneralNames.fromExtensions(extensions, Extension.subjectAlternativeName).names
                check(names.size == 1) { "One name only" }
                o.certificate = ca.issue(o.host, csr.publicKey, lifetime)
                o.status = "valid"
                reply(exchange, 200, order(id))
            }
            path.startsWith("/certificate/") -> {
                val pem = listOf(orders[id!!].certificate!!, ca.certificate).joinToString("") {
                    "-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(it.encoded) + "\n-----END CERTIFICATE-----\n"
                }
                reply(exchange, 200, pem, "application/pem-certificate-chain")
            }
            else -> reply(exchange, 404, "{}")
        }
    }

    private fun validate(order: Order) {
        fun ask(path: String) = http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${challengePort()}$path")).build(), HttpResponse.BodyHandlers.ofString())
        val answer = ask("/.well-known/acme-challenge/${order.token}")
        for (path in listOf("/", "/browser", "/api/v1/info", "/.well-known/acme-challenge/another")) strayStatuses += ask(path).statusCode()
        val expected = "${order.token}.${accountKey!!.calculateBase64urlEncodedThumbprint("SHA-256")}"
        val right = !refuses && answer.statusCode() == 200 && answer.body() == expected
        order.authorization = if (right) "valid" else "invalid"
        order.status = if (right) "ready" else "invalid"
    }

    private fun challenge(id: Int): String {
        val o = orders[id]
        val status = o.authorization
        val error = if (status == "invalid") ""","error":{"type":"urn:ietf:params:acme:error:unauthorized","detail":"The check did not pass"}""" else ""
        return """{"type":"http-01","url":"$base/challenge/$id","status":"$status","token":"${o.token}"$error}"""
    }

    private fun order(id: Int): String {
        val o = orders[id]
        val certificate = if (o.certificate != null) ""","certificate":"$base/certificate/$id"""" else ""
        return """{"status":"${o.status}","identifiers":[{"type":"${o.type}","value":"${o.host}"}],"authorizations":["$base/authz/$id"],"finalize":"$base/finalize/$id"$certificate}"""
    }

    private fun reply(exchange: HttpExchange, status: Int, body: String?, type: String = "application/json") {
        exchange.responseHeaders.add("Replay-Nonce", "nonce${++nonce}abcdefghij")
        if (body == null) {
            exchange.sendResponseHeaders(status, -1)
        } else {
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", type)
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.write(bytes)
        }
        exchange.close()
    }
}
