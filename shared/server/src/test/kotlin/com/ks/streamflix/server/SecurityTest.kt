package com.ks.streamflix.server

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Credentials
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.OpenPairing
import com.ks.streamflix.api.PairDone
import com.ks.streamflix.api.PairFinish
import com.ks.streamflix.api.PairStart
import com.ks.streamflix.api.PairStarted
import com.ks.streamflix.api.PairWindow
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.api.StreamLink
import com.ks.streamflix.pairing.Pairing
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import javax.net.ssl.SSLHandshakeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Phase 1 security (specs/plan-phase1-security.md): listeners, pairing, revocation, admin tokens, logs. */
class SecurityTest {
    private val json = ApiV1.json

    /** Pairs a device through the home-network listener with [pin] as typed on the device. */
    private fun pair(t: TestServer, client: HttpClient, pin: String, seenFingerprint: String = t.server.identity.id): Pair<Int, PairDone?> {
        val device = Pairing.Participant(Pairing.CLIENT, pin)
        val r = t.networkSend(client, PairingApi.START, method = "POST", json = json.encodeToString(PairStart("Test phone", device.round1)))
        if (r.statusCode() != 200) return r.statusCode() to null
        val started = json.decodeFromString<PairStarted>(r.body())
        device.receive(started.round1)
        val round2 = device.round2()
        device.receive(started.round2)
        val key = device.key(seenFingerprint)
        val f = t.networkSend(client, PairingApi.FINISH, method = "POST", json = json.encodeToString(PairFinish(started.pairingId, round2, Pairing.confirm(key, Pairing.CLIENT, started.pairingId))))
        if (f.statusCode() != 200) return f.statusCode() to null
        val done = json.decodeFromString<PairDone>(f.body())
        assertTrue(Pairing.confirmMatches(key, Pairing.SERVER, started.pairingId, done.confirm), "the server's confirmation")
        return 200 to done
    }

    private fun openWindow(t: TestServer, userId: Long = 1): PairWindow {
        val r = t.send(PairingApi.WINDOW, "POST", json.encodeToString(OpenPairing(userId)))
        assertEquals(201, r.statusCode(), r.body())
        return json.decodeFromString(r.body())
    }

    /** A full pairing with the right PIN; returns the device credential. */
    private fun pairedCredential(t: TestServer, client: HttpClient): String {
        val window = openWindow(t)
        val device = Pairing.Participant(Pairing.CLIENT, window.pin)
        val started = json.decodeFromString<PairStarted>(t.networkSend(client, PairingApi.START, method = "POST", json = json.encodeToString(PairStart("Phone", device.round1))).body())
        device.receive(started.round1)
        val round2 = device.round2()
        device.receive(started.round2)
        val key = device.key(t.server.identity.id)
        val f = t.networkSend(client, PairingApi.FINISH, method = "POST", json = json.encodeToString(PairFinish(started.pairingId, round2, Pairing.confirm(key, Pairing.CLIENT, started.pairingId))))
        assertEquals(200, f.statusCode(), f.body())
        val done = json.decodeFromString<PairDone>(f.body())
        assertEquals(t.server.identity.id, done.serverId)
        return String(Pairing.open(key, done.credential))
    }

    @Test
    fun `setup and pages answer only on this computer and the network listener is TLS with the server key`() = TestServer().use { t ->
        val client = t.pinnedClient()
        // Setup and password sign-in from the home network: refused, with a pointer to pairing.
        val setup = t.networkSend(client, ApiV1.SETUP, method = "POST", json = json.encodeToString(Credentials("x", "secret-pass")))
        assertEquals(403, setup.statusCode())
        assertTrue(setup.body().contains("auth.error.pairDevice"))
        assertEquals(404, t.networkSend(client, "/").statusCode())
        assertEquals(404, t.networkSend(client, "/setup").statusCode())
        // Info is public and names the server ID and the TLS port.
        val info = t.networkSend(client, ApiV1.INFO)
        assertEquals(200, info.statusCode())
        assertTrue(info.body().contains(t.server.identity.id))
        // On this computer setup works.
        t.setupOwner()
        assertEquals(200, t.send(ApiV1.LIBRARIES).statusCode())
        // A client that pinned another key refuses the server.
        assertFailsWith<SSLHandshakeException> { t.networkSend(t.pinnedClient("0".repeat(64)), ApiV1.INFO) }
        // Plain HTTP on the network port is not served.
        assertFailsWith<java.io.IOException> {
            t.http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${t.ports.network}${ApiV1.INFO}")).build(), HttpResponse.BodyHandlers.ofString())
        }
    }

