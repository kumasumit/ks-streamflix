package com.ks.streamflix.plugins.backup

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.db.AfterVersion
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.ProfilePin
import com.ks.streamflix.api.ProfileSelect
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.api.ProgressUpdate
import com.ks.streamflix.api.ServerInfo
import com.ks.streamflix.api.WatchStateApi
import com.ks.streamflix.plugins.networkadmin.NetworkAdminPlugin
import com.ks.streamflix.plugins.photos.PhotosPlugin
import com.ks.streamflix.plugins.tmdb.TmdbPlugin
import com.ks.streamflix.plugins.users.UsersPlugin
import com.ks.streamflix.plugins.watchstate.WatchStatePlugin
import com.ks.streamflix.plugins.web.WebPlugin
import com.ks.streamflix.secrets.FakeStore
import com.ks.streamflix.secrets.SecureStore
import com.ks.streamflix.server.ServerConfig
import com.ks.streamflix.server.StreamflixServer
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.mediaFolder
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import com.ks.streamflix.server.plugin.StoredData
import com.ks.streamflix.server.plugin.StoredDatabase
import com.ks.streamflix.server.plugin.StoredSetting
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.sql.DriverManager
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val PASSPHRASE = "purple kettle under the long bridge"
private const val TMDB_KEY = "tmdb-key-that-must-not-leak-0123456789"
private const val ADMIN_HASH = "network-admin-hash-that-must-not-leak"

private class MovingClock(var now: Instant = Instant.parse("2026-01-05T10:00:00Z")) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
    override fun instant(): Instant = now
}

/** Backup, restore and moving a server (phase 2, train C), switched on or off by the plugin's own parameter. */
class BackupTest {
    private val clock = MovingClock()

    /** A running server with every plugin that keeps data, as the apps have them. */
    private inner class Site(
        val dir: Path = Files.createTempDirectory("sf-backup"),
        enabled: Boolean = true,
        store: SecureStore? = null,
        extra: List<ServerPlugin> = emptyList(),
        owner: String? = "owner",
        beforeStart: (BackupPlugin) -> Unit = {},
    ) : AutoCloseable {
        val backup = BackupPlugin(enabled, clock, iterations = 1_000, firstCheckSeconds = 3_600).also(beforeStart)
        val test = TestServer(
            dir,
            listOf(WebPlugin(), WatchStatePlugin(), PhotosPlugin(), TmdbPlugin(), UsersPlugin(true, pinIterations = 1_000), NetworkAdminPlugin(true, iterations = 1_000)) + extra + backup,
            secureStore = store,
        )
        val service get() = backup.service!!

        init {
            if (!runBlocking { test.server.auth.setupNeeded() }) test.token = test.server.ownerSession()
            else owner?.let { test.setupOwner(it) }
        }

        val id get() = test.server.identity.id
        fun libraries() = runBlocking { test.server.libraries.libraries() }
        fun devices() = runBlocking { test.server.auth.devices() }
        fun users() = runBlocking { test.server.auth.users() }

        private var csrf: String? = null
        private fun token(): String = csrf ?: test.send("/plugins/backup").let { page ->
            assertEquals(200, page.statusCode(), page.body())
            page.headers().allValues("set-cookie").first { it.startsWith("sf_csrf") }.substringAfter('=').substringBefore(';').also { csrf = it }
        }

        fun post(path: String, vararg fields: Pair<String, String>): HttpResponse<ByteArray> {
            val sent = (listOf("csrf" to token()) + fields).joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" }
            val request = HttpRequest.newBuilder(URI("${test.base}$path")).header("Authorization", "Bearer ${test.token}")
                .header("Cookie", "sf_csrf=${token()}").header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(sent)).build()
            return test.http.send(request, HttpResponse.BodyHandlers.ofByteArray())
        }

