package com.ks.streamflix.plugins.browserremote

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.DevicePermissions
import com.ks.streamflix.api.EndpointsApi
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.NewUser
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.api.PlaybackDecision
import com.ks.streamflix.api.PlayMethod
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.api.QrPairingApi
import com.ks.streamflix.api.SubtitlesApi
import com.ks.streamflix.api.TranscodeApi
import com.ks.streamflix.api.UserUpdate
import com.ks.streamflix.api.UsersApi
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.plugins.networkadmin.NetworkAdminPlugin
import com.ks.streamflix.plugins.photos.PhotosPlugin
import com.ks.streamflix.plugins.qrpairing.QrPairingPlugin
import com.ks.streamflix.plugins.remoteaccess.RemoteAccessPlugin
import com.ks.streamflix.plugins.subtitles.SubtitlesPlugin
import com.ks.streamflix.plugins.transcode.TranscodePlugin
import com.ks.streamflix.plugins.users.UsersPlugin
import com.ks.streamflix.plugins.watchstate.WatchStatePlugin
import com.ks.streamflix.plugins.web.WebPlugin
import com.ks.streamflix.secrets.FakeStore
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.domain.LogRedaction
import com.ks.streamflix.server.http.RemoteLimits
import com.ks.streamflix.server.http.literalAddress
import com.ks.streamflix.server.mediaFolder
import com.ks.streamflix.server.plugin.ServerPlugin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Browser remote access (phase 2, train D; specs/browser-remote.md). Everything listens on loopback;
 * the certificate authority is a fake one in this process, and no outside service is contacted.
 */
class BrowserRemoteTest {
    private inline fun <reified T> T.json(): String = ApiV1.json.encodeToString(this)

    @Volatile private var now = System.currentTimeMillis()
    private val clock = { now }
    private val ca = TestCa(clock)
    private var challengePort = 0
    private val acme = FakeAcme(ca, { challengePort })

    /** How often the authority was asked. */
    private val asked = AtomicInteger()
    private var authority: CertificateAuthority = AcmeAuthority(acme.directory, java.time.Duration.ofSeconds(20))
    private val counting = CertificateAuthority { name, account, key, board, wanted ->
        asked.incrementAndGet()
        authority.order(name, account, key, board, wanted)
    }

    /** What the faked name service answers, what this computer's adapters hold, and the names looked up. */
    @Volatile private var resolves = listOf(literalAddress("93.184.215.14")!!)
    @Volatile private var ownAddresses = emptyList<InetAddress>()
    private val lookedUp = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun plugin(trainB: Boolean = true, trainD: Boolean = true, checkMillis: Long = 0) =
        BrowserRemotePlugin(
            trainB, trainD, { counting }, { listOf("192.168.1.20") }, clock, checkMillis, 1_000,
            { host -> lookedUp += host; resolves }, { ownAddresses },
        )

    private val browserRemote = plugin()
    private val service get() = browserRemote.service!!
    private val accounts get() = browserRemote.accounts!!
    private val native = RemoteAccessPlugin(true, true, addresses = { listOf("192.168.1.20") }, ipv6 = { emptyList() }, interfaces = { emptyList() })

    @AfterTest fun done() = acme.close()

    private fun plugins(browser: BrowserRemotePlugin = browserRemote, ffmpeg: Ffmpeg = Ffmpeg.locate()): List<ServerPlugin> = listOf(
        WebPlugin(trainA = true), WatchStatePlugin(), SubtitlesPlugin(ffmpeg), TranscodePlugin(ffmpeg), PhotosPlugin(ffmpeg),
        UsersPlugin(true, pinIterations = 1_000), QrPairingPlugin(true), NetworkAdminPlugin(true, iterations = 1_000), native, browser,
    )

    private fun server(data: Path = Files.createTempDirectory("sf-data"), plugins: List<ServerPlugin> = plugins(), store: FakeStore? = null) =
        TestServer(data, plugins, trainD = true, secureStore = store, remoteLimits = RemoteLimits(checkMillis = 200))

    private fun freePort() = ServerSocket(0).use { it.localPort }

    /** Turns it on with free ports for [name] and has the first certificate ordered. */
    private fun on(name: String = "films.example.org") {
        challengePort = freePort()
        assertNull(service.turnOn(name, freePort(), challengePort, accepted = true))
        runBlocking { service.look() }
    }

    private fun browser(host: String = "films.example.org") = Browser(ca.trustingContext(), { service.listeningOn!! }, host)

    private fun TestServer.films(name: String, vararg files: Pair<String, Int>, folder: Path = mediaFolder(*files)) = runBlocking {
        val library = server.ensureLibrary(name, LibraryKind.MOVIES, folder.toString())
        server.libraries.scan(library.id)
        library.id
    }

    private fun signIn(name: String, userId: Long): String = runBlocking { (accounts.add(name, userId) as BrowserAccounts.Made.Done).password }