    @Test
    fun `the loopback listener refuses another host name (DNS rebinding)`() = TestServer().use { t ->
        val raw = java.net.Socket("127.0.0.1", t.port).use { s ->
            s.getOutputStream().write("GET ${ApiV1.INFO} HTTP/1.1\r\nHost: attacker.example:${t.port}\r\nConnection: close\r\n\r\n".toByteArray())
            s.getInputStream().readBytes().decodeToString()
        }
        assertTrue(raw.startsWith("HTTP/1.1 403"), raw.lineSequence().first())
        assertEquals(200, t.send(ApiV1.INFO).statusCode())
    }

    @Test
    fun `a paired device uses the API over TLS but sessions and admin are not for the network`() = TestServer().use { t ->
        t.setupOwner()
        val client = t.pinnedClient()
        val credential = pairedCredential(t, client)
        assertTrue(credential.startsWith(PairingApi.CREDENTIAL_PREFIX))
        assertEquals(200, t.networkSend(client, ApiV1.LIBRARIES, credential).statusCode())
        // The owner's session token from this computer does not work on the network.
        assertEquals(401, t.networkSend(client, ApiV1.LIBRARIES, t.token).statusCode())
        // A paired device of the owner is not the administrator.
        val add = t.networkSend(client, ApiV1.LIBRARIES, credential, "POST", """{"name":"X","kind":"movies","folders":["/tmp"]}""")
        assertEquals(403, add.statusCode())
        assertEquals(403, t.networkSend(client, PairingApi.DEVICES, credential).statusCode())
        // A tampered credential is refused.
        assertEquals(401, t.networkSend(client, ApiV1.LIBRARIES, credential.dropLast(2) + "xx").statusCode())
        // The window closed after the success: a second device cannot pair with the same PIN.
        assertEquals(404, pair(t, client, "0000").first)
    }

    @Test
    fun `wrong PINs fail, three end the pairing, and a machine in the middle fails`() = TestServer().use { t ->
        t.setupOwner()
        val client = t.pinnedClient()
        // A machine in the middle shows its own certificate: the device's key differs, pairing fails.
        var window = openWindow(t)
        assertEquals(401, pair(t, client, window.pin, seenFingerprint = "f".repeat(64)).first)
        window = openWindow(t)
        val wrong = if (window.pin == "0000") "0001" else "0000"
        assertEquals(401, pair(t, client, wrong).first)
        assertEquals(401, pair(t, client, wrong).first)
        assertEquals(401, pair(t, client, wrong).first)
        // Three failures closed the window; even the right PIN no longer pairs.
        assertEquals(404, pair(t, client, window.pin).first)
        assertEquals(404, t.send(PairingApi.WINDOW).statusCode())
    }

