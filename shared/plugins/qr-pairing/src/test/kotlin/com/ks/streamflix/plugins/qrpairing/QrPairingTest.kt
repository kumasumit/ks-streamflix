package com.ks.streamflix.plugins.qrpairing

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.api.PairingLink
import com.ks.streamflix.api.QrChallenge
import com.ks.streamflix.api.QrPaired
import com.ks.streamflix.api.QrPairingApi
import com.ks.streamflix.api.QrProve
import com.ks.streamflix.pairing.QrClient
import com.ks.streamflix.pairing.QrConnection
import com.ks.streamflix.pairing.QrPairing
import com.ks.streamflix.pairing.QrPairingException
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.domain.ServerIdentity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pairing by QR code against the real server's TLS listener, with the apps' own client (specs/qr-pairing.md). */
class QrPairingTest {
    private val json = ApiV1.json
    private var now = System.currentTimeMillis()

    private class Setup(val server: TestServer, val service: QrPairingService) {
        val serverId = server.server.identity.id
        val address = "127.0.0.1:${server.ports.network}"
        fun open(userId: Long = 1): PairingLink = service.link(runBlocking { service.open(userId) }, serverId, listOf(address))
        fun devices() = runBlocking { server.server.auth.devices() }
        fun connect() = QrConnection.open(address, serverId)
    }

    private fun withServer(block: (Setup) -> Unit) {
        val plugin = QrPairingPlugin(true, clock = { now }, addresses = { listOf("127.0.0.1") })
        TestServer(plugins = listOf(plugin)).use { t ->
            t.setupOwner()
            block(Setup(t, plugin.service!!))
        }
    }

    private fun refused(link: PairingLink): String = assertFailsWith<QrPairingException> { QrClient.pair(link, "Test phone") }.code

    private fun PairingLink.with(secret: String = this.secret, serverId: String = this.serverId, addresses: List<String> = this.addresses) =
        PairingLink(serverId, secret, expires, addresses)

    private val wrongSecret = "0".repeat(32)

    private fun QrConnection.challenge(): QrChallenge {
        val (status, body) = post(QrPairingApi.CHALLENGE)
        assertEquals(200, status, body)
        return json.decodeFromString(body)
    }

    private fun proof(link: PairingLink, challenge: QrChallenge, name: String = "Test phone") =
        json.encodeToString(QrProve(name, QrPairing.deviceProof(link.secret, link.serverId, challenge.nonce, name)))

    @Test fun aRightCodePairsOnceAndTheCredentialWorks() = withServer { s ->
        val link = s.open()
        assertEquals(32, link.secret.length)
        assertNotEquals(link.secret, s.open().secret)
        val current = s.open()
        val paired = QrClient.pair(current, "Test phone")
        assertEquals(s.address, paired.address)
        assertTrue(paired.credential.startsWith(PairingApi.CREDENTIAL_PREFIX))
        assertEquals(200, s.server.networkSend(s.server.pinnedClient(), ApiV1.LIBRARIES, paired.credential).statusCode())
        assertEquals(listOf("Test phone"), s.devices().map { it.name })
        assertEquals("Test phone", s.service.paired)
        // Spent: the same code pairs nothing more.
        assertNull(s.service.current())
        assertEquals("qr.error.none", refused(current))
        assertEquals(1, s.devices().size)
    }

    @Test fun anExpiredCodeNeverPairs() = withServer { s ->
        val link = s.open()
        now += QrPairingService.WINDOW_MILLIS
        assertEquals("qr.error.none", refused(link))
        // Also when it expires between the challenge and the proof.
        val again = s.open()
        now += QrPairingService.WINDOW_MILLIS - 1_000
        s.connect().use { c ->
            val challenge = c.challenge()
            now += 1_000
            assertEquals(404, c.post(QrPairingApi.PROVE, proof(again, challenge)).first)
        }
        assertTrue(s.devices().isEmpty())
    }

