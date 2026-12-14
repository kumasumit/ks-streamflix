package com.ks.streamflix.plugins.users

import com.ks.streamflix.api.ApiError
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.ContinueList
import com.ks.streamflix.api.DeviceProfile
import com.ks.streamflix.api.DeviceProfiles
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemList
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.LibraryList
import com.ks.streamflix.api.NewUser
import com.ks.streamflix.api.PlaybackDecision
import com.ks.streamflix.api.PlaybackRequest
import com.ks.streamflix.api.Profile
import com.ks.streamflix.api.ProfileList
import com.ks.streamflix.api.ProfilePin
import com.ks.streamflix.api.ProfileSelect
import com.ks.streamflix.api.ProfileSession
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.api.ProgressUpdate
import com.ks.streamflix.api.StreamLink
import com.ks.streamflix.api.TranscodeApi
import com.ks.streamflix.api.UserSettings
import com.ks.streamflix.api.UserList
import com.ks.streamflix.api.UserUpdate
import com.ks.streamflix.api.UsersApi
import com.ks.streamflix.api.WatchStateApi
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.plugins.localmetadata.LocalMetadataPlugin
import com.ks.streamflix.plugins.transcode.TranscodePlugin
import com.ks.streamflix.plugins.watchstate.WatchStatePlugin
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Viewing profiles (phase 2, train B), switched on or off by the plugin's own parameter. */
class ProfilesTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)
    private inline fun <reified T> T.json(): String = ApiV1.json.encodeToString(this)

    private var now = 1_000_000L
    private val minute = 60_000L

    private fun plugins(profiles: Boolean) =
        listOf(LocalMetadataPlugin(), WatchStatePlugin(), UsersPlugin(profiles, clock = { now }, pinIterations = 1_000))

    /** A paired device, speaking to the home-network (TLS) listener. */
    private class Device(val server: TestServer, val id: Long, val credential: String) {
        private val client: HttpClient = server.pinnedClient()
        var session: String? = null

        fun send(path: String, method: String = "GET", json: String? = null, session: String? = this.session): HttpResponse<String> {
            val b = HttpRequest.newBuilder(URI("${server.networkBase}$path")).header("Authorization", "Bearer $credential")
            session?.let { b.header(ProfilesApi.SESSION_HEADER, it) }
            if (json != null) b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json))
            else b.method(method, HttpRequest.BodyPublishers.noBody())
            return client.send(b.build(), HttpResponse.BodyHandlers.ofString())
        }

        /** A request with the URL alone (a stream link, a conversion's files). */
        fun open(path: String): Int =
            client.send(HttpRequest.newBuilder(URI("${server.networkBase}$path")).build(), HttpResponse.BodyHandlers.discarding()).statusCode()
    }

    private fun TestServer.device(userId: Long, name: String = "Phone"): Device {
        val (id, credential) = runBlocking { server.auth.addDevice(userId, name) }
        return Device(this, id, credential)
    }

    /** The same device after the server was started again. */
    private fun TestServer.again(device: Device) = Device(this, device.id, device.credential)

    private fun Device.choose(profile: Long, pin: String? = null): HttpResponse<String> =
        send(ProfilesApi.session(profile), "POST", ProfileSelect(pin).json()).also {
            if (it.statusCode() == 200) session = it.body().decode<ProfileSession>().token
        }

    private fun Device.profiles(): List<Profile> = send(ProfilesApi.BASE).body().decode<ProfileList>().profiles
    private fun HttpResponse<String>.code() = body().decode<ApiError>().code
    private fun Device.libraries() = send(ApiV1.LIBRARIES).body().decode<LibraryList>().libraries.map { it.name }

    private fun film(root: Path, name: String, mpaa: String) {
        val dir = Files.createDirectories(root.resolve(name))
        Files.write(dir.resolve("film.mp4"), ByteArray(100))
        Files.writeString(dir.resolve("movie.nfo"), "<movie><mpaa>$mpaa</mpaa></movie>")
    }

    /** An owner, "Kid" (the Films library only, up to 10 years) and a second library only the owner and others see. */
    private class Home(val kid: Long, val films: Long, val series: Long, val cartoon: Item, val thriller: Item)

    private fun TestServer.home(): Home {
        setupOwner()
        val films = Files.createTempDirectory("films").also { film(it, "Cartoon (2010)", "G"); film(it, "Thriller (2011)", "Rated R") }
        val series = mediaFolder("Show/Show S01E01.mkv" to 10)
        val (f, s) = runBlocking {
            listOf(server.ensureLibrary("Films", LibraryKind.MOVIES, films.toString()), server.ensureLibrary("Series", LibraryKind.SHOWS, series.toString()))
                .onEach { server.libraries.scan(it.id) }
        }
        val kid = send(UsersApi.BASE, "POST", NewUser("Kid", "kid-pass-123", listOf(f.id), maxAge = 10).json()).body().decode<UserSettings>().id
        val items = send("${ApiV1.ITEMS}?library=${f.id}").body().decode<ItemList>().items.associateBy { it.title }
        return Home(kid, f.id, s.id, items.getValue("Cartoon"), items.getValue("Thriller"))
    }

    private fun TestServer.allow(device: Device, vararg profiles: Long) =
        assertEquals(204, send(ProfilesApi.device(device.id), "PUT", DeviceProfiles(profiles.toList()).json()).statusCode())

    private fun TestServer.pin(profile: Long, pin: String?) =
        assertEquals(204, send(ProfilesApi.pin(profile), "PUT", ProfilePin(pin).json()).statusCode())

    private fun Device.continuing() = send(WatchStateApi.CONTINUE).body().decode<ContinueList>().items.associate { it.item.id to it.progress.positionMs }

    private fun Device.watch(item: Long, positionMs: Long) =
        assertEquals(200, send(WatchStateApi.item(item), "PUT", ProgressUpdate(positionMs, 100_000).json()).statusCode())

    // issue: SF-035
    @Test fun aSeededTestServerOffersEveryProfileToEveryDevice() {
        TestServer(plugins = plugins(true)).use { s ->
            val home = s.home()
            val device = s.device(home.kid)
            val before = device.profiles().map { it.name }
            assertEquals(1, before.size, "by default a device has only the profile it was paired for")
            System.setProperty(Profiles.SEED_ALL_PROFILES, "true")
            try {
                assertTrue(device.profiles().size > 1, "the seeded test server offers all: ${device.profiles()}")
            } finally {
                System.clearProperty(Profiles.SEED_ALL_PROFILES)
            }
            assertEquals(before, device.profiles().map { it.name })
        }
    }

    @Test fun usersBecomeProfilesAndTheDataOpensWithAndWithoutThem() {
        val data = Files.createTempDirectory("sf-data")
        val file = data.resolve("plugins/users/profiles.json")
        lateinit var home: Home
        lateinit var first: Device
        var owner = 0L

        // Before: no profiles. The device watches as the user it was paired for.
        TestServer(data, plugins(false)).use { s ->
            home = s.home()
            owner = runBlocking { s.server.auth.users().first { it.owner }.id }
            first = s.device(home.kid)
            assertEquals(404, first.send(ProfilesApi.BASE).statusCode(), "no profiles API")
            assertEquals(listOf("Films"), first.libraries())
            first.watch(home.cartoon.id, 20_000)
        }
        val rules = data.resolve("plugins/users/rules.json").readText()
        assertFalse(file.exists())

        // With profiles: the same IDs, history, libraries and age limit; nothing to set up.
        TestServer(data, plugins(true)).use { s ->
            s.token = s.server.ownerSession()
            val device = s.again(first)
            assertEquals("profiles.error.select", device.send(ApiV1.LIBRARIES).code(), "device and profile together")
            assertEquals(listOf(Profile(home.kid, "Kid", kids = true)), device.profiles(), "only the profile it was paired for (up to 10 years: a kids profile)")
            assertEquals(200, device.choose(home.kid).statusCode())
            assertEquals(listOf("Films"), device.libraries())
            assertEquals(mapOf(home.cartoon.id to 20_000L), device.continuing())
            assertEquals(404, device.send(ApiV1.item(home.thriller.id)).statusCode())
            device.watch(home.cartoon.id, 30_000)
            s.allow(device, owner)
            s.pin(home.kid, "2468")
        }
        val saved = file.readText()
        assertFalse("2468" in saved, "the PIN is not kept")
        assertContains(saved, "pbkdf2-sha256$")
        assertEquals(rules, data.resolve("plugins/users/rules.json").readText())

        // An older build, or the flag off: as before, the PIN and the allowed profiles ignored and kept.
        TestServer(data, plugins(false)).use { s ->
            val device = s.again(first)
            assertEquals(404, device.send(ProfilesApi.BASE).statusCode())
            assertEquals(listOf("Films"), device.libraries())
            assertEquals(mapOf(home.cartoon.id to 30_000L), device.continuing())
            device.watch(home.cartoon.id, 40_000)
        }
        assertEquals(saved, file.readText())

        // And with profiles again, and once more: everything still there.
        repeat(2) {
            TestServer(data, plugins(true)).use { s ->
                val device = s.again(first)
                assertEquals(listOf(owner, home.kid), device.profiles().map { it.id })
                assertEquals("profiles.error.pinNeeded", device.choose(home.kid).code())
                assertEquals(200, device.choose(home.kid, "2468").statusCode())
                assertEquals(mapOf(home.cartoon.id to 40_000L), device.continuing())
            }
        }
    }

    @Test fun choosingAProfileNeverWidensWhatTheDeviceMayUse() = TestServer(plugins = plugins(true)).use { s ->
        val home = s.home()
        val owner = runBlocking { s.server.auth.users().first { it.owner }.id }
        val device = s.device(home.kid)
        val other = s.device(owner, "TV")
        s.pin(owner, "1357")

        // A profile the device may not use: refused before the PIN is looked at, however often.
        repeat(8) { assertEquals("profiles.error.notAllowed", device.choose(owner, "0000").code()) }
        assertEquals("profiles.error.notAllowed", device.choose(owner, "1357").code())
        assertEquals("profiles.error.notAllowed", device.choose(999).code())
        assertEquals(200, other.choose(owner, "1357").statusCode(), "not locked by the other device")
        // Another device's profile session is worth nothing with this credential.
        assertEquals("profiles.error.select", device.send(ApiV1.LIBRARIES, session = other.session).code())
        assertEquals("profiles.error.select", device.send(ApiV1.LIBRARIES, session = "made-up").code())
        // A profile session without a credential is nothing at all.
        assertEquals(401, Device(s, other.id, "sfd1.${other.id}.wrong").send(ApiV1.LIBRARIES, session = other.session).statusCode())

        s.allow(device, owner)
        assertEquals(200, device.choose(owner, "1357").statusCode())
        assertEquals(listOf("Films", "Series"), device.libraries())
        val ownerSession = device.session
        val link = device.send(ApiV1.link(home.thriller.id), "POST").body().decode<StreamLink>().path
        assertEquals(200, device.open(link))
        // The owner's profile on a device is no administrator.
        assertEquals(403, device.send(ProfilesApi.pin(owner), "PUT", ProfilePin(null).json()).statusCode())
        assertEquals(403, device.send(ProfilesApi.device(device.id), "PUT", DeviceProfiles(emptyList()).json()).statusCode())
        assertEquals(403, device.send(UsersApi.BASE, "POST", NewUser("Mine", "").json()).statusCode())
        assertEquals(403, device.send(UsersApi.user(home.kid), "DELETE").statusCode())

        // Switching to the child's profile: its libraries and age limit, and the owner's session and link end.
        assertEquals(200, device.choose(home.kid).statusCode())
        assertEquals(listOf("Films"), device.libraries())
        assertEquals(404, device.send(ApiV1.item(home.thriller.id)).statusCode())
        assertEquals(404, device.send(ApiV1.stream(home.thriller.id)).statusCode())
        assertEquals(404, device.send(ApiV1.link(home.thriller.id), "POST").statusCode())
        assertEquals(404, device.send("${ApiV1.ITEMS}?library=${home.series}").statusCode())
        assertEquals("profiles.error.select", device.send(ApiV1.LIBRARIES, session = ownerSession).code())
        assertEquals(401, device.open(link))
        // A stream with the credential but no profile is refused, as every other request.
        assertEquals(403, device.send(ApiV1.stream(home.cartoon.id), session = null).statusCode())

        // The administrator takes a profile away: its session ends.
        assertEquals(200, device.choose(owner, "1357").statusCode())
        s.allow(device)
        assertEquals("profiles.error.select", device.send(ApiV1.LIBRARIES).code())
        assertEquals(listOf(home.kid), device.profiles().map { it.id })
    }

    @Test fun wrongPinsAreCountedAndLockTheProfile() {
        val data = Files.createTempDirectory("sf-data")
        lateinit var first: Device
        var kid = 0L
        TestServer(data, plugins(true)).use { s ->
            kid = s.home().kid
            first = s.device(kid)
            assertEquals(400, s.send(ProfilesApi.pin(kid), "PUT", ProfilePin("123").json()).statusCode())
            assertEquals(400, s.send(ProfilesApi.pin(kid), "PUT", ProfilePin("12ab").json()).statusCode())
            s.pin(kid, "2468")
            assertTrue(first.profiles().single().pin)
            // Asking without a PIN is not a try.
            repeat(8) { assertEquals("profiles.error.pinNeeded", first.choose(kid).code()) }
            // A right PIN starts the count again.
            repeat(4) { assertEquals("profiles.error.wrongPin", first.choose(kid, "0000").code()) }
            assertEquals(200, first.choose(kid, "2468").statusCode())
            repeat(4) { assertEquals("profiles.error.wrongPin", first.choose(kid, "0000").code()) }
            val fifth = first.choose(kid, "0000")
            assertEquals(429, fifth.statusCode())
            assertEquals("profiles.error.locked", fifth.code())
            // Locked: the right PIN too, from any device.
            assertEquals("profiles.error.locked", first.choose(kid, "2468").code())
            assertEquals("profiles.error.locked", s.device(kid, "Tablet").choose(kid, "2468").code())
        }
        TestServer(data, plugins(true)).use { s ->
            s.token = s.server.ownerSession()
            val device = s.again(first)
            assertEquals("profiles.error.locked", device.choose(kid, "2468").code(), "a restart gives no tries back")
            now += 5 * minute
            repeat(4) { assertEquals("profiles.error.wrongPin", device.choose(kid, "0000").code()) }
            assertEquals("profiles.error.locked", device.choose(kid, "0000").code())
            now += 5 * minute
            assertEquals("profiles.error.locked", device.choose(kid, "2468").code(), "the second lock is twice as long")
            now += 5 * minute
            assertEquals(200, device.choose(kid, "2468").statusCode())
            // A new PIN ends the session; the old PIN is spent.
            s.pin(kid, "8642")
            assertEquals("profiles.error.select", device.send(ApiV1.LIBRARIES).code())
            assertEquals("profiles.error.wrongPin", device.choose(kid, "2468").code())
            assertEquals(200, device.choose(kid, "8642").statusCode())
            s.pin(kid, null)
            assertEquals(200, device.choose(kid).statusCode())
        }
    }

    @Test fun profileSessionsEndWithTimeRevocationAndRemoval() = TestServer(plugins = plugins(true)).use { s ->
        val home = s.home()
        val owner = runBlocking { s.server.auth.users().first { it.owner }.id }
        val device = s.device(home.kid)
        device.choose(home.kid)
        // Used often enough, it goes on; half an hour without a request ends it.
        repeat(3) { now += 29 * minute; assertEquals(200, device.send(ApiV1.LIBRARIES).statusCode()) }
        val link = device.send(ApiV1.link(home.cartoon.id), "POST").body().decode<StreamLink>().path
        now += 31 * minute
        assertEquals("profiles.error.select", device.send(ApiV1.LIBRARIES).code())
        assertEquals(401, device.open(link))
        // And after a day, however busy.
        device.choose(home.kid)
        repeat(60) { now += 25 * minute; device.send(ApiV1.LIBRARIES) }
        assertEquals("profiles.error.select", device.send(ApiV1.LIBRARIES).code())

        // The device leaves the profile.
        device.choose(home.kid)
        assertEquals(204, device.send(ProfilesApi.SESSION, "DELETE").statusCode())
        assertEquals("profiles.error.select", device.send(ApiV1.LIBRARIES).code())

        // Revoked: the session is nothing, no profile can be chosen, the link is dead.
        device.choose(home.kid)
        val last = device.send(ApiV1.link(home.cartoon.id), "POST").body().decode<StreamLink>().path
        assertEquals(204, s.send("/api/v1/devices/${device.id}", "DELETE").statusCode())
        assertEquals(401, device.send(ApiV1.LIBRARIES).statusCode())
        assertEquals(401, device.send(ProfilesApi.BASE).statusCode())
        assertEquals(401, device.choose(home.kid).statusCode())
        assertEquals(401, device.open(last))

        // A removed profile ends on the devices that could use it. A new user who gets its ID, and a
        // new device that gets an old one's, inherit neither PIN nor allowance.
        val guest = s.send(UsersApi.BASE, "POST", NewUser("Guest", "").json()).body().decode<UserSettings>().id
        val tv = s.device(owner, "TV")
        s.allow(tv, guest)
        s.pin(guest, "1111")
        assertEquals(200, tv.choose(guest, "1111").statusCode())
        assertEquals(204, s.send(UsersApi.user(guest), "DELETE").statusCode())
        assertEquals("profiles.error.select", tv.send(ApiV1.LIBRARIES).code())
        val next = s.send(UsersApi.BASE, "POST", NewUser("Next", "").json()).body().decode<UserSettings>().id
        assertEquals(guest, next, "the ID is used again")
        assertEquals(listOf(owner), tv.profiles().map { it.id })
        s.allow(tv, next)
        assertFalse(tv.profiles().first { it.id == next }.pin)
    }

    @Test fun anOlderBuildsRemovalLeavesNothingToInherit() {
        val data = Files.createTempDirectory("sf-data")
        var guest = 0L
        lateinit var first: Device
        TestServer(data, plugins(true)).use { s ->
            s.setupOwner()
            guest = s.send(UsersApi.BASE, "POST", NewUser("Guest", "").json()).body().decode<UserSettings>().id
            first = s.device(1, "TV")
            s.allow(first, guest)
            s.pin(guest, "1111")
        }
        TestServer(data, plugins(false)).use { s ->
            s.token = s.server.ownerSession()
            s.send(UsersApi.user(guest), "DELETE")
            Thread.sleep(5)
            assertEquals(guest, s.send(UsersApi.BASE, "POST", NewUser("Next", "next-pass-123").json()).body().decode<UserSettings>().id)
        }
        TestServer(data, plugins(true)).use { s ->
            val device = s.again(first)
            assertEquals(listOf(1L), device.profiles().map { it.id })
        }
    }

    @Test fun anUnreadableFileOpensNoProfileUntilTheAdministratorSavesAgain() {
        val data = Files.createTempDirectory("sf-data")
        val folder = Files.createDirectories(data.resolve("plugins/users"))
        folder.resolve("profiles.json").writeText("{ not json")
        TestServer(data, plugins(true)).use { s ->
            s.setupOwner()
            val device = s.device(1)
            assertEquals("profiles.error.unavailable", device.choose(1).code())
            s.pin(1, "2468")
            assertEquals(200, device.choose(1, "2468").statusCode())
        }
        assertTrue(Files.list(folder).use { files -> files.anyMatch { it.fileName.toString().startsWith("profiles.json.broken") } }, "kept aside")
    }

    // issue: SF-096
    // specs/settings-page.md: a device's profile list carries each profile's display names, whether it is the owner's, and the Kids mark
    // (another than the owner's with an age limit of 12 or less); the names come back after a restart and go with a removed profile.
    @Test fun profilesCarryTheirHindiNamesTheOwnerAndTheKidsMark() {
        val data = Files.createTempDirectory("sf-names")
        var kid = 0L
        var device: Device
        TestServer(data, plugins(true)).use { s ->
            val home = s.home()
            kid = home.kid
            device = s.device(home.kid)
            s.allow(device, 1)
            val saved = s.send(UsersApi.user(home.kid), "PUT", UserUpdate(listOf(home.films), maxAge = 10, displayNames = mapOf("hi" to " आशा ")).json())
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals(mapOf("hi" to "आशा"), saved.body().decode<UserSettings>().displayNames, "trimmed")
            val byId = device.profiles().associateBy { it.id }
            assertEquals(Profile(home.kid, "Kid", displayNames = mapOf("hi" to "आशा"), kids = true), byId.getValue(home.kid))
            assertEquals(Profile(1, "owner", owner = true), byId.getValue(1))
            assertEquals("आशा", byId.getValue(home.kid).shownName("hi"))
            assertEquals("Kid", byId.getValue(home.kid).shownName("en"))
            // Choosing it gives the same profile, names included.
            assertEquals(mapOf("hi" to "आशा"), device.choose(home.kid).body().decode<ProfileSession>().profile.displayNames)
            // A limit over 12 is no kids profile.
            s.send(UsersApi.user(home.kid), "PUT", UserUpdate(listOf(home.films), maxAge = 14).json())
            assertFalse(device.profiles().first { it.id == home.kid }.kids)
            assertEquals(mapOf("hi" to "आशा"), device.profiles().first { it.id == home.kid }.displayNames, "null displayNames leave them")
        }
        TestServer(data, plugins(true)).use { s ->
            s.token = s.server.ownerSession()
            device = s.again(device)
            assertEquals(mapOf("hi" to "आशा"), device.profiles().first { it.id == kid }.displayNames, "kept across a restart")
            // A refused name changes nothing, the rest of the update included.
            val long = s.send(UsersApi.user(kid), "PUT", UserUpdate(maxAge = 7, displayNames = mapOf("hi" to "क".repeat(61))).json())
            assertEquals(400, long.statusCode())
            assertEquals("users.error.displayName", long.code())
            assertEquals(400, s.send(UsersApi.user(kid), "PUT", UserUpdate(displayNames = mapOf("fr" to "Asha")).json()).statusCode())
            assertEquals(mapOf("hi" to "आशा"), device.profiles().first { it.id == kid }.displayNames)
            // An empty name removes it: the main name shows again.
            s.send(UsersApi.user(kid), "PUT", UserUpdate(maxAge = 14, displayNames = mapOf("hi" to "")).json())
            assertEquals(emptyMap(), device.profiles().first { it.id == kid }.displayNames)
            assertEquals("Kid", device.profiles().first { it.id == kid }.shownName("hi"))
            s.send(UsersApi.user(kid), "PUT", UserUpdate(maxAge = 14, displayNames = mapOf("hi" to "आशा")).json())
            assertEquals(204, s.send(UsersApi.user(kid), "DELETE").statusCode())
        }
        assertFalse(data.resolve("plugins/users/names.json").readText().contains("आशा"), "a removed profile's names go with it")
    }

    // issue: SF-096
    // The file is new: a server upgraded from a version without it starts with no display names; an unreadable one is set aside and counts as empty.
    @Test fun aMissingOrUnreadableNamesFileMeansNoDisplayNames() {
        val data = Files.createTempDirectory("sf-names-old")
        var kid = 0L
        TestServer(data, plugins(true)).use { s ->
            val home = s.home()
            kid = home.kid
            assertFalse(data.resolve("plugins/users/names.json").exists(), "nothing written until a name is given")
            assertEquals(emptyMap(), s.send(UsersApi.BASE).body().decode<UserList>().users.first { it.id == home.kid }.displayNames)
        }
        // An entry of an earlier user with the same ID (another creation time) is not this one's.
        data.resolve("plugins/users/names.json").writeText("""{"version":1,"names":{"$kid":{"created":1,"displayNames":{"hi":"पुराना"}}}}""")
        TestServer(data, plugins(true)).use { s ->
            s.token = s.server.ownerSession()
            assertEquals(emptyMap(), s.send(UsersApi.BASE).body().decode<UserList>().users.first { it.id == kid }.displayNames)
        }
        data.resolve("plugins/users/names.json").writeText("{not json")
        TestServer(data, plugins(true)).use { s ->
            s.token = s.server.ownerSession()
            assertTrue(s.send(UsersApi.BASE).body().decode<UserList>().users.all { it.displayNames.isEmpty() })
            assertTrue(Files.list(data.resolve("plugins/users")).use { f -> f.anyMatch { it.fileName.toString().startsWith("names.json.broken") } }, "kept aside")
        }
    }

    @Test fun theAdministratorManagesProfilesOnTheDashboard() = TestServer(plugins = plugins(true)).use { s ->
        val home = s.home()
        val device = s.device(home.kid, "Kitchen tablet")
        val cookies = "sf_session=${s.token}; sf_csrf=abcdefghijklmnopqrstuvwx"
        fun page() = s.send("/plugins/users", headers = mapOf("Cookie" to cookies))
        fun post(action: String, vararg fields: Pair<String, String>) {
            val body = (fields.toList() + ("csrf" to "abcdefghijklmnopqrstuvwx")).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
            val request = HttpRequest.newBuilder(URI("${s.base}/plugins/users/$action")).header("Cookie", cookies)
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build()
            val answer = s.http.send(request, HttpResponse.BodyHandlers.ofString())
            assertEquals(302, answer.statusCode(), answer.body())
            assertTrue(answer.headers().firstValue("Location").get().startsWith("/plugins/users?saved="), answer.headers().firstValue("Location").get())
        }
        assertContains(page().body(), "Kitchen tablet")
        assertContains(page().body(), "name=pin")
        assertFalse("name=password" in page().body())

        post("add", "name" to "Guest", "allLibraries" to "on", "pin" to "4321")
        val guest = runBlocking { s.server.auth.users().first { it.name == "Guest" }.id }
        post("update", "id" to "${home.kid}", "name" to "Asha", "library" to "${home.films}", "maxAge" to "10", "displayName.hi" to "आशा")
        // issue: SF-096
        assertContains(page().body(), "name=displayName.hi")
        assertContains(page().body(), "value=\"आशा\"")
        assertEquals(mapOf("hi" to "आशा"), runBlocking { s.send(UsersApi.BASE).body().decode<UserList>().users.first { it.id == home.kid }.displayNames })
        post("device", "id" to "${device.id}", "profile" to "$guest")
        assertEquals(listOf("Asha" to false, "Guest" to true), device.profiles().map { it.name to it.pin })
        post("update", "id" to "$guest", "name" to "Guest", "allLibraries" to "on", "removePin" to "on")
        assertEquals(200, device.choose(guest).statusCode())

        // The dashboard is for the administrator: not even the owner's profile on a device, on this computer.
        val tv = s.device(1, "TV")
        tv.choose(1)
        s.token = null
        val asDevice = mapOf("Authorization" to "Bearer ${tv.credential}")
        assertEquals(403, s.send("/plugins/users", headers = asDevice).statusCode())
        assertEquals(403, s.send("/plugins/users", headers = asDevice + (ProfilesApi.SESSION_HEADER to tv.session!!)).statusCode())
    }

    @Test fun aConversionEndsWithItsProfileSession() {
        val ff = Ffmpeg.locate()
        if (ff.ffmpeg == null || ff.ffprobe == null) return
        val media = Files.createTempDirectory("sf-media")
        runBlocking {
            ff.ffmpegOutput(listOf("-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25", "-t", "8", "-c:v", "mpeg4", "-y", media.resolve("Film (2020).mkv").toString()))
        }
        TestServer(plugins = plugins(true) + TranscodePlugin(ff)).use { s ->
            s.setupOwner()
            val library = runBlocking { s.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { s.server.libraries.scan(it.id) } }
            val item = s.send("${ApiV1.ITEMS}?library=${library.id}").body().decode<ItemList>().items.single()
            val device = s.device(1)
            device.choose(1)
            val request = PlaybackRequest(DeviceProfile(listOf("mp4"), listOf("mpeg4"), listOf("aac")), 0).json()
            val playlist = device.send(TranscodeApi.playback(item.id), "POST", request).body().decode<PlaybackDecision>().path
            assertEquals(200, device.open(playlist))
            // A new PIN ends the profile session, and the conversion's files with it.
            s.pin(1, "2468")
            assertEquals(404, device.open(playlist))
        }
    }
}