        fun upload(file: ByteArray, passphrase: String = "", csrfField: String = token()): HttpResponse<String> {
            val body = ByteArrayOutputStream()
            fun text(s: String) = body.write(s.toByteArray())
            listOf("csrf" to csrfField, "passphrase" to passphrase).forEach { (name, value) ->
                text("--edge\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
            }
            text("--edge\r\nContent-Disposition: form-data; name=\"file\"; filename=\"b.ksbackup\"\r\nContent-Type: application/octet-stream\r\n\r\n")
            body.write(file)
            text("\r\n--edge--\r\n")
            val request = HttpRequest.newBuilder(URI("${test.base}/plugins/backup/check")).header("Authorization", "Bearer ${test.token}")
                .header("Cookie", "sf_csrf=${token()}").header("Content-Type", "multipart/form-data; boundary=edge")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build()
            return test.http.send(request, HttpResponse.BodyHandlers.ofString())
        }

        fun export(): ByteArray {
            val answer = post("/plugins/backup/export", "passphrase" to PASSPHRASE, "again" to PASSPHRASE)
            assertContains(answer.headers().firstValue("content-disposition").orElse(""), "attachment")
            return answer.body()
        }

        override fun close() = test.close()
    }

    private class Seed(val kid: Long, val film: Long, val deviceId: Long, val credential: String, val passwordHash: String, val deviceHash: String)

    /** Libraries, a second profile with a PIN, watch history, settings with secrets and a paired device. */
    private fun Site.seed(): Seed {
        val media = mediaFolder("Alpha (2001).mkv" to 100)
        val library = runBlocking { test.server.ensureLibrary("Films", LibraryKind.MOVIES, media.toString()).also { test.server.libraries.scan(it.id) } }
        val film = runBlocking { test.server.libraries.items(library.id) }.single().id
        val kid = runBlocking { test.server.auth.addUser("kid", "kid-password-1") }.id
        assertEquals(204, test.send(ProfilesApi.pin(kid), "PUT", ApiV1.json.encodeToString(ProfilePin("4821"))).statusCode())
        assertEquals(200, test.send(WatchStateApi.item(film), "PUT", ApiV1.json.encodeToString(ProgressUpdate(30_000, 100_000))).statusCode())
        val (deviceId, credential) = runBlocking { test.server.auth.addDevice(kid, "Kid’s phone") }
        Files.writeString(dir.resolve("server-name"), "Living room")
        write("plugins/tmdb/settings.json", """{"enabled":false,"apiKey":"$TMDB_KEY"}""")
        write("plugins/network-admin/settings.json", """{"enabled":false,"passphrase":"$ADMIN_HASH"}""")
        return Seed(
            kid, film, deviceId, credential,
            query("streamflix.db", "SELECT password_hash FROM user WHERE name = 'owner'"),
            query("streamflix.db", "SELECT secret_hash FROM device"),
        )
    }