    @Test fun anOldChallengeIsRefused() = withServer { s ->
        val link = s.open()
        s.connect().use { c ->
            val challenge = c.challenge()
            now += QrPairingService.CHALLENGE_MILLIS
            val (status, body) = c.post(QrPairingApi.PROVE, proof(link, challenge))
            assertEquals(409, status)
            assertTrue("qr.error.session" in body)
        }
        assertTrue(s.devices().isEmpty())
    }

    @Test fun wrongSecretsFailThreeEndTheCodeAndTenAnHourEndPairing() = withServer { s ->
        var link = s.open()
        repeat(3) { assertEquals("qr.error.wrong", refused(link.with(secret = wrongSecret))) }
        assertEquals("qr.error.none", refused(link), "three wrong proofs close the window")
        // A new code ends the one before: the old secret no longer pairs.
        val old = s.open()
        link = s.open()
        assertEquals("qr.error.wrong", refused(old))
        repeat(2) { refused(link.with(secret = wrongSecret)) }
        repeat(2) { s.open().also { l -> repeat(if (it == 0) 3 else 1) { refused(l.with(secret = wrongSecret)) } } }
        // Ten failures within the hour: not even a right code, until the hour has passed.
        assertEquals("qr.error.tooMany", refused(s.open()))
        assertTrue(s.devices().isEmpty())
        now += 3_600_001
        QrClient.pair(s.open(), "Test phone")
        assertEquals(1, s.devices().size)
    }

    @Test fun aProofIsGoodOnlyOnTheConnectionItsChallengeCameOn() = withServer { s ->
        val link = s.open()
        s.connect().use { first ->
            s.connect().use { second ->
                val proof = proof(link, first.challenge())
                // Another connection, which got no challenge: refused, and nothing counted.
                val (status, body) = second.post(QrPairingApi.PROVE, proof)
                assertEquals(409, status)
                assertTrue("qr.error.session" in body)
                assertEquals(0, s.service.current()!!.failures)
                // Another connection with a challenge of its own: the proof is for another nonce.
                second.challenge()
                assertEquals(401, second.post(QrPairingApi.PROVE, proof).first)
                // On its own connection it pairs, once.
                val (ok, answer) = first.post(QrPairingApi.PROVE, proof)
                assertEquals(200, ok, answer)
                val paired = json.decodeFromString<QrPaired>(answer)
                assertTrue(paired.credential.startsWith(PairingApi.CREDENTIAL_PREFIX))
                assertEquals(409, first.post(QrPairingApi.PROVE, proof).first, "the challenge is read once")
            }
        }
        // Replayed on a new connection, even while another code is open.
        val next = s.open()
        s.connect().use { c ->
            val captured = proof(next, c.challenge())
            s.connect().use { assertEquals(409, it.post(QrPairingApi.PROVE, captured).first) }
        }
        assertEquals(1, s.devices().size)
    }

