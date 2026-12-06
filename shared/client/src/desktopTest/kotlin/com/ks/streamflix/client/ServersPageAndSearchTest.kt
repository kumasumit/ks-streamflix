package com.ks.streamflix.client

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** SF-051 and SF-052 (found on the Windows laptop): the Servers page has a Use button, an unreachable server is said so with its address, and the search ends in about 15 s. */
class ServersPageAndSearchTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shared/client/src/commonMain").isDirectory }
    private fun text(path: String) = File(root, "shared/client/src/commonMain/$path").readText()

    // issue: SF-051
    @Test fun everyServerNotInUseHasAVisibleUseButton() {
        val app = text("kotlin/com/ks/streamflix/client/ui/App.kt")
        assertContains(app, "Res.string.client_servers_use")
        assertContains(app, "if (!server.current)")
        for (lang in listOf("en", "hi")) assertContains(text("lang/$lang.json"), "\"client.servers.use\"")
    }

    // issue: SF-051
    @Test fun anUnreachableServerIsNamedWithItsAddressAndNotToldToPairAgain() {
        for (lang in listOf("en", "hi")) {
            val json = text("lang/$lang.json")
            for (key in listOf("client.server.unable", "client.server.unableYours")) {
                val line = json.lines().first { it.contains("\"$key\"") }
                assertContains(line, "{address}", message = "$lang $key")
                assertTrue("PIN" !in line, "$lang $key must not say to pair again")
            }
        }
    }

    // issue: SF-052
    @Test fun theSearchForALostServerGivesUpAfterThreeRoundsAboutFifteenSeconds() {
        assertEquals(3, Search.ATTEMPTS)
        // Worst case: three rounds at the saved-address timeout plus the pauses between them (2 s, then 4 s).
        val seconds = (3 * Search.SAVED_CONNECT_MILLIS + (Search.FIRST_PAUSE_MILLIS + Search.FIRST_PAUSE_MILLIS * 2)) / 1000.0
        assertTrue(seconds <= 16, "$seconds s")
    }
}
