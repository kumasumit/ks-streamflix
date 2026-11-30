package com.ks.streamflix.plugins.remoteaccess

import com.ks.streamflix.api.ApiError
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.DevicePermissions
import com.ks.streamflix.api.DeviceProfile
import com.ks.streamflix.api.DiscoveryAnswer
import com.ks.streamflix.api.DiscoveryApi
import com.ks.streamflix.api.EndpointList
import com.ks.streamflix.api.EndpointsApi
import com.ks.streamflix.api.SignedEndpoints
import com.ks.streamflix.api.ItemList
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.MediaInfoApi
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.api.PlaybackDecision
import com.ks.streamflix.api.PlaybackMarksApi
import com.ks.streamflix.api.PlaybackRequest
import com.ks.streamflix.api.ProfileSelect
import com.ks.streamflix.api.ProfileSession
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.api.QrPairingApi
import com.ks.streamflix.api.StreamLink
import com.ks.streamflix.api.SubtitlesApi
import com.ks.streamflix.api.TmdbApi
import com.ks.streamflix.api.TranscodeApi
import com.ks.streamflix.api.UsersApi
import com.ks.streamflix.api.WatchStateApi
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.plugins.discovery.DiscoveryPlugin
import com.ks.streamflix.plugins.mediainfo.MediaInfoPlugin
import com.ks.streamflix.plugins.networkadmin.NetworkAdminPlugin
import com.ks.streamflix.plugins.photos.PhotosPlugin
import com.ks.streamflix.plugins.playbackmarks.PlaybackMarksPlugin
import com.ks.streamflix.plugins.qrpairing.QrPairingPlugin
import com.ks.streamflix.plugins.subtitles.SubtitlesPlugin
import com.ks.streamflix.plugins.transcode.TranscodePlugin
import com.ks.streamflix.plugins.users.UsersPlugin
import com.ks.streamflix.plugins.watchstate.WatchStatePlugin
import com.ks.streamflix.plugins.web.WebPlugin
import com.ks.streamflix.server.Measurement
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.domain.internetAddress
import com.ks.streamflix.server.domain.sharedAddress
import com.ks.streamflix.server.http.RemoteLimits
import com.ks.streamflix.server.mediaFolder
import com.ks.streamflix.server.pinnedContext
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.Signature
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import javax.net.ssl.SSLSocket
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Remote access (phase 2, train D; specs/remote-listener.md). Everything listens on loopback only. */
class RemoteAccessTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)
    private inline fun <reified T> T.json(): String = ApiV1.json.encodeToString(this)

    private var now = 1_800_000_000_000L
    private var ipv6 = emptyList<InetAddress>()
    private val remote = RemoteAccessPlugin(
        true, true, addresses = { listOf("192.168.1.20") }, ipv6 = { ipv6 }, interfaces = { emptyList() }, clock = { now },
    )

    private fun plugins(ffmpeg: Ffmpeg = Ffmpeg.locate(), transcode: TranscodePlugin = TranscodePlugin(ffmpeg)): List<ServerPlugin> = listOf(
        WebPlugin(trainA = true), WatchStatePlugin(), MediaInfoPlugin(ffmpeg), SubtitlesPlugin(ffmpeg), transcode, PhotosPlugin(ffmpeg),
        PlaybackMarksPlugin(ffmpeg, enabled = true), UsersPlugin(true, pinIterations = 1_000), QrPairingPlugin(true),
        NetworkAdminPlugin(true, iterations = 1_000), remote,
    )

    private fun server(
        data: Path = Files.createTempDirectory("sf-data"), plugins: List<ServerPlugin> = plugins(), limits: RemoteLimits = RemoteLimits(checkMillis = 500, failures = 20),
    ) = TestServer(data, plugins, trainD = true, remoteLimits = limits)

    /** Turns remote access on (any free port) and returns the port. */
    private fun open(): Int {
        assertNull(remote.service!!.turnOn(0))
        return remote.service!!.listeningOn!!
    }

    private class Device(val s: TestServer, val id: Long, val credential: String) {
        val client: HttpClient = s.pinnedClient()
        var session: String? = null

        fun request(url: String, method: String = "GET", body: String? = null, signed: Boolean = true, headers: Map<String, String> = emptyMap()): HttpRequest {
            val b = HttpRequest.newBuilder(URI(url))
            if (signed) {
                b.header("Authorization", "Bearer $credential")
                session?.let { b.header(ProfilesApi.SESSION_HEADER, it) }
            }
            headers.forEach(b::header)
            if (body != null) b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body))
            else b.method(method, HttpRequest.BodyPublishers.noBody())
            return b.build()
        }

        fun send(url: String, method: String = "GET", body: String? = null, signed: Boolean = true, headers: Map<String, String> = emptyMap()): HttpResponse<String> =
            client.send(request(url, method, body, signed, headers), HttpResponse.BodyHandlers.ofString())

        fun stream(url: String, signed: Boolean = true): InputStream {
            val response = client.send(request(url, signed = signed), HttpResponse.BodyHandlers.ofInputStream())
            assertEquals(200, response.statusCode())
            response.body().readNBytes(256 * 1024)
            return response.body()
        }
    }

    private fun TestServer.device(allowed: Boolean = true, name: String = "Phone"): Device {
        val (id, credential) = runBlocking { server.auth.addDevice(1, name) }
        val device = Device(this, id, credential)
        permit(device, allowed)
        device.session = device.send("$networkBase${ProfilesApi.session(1)}", "POST", ProfileSelect(null).json()).body().decode<ProfileSession>().token
        return device
    }

    private fun TestServer.permit(device: Device, allowed: Boolean) =
        assertEquals(204, send(ProfilesApi.devicePermissions(device.id), "PUT", DevicePermissions(null, allowed).json()).statusCode())

    private fun TestServer.films(vararg files: Pair<String, Int>) = runBlocking {
        val library = server.ensureLibrary("Films", LibraryKind.MOVIES, mediaFolder(*files).toString())
        server.libraries.scan(library.id)
        library.id
    }

    private fun HttpResponse<String>.code() = body().decode<ApiError>().code

    /**
     * Reads on until the stream ends or breaks, no faster than [bytesPerSecond] when given; returns
     * the bytes read and the time taken.
     */
    private fun drain(body: InputStream, bytesPerSecond: Long? = null): Pair<Long, Long> {
        val started = System.nanoTime()
        var read = 0L
        val buffer = ByteArray(64 * 1024)
        runCatching {
            while (true) {
                val n = body.read(buffer)
                if (n < 0) break
                read += n
                if (bytesPerSecond != null) {
                    val early = read * 1_000 / bytesPerSecond - (System.nanoTime() - started) / 1_000_000
                    if (early > 0) Thread.sleep(early)
                }
                check(System.nanoTime() - started < 20_000_000_000L) { "still streaming" }
            }
        }
        return read to (System.nanoTime() - started) / 1_000_000
    }

    private fun refusesConnections(port: Int) = assertFails { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 2_000) } }

    private fun freePort() = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

    /** The dashboard on this computer, as its administrator: a page, or a posted form. */
    private fun TestServer.page(path: String, form: Map<String, String>? = null): HttpResponse<String> {
        val csrf = "abcdefghijklmnopqrstuvwx"
        val headers = mapOf("Cookie" to "sf_session=$token; sf_csrf=$csrf") +
            if (form == null) emptyMap() else mapOf("Content-Type" to "application/x-www-form-urlencoded")
        val body = form?.let { (it + ("csrf" to csrf)).entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" } }
        val b = HttpRequest.newBuilder(URI("$base$path"))
        headers.forEach(b::header)
        if (body != null) b.POST(HttpRequest.BodyPublishers.ofString(body))
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString())
    }

    @Test fun withoutBothTrainsNothingOpensAndNothingIsAdded() {
        for ((b, d) in listOf(false to false, true to false, false to true)) {
            val data = Files.createTempDirectory("sf-data")
            // Even with a file that says on.
            val file = data.resolve("plugins/remote-access/settings.json")
            Files.createDirectories(file.parent)
            val port = freePort()
            Files.writeString(file, """{"enabled":true,"port":$port}""")
            val plugin = RemoteAccessPlugin(b, d)
            TestServer(data, listOf(WebPlugin(), UsersPlugin(b, pinIterations = 1_000), plugin), trainD = d).use { s ->
                s.setupOwner()
                assertNull(plugin.service, "B=$b D=$d")
                assertNull(s.server.remoteAccess)
                refusesConnections(port)
                assertEquals(404, s.page(RemotePages.HOME).statusCode())
                assertEquals(404, s.page("${RemotePages.HOME}/on", mapOf("port" to "$port")).statusCode())
                assertFalse("/remote/stop" in s.page("/").body())
                assertEquals(emptyList(), plugin.storedData(file.parent, null).replaced)
            }
            assertEquals("""{"enabled":true,"port":$port}""", file.readText())
        }
    }

    @Test fun offUntilTheAdministratorTurnsItOnAtTheServerComputer() {
        val data = Files.createTempDirectory("sf-data")
        val port = freePort()
        server(data).use { s ->
            s.setupOwner()
            val device = s.device()
            assertFalse(remote.service!!.isOn)
            assertNull(remote.service!!.listeningOn)
            assertEquals(s.ports.network + 2, remote.service!!.port)
            // Neither the home network nor a paired device reaches the switch.
            assertEquals(404, device.send("${s.networkBase}${RemotePages.HOME}").statusCode())
            assertEquals(404, device.send("${s.networkBase}${RemotePages.HOME}/on", "POST").statusCode())
            assertContains(s.page(RemotePages.HOME).body(), "Remote access is off")
            assertContains(s.page("/").body(), RemotePages.HOME)
            // A form without the token changes nothing.
            assertEquals(403, s.send("${RemotePages.HOME}/on", "POST", headers = mapOf("Content-Type" to "application/x-www-form-urlencoded")).statusCode())
            for (bad in listOf("80", "0", "x", "70000")) assertContains(s.page("${RemotePages.HOME}/on", mapOf("port" to bad)).body(), "1024")
            for (home in listOf(s.ports.local, s.ports.network)) assertContains(s.page("${RemotePages.HOME}/on", mapOf("port" to "$home")).body(), "couldn’t be opened")
            assertContains(s.page("${RemotePages.HOME}/on", mapOf("port" to "$port", "proxies" to "proxy.example")).body(), "16 IP addresses")
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { taken ->
                assertContains(s.page("${RemotePages.HOME}/on", mapOf("port" to "${taken.localPort}")).body(), "couldn’t be opened")
            }
            assertFalse(remote.service!!.isOn)
            refusesConnections(port)

            assertEquals(302, s.page("${RemotePages.HOME}/on", mapOf("port" to "$port")).statusCode())
            val on = s.page(RemotePages.HOME).body()
            assertContains(on, "192.168.1.20:$port")
            assertContains(on, "can’t tell from here")
            assertEquals(200, device.send("https://127.0.0.1:$port${ApiV1.INFO}").statusCode())
            // TLS with the server's key only: another key is refused, and plain HTTP gets nothing.
            assertFails { s.pinnedClient("0".repeat(64)).send(device.request("https://127.0.0.1:$port${ApiV1.INFO}"), HttpResponse.BodyHandlers.ofString()) }
            assertFails { s.http.send(device.request("http://127.0.0.1:$port${ApiV1.INFO}"), HttpResponse.BodyHandlers.ofString()) }
            // "Stop remote access" on the dashboard's first page.
            assertContains(s.page("/").body(), "/remote/stop")
            assertEquals(404, device.send("${s.networkBase}/remote/stop", "POST").statusCode())
            assertTrue(remote.service!!.isOn)
        }
        // Left on, it opens again at the next start.
        refusesConnections(port)
        server(data).use { s ->
            assertEquals(port, remote.service!!.listeningOn)
            s.token = s.server.ownerSession()
            assertEquals(302, s.page("/remote/stop", emptyMap()).statusCode())
            assertFalse(remote.service!!.isOn)
            assertFalse("/remote/stop" in s.page("/").body())
            refusesConnections(port)
        }
        server(data).use { assertNull(remote.service!!.listeningOn) }
        refusesConnections(port)
    }

    @Test fun onlyTheApiOfAnAllowedDeviceAnswers() = server(limits = RemoteLimits(failures = 1_000)).use { s ->
        s.setupOwner()
        s.films("Film.2020.mkv" to 4096)
        // Network administration is on, so its pages answer at home.
        s.page("/plugins/network-admin/passphrase", mapOf("passphrase" to "a long admin passphrase", "again" to "a long admin passphrase"))
        s.page("/plugins/network-admin/on", emptyMap())
        val device = s.device()
        assertEquals(200, device.send("${s.networkBase}/home-admin").statusCode())
        val port = open()
        val far = "https://127.0.0.1:$port"

        val link = device.send("$far${ApiV1.item(1)}/link", "POST").body().decode<StreamLink>().path
        val allowed = listOf(
            ApiV1.INFO, ApiV1.LIBRARIES, "${ApiV1.LIBRARIES}/1", "${ApiV1.ITEMS}?library=1", ApiV1.item(1), "${ApiV1.item(1)}/details",
            ApiV1.stream(1), ProfilesApi.BASE, WatchStateApi.CONTINUE, WatchStateApi.progress(1), SubtitlesApi.list(1),
            PlaybackMarksApi.item(1), PhotosApi.ALBUMS, PhotosApi.MONTHS,
        )
        allowed.forEach { assertEquals(200, device.send("$far$it").statusCode(), it) }
        // A player with the link alone.
        assertEquals(200, device.send("$far$link", signed = false).statusCode())
        assertEquals(200, device.send("$far${WatchStateApi.watched(1)}", "POST", """{"watched":true}""").statusCode())

        val token = s.server.dashboardLink().substringAfter("t=")
        val refused = listOf(
            "GET /", "GET /setup", "POST /setup", "GET /login", "POST /login", "GET /admin?t=$token", "GET /lang?set=hi", "GET /folders",
            "POST /libraries", "GET /library/1", "GET /watch/1", "GET /devices/pin", "POST /devices/pair", "POST /server/name", "POST /remote/stop",
            "GET /plugins/remote-access", "POST /plugins/remote-access/off", "GET /plugins/users", "POST /plugins/users/device",
            "GET /plugins/network-admin", "GET /home-admin", "POST /home-admin/signin", "GET /devices/qr",
            "POST ${QrPairingApi.CHALLENGE}", "POST ${QrPairingApi.PROVE}",
            "POST ${PairingApi.START}", "POST ${PairingApi.FINISH}", "POST ${PairingApi.WINDOW}", "GET ${PairingApi.WINDOW}",
            "GET ${PairingApi.DEVICES}", "DELETE ${PairingApi.DEVICES}/${device.id}",
            "POST ${ApiV1.SETUP}", "POST ${ApiV1.LOGIN}", "POST ${ApiV1.LOGOUT}", "POST ${ApiV1.LIBRARIES}", "DELETE ${ApiV1.LIBRARIES}/1",
            "POST ${ApiV1.libraryScan(1)}", "GET ${UsersApi.BASE}", "POST ${UsersApi.BASE}", "PUT ${UsersApi.ME_PASSWORD}", "PUT ${UsersApi.user(1)}",
            "PUT ${ProfilesApi.pin(1)}", "PUT ${ProfilesApi.device(device.id)}", "PUT ${ProfilesApi.deviceName(device.id)}",
            "PUT ${ProfilesApi.devicePermissions(device.id)}", "GET ${TmdbApi.SETTINGS}", "POST ${PhotosApi.ALBUMS}", "DELETE ${PhotosApi.album(1)}",
            "GET ${TranscodeApi.STATUS}", "GET ${MediaInfoApi.STATUS}", "GET ${ApiV1.BASE}/%69nfo", "GET ${ApiV1.BASE}//info",
        )
        refused.forEach {
            val (method, path) = it.split(' ', limit = 2)
            val answer = device.send("$far$path", method, if (method == "GET") null else "{}")
            assertEquals(404, answer.statusCode(), "$it: ${answer.body()}")
        }
        // The dashboard's single-use token was not spent from outside.
        assertEquals(302, s.page("/admin?t=$token").statusCode())
        // Nothing of that was done.
        assertEquals(200, s.send("${ApiV1.LIBRARIES}/1").statusCode())
        assertEquals(200, device.send("${s.networkBase}${ApiV1.INFO}").statusCode())
    }

    @Test fun onlyPairedDevicesAllowedToConnectRemotelyAreAnswered() = server().use { s ->
        s.setupOwner()
        s.films("Film.2020.mkv" to 4096)
        val allowed = s.device()
        val home = s.device(allowed = false, name = "Home only")
        val port = open()
        val far = "https://127.0.0.1:$port"
        // No credential, a wrong one, and a session of the server computer: all refused, the info too.
        for (headers in listOf(emptyMap(), mapOf("Authorization" to "Bearer ${allowed.credential}x"), mapOf("Authorization" to "Bearer ${s.token}"), mapOf("Cookie" to "sf_session=${s.token}"))) {
            assertEquals(401, allowed.send("$far${ApiV1.INFO}", signed = false, headers = headers).statusCode(), "$headers")
        }
        val no = home.send("$far${ApiV1.LIBRARIES}")
        assertEquals(403, no.statusCode())
        assertEquals("remote.error.notAllowed", no.code())
        assertEquals(403, home.send("$far${ProfilesApi.session(1)}", "POST", ProfileSelect(null).json()).statusCode())
        // Its stream link works at home and not from outside, with or without another's credential.
        val link = home.send("${s.networkBase}${ApiV1.item(1)}/link", "POST").body().decode<StreamLink>().path
        assertEquals(200, home.send("${s.networkBase}$link", signed = false).statusCode())
        assertEquals(403, home.send("$far$link", signed = false).statusCode())
        assertEquals(403, allowed.send("$far$link").statusCode())
        assertEquals(200, allowed.send("$far${ApiV1.LIBRARIES}").statusCode())
        // Asked again on every request.
        s.permit(allowed, false)
        assertEquals(403, allowed.send("$far${ApiV1.LIBRARIES}").statusCode())
        s.permit(allowed, true)
        assertEquals(200, allowed.send("$far${ApiV1.LIBRARIES}").statusCode())
        runBlocking { s.server.auth.revokeDevice(allowed.id) }
        assertEquals(401, allowed.send("$far${ApiV1.LIBRARIES}").statusCode())
    }

    // ---- Signed addresses, the checks and the test from outside (specs/endpoints.md) ---------------

    private fun HttpResponse<String>.signed(s: TestServer): EndpointList {
        assertEquals(200, statusCode(), body())
        val signed = body().decode<SignedEndpoints>()
        val base64 = Base64.getDecoder()
        assertTrue(base64.decode(signed.publicKey).contentEquals(s.server.identity.certificate.publicKey.encoded))
        val holds = Signature.getInstance("SHA256withECDSA").run {
            initVerify(s.server.identity.certificate.publicKey)
            update((EndpointsApi.SIGNED_PREFIX + signed.payload).toByteArray())
            verify(base64.decode(signed.signature))
        }
        assertTrue(holds, "signed with the server's key")
        return signed.payload.decode()
    }

    @Test fun theSignedListNamesAddressesFromOutsideOnlyWhileOnAndForAllowedDevices() = server().use { s ->
        s.setupOwner()
        val allowed = s.device()
        val homeOnly = s.device(allowed = false, name = "Home only")
        val at = "${s.networkBase}${EndpointsApi.BASE}"
        val off = allowed.send(at).signed(s)
        assertEquals(s.server.identity.id, off.serverId)
        assertEquals(listOf("192.168.1.20:${s.ports.network}"), off.home)
        assertEquals(emptyList(), off.remote)
        assertEquals(now, off.issuedAt)
        assertEquals(now + EndpointsApi.LIFETIME_MILLIS, off.expiresAt)

        ipv6 = listOf(InetAddress.getByName("2400:1111::5"))
        assertEquals("remote.error.address", remote.service!!.setAddresses("https://home.example.org/", ""))
        assertNull(remote.service!!.setAddresses("home.example.org:9000", ""))
        // Still off: a typed address is not given out.
        assertEquals(emptyList(), allowed.send(at).signed(s).remote)
        val port = open()
        val on = allowed.send(at).signed(s)
        assertTrue(on.sequence > off.sequence, "every later list is higher, even at the same time")
        // IPv6 only where the port is open for it, which on 127.0.0.1 it is not.
        assertEquals(listOf("home.example.org:9000"), on.remote)
        assertEquals(emptyList(), homeOnly.send(at).signed(s).remote)
        // Asked from outside: the same, and only for an allowed device.
        assertEquals(on.remote, allowed.send("https://127.0.0.1:$port${EndpointsApi.BASE}").signed(s).remote)
        assertEquals(403, homeOnly.send("https://127.0.0.1:$port${EndpointsApi.BASE}").statusCode())
        assertNull(remote.service!!.setAddresses("", ""))
        assertEquals(emptyList(), allowed.send(at).signed(s).remote)
        remote.service!!.turnOff()
        assertEquals(emptyList(), allowed.send(at).signed(s).remote)
    }

    @Test fun noBrowserGetsTheAddresses() = server().use { s ->
        s.setupOwner()
        val device = s.device()
        val port = open()
        for (base in listOf(s.networkBase, "https://127.0.0.1:$port")) {
            val cookies = listOf(mapOf("Cookie" to "sf_session=${s.token}"), mapOf("Cookie" to "sf_session=${device.credential}"), mapOf("Authorization" to "Bearer ${s.token}"), emptyMap())
            for (headers in cookies) {
                val answer = device.send("$base${EndpointsApi.BASE}", signed = false, headers = headers)
                assertEquals(401, answer.statusCode(), "$headers: ${answer.body()}")
                assertFalse("192.168.1.20" in answer.body())
            }
        }
        // Nor on this computer, as its signed-in owner.
        assertEquals(401, s.send(EndpointsApi.BASE).statusCode())
    }

    @Test fun verifiedOnlyOnceAnAllowedDeviceCameInFromTheInternet() {
        val data = Files.createTempDirectory("sf-data")
        server(data).use { s ->
            s.setupOwner()
            val device = s.device()
            val homeOnly = s.device(allowed = false, name = "Home only")
            // A reverse proxy on this computer stands in for the router: it names the caller.
            assertNull(remote.service!!.turnOn(0, "127.0.0.1"))
            assertNull(remote.service!!.setAddresses("93.184.216.34", "93.184.216.34"))
            val port = remote.service!!.listeningOn!!
            fun from(who: Device, address: String?) = who.send(
                "https://127.0.0.1:$port${ApiV1.LIBRARIES}", headers = address?.let { mapOf("X-Forwarded-For" to it) }.orEmpty(),
            ).statusCode()
            fun page() = s.page(RemotePages.HOME).body()
            // This computer, the home network, a provider's shared range, and the home's own public address (a router looping back).
            for (address in listOf(null, "192.168.1.30", "100.72.0.9", "fd00::9", "93.184.216.34")) {
                assertEquals(200, from(device, address))
                assertNull(remote.service!!.verifiedAt, "$address")
            }
            // From the internet, but refused: not allowed, no credential, an unlisted route.
            assertEquals(403, from(homeOnly, "151.101.1.69"))
            assertEquals(401, device.send("https://127.0.0.1:$port${ApiV1.LIBRARIES}", signed = false, headers = mapOf("X-Forwarded-For" to "151.101.1.69")).statusCode())
            assertEquals(404, device.send("https://127.0.0.1:$port${ApiV1.SETUP}", headers = mapOf("X-Forwarded-For" to "151.101.1.69")).statusCode())
            assertNull(remote.service!!.verifiedAt)
            assertContains(page(), "Not verified yet")

            assertEquals(200, from(device, "151.101.1.69"))
            assertEquals(now, remote.service!!.verifiedAt)
            val verified = page()
            assertContains(verified, "Verified on ${DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()))}")
            assertFalse("Not verified yet" in verified)
            // Where the caller came from is not kept.
            assertFalse("151.101.1.69" in data.resolve("plugins/remote-access/settings.json").readText())

            // Stopped, the page claims nothing; on again with the same port and address, the date is back.
            remote.service!!.turnOff()
            assertContains(page(), "Not verified yet")
            assertNull(remote.service!!.turnOn(port, "127.0.0.1"))
            assertEquals(now, remote.service!!.verifiedAt)
            // Another public address, or another port, has to be verified again.
            assertNull(remote.service!!.setAddresses("93.184.216.35", ""))
            assertNull(remote.service!!.verifiedAt)
            now += 1_000
            assertEquals(200, from(device, "151.101.1.69"))
            assertNotNull(remote.service!!.verifiedAt)
            assertNull(remote.service!!.turnOn(0, "127.0.0.1"))
            assertNull(remote.service!!.verifiedAt)
        }
    }

    @Test fun theWizardSavesTheAddressAndWarnsWithoutClaimingItWorks() = server().use { s ->
        s.setupOwner()
        s.device()
        fun save(address: String, router: String) = s.page("${RemotePages.HOME}/address", mapOf("address" to address, "router" to router))
        assertContains(s.page(RemotePages.HOME).body(), "UPnP")
        assertContains(save("home example", "").body(), "Enter a name or an IP address")
        assertContains(save("home.example.org", "router").body(), "address as numbers")
        assertEquals(302, save("home.example.org", "100.80.1.2").statusCode())
        val page = s.page(RemotePages.HOME).body()
        assertContains(page, "home.example.org")
        assertContains(page, "CGNAT (the router")
        assertContains(page, "Not verified yet")
        assertContains(page, "can’t tell from here")
        assertEquals(302, save("home.example.org", "10.0.0.2").statusCode())
        assertContains(s.page(RemotePages.HOME).body(), "address is private")
    }

    @Test fun thePublicAddressIsANameOrAnAddressWithAnOptionalPort() {
        for ((typed, endpoint) in listOf(
            "home.example.org" to "home.example.org:8744", " Home.Example.org. " to "Home.Example.org:8744", "home.example.org:443" to "home.example.org:443",
            "203.0.113.7" to "203.0.113.7:8744", "203.0.113.7:9000" to "203.0.113.7:9000", "2400:1::5" to "[2400:1::5]:8744", "[2400:1::5]:443" to "[2400:1::5]:443",
        )) assertEquals(endpoint, PublicAddress.parse(typed)?.endpoint(8744), typed)
        for (typed in listOf("", "https://home.example.org", "home.example.org/path", "user@home.example.org", "home example", "300.1.1.1", "1.2.3", "host:", "host:0", "host:70000", "host:x", "[203.0.113.7]:1", "-a.example", "2400::zz")) {
            assertNull(PublicAddress.parse(typed), typed)
        }
    }

    @Test fun theChecksUseOnlyWhatIsTypedAndThisComputersAdapters() {
        fun at(text: String) = InetAddress.getByName(text)
        fun keys(public: String?, router: String?, interfaces: List<String> = emptyList(), six: List<String> = emptyList(), open: Boolean = false) =
            reachFindings(public?.let(PublicAddress::parse), router?.let(::at), interfaces.map(::at), six.map(::at), open).map { it.key.removePrefix("remote.check.") }
        assertEquals(listOf("noAddress", "noRouter", "noIpv6"), keys(null, null))
        assertEquals(listOf("name", "cgnat", "noIpv6"), keys("home.example.org", "100.64.0.1"))
        assertEquals(listOf("publicShared", "doubleNat", "computerShared", "noIpv6"), keys("100.127.0.1", "192.168.0.2", listOf("100.100.1.1")))
        assertEquals(listOf("publicPrivate", "routerPublic", "noIpv6"), keys("192.168.1.2", "93.184.216.34"))
        assertEquals(listOf("differs", "ipv6Closed"), keys("93.184.216.34", "93.184.216.35", six = listOf("2400:1::5")))
        assertEquals(listOf("routerPublic", "ipv6"), keys("93.184.216.34", "93.184.216.34", six = listOf("2400:1::5"), open = true))
        // Just outside the shared range.
        assertFalse(sharedAddress(at("100.128.0.1")) || sharedAddress(at("100.63.255.255")))
        for (home in listOf("127.0.0.1", "10.1.1.1", "172.16.0.1", "192.168.1.1", "169.254.1.1", "100.64.0.1", "0.0.0.0", "255.255.255.255", "::1", "fe80::1", "fd00::1", "2001:db8::1", "2002:c000:204::1")) {
            assertFalse(internetAddress(at(home)), home)
        }
        // This computer's own IPv6 network is home.
        assertFalse(fromInternet(at("2400:1::99"), emptyList(), listOf(at("2400:1::5"))))
        assertTrue(fromInternet(at("2400:2::99"), emptyList(), listOf(at("2400:1::5"))))
    }

    @Test fun thePortAlsoAnswersOnIpv6() {
        val loopback = runCatching { ServerSocket(0, 1, InetAddress.getByName("::1")).use { } }
        if (loopback.isFailure) return println("IPv6 loopback not available: not tested")
        ipv6 = listOf(InetAddress.getByName("2400:1::5"))
        TestServer(plugins = plugins(), trainD = true, host = "::1").use { s ->
            s.setupOwner()
            val (_, credential) = runBlocking { s.server.auth.addDevice(1, "Phone") }
            val id = runBlocking { s.server.auth.devices() }.single().id
            assertEquals(204, s.send(ProfilesApi.devicePermissions(id), "PUT", DevicePermissions(null, true).json()).statusCode())
            val port = open()
            val client = s.pinnedClient()
            val request = HttpRequest.newBuilder(URI("https://[::1]:$port${EndpointsApi.BASE}")).header("Authorization", "Bearer $credential").build()
            val answer = client.send(request, HttpResponse.BodyHandlers.ofString())
            assertEquals(listOf("[2400:1:0:0:0:0:0:5]:$port"), answer.signed(s).remote)
        }
    }

    private fun cutWhileHomePlaysOn(name: String, cut: (TestServer, Device) -> Unit) {
        server().use { s ->
            s.setupOwner()
            val size = 64 * 1024 * 1024
            s.films("Big.Film.2020.mkv" to size)
            val device = s.device()
            val port = open()
            val far = "https://127.0.0.1:$port"
            val link = device.send("$far${ApiV1.item(1)}/link", "POST").body().decode<StreamLink>().path
            val away = listOf(device.stream("$far${ApiV1.stream(1)}"), device.stream("$far$link", signed = false))
            val home = device.stream("${s.networkBase}${ApiV1.stream(1)}")
            val started = System.nanoTime()
            cut(s, device)
            away.forEach {
                // Slowly, so the whole film would take longer than the limit: a fast loopback must
                // not finish the transfer before the permission is checked again.
                val (read, _) = drain(it, bytesPerSecond = size / 18L)
                assertTrue(read < size - 1024 * 1024, "the remote stream was cut, not finished (read $read bytes)")
            }
            val millis = (System.nanoTime() - started) / 1_000_000
            Measurement.record("remote.$name", "$millis ms")
            assertTrue(millis < 15_000, "ended within 15 s ($millis ms)")
            assertEquals((size - 256 * 1024).toLong(), drain(home).first, "playback at home went on to the end")
            assertEquals(200, device.send("${s.networkBase}${ApiV1.LIBRARIES}").statusCode())
        }
    }

    @Test fun revokingADeviceEndsItsOpenRemoteStreamsWithin15Seconds() = server().use { s ->
        s.setupOwner()
        val size = 64 * 1024 * 1024
        s.films("Big.Film.2020.mkv" to size)
        val device = s.device()
        val port = open()
        val far = "https://127.0.0.1:$port"
        val link = device.send("$far${ApiV1.item(1)}/link", "POST").body().decode<StreamLink>().path
        val away = listOf(device.stream("$far${ApiV1.stream(1)}"), device.stream("$far$link", signed = false))
        val started = System.nanoTime()
        runBlocking { s.server.auth.revokeDevice(device.id) }
        away.forEach {
            val (read, _) = drain(it, bytesPerSecond = size / 18L)
            assertTrue(read < size - 1024 * 1024, "the remote stream was cut, not finished (read $read bytes)")
        }
        val millis = (System.nanoTime() - started) / 1_000_000
        Measurement.record("remote.revoked", "$millis ms")
        assertTrue(millis < 15_000, "ended within 15 s ($millis ms)")
        assertEquals(401, device.send("$far${ApiV1.LIBRARIES}").statusCode())
        // Its link is refused too: no device may use it from outside any more.
        assertEquals(403, device.send("$far$link", signed = false).statusCode())
    }

    @Test fun stopRemoteAccessEndsRemoteStreamsWithin15SecondsAndHomePlaysOn() = cutWhileHomePlaysOn("stopped") { _, _ ->
        val port = remote.service!!.listeningOn!!
        // What the menu bar and tray item calls.
        remote.service!!.turnOff()
        refusesConnections(port)
    }

    @Test fun takingRemoteAccessFromADeviceEndsItsRemoteStreams() = cutWhileHomePlaysOn("deviceNotAllowed") { s, device -> s.permit(device, false) }

    /** A TLS connection of its own, as any caller on the internet could make. */
    private fun tls(port: Int, id: String): SSLSocket =
        (pinnedContext(id).socketFactory.createSocket("127.0.0.1", port) as SSLSocket).apply { soTimeout = 10_000 }

    /** True once the server has closed [socket]; false when it is still open after [millis]. */
    private fun closedWithin(socket: Socket, millis: Int): Boolean {
        socket.soTimeout = millis
        return try {
            while (socket.getInputStream().read() >= 0) Unit
            true
        } catch (_: java.net.SocketTimeoutException) {
            false
        } catch (_: java.io.IOException) {
            true
        }
    }

    @Test fun connectionsAreLimitedAndOnesThatShowNothingAreClosed() = server(limits = RemoteLimits(perAddress = 3, admitMillis = 1_500)).use { s ->
        s.setupOwner()
        val device = s.device()
        val port = open()
        // Three silent connections, not even TLS, from one address; a fourth is closed at once.
        val silent = List(3) { Socket("127.0.0.1", port) }
        Socket("127.0.0.1", port).use { assertTrue(closedWithin(it, 1_000), "over the limit of one address") }
        silent.forEach { assertTrue(closedWithin(it, 5_000), "closed without an accepted request"); it.close() }
        // A request sent a byte at a time does not keep a connection either.
        tls(port, s.server.identity.id).use { socket ->
            val started = System.nanoTime()
            runCatching {
                for (c in "GET ${ApiV1.INFO} HTTP/1.1\r\nHost: x\r\n") {
                    socket.outputStream.write(c.code); socket.outputStream.flush(); Thread.sleep(200)
                }
            }
            assertTrue(closedWithin(socket, 3_000))
            assertTrue(System.nanoTime() - started < 15_000_000_000L)
        }
        // An accepted request keeps its connection past that time.
        tls(port, s.server.identity.id).use { socket ->
            socket.outputStream.write("GET ${ApiV1.INFO} HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer ${device.credential}\r\n\r\n".toByteArray())
            val first = ByteArray(15).also { socket.inputStream.readNBytes(it, 0, it.size) }
            assertEquals("HTTP/1.1 200 OK", String(first))
            assertFalse(closedWithin(socket, 2_500))
        }
        fun raw(request: String): String = tls(port, s.server.identity.id).use { socket ->
            socket.outputStream.write(request.toByteArray())
            runCatching { String(socket.inputStream.readNBytes(64)) }.getOrDefault("")
        }
        val path = "${ApiV1.item(1)}/link"
        val auth = "Authorization: Bearer ${device.credential}\r\n"
        assertContains(raw("POST $path HTTP/1.1\r\nHost: x\r\n${auth}Content-Length: 10000000\r\n\r\n"), " 413 ")
        assertContains(raw("POST $path HTTP/1.1\r\nHost: x\r\n${auth}Transfer-Encoding: chunked\r\n\r\n0\r\n\r\n"), " 413 ")
        // Over-long request lines and headers get no answer from any route.
        for (request in listOf("GET /${"a".repeat(8_000)} HTTP/1.1\r\n\r\n", "GET / HTTP/1.1\r\nX: ${"a".repeat(20_000)}\r\n\r\n")) {
            assertFalse(" 200 " in raw(request))
        }
    }

    @Test fun refusedRequestsLockTheCallerOutAndForwardedHeadersCountOnlyFromATrustedProxy() = server(limits = RemoteLimits(failures = 3)).use { s ->
        s.setupOwner()
        val device = s.device()
        var port = open()
        fun get(forwarded: String?, credential: String): Int = runCatching {
            val headers = mapOf("Authorization" to "Bearer $credential") + listOfNotNull(forwarded?.let { "X-Forwarded-For" to it })
            s.pinnedClient().send(device.request("https://127.0.0.1:$port${ApiV1.INFO}", signed = false, headers = headers), HttpResponse.BodyHandlers.discarding()).statusCode()
        }.getOrDefault(0)
        // No proxy is trusted by default: a new header each time changes nothing.
        repeat(3) { assertEquals(401, get("203.0.113.$it", "sfd1.99.wrong")) }
        // Locked out: new connections are closed at once, even with a good credential.
        assertEquals(0, get("203.0.113.9", device.credential))
        // The home network is not affected.
        assertEquals(200, device.send("${s.networkBase}${ApiV1.INFO}").statusCode())

        // Behind a trusted proxy each caller is counted apart; the last untrusted address counts.
        server(limits = RemoteLimits(failures = 3)).use { t ->
            t.setupOwner()
            val other = t.device()
            assertNull(remote.service!!.turnOn(0, "127.0.0.1"))
            port = remote.service!!.listeningOn!!
            fun via(forwarded: String, credential: String) = t.pinnedClient().send(
                other.request("https://127.0.0.1:$port${ApiV1.INFO}", signed = false, headers = mapOf("Authorization" to "Bearer $credential", "X-Forwarded-For" to forwarded)),
                HttpResponse.BodyHandlers.discarding(),
            ).statusCode()
            repeat(3) { assertEquals(401, via("198.51.100.$it, 203.0.113.5", "sfd1.99.wrong")) }
            assertEquals(429, via("203.0.113.5", other.credential))
            assertEquals(200, via("203.0.113.6", other.credential))
            // The header allows nothing: it is only for counting.
            assertEquals(401, via("127.0.0.1", "sfd1.99.wrong"))
        }
    }

    @Test fun requestsFromOneAddressAreCapped() = server(limits = RemoteLimits(requestsPerMinute = 5)).use { s ->
        s.setupOwner()
        val device = s.device()
        val port = open()
        val statuses = List(7) { device.send("https://127.0.0.1:$port${ApiV1.INFO}").statusCode() }
        assertEquals(listOf(200, 200, 200, 200, 200, 429, 429), statuses)
    }

    @Test fun discoveryNeverNamesTheRemotePort() {
        val discovery = DiscoveryPlugin(0)
        server(plugins = plugins() + discovery).use { s ->
            s.setupOwner()
            val port = open()
            fun ask(udp: Int): DiscoveryAnswer? = DatagramSocket().use { socket ->
                socket.soTimeout = 1_000
                val question = DiscoveryApi.QUESTION.toByteArray()
                socket.send(DatagramPacket(question, question.size, InetAddress.getLoopbackAddress(), udp))
                runCatching {
                    val packet = DatagramPacket(ByteArray(1024), 1024).also(socket::receive)
                    String(packet.data, 0, packet.length).decode<DiscoveryAnswer>()
                }.getOrNull()
            }
            assertEquals(s.ports.network, assertNotNull(ask(discovery.boundPort)).port)
            assertNull(ask(port), "nothing answers discovery on the remote port")
        }
    }

    @Test fun conversionsWorkAwayFromHomeAndStopWithRemoteAccess() {
        val ff = Ffmpeg.locate()
        if (ff.ffmpeg == null || ff.ffprobe == null) return
        val media = Files.createTempDirectory("sf-media")
        runBlocking {
            ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25", "-t", "8", "-c:v", "mpeg4", "-y", media.resolve("Film (2020).mkv").toString()))
        }
        val transcode = TranscodePlugin(ff)
        server(plugins = plugins(ff, transcode)).use { s ->
            s.setupOwner()
            runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }
            val item = s.send("${ApiV1.ITEMS}?library=1").body().decode<ItemList>().items.single()
            val device = s.device()
            val home = s.device(allowed = false, name = "Home only")
            val far = "https://127.0.0.1:${open()}"
            val ask = PlaybackRequest(DeviceProfile(listOf("mp4"), listOf("h264"), listOf("aac"))).json()
            fun play(d: Device, at: String) = d.send("$at${TranscodeApi.playback(item.id)}", "POST", ask).body().decode<PlaybackDecision>()
            val theirs = play(home, s.networkBase)
            val mine = play(device, far)
            // A player asks for the files with the key in the address, or with the credential.
            assertEquals(200, device.send("$far${mine.path}", signed = false).statusCode())
            val init = mine.path.replace("index.m3u8", "init.mp4")
            assertEquals(200, device.send("$far$init", signed = false).statusCode())
            assertEquals(200, device.send("$far${init.substringBefore('?')}").statusCode())
            // The conversion's ID alone is not enough, away or at home.
            assertEquals(401, device.send("$far${init.substringBefore('?')}", signed = false).statusCode())
            assertEquals(404, device.send("${s.networkBase}${init.substringBefore('?')}", signed = false).statusCode())
            // Another conversion's key is not this one's.
            assertEquals(401, device.send("$far${init.substringBefore('?')}?${theirs.path.substringAfter('?')}", signed = false).statusCode())
            assertEquals(200, home.send("${s.networkBase}${theirs.path}", signed = false).statusCode())
            assertEquals(403, home.send("$far${theirs.path}", signed = false).statusCode())
            assertEquals(403, device.send("$far${theirs.path}").statusCode())
            assertEquals(2, transcode.running)
            remote.service!!.turnOff()
            val deadline = System.currentTimeMillis() + 10_000
            while (transcode.running != 1 && System.currentTimeMillis() < deadline) Thread.sleep(100)
            assertEquals(1, transcode.running, "the one made from outside stopped; the one at home stays")
            assertEquals(200, home.send("${s.networkBase}${theirs.path}", signed = false).statusCode())
        }
    }

    @Test fun anUnreadableSettingMeansOffAndARestoreSetsItAside() {
        val data = Files.createTempDirectory("sf-data")
        val file = data.resolve("plugins/remote-access/settings.json")
        Files.createDirectories(file.parent)
        Files.writeString(file, "not json")
        server(data).use { assertFalse(remote.service!!.isOn) }
        assertEquals(listOf("settings.json"), remote.storedData(file.parent, null).replaced)
        assertEquals(emptyList(), remote.storedData(file.parent, null).settings)
        assertTrue(file.exists())
    }
}
