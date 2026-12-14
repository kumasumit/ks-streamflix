package com.ks.streamflix.server

import com.ks.streamflix.api.ApiV1
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The seeded DEV test server (SF-024). */
class DevSeedTest {
    private class Exited(val code: Int) : RuntimeException()

    private fun seedFile(media: Path): Path {
        // Forward slashes: a Windows path's backslashes would be escapes in the JSON.
        val folder = media.toString().replace('\\', '/')
        val file = Files.createTempDirectory("sf-seed").resolve("seed.json")
        Files.writeString(
            file,
            """{"owner":{"name":"dev-owner","password":"owner-pass-1"},"viewer":{"name":"dev-viewer","password":"viewer-pass-1"},"pin":"4821",
               "libraries":[{"name":"Films","kind":"movies","folders":["$folder"]},{"name":"Missing","kind":"songs","folders":["/no/such/folder"]}]}""",
        )
        return file
    }

    private fun parse(vararg args: String, dev: Boolean) =
        ServerMain.parse(arrayOf(*args), Files.createTempDirectory("sf-default"), dev)

    private fun refused(vararg args: String, dev: Boolean): Int {
        val before = ServerMain.exit
        ServerMain.exit = { throw Exited(it) }
        try { parse(*args, dev = dev) } catch (e: Exited) { return e.code } finally { ServerMain.exit = before }
        error("not refused")
    }

    /** Every file under [root] with its size and modification time. */
    private fun snapshot(root: Path): List<Triple<String, Long, Long>> = Files.walk(root).use { walk ->
        walk.toList().sorted().map { Triple(root.relativize(it).toString(), if (Files.isRegularFile(it)) Files.size(it) else -1L, Files.getLastModifiedTime(it).toMillis()) }
    }

    // issue: SF-024
    @Test fun aProductionServerRefusesASeedAndADevOneNeedsItsOwnDataFolder() {
        val seed = seedFile(mediaFolder("A Film (2020).mp4" to 10))
        assertEquals(2, refused("--seed", seed.toString(), "--data", "/tmp/x", dev = false))
        assertEquals(2, refused("--seed", seed.toString(), dev = true), "--data is required")
        assertNotNull(parse("--seed", seed.toString(), "--data", Files.createTempDirectory("sf-d").toString(), dev = true).seed)
        assertEquals(null, parse("--data", "/tmp/x", dev = false).seed)
        assertEquals(2, refused("--seed", "/no/such/seed.json", "--data", "/tmp/x", dev = true))
        assertFailsWith<IllegalStateException> {
            TestServerNoDev().use { it.server.seedPairing(1, "4821") }
        }
    }

    // issue: SF-024
    @Test fun theSeedMakesOwnerViewerLibrariesAndAFixedPinAndOnlyReadsTheMediaFolder() {
        val media = mediaFolder("A Film (2020).mp4" to 5_000, "Other Film (2019)/o.mkv" to 2_000, "extra/readme.txt" to 12)
        val before = snapshot(media)
        val data = Files.createTempDirectory("sf-dev-data")
        val log = mutableListOf<String>()
        val options = ServerMain.parse(
            arrayOf("--seed", seedFile(media).toString(), "--data", data.toString(), "--port", "0", "--local-port", "0", "--bind", "127.0.0.1", "--headless"),
            Files.createTempDirectory("sf-default"), dev = true,
        )
        val (server, ports) = ServerMain.start(options, emptyList(), log::add)
        server.use {
            kotlinx.coroutines.runBlocking {
                // The test viewer can sign in; the owner too; a library per existing folder, a missing folder skipped.
                assertEquals("dev-viewer", server.auth.signIn("dev-viewer", "viewer-pass-1", "t").second.name)
                assertTrue(server.auth.signIn("dev-owner", "owner-pass-1", "t").second.owner)
                assertEquals(listOf("Films"), server.libraries.libraries().map { it.name })
                // The startup scan may have run already; scanning again finds the same two films.
                val id = server.libraries.libraries().single().id
                server.libraries.scan(id)
                assertEquals(2, server.libraries.items(id).size)
            }
            // The PIN is fixed, for the viewer, and stays after the window is used up or closed.
            val window = assertNotNull(server.pairingWindow())
            assertEquals("4821", window.pin)
            assertEquals("dev-viewer", kotlinx.coroutines.runBlocking { server.auth.user(window.userId).name })
            server.seedPairingClose()
            assertEquals("4821", assertNotNull(server.pairingWindow()).pin)

            // Address and PIN: in the log and in a JSON file in the data folder.
            assertTrue(log.any { it.startsWith("DEV TEST SERVER: enter address") && "4821" in it }, log.toString())
            val info = ApiV1.json.decodeFromString<DevServerInfo>(Files.readString(data.resolve(DevSeeds.INFO_FILE)))
            assertEquals("4821", info.pin)
            assertEquals("dev-viewer", info.viewer)
            assertEquals("localhost:${ports.network}", info.localAddress)
            assertEquals(listOf("Films"), info.libraries)
        }
        // Read-only: same files, sizes and modification times; everything new is in the data folder.
        assertEquals(before, snapshot(media))
        assertNotEquals(media, data)
        assertTrue(!data.startsWith(media))
    }

    private class TestServerNoDev : AutoCloseable {
        val server = StreamflixServer(ServerConfig(dataDir = Files.createTempDirectory("sf-nodev"), port = 0, localPort = 0, host = "127.0.0.1", passwordIterations = 1_000), emptyList())
        override fun close() = server.close()
    }

    // issue: SF-066
    @Test fun restartingSeededDevServerRefreshesAddressesInDevTestServerJson() {
        val media = mediaFolder("Film (2022).mp4" to 500)
        val data = Files.createTempDirectory("sf-dev-refresh")
        val initial = ServerMain.parse(
            arrayOf("--seed", seedFile(media).toString(), "--data", data.toString(), "--port", "0", "--local-port", "0", "--bind", "127.0.0.1", "--headless"),
            Files.createTempDirectory("sf-default"), dev = true,
        )
        ServerMain.start(initial, emptyList()).first.close()
        val infoFile = data.resolve(DevSeeds.INFO_FILE)
        val seeded = ApiV1.json.decodeFromString<DevServerInfo>(Files.readString(infoFile))
        Files.writeString(infoFile, ApiV1.json.encodeToString(seeded.copy(addresses = listOf("192.168.1.99:8752"), localAddress = "localhost:9999")))

        // Restart DEV server without passing --seed again (the normal Mac/Windows DEV launch path after DHCP renewal).
        val relaunch = ServerMain.parse(
            arrayOf("--data", data.toString(), "--port", "0", "--local-port", "0", "--bind", "127.0.0.1", "--headless"),
            Files.createTempDirectory("sf-default"), dev = true,
        )
        val (restarted, newPorts) = ServerMain.start(relaunch, emptyList())
        restarted.use {
            val updated = ApiV1.json.decodeFromString<DevServerInfo>(Files.readString(infoFile))
            assertEquals("localhost:${newPorts.network}", updated.localAddress)
            assertTrue(updated.addresses.none { it == "192.168.1.99:8752" }, "stale DHCP address was replaced: ${updated.addresses}")
            assertTrue(updated.addresses.all { it.endsWith(":${newPorts.network}") }, "refreshed addresses carry current port: ${updated.addresses}")
            assertEquals(seeded.pin, updated.pin)
            assertEquals(seeded.viewer, updated.viewer)
        }
    }
}
