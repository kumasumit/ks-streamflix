package com.ks.streamflix.plugins.networkadmin

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.plugins.web.WebPlugin
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.http.homeAddress
import com.ks.streamflix.server.mediaFolder
import com.ks.streamflix.server.pinnedContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import javax.net.ssl.SSLSocket
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val PASSPHRASE = "violet harbour ladder moon"
private const val OWNER_PASSWORD = "secret-pass"
private const val MINUTE = 60_000L

/** Administration from the home network (specs/network-admin.md), against the real server's two listeners. */
class NetworkAdminTest {
    private class Setup(val dataDir: Path = Files.createTempDirectory("sf-netadmin"), enabled: Boolean = true, plugin: Boolean = true, owner: Boolean = true) : AutoCloseable {
        var now = 1_000_000L
        val admin = NetworkAdminPlugin(enabled, clock = { now }, iterations = 1_000, addresses = { listOf("192.168.1.20") }, computerName = { "Study-Mac.local" })
        val t = TestServer(dataDir, listOfNotNull(WebPlugin(), admin.takeIf { plugin }))
        val client = t.pinnedClient()
        val origin = t.networkBase

        init {
            if (owner) t.setupOwner(password = OWNER_PASSWORD)
        }

        /** The administrator's browser on the server computer: the owner's cookie and the CSRF pair. */
        fun computer(path: String, form: Map<String, String>? = null, csrf: Boolean = true): HttpResponse<String> {
            val token = "c".repeat(32)
            val headers = mutableMapOf("Cookie" to "sf_session=${t.token}; sf_csrf=$token")
            if (form == null) return t.send(path, headers = headers)
            headers["Content-Type"] = "application/x-www-form-urlencoded"
            val body = encode(if (csrf) form + ("csrf" to token) else form)
            val request = HttpRequest.newBuilder(URI("${t.base}$path")).POST(HttpRequest.BodyPublishers.ofString(body))
            headers.forEach(request::header)
            return t.http.send(request.build(), HttpResponse.BodyHandlers.ofString())
        }

        fun setPassphrase(passphrase: String = PASSPHRASE, again: String = passphrase) =
            computer("${ComputerPages.HOME}/passphrase", mapOf("passphrase" to passphrase, "again" to again))

        fun turnOn() = computer("${ComputerPages.HOME}/on", emptyMap())
        fun turnOff() = computer("${ComputerPages.HOME}/off", emptyMap())
        fun on() = apply { assertEquals(200, setPassphrase().statusCode()); assertEquals(302, turnOn().statusCode()) }

        /** A request to the home-network listener, as a browser there makes it. */
        fun home(path: String, cookies: List<String> = emptyList(), form: Map<String, String>? = null, from: String? = origin, headers: Map<String, String> = emptyMap()): HttpResponse<String> {
            val b = HttpRequest.newBuilder(URI("${t.networkBase}$path"))
            // One header each, as a browser may send them over HTTP/2.
            cookies.forEach { b.header("Cookie", it) }
            headers.forEach(b::header)
            if (form != null) {
                b.header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(encode(form)))
                from?.let { b.header("Origin", it) }
            }
            return client.send(b.build(), HttpResponse.BodyHandlers.ofString())
        }

        class Browser(val cookie: String, val csrf: String, val response: HttpResponse<String>)

        /** Opens the sign-in page and posts [passphrase]. */
        fun attempt(passphrase: String): HttpResponse<String> {
            val page = home(NetworkPages.HOME)
            assertEquals(200, page.statusCode(), page.body())
            val csrfCookie = page.cookie(NetworkPages.SIGN_IN_CSRF)!!.substringBefore(';')
            return home("${NetworkPages.HOME}/login", listOf(csrfCookie), mapOf("passphrase" to passphrase, "csrf" to page.csrf()))
        }

        fun signIn(passphrase: String = PASSPHRASE): Browser {
            val done = attempt(passphrase)
            assertEquals(302, done.statusCode(), done.body())
            val cookie = done.cookie(NetworkPages.SESSION)!!.substringBefore(';')
            val page = home(NetworkPages.HOME, listOf(cookie))
            assertContains(page.body(), "Sign out")
            return Browser(cookie, page.csrf(), done)
        }

        fun signedIn(browser: Browser) = "action=\"${NetworkPages.HOME}/logout\"" in home(NetworkPages.HOME, listOf(browser.cookie)).body()