    /** The dashboard on this computer, as its administrator: a page, or a posted form. */
    private fun TestServer.page(path: String, form: Map<String, String>? = null): HttpResponse<String> {
        val csrf = "abcdefghijklmnopqrstuvwx"
        val b = HttpRequest.newBuilder(URI("$base$path")).header("Cookie", "sf_session=$token; sf_csrf=$csrf")
        if (form != null) {
            b.header("Content-Type", "application/x-www-form-urlencoded")
            b.POST(HttpRequest.BodyPublishers.ofString((form + ("csrf" to csrf)).entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }))
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun refusesConnections(port: Int) = assertFails { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 2_000) } }

    private fun eventually(what: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!what()) {
            assertTrue(System.currentTimeMillis() < deadline, "not in time")
            Thread.sleep(50)
        }
    }

    @Test fun withoutBothTrainsNothingOpensAndNothingIsAdded() {
        for ((b, d) in listOf(false to false, true to false, false to true)) {
            val data = Files.createTempDirectory("sf-data")
            val file = data.resolve("plugins/browser-remote/settings.json")
            Files.createDirectories(file.parent)
            val saved = """{"enabled":true,"name":"films.example.org","termsAccepted":1}"""
            Files.writeString(file, saved)
            val off = plugin(b, d)
            server(data, plugins(off)).use { s ->
                s.setupOwner()
                assertNull(off.service)
                assertEquals(404, s.page(ComputerPages.HOME).statusCode())
                assertFalse("browser-remote" in s.page("/").body())
                assertEquals(saved, file.readText())
                assertEquals(listOf("settings.json"), Files.list(file.parent).use { all -> all.map { it.fileName.toString() }.toList() })
            }
            assertTrue(off.storedData(file.parent, null).let { it.settings.isEmpty() && it.replaced.isEmpty() })
        }
        assertEquals(0, asked.get())
        assertTrue(acme.requests.isEmpty())
    }

    @Test fun nobodyIsContactedBeforeTheOwnerAcceptsAndTurnsItOn() = server().use { s ->
        s.setupOwner()
        runBlocking { service.look() }
        assertFalse(service.isOn)
        val page = s.page(ComputerPages.HOME)
        assertEquals(200, page.statusCode())
        assertContains(page.body(), ComputerPages.TERMS)
        assertContains(s.page("/").body(), ComputerPages.HOME)
        // Without accepting the terms nothing happens.
        val form = mapOf("name" to "films.example.org", "port" to "${freePort()}", "challenge" to "${freePort()}")
        assertEquals(200, s.page("${ComputerPages.HOME}/on", form).statusCode())
        assertFalse(service.isOn)
        assertEquals("browser.error.terms", service.turnOn("films.example.org", 9000, 9001, accepted = false))
        for (bad in listOf("", "localhost", "server.local", "nas", "192.168.1.5", "10.0.0.1", "127.0.0.1", "100.64.1.1", "fe80::1", "https://films.example.org", "a b.example.org", "999.1.1.1")) {
            assertEquals("browser.error.name", service.turnOn(bad, 9000, 9001, accepted = true), bad)
        }
        assertEquals("browser.error.ports", service.turnOn("films.example.org", 9000, 9000, accepted = true))
        runBlocking { service.look() }
        assertEquals(0, asked.get())
        assertTrue(acme.requests.isEmpty())
        assertNull(service.listeningOn)
        // A file that says on, without the acceptance, is not on.
        assertFalse(service.isOn)
    }

    @Test fun orderingByAcmeOpensThePortWithACertificateABrowserTrusts() = server().use { s ->
        s.setupOwner()
        on()
        assertNull(service.saved.error, service.saved.detail)
        assertEquals(1, asked.get())
        val order = acme.orders.single()
        assertEquals("films.example.org" to "dns", order.host to order.type)
        assertNull(order.profile)
        // The terms were accepted for the account, and no contact address was sent.
        assertEquals("true", acme.accounts.single()["termsOfServiceAgreed"].toString())
        assertNull(acme.accounts.single()["contact"])
        // The check port answered only the token, and is closed again.
        assertTrue(acme.strayStatuses.isNotEmpty() && acme.strayStatuses.all { it == 404 }, "${acme.strayStatuses}")
        assertNull(service.challenges.port)
        refusesConnections(challengePort)
        assertEquals(200, browser().send("/browser/sign-in").status)
        // The certificate's own name only: a browser refuses another name.
        assertFails { browser("other.example.org").certificate() }
        // Another look orders nothing.
        runBlocking { service.look() }
        assertEquals(1, asked.get())
        assertContains(s.page(ComputerPages.HOME).body(), "https://films.example.org")
    }

    @Test fun anInternetAddressGetsAShortLivedCertificate() = server().use { s ->
        s.setupOwner()
        on("203.0.113.7:8443")
        assertNull(service.saved.error, service.saved.detail)
        val order = acme.orders.single()
        assertEquals(Triple("203.0.113.7", "ip", "shortlived"), Triple(order.host, order.type, order.profile))
        assertEquals(200, browser("203.0.113.7").send("/browser/sign-in", headers = mapOf("Host" to "203.0.113.7:8443")).status)
        // IPv6 too, written as a browser shortens it.
        service.turnOff()
        now += 3_600_000
        on("[2400:cb00::1]")
        assertNull(service.saved.error, service.saved.detail)
        assertEquals("ip" to "shortlived", acme.orders.last().let { it.type to it.profile })
        val six = browser("2400:cb00::1")
        assertEquals(200, six.send("/browser/sign-in", headers = mapOf("Host" to "[2400:cb00::1]")).status)
        assertEquals(403, six.send("/browser/sign-in", headers = mapOf("Host" to "[2400:cb00::2]")).status)
    }

    @Test fun theCertificateRenewsUnattendedForAWeekWithoutEndingConnections() = server().use { s ->
        s.setupOwner()
        on()
        val started = now
        val first = browser().certificate()
        // A connection open across the renewals.
        val held = browser()
        held.connect().use { socket ->
            held.write(socket, "GET", "/browser/sign-in", emptyMap(), null, close = false)
            assertEquals(200, held.read(socket.getInputStream()).status)
            val seen = linkedSetOf(first.serialNumber)
            // Eight days, looked at every hour, with nobody doing anything.
            while (now - started < 8 * TestCa.DAY) {
                now += 3_600_000
                runBlocking { service.look() }
                assertNull(service.saved.error, service.saved.detail)
                val serving: X509Certificate = browser().certificate()
                serving.checkValidity(java.util.Date(now))
                seen += serving.serialNumber
            }
            // A 160-hour certificate is replaced once about 107 hours have passed.
            assertEquals(2, seen.size)
            assertEquals(2, asked.get())
            held.write(socket, "GET", "/browser/sign-in", emptyMap(), null, close = false)
            assertEquals(200, held.read(socket.getInputStream()).status)
        }
        assertEquals(1, acme.accounts.map { it.toString() }.distinct().size)
    }

    @Test fun aRestartServesTheKeptCertificateWithoutAskingAgain() {
        val data = Files.createTempDirectory("sf-data")
        val port = freePort()
        lateinit var serial: java.math.BigInteger
        server(data).use { s ->
            s.setupOwner()
            challengePort = freePort()
            assertNull(service.turnOn("films.example.org", port, challengePort, accepted = true))
            runBlocking { service.look() }
            serial = browser().certificate().serialNumber
        }
        refusesConnections(port)
        val again = plugin(checkMillis = 100)
        server(data, plugins(again)).use {
            eventually { again.service!!.listeningOn == port }
            assertEquals(serial, Browser(ca.trustingContext(), { port }).certificate().serialNumber)
        }
        assertEquals(1, asked.get())
    }

    @Test fun failuresWaitLongerAndAnExpiredCertificateClosesThePort() = server().use { s ->
        s.setupOwner()
        on()
        val port = service.listeningOn!!
        acme.refuses = true
        now += 108 * 3_600_000L
        runBlocking { service.look() }
        assertEquals("browser.error.authority", service.saved.error)
        assertEquals(1, service.saved.failures)
        assertEquals(2, asked.get())
        // The old certificate still serves.
        assertEquals(200, browser().send("/browser/sign-in").status)
        now += 59 * 60_000
        runBlocking { service.look() }
        assertEquals(2, asked.get())
        now += 2 * 60_000
        runBlocking { service.look() }
        assertEquals(3, asked.get())
        assertEquals(2 * 3_600_000L, service.saved.nextTry - now)
        assertEquals(12 * 3_600_000L, BrowserRemote.backoff(30))
        assertContains(s.page(ComputerPages.HOME).body(), "The check did not pass")
        // Turning it off and on does not ask sooner than a quarter of an hour after a failure.
        service.turnOff()
        assertNull(service.turnOn("films.example.org", port, challengePort, accepted = true))
        runBlocking { service.look() }
        assertEquals(3, asked.get())
        assertEquals(port, service.listeningOn)
        // Run out: the port closes.
        now += 60 * 3_600_000L
        runBlocking { service.look() }
        assertNull(service.listeningOn)
        refusesConnections(port)
        // And opens again by itself once the authority answers.
        acme.refuses = false
        now += 13 * 3_600_000L
        runBlocking { service.look() }
        assertNull(service.saved.error, service.saved.detail)
        assertEquals(port, service.listeningOn)
    }

    @Test fun aCertificateForAnotherKeyOrNameIsNotUsed() = server().use { s ->
        s.setupOwner()
        authority = CertificateAuthority { _, _, key, _, _ -> listOf(ca.issue("other.example.org", key.public, TestCa.DAY)) }
        on()
        assertEquals("browser.error.certificate", service.saved.error)
        assertNull(service.listeningOn)
        service.turnOff()
        authority = CertificateAuthority { name, _, _, _, _ -> listOf(ca.issue(name.host, KeyStorage.newKey().public, TestCa.DAY)) }
        now += 3_600_000
        on()
        assertEquals("browser.error.certificate", service.saved.error)
        assertNull(service.listeningOn)
    }

    @Test fun stopRemoteAccessClosesEverythingAndEndsAnOrderOnItsWay() = server().use { s ->
        s.setupOwner()
        on()
        val browserPort = service.listeningOn!!
        val nativePort = freePort()
        assertEquals(302, s.page("/plugins/remote-access/on", mapOf("port" to "$nativePort")).statusCode())
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", nativePort), 2_000) }
        val held = browser()
        val socket = held.connect()
        held.write(socket, "GET", "/browser/sign-in", emptyMap(), null, close = false)
        held.read(socket.getInputStream())
        // The dashboard's first page offers the one switch.
        assertContains(s.page("/").body(), "/remote/stop")
        assertEquals(302, s.page("/remote/stop", emptyMap()).statusCode())
        refusesConnections(browserPort)
        refusesConnections(nativePort)
        assertTrue(runCatching { socket.getInputStream().read() }.getOrDefault(-1) < 0)
        socket.close()
        assertFalse(service.isOn)
        assertFalse(s.server.remoteAccess!!.isOn)
        // The paired apps' page stops the browser's port too.
        now += 3_600_000
        on()
        assertEquals(302, s.page("/plugins/remote-access/off", emptyMap()).statusCode())
        assertFalse(service.isOn)
        assertNull(service.listeningOn)

        // While an order runs: the check port closes at once and the answer is ignored.
        val asking = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        authority = CertificateAuthority { _, _, _, _, _ ->
            asking.countDown()
            try {
                Thread.sleep(60_000)
            } catch (e: InterruptedException) {
                interrupted.countDown()
                throw e
            }
            error("not reached")
        }
        val waiting = plugin(checkMillis = 60_000)
        server(plugins = plugins(waiting)).use { second ->
            second.setupOwner()
            val check = freePort()
            assertNull(waiting.service!!.turnOn("films.example.org", freePort(), check, accepted = true))
            assertTrue(asking.await(10, TimeUnit.SECONDS))
            eventually { waiting.service!!.challenges.port == check }
            second.server.remoteAccess!!.turnOff()
            refusesConnections(check)
            assertTrue(interrupted.await(10, TimeUnit.SECONDS))
            assertFalse(waiting.service!!.isOn)
            assertNull(waiting.service!!.listeningOn)
            assertNull(waiting.service!!.saved.error)
        }
        // And for one the periodic look started, which goes on looking afterwards.
        val periodic = plugin(checkMillis = 100)
        val started = java.util.concurrent.Semaphore(0)
        val stopped = java.util.concurrent.Semaphore(0)
        authority = CertificateAuthority { _, _, _, _, _ ->
            started.release()
            try {
                Thread.sleep(60_000)
            } catch (e: InterruptedException) {
                stopped.release()
                throw e
            }
            error("not reached")
        }
        val data = Files.createTempDirectory("sf-data")
        val file = data.resolve("plugins/browser-remote/settings.json")
        Files.createDirectories(file.parent)
        Files.writeString(file, """{"enabled":true,"name":"films.example.org","port":${freePort()},"challengePort":${freePort()},"termsAccepted":1}""")
        server(data, plugins(periodic)).use { third ->
            assertTrue(started.tryAcquire(10, TimeUnit.SECONDS))
            third.server.remoteAccess!!.turnOff()
            assertTrue(stopped.tryAcquire(10, TimeUnit.SECONDS))
            // On again: the same periodic look orders again.
            now += 3_600_000
            third.setupOwner()
            assertNull(periodic.service!!.turnOn("films.example.org", freePort(), freePort(), accepted = true))
            assertTrue(started.tryAcquire(10, TimeUnit.SECONDS))
            periodic.service!!.turnOff()
        }
    }

    @Test fun onlyBrowsingAndPlayingAnswerThereAndOnlyForThatUsersLibraries() = server().use { s ->
        s.setupOwner()
        val films = mediaFolder("Shown (2001).mp4" to 300_000)
        Files.writeString(films.resolve("Shown (2001).en.srt"), "1\n00:00:00,500 --> 00:00:01,500\nNamaste\n")
        val shown = s.films("Films", folder = films)
        val private = s.films("Private", "Hidden (2002).mp4" to 1_000)
        val child = runBlocking { s.server.auth.addUser("child", "child-password") }
        assertEquals(200, s.send(UsersApi.user(child.id), "PUT", UserUpdate(libraries = listOf(shown)).json()).statusCode())
        val items = runBlocking { s.server.libraries.items(shown) + s.server.libraries.items(private) }
        val (item, hidden) = items.first().id to items.last().id
        val password = signIn("asha", child.id)
        on()

        val b = browser()
        assertEquals("/browser", b.send("/").header("Location"))
        assertEquals("/browser/sign-in", b.send("/browser").header("Location"))
        // The user's own password opens nothing here.
        assertEquals(401, b.signIn("child", "child-password").status)
        val signedIn = b.signIn("asha", password)
        assertEquals(302, signedIn.status)
        val cookie = signedIn.all("Set-Cookie").first { it.startsWith("__Host-sf_remote=") }
        for (part in listOf("Secure", "HttpOnly", "SameSite=Strict", "Path=/")) assertContains(cookie, part)
        assertFalse("Domain=" in cookie)

        val home = b.send("/browser")
        assertEquals(200, home.status)
        assertContains(home.body, "Films")
        assertFalse("Private" in home.body)
        assertContains(home.header("Content-Security-Policy")!!, "script-src 'nonce-")
        assertContains(b.send("/browser/library/$shown").body, "Shown")
        assertEquals(404, b.send("/browser/library/$private").status)
        assertEquals(404, b.send("/browser/watch/$hidden").status)
        val watch = b.send("/browser/watch/$item")
        assertContains(watch.body, "X-StreamFlix-CSRF")
        // No folder, home address or setting is on any page.
        for (page in listOf(home, b.send("/browser/library/$shown"), watch)) {
            for (secret in listOf(films.toString(), "192.168.1.20", "/plugins/browser-remote", "/devices", "/libraries")) {
                assertFalse(secret in page.body, secret)
            }
        }

        // Playing: the stream in ranges, details, subtitles.
        val part = b.send(ApiV1.stream(item), headers = mapOf("Range" to "bytes=100-199"))
        assertEquals(206, part.status)
        assertTrue(part.bytes.contentEquals(Files.readAllBytes(films.resolve("Shown (2001).mp4")).copyOfRange(100, 200)))
        assertEquals(200, b.send("${ApiV1.ITEMS}/$item/details").status)
        assertEquals(200, b.send("${SubtitlesApi.BASE}/items/$item").status)
        assertContains(b.send(SubtitlesApi.track(item, "file-0")).body, "Namaste")
        for (path in listOf(ApiV1.stream(hidden), "${ApiV1.ITEMS}/$hidden/details", "${ApiV1.ITEMS}/$hidden/image/poster", "${SubtitlesApi.BASE}/items/$hidden")) {
            assertEquals(404, b.send(path).status, path)
        }

        // A change needs this site's Origin and the sign-in's token.
        val playback = "${TranscodeApi.BASE}/items/$item/playback"
        val csrf = b.csrf()
        val json = mapOf("Content-Type" to "application/json", "X-StreamFlix-CSRF" to csrf)
        val ask = """{"profile":{"containers":["mp4"],"videoCodecs":["h264"],"audioCodecs":["aac"],"maxHeight":1080}}""".toByteArray()
        assertEquals(200, b.send(playback, "POST", json, ask).status)
        assertEquals(403, b.send(playback, "POST", json + ("X-StreamFlix-CSRF" to null), ask).status)
        assertEquals(403, b.send(playback, "POST", json + ("X-StreamFlix-CSRF" to "wrong"), ask).status)
        assertEquals(403, b.send(playback, "POST", json + ("Origin" to "https://evil.example.org"), ask).status)
        assertEquals(403, b.send(playback, "POST", json + ("Origin" to null), ask).status)
        assertEquals(403, b.send(playback, "POST", json + ("Origin" to "http://films.example.org"), ask).status)
        assertEquals(403, b.post("/browser/sign-out", mapOf("csrf" to "wrong")).status)
        assertEquals(403, b.send("/browser", headers = mapOf("Host" to "evil.example.org")).status)
        assertEquals(403, b.send("/browser", headers = mapOf("Host" to "127.0.0.1")).status)
    }

    @Test fun nothingElseExistsThere() = server().use { s ->
        s.setupOwner()
        val library = s.films("Films", "Shown (2001).mp4" to 1_000)
        val item = runBlocking { s.server.libraries.items(library).single().id }
        // Even the owner's own browser sign-in manages nothing.
        val password = signIn("boss", 1)
        val (_, credential) = runBlocking { s.server.auth.addDevice(1, "Phone") }
        on()
        val b = browser()
        assertEquals(302, b.signIn("boss", password).status)
        val csrf = b.csrf()
        val closed = listOf(
            "GET ${ApiV1.INFO}", "GET ${ApiV1.LIBRARIES}", "GET ${ApiV1.ITEMS}?library=$library", "GET ${ApiV1.ITEMS}/$item", "POST ${ApiV1.ITEMS}/$item/link",
            "POST ${ApiV1.SETUP}", "POST ${ApiV1.LOGIN}", "POST ${ApiV1.LOGOUT}", "POST ${ApiV1.LIBRARIES}", "DELETE ${ApiV1.LIBRARIES}/$library", "POST ${ApiV1.LIBRARIES}/$library/scan",
            "GET /setup", "POST /setup", "GET /login", "POST /login", "GET /admin", "GET /folders", "POST /libraries", "POST /server/name", "POST /devices/pair", "GET /devices/pin",
            "POST /remote/stop", "GET /library/$library", "GET /watch/$item", "GET /home-admin", "GET /plugins/users", "GET /plugins/remote-access", "GET ${ComputerPages.HOME}",
            "POST ${ComputerPages.HOME}/account", "GET ${EndpointsApi.BASE}", "POST ${PairingApi.START}", "POST ${PairingApi.FINISH}", "GET ${PairingApi.WINDOW}", "GET ${PairingApi.DEVICES}", "POST ${QrPairingApi.CHALLENGE}", "POST ${QrPairingApi.PROVE}",
            "GET ${UsersApi.BASE}", "GET ${ProfilesApi.BASE}", "GET ${TranscodeApi.BASE}/status", "GET /.well-known/acme-challenge/x", "GET /browser/%2e%2e/setup", "GET //api/v1/info",
        )
        // Fewer at a time than would lock this address out.
        closed.chunked(15).forEach { some ->
            for (route in some) {
                val (method, path) = route.split(' ')
                val answer = b.send(path, method, mapOf("X-StreamFlix-CSRF" to csrf))
                assertEquals(404, answer.status, route)
            }
        }
        // A paired device's credential and this computer's session are nothing here.
        val other = browser()
        for (token in listOf(credential, s.token!!)) {
            assertEquals(401, other.send(ApiV1.stream(item), headers = mapOf("Authorization" to "Bearer $token")).status)
        }
        other.cookies["sf_session"] = s.token!!
        assertEquals(401, other.send(ApiV1.stream(item)).status)
        assertEquals("/browser/sign-in", other.send("/browser").header("Location"))
        // A stream link's key opens nothing without a sign-in.
        assertEquals(401, other.send("${ApiV1.stream(item)}?key=anything").status)

        // The browser pages exist nowhere else, and the browser's cookie opens nothing elsewhere.
        val session = b.cookies.getValue("__Host-sf_remote")
        assertEquals(404, s.send("/browser").statusCode())
        assertEquals(404, s.send("/browser/sign-in").statusCode())
        assertEquals(404, s.networkSend(s.pinnedClient(), "/browser").statusCode())
        s.token = null
        assertEquals(401, s.send(ApiV1.stream(item), headers = mapOf("Cookie" to "__Host-sf_remote=$session")).statusCode())
        assertEquals(401, s.send(ApiV1.stream(item), headers = mapOf("Authorization" to "Bearer $session")).statusCode())
        assertEquals(404, s.networkSend(s.pinnedClient(), ComputerPages.HOME).statusCode())
    }

    @Test fun refusedRequestsLockAnAddressOut() = server().use { s ->
        s.setupOwner()
        on()
        val b = browser()
        repeat(RemoteLimits().failures) { assertEquals(404, b.send("/wp-login.php").status) }
        assertFails { b.send("/browser/sign-in") }
    }

    @Test fun conversionsBelongToOneSignInAndEndWithIt() {
        val ffmpeg = Ffmpeg.locate()
        if (ffmpeg.ffmpeg == null || ffmpeg.videoEncoder == null) return println("skipped: no FFmpeg")
        val folder = Files.createTempDirectory("sf-film")
        val film = folder.resolve("Clip (2003).mkv")
        val made = ProcessBuilder(
            ffmpeg.ffmpeg!!.path, "-v", "error", "-f", "lavfi", "-i", "testsrc=size=320x240:rate=25:duration=8", "-f", "lavfi", "-i", "sine=duration=8",
            "-c:v", ffmpeg.h264Encoder, *ffmpeg.videoEncoder!!.options.toTypedArray(), "-c:a", "aac", "-shortest", film.toString(),
        ).inheritIO().start()
        assertTrue(made.waitFor(60, TimeUnit.SECONDS) && made.exitValue() == 0)
        server(plugins = plugins(ffmpeg = ffmpeg)).use { s ->
            s.setupOwner()
            val library = s.films("Films", folder = folder)
            val item = runBlocking { s.server.libraries.items(library).single().id }
            val one = signIn("one", 1)
            val two = signIn("two", 1)
            on()
            val first = browser().apply { signIn("one", one) }
            val second = browser().apply { signIn("two", two) }
            fun start(b: Browser): PlaybackDecision {
                val answer = b.send(
                    "${TranscodeApi.BASE}/items/$item/playback", "POST", mapOf("Content-Type" to "application/json", "X-StreamFlix-CSRF" to b.csrf()),
                    """{"profile":{"containers":["mp4"],"videoCodecs":["h264"],"audioCodecs":["aac"],"maxHeight":1080}}""".toByteArray(),
                )
                assertEquals(200, answer.status, answer.body)
                return ApiV1.json.decodeFromString(answer.body)
            }
            val decision = start(first)
            assertNotEquals(PlayMethod.DIRECT, decision.method)
            assertContains(first.send(decision.path).body, "#EXTM3U")
            assertEquals(200, first.send(decision.path.replace("index.m3u8", "init.mp4")).status)
            assertEquals(200, first.send(decision.path.replace("index.m3u8", "seg_00000.m4s")).status)
            // Nobody else: not another sign-in, no sign-in, this computer or the home network.
            assertEquals(404, second.send(decision.path).status)
            assertEquals(401, browser().send(decision.path).status)
            assertEquals(404, s.send(decision.path).statusCode())
            assertEquals(404, s.networkSend(s.pinnedClient(), decision.path).statusCode())
            // A browser's conversion has no key: the sign-in's cookie is the only way.
            assertFalse('?' in decision.path, decision.path)
            val session = "${TranscodeApi.BASE}/sessions/${decision.sessionId}"
            assertEquals(204, second.send(session, "DELETE", mapOf("X-StreamFlix-CSRF" to second.csrf())).status)
            assertEquals(200, first.send(decision.path).status)
            assertEquals(204, s.send(session, "DELETE").statusCode())
            assertEquals(200, first.send(decision.path).status)
            // A removed sign-in: refused at once, and its conversion goes.
            accounts.remove(accounts.accounts.first { it.name == "one" }.id)
            assertEquals(401, first.send(decision.path).status)
            val files = s.dataDir.resolve("plugins/transcode/sessions/${decision.sessionId}")
            eventually { !files.exists() }
        }
    }

    @Test fun signInsAreMadeOnTheComputerStoredAsHashesAndEnd() {
        val data = Files.createTempDirectory("sf-data")
        server(data).use { s ->
            s.setupOwner()
            val child = runBlocking { s.server.auth.addUser("child", "child-password") }
            val page = s.page("${ComputerPages.HOME}/account", mapOf("name" to "asha", "user" to "${child.id}")).body()
            val password = Regex("<code>([a-z2-9]{5}(?:-[a-z2-9]{5}){3})</code>").find(page)!!.groupValues[1]
            // Shown once only.
            assertFalse(password in s.page(ComputerPages.HOME).body())
            val file = data.resolve("plugins/browser-remote/accounts.json")
            assertFalse(password in file.readText() || password.replace("-", "") in file.readText())
            assertContains(file.readText(), "pbkdf2")
            assertContains(s.page("${ComputerPages.HOME}/account", mapOf("name" to "ASHA", "user" to "${child.id}")).body(), "role=alert")
            on()
            val b = browser()
            // Typed without the hyphens and in capitals, as on a phone.
            assertEquals(302, b.signIn("Asha", password.replace("-", "").uppercase()).status)
            assertEquals(200, b.send("/browser").status)
            assertEquals(302, b.post("/browser/sign-out", mapOf("csrf" to b.csrf())).status)
            assertTrue("__Host-sf_remote" !in b.cookies)

            // A new password signs out at once, open connections too.
            b.signIn("asha", password)
            val socket = b.connect()
            b.write(socket, "GET", "/browser", emptyMap(), null, close = false)
            assertEquals(200, b.read(socket.getInputStream()).status)
            val id = accounts.accounts.single().id
            assertEquals(200, s.page("${ComputerPages.HOME}/account/$id/password", emptyMap()).statusCode())
            assertTrue(runCatching { socket.getInputStream().read() }.getOrDefault(-1) < 0)
            socket.close()
            assertEquals(302, b.send("/browser").status)
            assertEquals(401, b.signIn("asha", password).status)

            // Idle and absolute ends.
            val fresh = runBlocking { (accounts.newPasswordFor(id) as BrowserAccounts.Made.Done).password }
            b.signIn("asha", fresh)
            now += BrowserAccounts.IDLE_MILLIS - 1_000
            assertEquals(200, b.send("/browser").status)
            now += BrowserAccounts.IDLE_MILLIS
            assertEquals(302, b.send("/browser").status)
            b.signIn("asha", fresh)
            repeat(4) {
                now += BrowserAccounts.IDLE_MILLIS - 60_000
                b.send("/browser")
            }
            assertEquals(302, b.send("/browser").status)

            // A removed user's sign-in goes with them.
            b.signIn("asha", fresh)
            runBlocking { s.server.auth.removeUser(child.id) }
            assertTrue(accounts.accounts.isEmpty())
            assertEquals(302, b.send("/browser").status)
        }
    }

    @Test fun wrongPasswordsLockOutAndTheSignInPageNeedsItsToken() = server().use { s ->
        s.setupOwner()
        val password = signIn("asha", 1)
        on()
        val b = browser()
        val page = b.send("/browser/sign-in")
        assertEquals(403, b.post("/browser/sign-in", mapOf("name" to "asha", "password" to password)).status)
        assertEquals(403, b.post("/browser/sign-in", mapOf("csrf" to "wrong", "name" to "asha", "password" to password)).status)
        assertContains(page.all("Set-Cookie").first { it.startsWith("__Host-sf_remote_csrf=") }, "SameSite=Strict")
        repeat(BrowserAccounts.ATTEMPTS) { assertEquals(401, b.signIn(if (it % 2 == 0) "asha" else "nobody", "wrong").status) }
        assertEquals(429, b.signIn("asha", password).status)
        now += BrowserAccounts.LOCKOUT_MILLIS + 1
        // The next lockout of the same address is twice as long.
        repeat(BrowserAccounts.ATTEMPTS) { assertEquals(401, b.signIn("asha", "wrong").status) }
        now += BrowserAccounts.LOCKOUT_MILLIS + 1
        assertEquals(429, b.signIn("asha", password).status)
        now += BrowserAccounts.LOCKOUT_MILLIS
        assertEquals(302, b.signIn("asha", password).status)
        // And all addresses together within an hour.
        now += 2 * 3_600_000
        runBlocking {
            repeat(BrowserAccounts.ALL_ATTEMPTS_PER_HOUR) { assertEquals(BrowserAccounts.SignIn.Wrong, accounts.signIn("asha", "wrong", "198.51.100.$it")) }
            assertEquals(BrowserAccounts.SignIn.Locked, accounts.signIn("asha", password, "198.51.100.200"))
        }
    }

    @Test fun noCertificateIsAskedForUnlessTheNameLeadsHere() = server().use { s ->
        s.setupOwner()
        challengePort = freePort()
        val port = freePort()
        fun on(address: String = "") = service.turnOn("films.example.org", port, challengePort, accepted = true, address = address)
        fun look() = runBlocking { service.look() }
        assertEquals("browser.error.address", on("192.168.1.5"))
        assertEquals("browser.error.address", on("films.example.org"))

        // Not found, a home address, and another internet address than the one typed.
        resolves = emptyList()
        assertNull(on())
        look()
        assertEquals("browser.error.lookup", service.saved.error)
        resolves = listOf(literalAddress("192.168.1.20")!!)
        assertNull(on())
        look()
        assertEquals("browser.error.elsewhere", service.saved.error)
        resolves = listOf(literalAddress("93.184.215.14")!!)
        assertNull(on("151.101.1.69"))
        look()
        assertEquals("browser.error.elsewhere", service.saved.error)
        assertContains(service.saved.detail!!, "93.184.215.14")
        assertEquals(0, asked.get(), "the authority heard nothing")
        assertNull(service.listeningOn)
        assertEquals(0, service.saved.failures)
        assertContains(s.page(ComputerPages.HOME).body(), "doesn’t point to this server’s internet address")
        // Looked up again by itself, a little later: the name is right now.
        val before = lookedUp.size
        look()
        assertEquals(before, lookedUp.size, "not at once")
        resolves = listOf(literalAddress("151.101.1.69")!!)
        now += BrowserRemote.CHECK_SPACING
        look()
        assertEquals(1, asked.get())
        assertEquals(port, service.listeningOn)
        assertNull(service.saved.error)
        assertEquals(setOf("films.example.org"), lookedUp.toSet())
    }

    @Test fun theNameIsComparedWithWhatIsKnownHere() {
        val a = literalAddress("93.184.215.14")!!
        val b = literalAddress("151.101.1.69")!!
        val six = literalAddress("2400:1::5")!!
        val otherSix = literalAddress("2400:1::6")!!
        fun problem(found: List<InetAddress>, typed: InetAddress? = null, own: List<InetAddress> = emptyList(), name: String = "films.example.org") =
            nameProblem(CertName.parse(name)!!, typed, own) { found }?.error
        // Behind a router with nothing typed, any internet address may be it.
        assertNull(problem(listOf(a)))
        assertNull(problem(listOf(a), typed = a))
        assertEquals("browser.error.elsewhere", problem(listOf(a), typed = b))
        // Detected on an adapter, with nothing typed.
        assertNull(problem(listOf(six), own = listOf(six)))
        assertEquals("browser.error.elsewhere", problem(listOf(otherSix), own = listOf(six)))
        assertNull(problem(listOf(a, otherSix), own = listOf(six)), "the IPv4 address cannot be known here")
        assertEquals("browser.error.elsewhere", problem(listOf(a), own = listOf(b)))
        assertEquals("browser.error.lookup", nameProblem(CertName.parse("films.example.org")!!, null, emptyList()) { throw java.net.UnknownHostException(it) }?.error)
        // An address as the name is not looked up.
        val literal = CertName.parse("93.184.215.14")!!
        assertNull(nameProblem(literal, null, listOf(b)) { error("not looked up") })
        assertEquals("browser.error.elsewhere", nameProblem(literal, b, emptyList()) { error("not looked up") }?.error)
    }

    @Test fun theKeysAreKeptAsTheOtherSecretsAre() {
        val data = Files.createTempDirectory("sf-data")
        val store = FakeStore()
        val dir = data.resolve("plugins/browser-remote")
        val port = freePort()
        server(data, store = store).use { s ->
            s.setupOwner()
            challengePort = freePort()
            assertNull(service.turnOn("films.example.org", port, challengePort, accepted = true))
            runBlocking { service.look() }
            assertEquals(port, service.listeningOn)
            // Moved into the store: no key file stays.
            for (name in listOf(KeyStorage.ACCOUNT, KeyStorage.CERTIFICATE)) {
                assertTrue(dir.resolve("$name.sealed").exists(), name)
                assertFalse(dir.resolve(name).exists(), name)
            }
        }
        val second = plugin()
        server(data, plugins(second), store).use {
            runBlocking { second.service!!.look() }
            assertEquals(port, second.service!!.listeningOn)
            assertFalse(dir.resolve(KeyStorage.CERTIFICATE).exists())
        }
        // The store does not give the certificate's key: nothing is asked or replaced.
        val before = dir.resolve("${KeyStorage.CERTIFICATE}.sealed").readText()
        assertNotNull(store.entries.remove(before.lines()[1]))
        val third = plugin()
        server(data, plugins(third), store).use {
            runBlocking { third.service!!.look() }
            assertEquals("browser.error.key", third.service!!.saved.error)
            assertNull(third.service!!.listeningOn)
        }
        assertEquals(1, asked.get())
        assertEquals(before, dir.resolve("${KeyStorage.CERTIFICATE}.sealed").readText())

        val kept = browserRemote.storedData(dir, null)
        assertTrue(kept.replaced.containsAll(KeyStorage.FILES + "settings.json"))
        assertNull(kept.settings.single().read(false))
    }

    @Test fun theBrowsersCookiesAreNotLogged() {
        val line = LogRedaction.line("Cookie: __Host-sf_remote=abcdefgh12345; __Host-sf_remote_csrf=zzzzzzzz99999; __Host-sf_remote_dev=qqqq1111")
        for (secret in listOf("abcdefgh12345", "zzzzzzzz99999", "qqqq1111")) assertFalse(secret in line, line)
    }
}
