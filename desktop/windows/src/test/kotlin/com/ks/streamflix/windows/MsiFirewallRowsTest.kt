package com.ks.streamflix.windows

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * SF-033: the server's installer opens its ports to the local network on every network profile. The .msi is patched
 * by scripts/msi-firewall.ps1 (Windows only); the Windows CI job checks the real .msi tables and the installed rules.
 * Here the script's own definition of the rows is checked on any computer.
 */
class MsiFirewallRowsTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "scripts/msi-firewall.ps1").exists() }
    private val script = File(root, "scripts/msi-firewall.ps1").readText()
    private val addRules = Regex("""@\("KsFirewall(Tcp|Udp)Add", "(.*?)", '(.*?)', (\d+)\)""").findAll(script).toList()
    private val deleteRules = Regex("""@\("KsFirewall(Tcp|Udp)Del", "(.*?)", '(.*?)', (\d+)\)""").findAll(script).toList()

    // issue: SF-033
    @Test fun oneTcpAndOneUdpRuleForEveryProfileAndTheLocalSubnetOnly() {
        assertEquals(listOf("Tcp", "Udp"), addRules.map { it.groupValues[1] })
        for (rule in addRules) {
            val command = rule.groupValues[2]
            for (part in listOf("dir=in", "action=allow", "profile=any", "remoteip=LocalSubnet", "enable=yes", "program=")) assertContains(command, part)
            assertContains(command, "protocol=${rule.groupValues[1].uppercase()}")
            assertTrue("profile=private" !in command && "profile=public" !in command, "no single profile: $command")
        }
    }

    // issue: SF-033
    @Test fun theRulesAreRemovedOnUninstallButNotDuringAnUpgrade() {
        assertEquals(2, deleteRules.size)
        for (rule in deleteRules) {
            assertContains(rule.groupValues[2], "delete rule")
            assertContains(rule.groupValues[3], "REMOVE=\"ALL\"")
            assertContains(rule.groupValues[3], "NOT UPGRADINGPRODUCTCODE")
        }
        // The rules are added after the files are installed and before the install is finalised; removed before the files go.
        assertTrue(addRules.all { it.groupValues[4].toInt() in 5000..6599 })
        assertTrue(deleteRules.all { it.groupValues[4].toInt() < 3500 })
    }

    // The standard sequence numbers: InstallInitialize 1500, RemoveFiles 3500, InstallFinalize 6600.
    // issue: SF-061
    @Test fun everyDeferredFirewallActionSitsBetweenInstallInitializeAndInstallFinalize() {
        val all = addRules + deleteRules
        assertEquals(4, all.size)
        for (rule in all) {
            val sequence = rule.groupValues[4].toInt()
            assertTrue(sequence > 1500 && sequence < 6600, "KsFirewall${rule.groupValues[1]} at $sequence: outside InstallInitialize (1500) and InstallFinalize (6600), the installer stops with error 2762 and the .msi cannot be uninstalled (1603)")
        }
        assertTrue(deleteRules.all { it.groupValues[4].toInt() < 3500 }, "the delete rows go before RemoveFiles (3500)")
    }

    // The script's own -Check reads the sequence from the finished .msi; the build and CI must keep calling it.
    // issue: SF-061
    @Test fun theMsiCheckAssertsTheOrder() {
        assertContains(script, "outside InstallInitialize")
        assertContains(script, "InstallFinalize")
        val ci = File(root, ".github/workflows/ci.yml").readText()
        assertContains(ci, "msi-roundtrip.ps1 -Msi")   // the production .msi's uninstall, with the installer log
        assertContains(ci, "-PksVariant=dev :desktop:windows:packageMsi")   // and the DEV .msi's round trip
    }

    // issue: SF-033
    @Test fun gradlePatchesEveryMsiItBuilds() {
        val gradle = File(root, "desktop/windows/build.gradle.kts").readText()
        assertContains(gradle, "scripts/msi-firewall.ps1")
        assertContains(gradle, "finalizedBy(addFirewallRules, allowDevUpgrade)")
        assertContains(File(root, ".github/workflows/ci.yml").readText(), "Get-NetFirewallRule")
    }
}