        override fun close() = t.close()
    }

    private companion object {
        fun encode(form: Map<String, String>) = form.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" }
        fun HttpResponse<String>.cookie(name: String) = headers().allValues("Set-Cookie").firstOrNull { it.startsWith("$name=") }
        fun HttpResponse<String>.csrf() = Regex("name=csrf value=\"([^\"]+)\"").find(body())!!.groupValues[1]
        val NETWORK_PATHS = NetworkPages.PATHS.toList()
        val COMPUTER_PATHS = listOf("", "/passphrase", "/on", "/off").map { ComputerPages.HOME + it }
    }

    @Test
    fun `without the train the home-network listener serves only the API and nothing is added`() {
        val paths = listOf("/", "/setup", "/admin", "/login", "/folders") + NETWORK_PATHS + COMPUTER_PATHS
        // A file left by a build with the train changes nothing.
        val dir = Files.createTempDirectory("sf-netadmin-off")
        Setup(dir).use { it.on() }
        val saved = Files.readString(dir.resolve("plugins/network-admin/settings.json"))
        val before = Setup(plugin = false).use { s -> paths.map { s.home(it).let { r -> r.statusCode() to r.body() } to s.home(it, form = emptyMap()).statusCode() } }
        Setup(dir, enabled = false, owner = false).use { s ->
            assertNull(s.admin.service)
            assertEquals(before, paths.map { s.home(it).let { r -> r.statusCode() to r.body() } to s.home(it, form = emptyMap()).statusCode() })
            before.forEach { (get, post) ->
                assertEquals(404, get.first)
                assertContains(get.second, "auth.error.serverComputer")
                assertEquals(404, post)
            }
            assertEquals(200, s.home(ApiV1.INFO).statusCode())
        }
        Setup(enabled = false).use { s ->
            assertEquals(404, s.computer(ComputerPages.HOME).statusCode())
            assertFalse(ComputerPages.HOME in s.computer("/").body())
            assertFalse(Files.exists(s.dataDir.resolve("plugins/network-admin")))
        }
        assertEquals(saved, Files.readString(dir.resolve("plugins/network-admin/settings.json")))
    }

    @Test
    fun `it is off by default and turned on only here, after a passphrase of its own`() = Setup().use { s ->
        NETWORK_PATHS.forEach {
            assertEquals(404, s.home(it).statusCode(), it)
            assertEquals(404, s.home(it, form = mapOf("passphrase" to PASSPHRASE)).statusCode(), it)
        }
        val page = s.computer(ComputerPages.HOME).body()
        assertContains(page, "<b>Off</b>")
        assertContains(s.computer("/").body(), ComputerPages.HOME)
        // No passphrase, no turning on.
        assertContains(s.turnOn().body(), "Set the passphrase first.")
        assertContains(s.setPassphrase("too short").body(), "15 to 200")
        assertContains(s.setPassphrase("aaaaaaaaaaaaaaaaaaaa").body(), "different characters")
        assertContains(s.setPassphrase(PASSPHRASE, "$PASSPHRASE!").body(), "not the same")
        runBlocking { s.t.server.auth.addUser("long", "a long user password") }
        assertContains(s.setPassphrase("a long user password").body(), "user’s password")
        assertFalse(s.admin.service!!.hasPassphrase)
        // The computer's page needs the CSRF token, and the owner's session.
        assertEquals(403, s.computer("${ComputerPages.HOME}/passphrase", mapOf("passphrase" to PASSPHRASE, "again" to PASSPHRASE), csrf = false).statusCode())
        assertEquals(302, s.t.http.send(HttpRequest.newBuilder(URI("${s.t.base}${ComputerPages.HOME}")).build(), HttpResponse.BodyHandlers.ofString()).statusCode())
        assertEquals(200, s.setPassphrase().statusCode())
        assertEquals(404, s.home(NetworkPages.HOME).statusCode(), "a passphrase alone turns nothing on")
        assertEquals(403, s.computer("${ComputerPages.HOME}/on", emptyMap(), csrf = false).statusCode())
        assertEquals(302, s.turnOn().statusCode())
        assertEquals(200, s.home(NetworkPages.HOME).statusCode())
        val on = s.computer(ComputerPages.HOME).body()
        assertContains(on, "https://192.168.1.20:${s.t.ports.network}${NetworkPages.HOME}")
        assertContains(on, s.t.server.identity.certificateSha256)
        val saved = Files.readString(s.dataDir.resolve("plugins/network-admin/settings.json"))
        assertContains(saved, "pbkdf2-sha256$")
        assertFalse(PASSPHRASE in saved)
    }

    @Test
    fun `on the network only its own pages open and the computer's stay on the computer`() = Setup().use { s ->
        s.on()
        val browser = s.signIn()
        (listOf("/", "/setup", "/admin", "/login", "/folders", "/libraries", "/plugins/users", "/devices/pair", "${NetworkPages.HOME}/", "${NetworkPages.HOME}/on", "${NetworkPages.HOME}/passphrase") + COMPUTER_PATHS).forEach {
            assertEquals(404, s.home(it, listOf(browser.cookie)).statusCode(), it)
            assertEquals(404, s.home(it, listOf(browser.cookie), mapOf("csrf" to browser.csrf)).statusCode(), it)
        }
        assertEquals(403, s.home(ApiV1.SETUP, listOf(browser.cookie), emptyMap()).statusCode())
        assertEquals(403, s.home(ApiV1.LOGIN, listOf(browser.cookie), emptyMap()).statusCode())
        // The network pages do not exist on the computer's listener, and its own administration works as before.
        NETWORK_PATHS.forEach { path ->
            listOf("GET", "POST").forEach {
                val r = s.t.send(path, it, headers = mapOf("Cookie" to browser.cookie))
                assertTrue(r.statusCode() == 404 || r.statusCode() == 405, "$it $path: ${r.statusCode()}")
                assertTrue(r.headers().allValues("Set-Cookie").isEmpty())
            }
        }
        assertEquals(200, s.computer("/").statusCode())
        assertContains(s.computer("/").body(), "Add a library")
    }

    @Test
    fun `signed in, it scans, removes a device and renames the server`() = Setup().use { s ->
        val media = mediaFolder("Film (2020).mp4" to 100)
        val library = runBlocking { s.t.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()) }
        val (device, credential) = runBlocking { s.t.server.auth.addDevice(1, "Old <phone>") }
        s.on()
        val b = s.signIn()
        val set = b.response.cookie(NetworkPages.SESSION)!!
        listOf("Secure", "HttpOnly", "SameSite=Strict", "Path=/", "Max-Age=28800").forEach { assertContains(set, it) }
        assertFalse("Domain" in set)
        val page = s.home(NetworkPages.HOME, listOf(b.cookie))
        assertEquals(HttpClient.Version.HTTP_2, page.version(), "what a browser speaks")
        // And over HTTP/1.1.
        val old = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).sslContext(pinnedContext(s.t.server.identity.id)).build()
        val form = HttpRequest.newBuilder(URI("${s.t.networkBase}${NetworkPages.HOME}/name"))
            .header("Cookie", b.cookie).header("Origin", s.origin).header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(encode(mapOf("csrf" to b.csrf, "name" to "test")))).build()
        assertEquals(200, old.send(form, HttpResponse.BodyHandlers.ofString()).statusCode())
        assertContains(page.body(), "Old &lt;phone&gt;")
        assertFalse(media.toString() in page.body(), "no folder of this computer is told")
        assertEquals("no-store", page.headers().firstValue("Cache-Control").get())
        assertContains(page.headers().firstValue("Content-Security-Policy").get(), "frame-ancestors 'none'")
        // A second cookie in a header of its own does not hide the session; the language is followed.
        assertContains(s.home(NetworkPages.HOME, listOf("sf_lang=hi", b.cookie)).body(), "लॉग आउट")
        fun act(what: String, field: Pair<String, String>) = s.home("${NetworkPages.HOME}/$what", listOf(b.cookie), mapOf("csrf" to b.csrf, field))
        assertContains(act("scan", "library" to library.id.toString()).body(), "Scan finished")
        assertContains(act("name", "name" to "Den").body(), "value=\"Den\"")
        assertEquals("Den", s.t.server.name)
        assertEquals(200, s.home(ApiV1.LIBRARIES, headers = mapOf("Authorization" to "Bearer $credential")).statusCode())
        assertContains(act("revoke", "device" to device.toString()).body(), "The device is removed.")
        assertEquals(401, s.home(ApiV1.LIBRARIES, headers = mapOf("Authorization" to "Bearer $credential")).statusCode())
        assertEquals(302, act("logout", "x" to "").statusCode())
        assertFalse(s.signedIn(b))
    }

    @Test
    fun `wrong passphrases, other passwords and lockouts`() = Setup().use { s ->
        s.on()
        assertEquals(401, s.attempt(OWNER_PASSWORD).statusCode(), "a user's password opens nothing here")
        repeat(4) { assertEquals(401, s.attempt("wrong passphrase $it").statusCode()) }
        // Locked out: even the right one, and nothing is set.
        val locked = s.attempt(PASSPHRASE)
        assertEquals(429, locked.statusCode())
        assertNull(locked.cookie(NetworkPages.SESSION))
        s.now += 15 * MINUTE - 1
        assertEquals(429, s.attempt(PASSPHRASE).statusCode())
        s.now += 1
        // The second lockout lasts twice as long.
        repeat(5) { assertEquals(401, s.attempt("wrong again $it").statusCode()) }
        s.now += 30 * MINUTE - 1
        assertEquals(429, s.attempt(PASSPHRASE).statusCode())
        s.now += 1
        s.signIn()
        // The server computer is never locked out, and turning on again starts the counting afresh.
        repeat(5) { s.attempt("wrong once more $it") }
        assertEquals(200, s.computer(ComputerPages.HOME).statusCode())
        s.turnOff()
        s.turnOn()
        s.signIn()
        Unit
    }

    @Test
    fun `all addresses together have a limit, and attempts sent at once are counted`(): Unit = runBlocking {
        Setup().use { s ->
            s.on()
            val admin = s.admin.service!!
            repeat(20) { assertEquals(NetworkAdmin.SignIn.Wrong, admin.signIn("wrong passphrase", "192.168.1.${it + 1}")) }
            assertEquals(NetworkAdmin.SignIn.Locked, admin.signIn(PASSPHRASE, "192.168.1.99"))
            s.now += 60 * MINUTE
            assertTrue(admin.signIn(PASSPHRASE, "192.168.1.99") is NetworkAdmin.SignIn.Done)
            val results = (1..12).map { async(kotlinx.coroutines.Dispatchers.Default) { admin.signIn("guess $it", "192.168.2.2") } }.awaitAll()
            assertEquals(5, results.count { it == NetworkAdmin.SignIn.Wrong })
            assertEquals(7, results.count { it == NetworkAdmin.SignIn.Locked })
        }
    }

    @Test
    fun `a session idles out, ends after eight hours, and needs TLS`() = Setup().use { s ->
        s.on()
        val idle = s.signIn()
        s.now += 15 * MINUTE - 1
        assertTrue(s.signedIn(idle))
        s.now += 15 * MINUTE
        assertFalse(s.signedIn(idle))
        val long = s.signIn()
        repeat(47) { s.now += 10 * MINUTE; assertTrue(s.signedIn(long), "after ${(it + 1) * 10} minutes") }
        s.now += 10 * MINUTE
        assertFalse(s.signedIn(long))
        // Plain HTTP is not answered on the network port, so no cookie is ever made without TLS.
        assertFailsWith<java.io.IOException> {
            s.t.http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${s.t.ports.network}${NetworkPages.HOME}")).build(), HttpResponse.BodyHandlers.ofString())
        }
        val plain = s.t.send("${NetworkPages.HOME}/login", "POST")
        assertEquals(404, plain.statusCode())
        assertTrue(plain.headers().allValues("Set-Cookie").isEmpty())
    }

    @Test
    fun `other sites and other names are refused`() = Setup().use { s ->
        val (device, _) = runBlocking { s.t.server.auth.addDevice(1, "Phone") }
        s.on()
        val b = s.signIn()
        val good = mapOf("csrf" to b.csrf, "device" to device.toString())
        val revoke = "${NetworkPages.HOME}/revoke"
        assertEquals(403, s.home(revoke, listOf(b.cookie), good, from = "https://attacker.example").statusCode())
        assertEquals(403, s.home(revoke, listOf(b.cookie), good, from = "null").statusCode())
        assertEquals(403, s.home(revoke, listOf(b.cookie), good, from = null).statusCode())
        assertEquals(403, s.home(revoke, listOf(b.cookie), good, from = s.origin.replace("https", "http")).statusCode())
        assertEquals(403, s.home(revoke, listOf(b.cookie), mapOf("device" to device.toString())).statusCode())
        assertEquals(403, s.home(revoke, listOf(b.cookie), good + ("csrf" to "x".repeat(43))).statusCode())
        assertEquals(403, s.home(revoke, listOf(b.cookie), good + ("padding" to "x".repeat(5_000))).statusCode())
        assertEquals(401, s.home(revoke, form = good).statusCode())
        // Signing in needs the same: its own page and token.
        val login = "${NetworkPages.HOME}/login"
        assertEquals(403, s.home(login, form = mapOf("passphrase" to PASSPHRASE)).statusCode())
        assertEquals(403, s.home(login, listOf("${NetworkPages.SIGN_IN_CSRF}=${b.csrf}"), mapOf("passphrase" to PASSPHRASE, "csrf" to b.csrf), from = "https://attacker.example").statusCode())
        assertEquals(1, runBlocking { s.t.server.auth.devices() }.size)
        val port = s.t.ports.network
        /** A request with any Host header, over TLS. */
        fun status(host: String): String = (pinnedContext(s.t.server.identity.id).socketFactory.createSocket("127.0.0.1", port) as SSLSocket).use { socket ->
            socket.outputStream.write("GET ${NetworkPages.HOME} HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
            socket.inputStream.readBytes().decodeToString().lineSequence().first()
        }
        listOf("127.0.0.1:$port", "192.168.1.20:$port", "[fd00::2]:$port", "study-mac.local:$port", "Study-Mac:$port", "localhost:$port")
            .forEach { assertContains(status(it), " 200", message = it) }
        listOf("attacker.example:$port", "study-mac.attacker.example:$port", "8.8.8.8:$port", "127.0.0.1.nip.io:$port", "127.0.0.1:1", "127.0.0.1", "[2001:db8::1]:$port", "")
            .forEach { assertContains(status(it), " 403", message = it) }
        // HTTP/2, as browsers speak it, names the host in :authority.
        assertTrue(http2Opens(s, "127.0.0.1:$port"))
        assertTrue(http2Opens(s, "[fd00::2]:$port"))
        listOf("attacker.example:$port", "8.8.8.8:$port", "127.0.0.1:1", "[2001:db8::1]:$port")
            .forEach { assertFalse(http2Opens(s, it), it) }
    }

    /** Asks for the sign-in page over HTTP/2 with any :authority; true when the answer is 200. */
    private fun http2Opens(s: Setup, authority: String): Boolean =
        (pinnedContext(s.t.server.identity.id).socketFactory.createSocket("127.0.0.1", s.t.ports.network) as SSLSocket).use { socket ->
            socket.sslParameters = socket.sslParameters.apply { applicationProtocols = arrayOf("h2") }
            socket.startHandshake()
            assertEquals("h2", socket.applicationProtocol)
            socket.soTimeout = 10_000
            fun frame(type: Int, flags: Int, stream: Int, payload: ByteArray) =
                byteArrayOf(0, 0, payload.size.toByte(), type.toByte(), flags.toByte(), 0, 0, 0, stream.toByte()) + payload
            /** An HPACK literal, not indexed, whose name is entry [name] of the static table. */
            fun literal(name: Int, value: String) = byteArrayOf(name.toByte(), value.length.toByte()) + value.toByteArray()
            // :method GET and :scheme https are whole entries of the table (2 and 7).
            val headers = byteArrayOf(0x82.toByte(), 0x87.toByte()) + literal(4, NetworkPages.HOME) + literal(1, authority)
            socket.outputStream.write("PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray() + frame(4, 0, 0, ByteArray(0)) + frame(1, 0x05, 1, headers))
            val input = java.io.DataInputStream(socket.inputStream)
            while (true) {
                val head = ByteArray(9).also(input::readFully)
                val payload = ByteArray(((head[0].toInt() and 255) shl 16) or ((head[1].toInt() and 255) shl 8) or (head[2].toInt() and 255)).also(input::readFully)
                // The answer's HEADERS; ":status 200" is entry 8 of the table.
                if (head[3].toInt() == 1 && head[8].toInt() == 1) return@use payload[0] == 0x88.toByte()
            }
            @Suppress("UNREACHABLE_CODE")
            false
        }

    @Test
    fun `a paired device's credential gives no administration, and the session gives no API`() = Setup().use { s ->
        val (device, credential) = runBlocking { s.t.server.auth.addDevice(1, "Phone") }
        fun api() = s.home(ApiV1.LIBRARIES, headers = mapOf("Authorization" to "Bearer $credential"))
        val off = api().let { it.statusCode() to it.body() }
        s.on()
        assertEquals(off, api().let { it.statusCode() to it.body() })
        val bearer = mapOf("Authorization" to "Bearer $credential")
        assertFalse("/logout\"" in s.home(NetworkPages.HOME, headers = bearer).body())
        for (cookie in listOf("${NetworkPages.SESSION}=$credential", "sf_session=$credential", "sf_session=${s.t.token}", "${NetworkPages.SESSION}=${s.t.token}")) {
            assertFalse("/logout\"" in s.home(NetworkPages.HOME, listOf(cookie), headers = bearer).body())
            assertEquals(401, s.home("${NetworkPages.HOME}/revoke", listOf(cookie), mapOf("csrf" to "x", "device" to device.toString()), headers = bearer).statusCode())
        }
        // The device's credential is not the passphrase either.
        assertEquals(401, s.attempt(credential).statusCode())
        val b = s.signIn()
        val token = b.cookie.substringAfter('=')
        assertEquals(401, s.home(ApiV1.LIBRARIES, headers = mapOf("Authorization" to "Bearer $token")).statusCode())
        assertEquals(401, s.home(ApiV1.LIBRARIES, listOf(b.cookie)).statusCode())
        assertEquals(1, runBlocking { s.t.server.auth.devices() }.size)
        s.turnOff()
        assertEquals(off, api().let { it.statusCode() to it.body() })
    }

    @Test
    fun `turning it off or changing the passphrase ends the sessions at once`() {
        val dir = Files.createTempDirectory("sf-netadmin-restart")
        val kept = Setup(dir).use { s ->
            s.on()
            val first = s.signIn()
            val second = s.signIn()
            assertEquals(302, s.turnOff().statusCode())
            assertEquals(404, s.home(NetworkPages.HOME, listOf(first.cookie)).statusCode())
            assertEquals(404, s.home("${NetworkPages.HOME}/name", listOf(second.cookie), mapOf("csrf" to second.csrf, "name" to "Taken")).statusCode())
            assertEquals("test", s.t.server.name)
            s.turnOn()
            assertFalse(s.signedIn(first))
            assertFalse(s.signedIn(second))
            val third = s.signIn()
            s.setPassphrase("an entirely new passphrase")
            assertFalse(s.signedIn(third))
            assertEquals(401, s.attempt(PASSPHRASE).statusCode())
            s.signIn("an entirely new passphrase")
        }
        // It stays on after a restart; the sessions do not.
        Setup(dir, owner = false).use { s ->
            assertFalse(s.signedIn(kept))
            s.signIn("an entirely new passphrase")
        }
        // An unreadable file: off.
        Files.writeString(dir.resolve("plugins/network-admin/settings.json"), "{")
        Setup(dir, owner = false).use { s -> assertEquals(404, s.home(NetworkPages.HOME).statusCode()) }
    }

    @Test
    fun `no passphrase or token reaches the log`() {
        val out = System.out
        val err = System.err
        val seen = ByteArrayOutputStream()
        val secrets = mutableListOf(PASSPHRASE, "a wrong passphrase 123")
        try {
            System.setOut(PrintStream(seen, true))
            System.setErr(PrintStream(seen, true))
            Setup().use { s ->
                s.on()
                s.attempt("a wrong passphrase 123")
                val b = s.signIn()
                secrets += listOf(b.cookie.substringAfter('='), b.csrf)
                s.home("${NetworkPages.HOME}/scan", listOf(b.cookie), mapOf("csrf" to b.csrf, "library" to "99"))
                s.turnOff()
            }
        } finally {
            System.setOut(out)
            System.setErr(err)
        }
        secrets.forEach { assertFalse(it in seen.toString(), "a secret is in the log") }
    }

    @Test
    fun `only home addresses are let in`() {
        listOf("127.0.0.1", "10.1.2.3", "172.16.0.9", "192.168.0.4", "169.254.3.3", "::1", "fe80::1", "fd12::5", "::ffff:192.168.0.4")
            .forEach { assertTrue(homeAddress(InetAddress.getByName(it)), it) }
        listOf("8.8.8.8", "100.64.0.1", "172.32.0.1", "0.0.0.0", "2001:db8::1", "2606:4700::1111", "::ffff:8.8.8.8")
            .forEach { assertFalse(homeAddress(InetAddress.getByName(it)), it) }
    }
}
