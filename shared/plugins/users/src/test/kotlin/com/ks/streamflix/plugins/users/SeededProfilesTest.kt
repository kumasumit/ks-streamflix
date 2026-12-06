package com.ks.streamflix.plugins.users

import com.ks.streamflix.server.DevSeeds
import com.ks.streamflix.server.ServerMain
import com.ks.streamflix.server.mediaFolder
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** SF-024 with train B: the seeded DEV server's profiles and their PINs. */
class SeededProfilesTest {
    // issue: SF-024
    @Test fun theSeedMakesProfilesAndSetsTheirPinsThroughTheAdministratorsRoute() {
        val media = mediaFolder("A Film (2020).mp4" to 100).toString().replace('\\', '/')
        val seed = Files.createTempDirectory("sf-seed").resolve("seed.json")
        Files.writeString(
            seed,
            """{"owner":{"name":"dev-owner","password":"owner-pass-1"},"viewer":{"name":"dev-viewer","password":"viewer-pass-1"},"pin":"4821",
               "profiles":[{"name":"dev-kid","password":"kid-pass-123","pin":"2468"}],
               "libraries":[{"name":"Films","kind":"movies","folders":["$media"]}]}""",
        )
        val data = Files.createTempDirectory("sf-dev-data")
        val log = mutableListOf<String>()
        val options = ServerMain.parse(
            arrayOf("--seed", seed.toString(), "--data", data.toString(), "--port", "0", "--local-port", "0", "--bind", "127.0.0.1", "--headless"),
            Files.createTempDirectory("sf-default"), dev = true,
        )
        val (server, _) = ServerMain.start(options, listOf(UsersPlugin(profiles = true)), log::add)
        server.use {
            val users = kotlinx.coroutines.runBlocking { server.auth.users().map { it.name } }
            assertTrue(users.containsAll(listOf("dev-owner", "dev-viewer", "dev-kid")), users.toString())
            // The kid has a PIN hash saved; the viewer, with no PIN in the seed, has none.
            val saved = Files.readString(data.resolve("plugins/users/profiles.json"))
            val kid = kotlinx.coroutines.runBlocking { server.auth.users().first { it.name == "dev-kid" }.id }
            val viewer = kotlinx.coroutines.runBlocking { server.auth.users().first { it.name == "dev-viewer" }.id }
            assertContains(saved, "\"$kid\"")
            assertFalse(saved.contains("\"$viewer\":{"), saved)
            assertFalse(saved.contains("2468"), "only a hash is kept")
            assertFalse(log.any { it.contains("PIN not set") }, log.toString())
            assertContains(Files.readString(data.resolve(DevSeeds.INFO_FILE)), "dev-kid")
        }
    }
}