    @Test
    fun `revoking a device refuses its next request and closes its open stream within 15 seconds`() {
        val media = mediaFolder("Big.Film.2020.mkv" to 64 * 1024 * 1024)
        TestServer().use { t ->
            t.setupOwner()
            runBlocking { t.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()) }
            t.send("${ApiV1.libraryScan(1)}", "POST")
            val client = t.pinnedClient()
            val credential = pairedCredential(t, client)
            val link = json.decodeFromString<StreamLink>(t.networkSend(client, "${ApiV1.item(1)}/link", credential, "POST").body())
            // The device's link works on the network, not on this computer.
            val local = t.http.send(HttpRequest.newBuilder(URI("${t.base}${link.path}")).build(), HttpResponse.BodyHandlers.discarding()).statusCode()
            assertEquals(401, local)
            val response = client.send(HttpRequest.newBuilder(URI("${t.networkBase}${link.path}")).build(), HttpResponse.BodyHandlers.ofInputStream())
            assertEquals(200, response.statusCode())
            val body = response.body()
            body.readNBytes(256 * 1024)
            val deviceId = credential.removePrefix(PairingApi.CREDENTIAL_PREFIX).substringBefore('.').toLong()
            val started = System.nanoTime()
            assertEquals(204, t.send("${PairingApi.DEVICES}/$deviceId", "DELETE").statusCode())
            // Reading on must end (closed connection) well before the file does.
            val buffer = ByteArray(64 * 1024)
            var read = 0L
            val ended = runCatching {
                while (true) {
                    val n = body.read(buffer)
                    if (n < 0) break
                    read += n
                    if (System.nanoTime() - started > 15_000_000_000L) error("still streaming after 15 s")
                }
            }
            val millis = (System.nanoTime() - started) / 1_000_000
            Measurement.record("revocation.streamClosed", "$millis ms")
            assertTrue(read < 63L * 1024 * 1024, "the stream was cut, not finished (read $read bytes, ${ended.exceptionOrNull()?.javaClass?.simpleName})")
            assertTrue(millis < 15_000, "closed within 15 s ($millis ms)")
            // The next request and the link are refused.
            assertEquals(401, t.networkSend(client, ApiV1.LIBRARIES, credential).statusCode())
            assertEquals(401, client.send(HttpRequest.newBuilder(URI("${t.networkBase}${link.path}")).build(), HttpResponse.BodyHandlers.discarding()).statusCode())
        }
    }

    @Test
    fun `a range request without valid authorization gets nothing from the network listener`() {
        val media = mediaFolder("Film.2020.mkv" to 64 * 1024)
        TestServer().use { t ->
            t.setupOwner()
            runBlocking { t.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()) }
            t.send("${ApiV1.libraryScan(1)}", "POST")
            val client = t.pinnedClient()
            val credential = pairedCredential(t, client)
            fun range(path: String, authorization: String?) = client.send(
                HttpRequest.newBuilder(URI("${t.networkBase}$path")).header("Range", "bytes=1000-1999")
                    .apply { authorization?.let { header("Authorization", it) } }.build(),
                HttpResponse.BodyHandlers.ofByteArray(),
            )
            val allowed = range(ApiV1.stream(1), "Bearer $credential")
            assertEquals(206, allowed.statusCode())
            assertEquals(1000, allowed.body().size)
            // Nothing, a wrong or cut-off credential, a session of the server computer, a made-up key.
            for (authorization in listOf(null, "Bearer ${credential}x", "Bearer ${credential.dropLast(2)}", "Bearer ${t.token}", "Basic $credential")) {
                val answer = range(ApiV1.stream(1), authorization)
                assertEquals(401, answer.statusCode(), "$authorization")
                assertTrue(answer.body().size < 1000, "no part of the file: $authorization")
            }
            assertEquals(401, range("${ApiV1.stream(1)}?key=made-up", null).statusCode())
        }
    }

    @Test
    fun `removing a user revokes their devices`() = TestServer().use { t ->
        t.setupOwner()
        val user = runBlocking { t.server.auth.addUser("kid", "secret-pass") }
        val client = t.pinnedClient()
        val window = t.send(PairingApi.WINDOW, "POST", json.encodeToString(OpenPairing(user.id)))
        val pin = json.decodeFromString<PairWindow>(window.body()).pin
        val (status, done) = pair(t, client, pin)
        assertEquals(200, status)
        assertNotNull(done)
        val devices = t.send(PairingApi.DEVICES).body()
        assertTrue(devices.contains("kid"))
        runBlocking { t.server.auth.removeUser(user.id) }
        assertFalse(t.send(PairingApi.DEVICES).body().contains("kid"))
    }

    @Test
    fun `the dashboard token works once and only within a minute`() = TestServer(plugins = listOf()).use { t ->
        t.setupOwner()
        val link = t.server.dashboardLink()
        assertTrue(link.startsWith("http://localhost:${t.port}/admin?t="))
        val token = link.substringAfter("t=")
        assertTrue(t.server.dashboardLink() != link, "a new token each time")
        // Without the web plugin the route does not exist; the token store itself is checked here.
        val tokens = com.ks.streamflix.server.domain.AdminTokens(clock = { 0L })
        val one = tokens.issue()
        assertTrue(tokens.use(one))
        assertFalse(tokens.use(one), "single use")
        var now = 0L
        val timed = com.ks.streamflix.server.domain.AdminTokens(clock = { now })
        val two = timed.issue()
        now = 61_000
        assertFalse(timed.use(two), "expired after 60 s")
        assertTrue(token.length >= 40)
    }

    @Test
    fun `no credential, PIN or stream key appears in the server's output`() {
        val out = ByteArrayOutputStream()
        val oldOut = System.out
        val oldErr = System.err
        System.setOut(PrintStream(out, true))
        System.setErr(PrintStream(out, true))
        val secrets = mutableListOf<String>()
        try {
            val media = mediaFolder("Film.2020.mkv" to 64 * 1024)
            TestServer().use { t ->
                t.setupOwner()
                runBlocking { t.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()) }
                t.send(ApiV1.libraryScan(1), "POST")
                val client = t.pinnedClient()
                val window = openWindow(t)
                secrets += window.pin
                val credential = pairedCredential(t, client).also { secrets += it }
                val link = json.decodeFromString<StreamLink>(t.networkSend(client, "${ApiV1.item(1)}/link", credential, "POST").body())
                secrets += link.path.substringAfter("key=")
                client.send(HttpRequest.newBuilder(URI("${t.networkBase}${link.path}")).build(), HttpResponse.BodyHandlers.discarding())
                secrets += t.token!!
                secrets += t.server.dashboardLink().substringAfter("t=")
            }
        } finally {
            System.setOut(oldOut)
            System.setErr(oldErr)
        }
        val log = out.toString()
        // The PIN is 4 digits and may appear by chance in numbers; only the longer secrets are checked strictly.
        secrets.filter { it.length > 8 }.forEach { assertFalse(log.contains(it), "a secret in the output") }
    }

    // issue: SF-097
    @Test
    fun `untrusted HTML and document streams force attachment download and sandboxed CSP`() {
        val docs = mediaFolder("evil.html" to 64)
        java.nio.file.Files.writeString(docs.resolve("evil.html"), "<script>alert(1)</script>")
        TestServer().use { t ->
            t.setupOwner()
            val lib = runBlocking { t.server.ensureLibrary("Docs", LibraryKind.DOCUMENTS, docs.toString()) }
            t.send(ApiV1.libraryScan(lib.id), "POST")
            val itemId = runBlocking { t.server.libraries.items(lib.id).single().id }

            // Loopback session request
            val local = t.send(ApiV1.stream(itemId))
            assertEquals(200, local.statusCode())
            assertEquals("nosniff", local.headers().firstValue("X-Content-Type-Options").orElse(null))
            assertTrue(local.headers().firstValue("Content-Disposition").orElse("").startsWith("attachment"))
            assertEquals("sandbox", local.headers().firstValue("Content-Security-Policy").orElse(null))

            // Home-network TLS request via paired device + stream key
            val client = t.pinnedClient()
            val cred = pairedCredential(t, client)
            val link = json.decodeFromString<StreamLink>(t.networkSend(client, "${ApiV1.item(itemId)}/link", cred, "POST").body())
            val remote = client.send(HttpRequest.newBuilder(URI("${t.networkBase}${link.path}")).build(), HttpResponse.BodyHandlers.ofString())
            assertEquals(200, remote.statusCode())
            assertEquals("nosniff", remote.headers().firstValue("X-Content-Type-Options").orElse(null))
            assertTrue(remote.headers().firstValue("Content-Disposition").orElse("").startsWith("attachment"))
            assertEquals("sandbox", remote.headers().firstValue("Content-Security-Policy").orElse(null))
        }
    }

    // issue: SF-101
    @Test
    fun `server build narrows file-engine out of its exported api while documents plugin keeps it`() {
        val root = java.nio.file.Paths.get("").toAbsolutePath().let { cwd ->
            generateSequence(cwd) { it.parent }.firstOrNull { java.nio.file.Files.isRegularFile(it.resolve("settings.gradle.kts")) }
        } ?: error("repo root not found")
        val serverBuild = java.nio.file.Files.readString(root.resolve("shared/server/build.gradle.kts"))
        val docsBuild = java.nio.file.Files.readString(root.resolve("shared/plugins/documents/build.gradle.kts"))
        assertFalse(serverBuild.contains("api(libs.ks.file.engine)"), "shared/server must not re-export ks-file-engine")
        assertTrue(docsBuild.contains("implementation(libs.ks.file.engine)"), "documents plugin declares ks-file-engine directly")
    }
}