    private fun Site.write(path: String, text: String) {
        val file = dir.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    private fun Site.query(db: String, sql: String) = query(dir.resolve(db), sql)

    private fun query(db: Path, sql: String): String = DriverManager.getConnection("jdbc:sqlite:$db").use { c ->
        c.createStatement().use { s -> s.executeQuery(sql).use { if (it.next()) it.getString(1).orEmpty() else "" } }
    }

    /** Every entry of a backup, unpacked. */
    private fun entries(file: Path): Map<String, ByteArray> = ZipFile(file.toFile()).use { zip ->
        zip.entries().asSequence().associate { it.name to zip.getInputStream(it).readBytes() }
    }

    private fun ByteArray.has(text: String) = String(this, Charsets.ISO_8859_1).contains(String(text.toByteArray(), Charsets.ISO_8859_1))

    private fun zip(entries: Map<String, ByteArray>, sums: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        val all = if (!sums) entries else (entries - "checksums.sha256").let { rest ->
            rest + ("checksums.sha256" to rest.entries.joinToString("") { (name, bytes) ->
                MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } + "  $name\n"
            }.toByteArray())
        }
        ZipOutputStream(out).use { z -> all.forEach { (name, bytes) -> z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
        return out.toByteArray()
    }

    private fun zip(file: ByteArray): Map<String, ByteArray> =
        entries(Files.createTempFile("sf", ".ksbackup").also { Files.write(it, file) })

    private fun ByteArray.flipped(at: Int = size / 2) = copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }

    private fun wipe(dir: Path) = dir.listDirectoryEntries().forEach(::deleteTree)

    private fun Site.refused(file: ByteArray, passphrase: String? = null): String {
        val temp = Files.createTempFile("sf", ".ksbackup").also { Files.write(it, file) }
        return assertFailsWith<BackupException> { service.restores.check(temp, passphrase?.toCharArray()) }.code
    }

    @Test fun withoutTheTrainNothingIsDoneOrAdded() {
        Site(enabled = false).use { site ->
            site.seed()
            assertNull(site.backup.service)
            assertEquals(404, site.test.send("/plugins/backup").statusCode())
            assertFalse(site.test.send("/").body().contains("/plugins/backup"))
            listOf("backups", "backup.lock", "restore").forEach { assertFalse(site.dir.resolve(it).exists(), it) }
            assertFalse(site.test.send(ApiV1.INFO).body().contains("instance"))
        }
    }

    @Test fun aKeptBackupHoldsNoKeyAndNoCredential() {
        Site().use { site ->
            val seed = site.seed()
            site.test.send("/")
            assertEquals(302, site.post("/plugins/backup/now").statusCode())
            val kept = site.service.backups.list().single()
            assertEquals(Kind.MANUAL, kept.kind)
            val found = entries(kept.file)
            assertEquals(
                setOf("manifest.json", "checksums.sha256", "settings.json", "databases/streamflix.db", "databases/plugins/watch-state/watch-state.db", "databases/plugins/photos/photos.db"),
                found.keys,
            )
            val secrets = listOf(seed.passwordHash, seed.deviceHash, TMDB_KEY, ADMIN_HASH, "pbkdf2-sha256", String(Files.readAllBytes(site.dir.resolve("identity/server.secret"))))
            secrets.forEach { secret -> found.forEach { (name, bytes) -> assertFalse(bytes.has(secret), "$name holds a secret") } }
            val db = Files.createTempFile("sf", ".db").also { Files.write(it, found.getValue("databases/streamflix.db")) }
            assertEquals("0", query(db, "SELECT COUNT(*) FROM device"))
            assertEquals("0", query(db, "SELECT COUNT(*) FROM session"))
            assertEquals("2", query(db, "SELECT COUNT(*) FROM user"))
            // The server's own data is untouched.
            assertEquals(1, site.devices().size)
            assertEquals(200, site.test.send(ApiV1.LIBRARIES).statusCode())
            assertTrue(site.dir.resolve("backups/.work").let { !it.exists() || it.listDirectoryEntries().isEmpty() })
        }
    }

    @Test fun backUpWipeAndRestoreOnTheSameAndOnAnotherComputer() {
        val first = Site()
        val seed = first.seed()
        val oldId = first.id
        first.service.backUp(Kind.MANUAL)
        val file = first.service.backups.list().single().file.readBytes()
        first.close()
        wipe(first.dir)

        for (dir in listOf(first.dir, Files.createTempDirectory("sf-other"))) {
            Site(dir, owner = "temporary").use { site ->
                val shown = site.upload(file)
                assertContains(shown.body(), "Films")
                assertContains(shown.body(), "gets a new identity")
                // Before anything changes: said plainly, with the way that keeps devices paired.
                assertContains(shown.body(), "Devices will need to pair again")
                assertContains(shown.body(), "<a href=\"#move\">Move to another computer</a>")
                assertContains(shown.body(), "<h2 id=move>Move to another computer</h2>")
                val id = site.service.restores.preview!!.id
                assertEquals(302, site.post("/plugins/backup/confirm", "id" to id).statusCode())
                assertTrue(site.service.restores.pending)
                // Nothing changes while the server runs.
                assertTrue(site.libraries().isEmpty())
            }
            Site(dir, owner = null).use { site ->
                assertEquals(Outcome.RESTORED, site.service.restores.outcome)
                assertFalse(dir.resolve("restore").exists())
                assertEquals(listOf("Films"), site.libraries().map { it.name })
                assertEquals(listOf("owner", "kid"), site.users().map { it.name })
                assertEquals("Living room", site.test.server.name)
                assertNotEquals(oldId, site.id)
                assertTrue(site.devices().isEmpty())
                assertEquals(30_000, ApiV1.json.decodeFromString<com.ks.streamflix.api.ProgressList>(site.test.send(WatchStateApi.progress(1)).body()).progress.single().positionMs)
                // A profile that had a PIN does not open without a new one.
                val (_, credential) = runBlocking { site.test.server.auth.addDevice(seed.kid, "Again") }
                val client = site.test.pinnedClient()
                for (pin in listOf(null, "4821")) {
                    val answer = site.test.networkSend(client, ProfilesApi.session(seed.kid), credential, "POST", ApiV1.json.encodeToString(ProfileSelect(pin)))
                    assertEquals(403, answer.statusCode(), answer.body())
                }
                assertNull(ApiV1.json.decodeFromString<ServerInfo>(site.test.send(ApiV1.INFO).body()).instance)
                // The data replaced was backed up first.
                assertEquals(1, site.service.backups.list().count { it.kind == Kind.RESTORE })
            }
        }
    }

    @Test fun theEncryptedExportMovesTheServerWithItsDevicesAndKeys() {
        val oldStore = FakeStore()
        val oldDir = Files.createTempDirectory("sf-old")
        // The old computer keeps its keys only in its secure store.
        val old = Site(oldDir, store = oldStore)
        val seed = old.seed()
        old.test.server.identity
        val file = old.export()
        val found = zip(file)
        assertEquals(setOf("manifest.json", "payload.enc", "checksums.sha256"), found.keys)
        listOf(seed.passwordHash, seed.deviceHash, TMDB_KEY, ADMIN_HASH, "Films", "kid", PASSPHRASE).forEach { secret ->
            found.forEach { (name, bytes) -> assertFalse(bytes.has(secret), "$name shows $secret") }
        }
        // Nothing of the export stays on the computer.
        assertTrue(old.dir.resolve("backups/.work").listDirectoryEntries().isEmpty())

        val newStore = FakeStore()
        val dir = Files.createTempDirectory("sf-new")
        Site(dir, store = newStore, owner = "temporary").use { site ->
            assertNotEquals(old.id, site.id)
            assertContains(site.upload(file, "a passphrase that is not it").body(), "The passphrase is wrong")
            assertContains(site.upload(file).body(), "Enter its passphrase")
            val shown = site.upload(file, PASSPHRASE)
            assertContains(shown.body(), "This moves the server ${old.id.take(16)}")
            val id = site.service.restores.preview!!.id
            assertContains(String(site.post("/plugins/backup/confirm", "id" to id).body()), "Confirm that the old server is shut down")
            assertFalse(site.service.restores.pending)
            assertEquals(302, site.post("/plugins/backup/confirm", "id" to id, "retired" to "yes").statusCode())
        }
        Site(dir, store = newStore, owner = null).use { site ->
            assertEquals(old.id, site.id)
            val info = ApiV1.json.decodeFromString<ServerInfo>(site.test.send(ApiV1.INFO).body())
            assertEquals(clock.millis(), info.instance)
            // The paired device carries on, with its profile's PIN.
            val client = site.test.pinnedClient(old.id)
            val chosen = site.test.networkSend(client, ProfilesApi.session(seed.kid), seed.credential, "POST", ApiV1.json.encodeToString(ProfileSelect("4821")))
            assertEquals(200, chosen.statusCode(), chosen.body())
            assertEquals(seed.deviceHash, site.query("streamflix.db", "SELECT secret_hash FROM device"))
            assertEquals(seed.passwordHash, site.query("streamflix.db", "SELECT password_hash FROM user WHERE name = 'owner'"))
            assertEquals("1", site.query("plugins/watch-state/watch-state.db", "SELECT COUNT(*) FROM progress"))
            assertContains(site.dir.resolve("plugins/network-admin/settings.json").readText(), ADMIN_HASH)
            assertTrue(newStore.entries.values.any { it.decodeToString() == TMDB_KEY }, "the key went into this computer's store")
            // The next export is of this copy: a later move gets a higher number.
            clock.now = clock.now.minusSeconds(86_400)
            val again = Files.createTempFile("sf", ".ksbackup").also { Files.write(it, site.export()) }
            assertEquals(info.instance, Archive.manifest(again).instance)
            Site(owner = "temporary").use { third ->
                third.service.restores.check(again, PASSPHRASE.toCharArray())
                assertTrue(third.dir.resolve("restore/check/identity/instance").readText().toLong() > info.instance!!)
            }
        }
        old.close()
    }

    @Test fun damagedForeignAndNewerFilesAreRefusedAndChangeNothing() {
        Site().use { site ->
            site.seed()
            site.service.backUp(Kind.MANUAL)
            val plain = site.service.backups.list().single().file.readBytes()
            val sealed = site.export()
            val parts = zip(plain)
            val sealedParts = zip(sealed)
            assertEquals("backup.error.notBackup", site.refused(zip(mapOf("a" to ByteArray(1)))))
            assertEquals("backup.error.damaged", site.refused("not a zip".toByteArray()))
            assertEquals("backup.error.damaged", site.refused(plain.copyOf(plain.size / 2)))
            // Changed without, and with, new checksums.
            val db = "databases/streamflix.db"
            assertEquals("backup.error.damaged", site.refused(zip(parts + (db to parts.getValue(db).flipped(200)), sums = false)))
            assertEquals("backup.error.damaged", site.refused(zip(parts + (db to ByteArray(4096) { 7 }))))
            assertEquals("backup.error.damaged", site.refused(zip(parts - db)))
            val payload = "payload.enc"
            assertEquals("backup.error.damaged", site.refused(zip(sealedParts + (payload to sealedParts.getValue(payload).flipped()), sums = false), PASSPHRASE))
            assertEquals("backup.error.passphraseWrong", site.refused(zip(sealedParts + (payload to sealedParts.getValue(payload).flipped())), PASSPHRASE))
            // The manifest is sealed with the payload.
            val manifest = sealedParts.getValue("manifest.json").decodeToString()
            val changed = manifest.replace(Regex("\"instance\":\\d+"), "\"instance\":99")
            assertNotEquals(manifest, changed)
            assertEquals("backup.error.passphraseWrong", site.refused(zip(sealedParts + ("manifest.json" to changed.toByteArray())), PASSPHRASE))
            // Never a path of the file's own choosing, and no identity outside the payload.
            assertEquals("backup.error.newer", site.refused(zip(parts + ("databases/../../outside.db" to parts.getValue(db)))))
            assertEquals("backup.error.damaged", site.refused(zip(parts + ("identity.json" to "{}".toByteArray()))))
            assertEquals("backup.error.damaged", site.refused(zip(parts + ("../outside" to ByteArray(1)))))
            val text = parts.getValue("manifest.json").decodeToString()
            fun with(from: String, to: String) = zip(parts + ("manifest.json" to text.replace(from, to).also { assertNotEquals(text, it) }.toByteArray()))
            assertEquals("backup.error.variant", site.refused(with("\"variant\":\"prod\"", "\"variant\":\"dev\"")))
            assertEquals("backup.error.newer", site.refused(with("\"format\":1", "\"format\":2")))
            assertEquals("backup.error.notBackup", site.refused(with("com.ks.streamflix", "com.ks.other")))
            // A database of a later schema.
            val copy = Files.createTempFile("sf", ".db").also { Files.write(it, parts.getValue(db)) }
            DriverManager.getConnection("jdbc:sqlite:$copy").use { it.createStatement().execute("PRAGMA user_version = 999") }
            assertEquals("backup.error.newer", site.refused(zip(parts + (db to copy.readBytes()))))
            // Something that would run by itself.
            DriverManager.getConnection("jdbc:sqlite:$copy").use {
                it.createStatement().execute("PRAGMA user_version = 2")
                it.createStatement().execute("CREATE TRIGGER t AFTER INSERT ON library BEGIN DELETE FROM user; END")
            }
            assertEquals("backup.error.damaged", site.refused(zip(parts + (db to copy.readBytes()))))

            assertNull(site.service.restores.preview)
            assertFalse(site.dir.resolve("restore/check").exists())
            assertEquals(1, site.libraries().size)
            assertEquals(1, site.devices().size)
        }
    }

    @Test fun thePageIsTheAdministratorsOnThisComputerAlone() {
        Site().use { site ->
            val seed = site.seed()
            val page = site.test.send("/plugins/backup")
            assertContains(page.body(), "Back up now")
            assertContains(site.test.send("/").body(), "/plugins/backup")
            // Not on the home network, whoever asks.
            val client = site.test.pinnedClient()
            assertEquals(404, site.test.networkSend(client, "/plugins/backup", seed.credential).statusCode())
            assertEquals(404, site.test.networkSend(client, "/plugins/backup/export", site.test.token, "POST", "{}").statusCode())
            // Not without signing in, not as another user, not without the form's token.
            val owner = site.test.token
            site.test.token = null
            assertEquals(302, site.test.send("/plugins/backup").statusCode())
            site.test.token = runBlocking { site.test.server.auth.signIn("kid", "kid-password-1", "x").first }
            assertEquals(403, site.test.send("/plugins/backup").statusCode())
            site.test.token = owner
            assertEquals(403, site.test.send("/plugins/backup/now", "POST", headers = mapOf("Content-Type" to "application/x-www-form-urlencoded")).statusCode())
            site.service.backUp(Kind.MANUAL)
            val name = site.service.backups.list().single().file.fileName.toString()
            assertEquals(200, site.test.bytes("/plugins/backup/file/$name", mapOf("Authorization" to "Bearer $owner")).statusCode())
            assertEquals(404, site.test.send("/plugins/backup/file/..%2Fstreamflix.db").statusCode())
            assertEquals(403, site.upload(zip(mapOf("a" to ByteArray(1))), csrfField = "wrong").statusCode())
            // A kept one is restored from the list.
            assertContains(String(site.post("/plugins/backup/restore", "name" to name).body()), "Restore this backup?")
            assertEquals(302, site.post("/plugins/backup/cancel").statusCode())
            assertNull(site.service.restores.preview)
            // A short passphrase makes no export.
            assertContains(String(site.post("/plugins/backup/export", "passphrase" to "short", "again" to "short").body()), "needs 15")
        }
    }

    /** A server whose data is to be replaced by a backup holding the library "Films". */
    private fun pending(): Pair<Path, String> {
        val source = Site()
        source.seed()
        source.service.backUp(Kind.MANUAL)
        val file = source.service.backups.list().single().file
        val site = Site(owner = "present")
        runBlocking { site.test.server.ensureLibrary("Current", LibraryKind.MOVIES, mediaFolder("Beta (2002).mkv" to 10).toString()) }
        site.write("plugins/users/rules.json", "{}")
        site.service.restores.check(file, null)
        site.service.restores.confirm(site.service.restores.preview!!.id, retired = false)
        val id = site.id
        // A second server on the same folder leaves the waiting restore alone.
        Site(site.dir, owner = null).use { second ->
            assertNull(second.backup.service)
            assertEquals(listOf("Current"), second.libraries().map { it.name })
        }
        assertTrue(site.service.restores.pending)
        site.close()
        source.close()
        return site.dir to id
    }

    private fun assertEarlierData(dir: Path, id: String, outcome: Outcome) {
        Site(dir, owner = null).use { site ->
            assertEquals(outcome, site.service.restores.outcome)
            assertEquals(listOf("Current"), site.libraries().map { it.name })
            assertEquals(listOf("present"), site.users().map { it.name })
            assertEquals(id, site.id)
            assertEquals("{}", dir.resolve("plugins/users/rules.json").readText())
            assertFalse(dir.resolve("restore").exists())
        }
    }

    @Test fun anInterruptedRestoreIsUndoneAtTheNextStart() {
        // Cut short after each of the things that change places.
        val (dir, _) = pending()
        val order = mutableListOf<String>()
        Site(dir, owner = null, beforeStart = { it.onMove = { path -> order += path } }).close()
        assertContains(order, "streamflix.db")
        assertContains(order, "identity")
        for (cut in listOf("streamflix.db", "streamflix.db-journal", "server-name", "identity", order.last())) {
            val (data, id) = pending()
            assertFailsWith<Error> { Site(data, owner = null, beforeStart = { it.onMove = { path -> if (path == cut) throw Error("power cut") } }) }
            assertEarlierData(data, id, Outcome.UNDONE)
        }
    }

    @Test fun aRestoreThatFailsToApplyChangesNothing() {
        val (dir, id) = pending()
        Site(dir, owner = null, beforeStart = { it.onMove = { path -> if (path == "identity") throw java.io.IOException("disk") } }).use {
            assertEquals(Outcome.FAILED, it.service.restores.outcome)
            assertEquals(id, it.id)
            assertEquals(listOf("Current"), it.libraries().map { l -> l.name })
        }
    }

    @Test fun aConfirmedRestoreWithoutItsFilesIsDropped() {
        val (dir, id) = pending()
        deleteTree(dir.resolve("restore/staged"))
        assertEarlierData(dir, id, Outcome.FAILED)
    }

    @Test fun aServerThatCannotStartWithTheRestoredDataGetsTheEarlierDataBack() {
        val (dir, id) = pending()
        val broken = object : ServerPlugin {
            override val id = "broken"
            override fun install(context: PluginContext) = error("cannot start")
        }
        // First in the list, so no other plugin holds a file open when the start fails (as when the process ends).
        val config = ServerConfig(dataDir = dir, port = 0, host = "127.0.0.1", passwordIterations = 1_000)
        assertFailsWith<IllegalStateException> {
            StreamflixServer(config, listOf(broken, WatchStatePlugin(), BackupPlugin(true, clock, iterations = 1_000)))
        }
        // Until a clean start the replaced data is there.
        assertTrue(dir.resolve("restore/replaced/streamflix.db").exists())
        assertEarlierData(dir, id, Outcome.UNDONE)
    }

    /** A plugin whose database has two versions: a build that brings version 1 up to date. */
    private class Growing(val failing: Boolean = false) : ServerPlugin {
        override val id = "growing"
        override fun install(context: PluginContext) = Unit
        override fun storedData(dir: Path, secrets: com.ks.streamflix.secrets.ProtectedSecrets?) = StoredData(
            databases = listOf(StoredDatabase("g.db", object : SqlSchema<QueryResult.Value<Unit>> {
                override val version = 2L
                override fun create(driver: SqlDriver) = QueryResult.Unit
                override fun migrate(driver: SqlDriver, oldVersion: Long, newVersion: Long, vararg callbacks: AfterVersion) = QueryResult.Unit
            })),
            settings = if (failing) listOf(StoredSetting("s") { error("unreadable") }) else emptyList(),
        )
    }

    private fun oldDatabase(): Path {
        val dir = Files.createTempDirectory("sf-update")
        val db = Files.createDirectories(dir.resolve("plugins/growing")).resolve("g.db")
        DriverManager.getConnection("jdbc:sqlite:$db").use {
            it.createStatement().execute("CREATE TABLE t (v TEXT)")
            it.createStatement().execute("INSERT INTO t VALUES ('kept')")
            it.createStatement().execute("PRAGMA user_version = 1")
        }
        return dir
    }

    @Test fun anOlderDatabaseIsBackedUpBeforeAnythingOpensIt() {
        val dir = oldDatabase()
        Site(dir, extra = listOf(Growing())).use { site ->
            val kept = site.service.backups.list().single()
            assertEquals(Kind.UPDATE, kept.kind)
            val copy = Files.createTempFile("sf", ".db").also { Files.write(it, entries(kept.file).getValue("databases/plugins/growing/g.db")) }
            assertEquals("kept", query(copy, "SELECT v FROM t"))
            assertEquals("1", query(copy, "PRAGMA user_version"))
        }
        // Without that backup the server does not start, and nothing is touched.
        val other = oldDatabase()
        val before = other.resolve("plugins/growing/g.db").readBytes()
        assertFailsWith<IllegalStateException> { Site(other, owner = null, extra = listOf(Growing(failing = true))) }
        assertTrue(before.contentEquals(other.resolve("plugins/growing/g.db").readBytes()))
        assertFalse(other.resolve("streamflix.db").exists())
        assertTrue(other.resolve("backups").listDirectoryEntries("*.ksbackup").isEmpty())
    }

    @Test fun sevenDailyAndFourWeeklyAreKeptAndAFailureRemovesNothing() {
        var broken = false
        val failing = object : ServerPlugin {
            override val id = "failing"
            override fun install(context: PluginContext) = Unit
            override fun storedData(dir: Path, secrets: com.ks.streamflix.secrets.ProtectedSecrets?) =
                StoredData(settings = listOf(StoredSetting("s") { if (broken) error("unreadable") else null }))
        }
        Site(extra = listOf(failing)).use { site ->
            repeat(60) {
                site.service.backUpIfDue()
                // Not due again the same day.
                site.service.backUpIfDue()
                clock.now = clock.now.plusSeconds(86_400)
            }
            repeat(8) { site.service.backUp(Kind.MANUAL) }
            val kept = site.service.backups.list()
            val daily = kept.filter { it.kind == Kind.DAILY }.map { it.made.toLocalDate() }
            assertEquals(11, daily.size, "$daily")
            val last = daily.first()
            assertEquals((0L..6L).map { last.minusDays(it) }, daily.take(7))
            // The four weeks before them, each by its last day (a Sunday).
            assertEquals(4, daily.drop(7).size)
            daily.drop(8).forEach { assertEquals(java.time.DayOfWeek.SUNDAY, it.dayOfWeek) }
            assertEquals(5, kept.count { it.kind == Kind.MANUAL })

            val names = kept.map { it.file }
            clock.now = clock.now.plusSeconds(86_400)
            broken = true
            site.service.backUp(Kind.DAILY)
            assertEquals("backup.error.failed", site.service.problem)
            assertEquals(names, site.service.backups.list().map { it.file })
            assertTrue(site.dir.resolve("backups/.work").listDirectoryEntries().isEmpty())
        }
    }

    @Test fun anUnreadableProfileFileStaysUnreadable() {
        Site().use { site ->
            site.write("plugins/users/profiles.json", "{ not json")
            site.service.backUp(Kind.MANUAL)
            assertContains(entries(site.service.backups.list().single().file).getValue("settings.json").decodeToString(), "unreadable")
        }
    }
}
