package com.ks.streamflix.windows

import com.ks.streamflix.server.TestServer
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The firewall offer (specs/plan-phase2.md, B7). `netsh` never runs here: the command is only built and checked. */
class WindowsFirewallTest {
    private fun decode(base64: String) = Base64.getDecoder().decode(base64).toString(Charsets.UTF_16LE)

    @Test fun theCommandAddsTwoRulesForPrivateNetworksOnlyBehindTheAdministratorPrompt() {
        val command = WindowsFirewall.command(WindowsFirewall.ruleName(false), 8742, 8743)
        assertEquals(listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-EncodedCommand"), command.dropLast(1))
        val launcher = decode(command.last())
        assertContains(launcher, "-Verb RunAs")
        assertContains(launcher, "-Wait -PassThru")
        assertContains(launcher, "catch { exit 1 }")
        val elevated = decode(Regex("""'-EncodedCommand','([A-Za-z0-9+/=]+)'""").find(launcher)!!.groupValues[1])
        val rules = elevated.lines().filter { "netsh" in it }
        val start = "& \"\$env:SystemRoot\\System32\\netsh.exe\" advfirewall firewall add rule 'name=KS StreamFlix (home network)' dir=in action=allow profile=private"
        assertEquals(listOf("$start protocol=TCP localport=8742", "$start protocol=UDP localport=8743"), rules)
        for (never in listOf("public", "domain", "profile=any", "delete", " set ")) assertFalse(never in elevated, never)
    }

    @Test fun devAndProductionHaveTheirOwnRuleNames() {
        assertEquals("KS StreamFlix (home network)", WindowsFirewall.ruleName(false))
        assertEquals("KS StreamFlix DEV (home network)", WindowsFirewall.ruleName(true))
    }

    private fun server(data: java.nio.file.Path, plugin: WindowsFirewall) = TestServer(data, listOf(plugin))

    private fun TestServer.page(path: String, post: Boolean = false): HttpResponse<String> {
        val csrf = "abcdefghijklmnopqrstuvwx"
        val request = HttpRequest.newBuilder(URI("$base$path")).header("Cookie", "sf_session=$token; sf_csrf=$csrf")
        if (post) request.header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("csrf=$csrf"))
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    @Test fun aNoIsRememberedAndTheDashboardOffersItAgain() {
        val data = Files.createTempDirectory("sf-data")
        val ran = mutableListOf<List<String>>()
        var answer = 0
        fun plugin() = WindowsFirewall(enabled = true, dev = false, discoveryPort = 8743, run = { ran += it; answer })
        val first = plugin()
        server(data, first).use {
            assertTrue(first.askNow, "asked on the first start")
            first.decline()
            assertFalse(first.askNow)
        }
        val second = plugin()
        server(data, second).use { s ->
            s.setupOwner()
            assertFalse(second.askNow, "the no is remembered")
            assertTrue(ran.isEmpty(), "nothing ran by itself")
            assertContains(s.page(WindowsFirewall.HOME).body(), "hasn’t added the rule")
            // Refused at Windows' prompt.
            answer = 1
            val refused = s.page("${WindowsFirewall.HOME}/add", post = true)
            assertEquals("${WindowsFirewall.HOME}?failed", refused.headers().firstValue("Location").get())
            assertContains(s.page("${WindowsFirewall.HOME}?failed").body(), "permission was refused")
            answer = 0
            assertEquals(WindowsFirewall.HOME, s.page("${WindowsFirewall.HOME}/add", post = true).headers().firstValue("Location").get())
            assertContains(s.page(WindowsFirewall.HOME).body(), "The rule was added.")
            assertEquals(WindowsFirewall.command(WindowsFirewall.ruleName(false), s.ports.network, 8743), ran.last())
            assertEquals(2, ran.size)
            // Only the administrator on this computer, with the page's token.
            s.token = null
            assertEquals(302, s.page("${WindowsFirewall.HOME}/add", post = true).statusCode())
            assertEquals(404, s.networkSend(s.pinnedClient(), WindowsFirewall.HOME).statusCode())
            assertEquals(2, ran.size)
        }
    }

    @Test fun aRefusalAtTheFirstQuestionIsANo() {
        val data = Files.createTempDirectory("sf-data")
        val first = WindowsFirewall(enabled = true, discoveryPort = 8743, run = { error("no PowerShell") })
        server(data, first).use {
            assertFalse(first.add())
            assertFalse(first.askNow)
        }
    }

    @Test fun withoutTheTrainOrElsewhereNothingShows() {
        val data = Files.createTempDirectory("sf-data")
        val plugin = WindowsFirewall(enabled = false, run = { error("never") })
        server(data, plugin).use { s ->
            s.setupOwner()
            assertFalse(plugin.askNow)
            assertFalse(plugin.add())
            assertEquals(404, s.page(WindowsFirewall.HOME).statusCode())
            assertFalse("Windows Firewall" in s.page("/").body())
        }
        assertFalse(Files.exists(data.resolve("plugins/windows-firewall/answer")))
    }
}