    @Test fun aServerWithAnotherKeyGetsNothing() = withServer { s ->
        // Another identity at the address, counting what arrives after the handshake.
        val other = ServerIdentity.loadOrCreate(Files.createTempDirectory("sf-other"))
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(other.keyStore, other.keyStorePassword) }
        val context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        val listener = context.serverSocketFactory.createServerSocket(0, 5, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        listener.use {
            val received = CompletableFuture<Int>()
            thread(isDaemon = true) {
                var bytes = 0
                runCatching {
                    listener.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val buffer = ByteArray(1024)
                        while (true) {
                            val n = socket.getInputStream().read(buffer)
                            if (n < 0) break
                            bytes += n
                        }
                    }
                }
                received.complete(bytes)
            }
            val link = s.open().with(addresses = listOf("127.0.0.1:${listener.localPort}"))
            assertEquals("client.qr.otherServer", refused(link))
            assertEquals(0, received.get(10, TimeUnit.SECONDS))
        }
        // A code naming another key does not reach this server's pairing either.
        val link = s.open()
        assertEquals("client.qr.otherServer", refused(link.with(serverId = other.id)))
        assertEquals(0, s.service.current()!!.failures)
        // The next address is tried: only the one with the right key gets the proof.
        QrClient.pair(link.with(addresses = listOf("127.0.0.1:1", s.address)), "Test phone")
        assertEquals(1, s.devices().size)
        assertEquals("client.qr.unreachable", refused(link.with(addresses = listOf("127.0.0.1:1"))))
    }

    @Test fun aServerThatDoesNotKnowTheSecretIsNotBelieved() {
        val secret = "1".repeat(32)
        val right = QrPairing.serverProof(secret, "a".repeat(64), "ab", "Phone", 1, "sfd1.1.x")
        assertNotEquals(right, QrPairing.serverProof(wrongSecret, "a".repeat(64), "ab", "Phone", 1, "sfd1.1.x"))
        assertNotEquals(right, QrPairing.serverProof(secret, "a".repeat(64), "ab", "Phone", 1, "sfd1.1.y"))
        // Fields cannot run into each other, and the two sides' proofs differ.
        assertNotEquals(QrPairing.deviceProof(secret, "ab", "cd", "e"), QrPairing.deviceProof(secret, "a", "bcd", "e"))
        assertNotEquals(QrPairing.deviceProof(secret, "ab", "cd", "e"), QrPairing.deviceProof(secret, "ab", "ce", "e"))
    }

    @Test fun theDeviceRefusesTheServerBeforeProvingAnything() = withServer { s ->
        val link = s.open()
        assertFailsWith<IllegalStateException> { QrClient.pair(link, "Test phone") { error("not this one") } }
        assertEquals(0, s.service.current()!!.failures)
        assertTrue(s.devices().isEmpty())
    }

    @Test fun aUserRemovedMeanwhileIsNotPairedNorTheirSuccessor() = withServer { s ->
        val kid = runBlocking { s.server.server.auth.addUser("Kid", "kid-pass-123").id }
        val link = s.open(kid)
        runBlocking { s.server.server.auth.removeUser(kid) }
        Thread.sleep(5)
        runBlocking { s.server.server.auth.addUser("Next", "next-pass-123") }
        assertEquals("qr.error.none", refused(link))
        assertTrue(s.devices().isEmpty())
    }

    @Test fun thePageIsForTheOwnerOnThisComputerAndTheRoutesForTls() = withServer { s ->
        val t = s.server
        val page = t.send(QrPages.HOME)
        assertEquals(200, page.statusCode())
        assertFalse("<svg" in page.body())
        val cookie = page.headers().allValues("set-cookie").first { it.startsWith("sf_csrf") }.substringBefore(';')
        val csrf = cookie.substringAfter('=')
        fun post(path: String, form: String) = t.http.send(
            t.request(path).let {
                HttpRequest.newBuilder(it.uri()).header("Authorization", "Bearer ${t.token}").header("Cookie", cookie)
                    .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build()
            },
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(403, post("${QrPages.HOME}/open", "user=1").statusCode(), "no CSRF token")
        assertNull(s.service.current())
        assertEquals(302, post("${QrPages.HOME}/open", "user=1&csrf=$csrf").statusCode())
        val shown = t.send(QrPages.HOME)
        assertTrue("<svg" in shown.body())
        assertEquals("no-store", shown.headers().firstValue("cache-control").orElse(""))
        assertEquals("open", t.send("${QrPages.HOME}/state").body())
        // The link on the page is the one that pairs.
        val text = shown.body().substringAfter("<textarea").substringAfter('>').substringBefore("</textarea>").replace("&amp;", "&")
        val link = PairingLink.parse(text, dev = false)!!
        assertEquals(s.address, link.addresses.single())
        // Over TLS only: the loopback listener has no pairing routes; the network has no page.
        assertEquals(404, t.send(QrPairingApi.CHALLENGE, "POST").statusCode())
        val client = t.pinnedClient()
        assertEquals(404, t.networkSend(client, QrPages.HOME).statusCode())
        assertEquals(404, t.networkSend(client, "${QrPages.HOME}/state", t.token).statusCode())
        // A paired device is not the administrator, and nobody signed out sees the code.
        val device = QrClient.pair(link, "Test phone")
        assertEquals("closed", t.send("${QrPages.HOME}/state").body())
        assertTrue("Test phone" in t.send(QrPages.HOME).body())
        assertEquals(404, t.networkSend(client, QrPages.HOME, device.credential).statusCode())
        t.token = null
        assertEquals(302, t.send(QrPages.HOME).statusCode())
    }

    @Test fun withoutTheTrainThereIsNothing() {
        val plugin = QrPairingPlugin(false)
        TestServer(plugins = listOf(plugin)).use { t ->
            t.setupOwner()
            assertNull(plugin.service)
            assertEquals(404, t.send(QrPages.HOME).statusCode())
            assertEquals(404, t.networkSend(t.pinnedClient(), QrPairingApi.CHALLENGE, method = "POST").statusCode())
            assertFalse(Files.exists(t.dataDir.resolve("plugins/qr-pairing")))
        }
    }

    @Test fun noSecretOrCredentialAppearsInTheServersOutput() {
        val out = ByteArrayOutputStream()
        val oldOut = System.out
        val oldErr = System.err
        System.setOut(PrintStream(out, true))
        System.setErr(PrintStream(out, true))
        val secrets = mutableListOf<String>()
        try {
            withServer { s ->
                val link = s.open()
                secrets += link.secret
                refused(link.with(secret = wrongSecret))
                secrets += QrClient.pair(link, "Test phone").credential
                println("$link")
                s.server.send(QrPages.HOME)
            }
        } finally {
            System.setOut(oldOut)
            System.setErr(oldErr)
        }
        secrets.forEach { assertFalse(it in out.toString(), "a secret in the output") }
    }

    @Test fun aLinkIsReadExactlyAndOnlyForHomeAddresses() {
        val link = PairingLink("ab".repeat(32), "cd".repeat(16), 1_796_000_000, listOf("192.168.1.20:8742", "10.0.0.5:8742"))
        val text = link.encode(dev = false)
        assertTrue(text.startsWith("ksstreamflix-pair:v1?"))
        val read = PairingLink.parse(" $text\n", dev = false)!!
        assertEquals(listOf(link.serverId, link.secret, link.addresses), listOf(read.serverId, read.secret, read.addresses))
        assertEquals(link.expires, read.expires)
        // A DEV build's links and production's are not each other's.
        assertNull(PairingLink.parse(text, dev = true))
        assertNull(PairingLink.parse(link.encode(dev = true), dev = false))
        listOf(
            "", "https://192.168.1.20:8742", text.replace("v1", "v2"), "$text&x=1", "$text&k=${"cd".repeat(16)}",
            text.replace("cd".repeat(16), "cd".repeat(15)), text.replace("ab".repeat(32), "AB".repeat(32)),
            text.replace("192.168.1.20", "8.8.8.8"), text.replace("192.168.1.20", "example.com"), text.replace("192.168.1.20", "172.32.0.1"),
            text.replace("8742", "70000"), text.replace("8742", "0"), text.replace("10.0.0.5:8742", "10.0.0.5:8742\r\nHost: x"),
            text.substringBefore("&a="), text + "&a=10.0.0.6:1".repeat(3),
        ).forEach { assertNull(PairingLink.parse(it, dev = false), it) }
        assertFalse(link.secret in link.toString())
        // The longest link fits the page's QR code.
        val longest = PairingLink("a".repeat(64), "b".repeat(32), 999_999_999_999, List(4) { "192.168.100.100:65535" }).encode(dev = true)
        QrCode.encode(longest.toByteArray())
    }
}
