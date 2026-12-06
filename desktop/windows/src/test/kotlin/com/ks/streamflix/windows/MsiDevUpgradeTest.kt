package com.ks.streamflix.windows

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * SF-039: a DEV .msi over an older build of the same version stopped with error 1638. scripts/msi-dev-upgrade.ps1
 * sets the same-version flag on the upgrade rows (Windows only; the Windows CI job runs its -Check on the real .msi).
 * Here: the script sets the flag 256 and both installers' builds run it, for DEV only.
 */
class MsiDevUpgradeTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "scripts/msi-dev-upgrade.ps1").exists() }

    // issue: SF-039
    @Test fun theScriptSetsTheSameVersionFlagOnTheUpgradeRows() {
        val script = File(root, "scripts/msi-dev-upgrade.ps1").readText()
        assertContains(script, "-bor 256")
        assertContains(script, "DELETE FROM ``Upgrade``")
        assertContains(script, "INSERT INTO ``Upgrade``")
        assertTrue("UPDATE ``Upgrade``" !in script, "Attributes is part of the primary key: delete and insert, never update")
        assertContains(script, "-Check")
    }

    // issue: SF-039
    @Test fun serverAndClientDevInstallersRunItAndProductionNever() {
        for (module in listOf("desktop/windows/build.gradle.kts", "desktop/windows/client/build.gradle.kts")) {
            val gradle = File(root, module).readText()
            assertContains(gradle, "scripts/msi-dev-upgrade.ps1")
            assertContains(gradle, "onlyIf { devBuild && ")
            assertContains(gradle, "allowDevUpgrade")
        }
        assertFalse("-bor 256" in File(root, "scripts/msi-firewall.ps1").readText())
    }

    // issue: SF-039 — the real laptop showed the Upgrade row alone still gives 1638: both builds of one version carry the same
    // ProductCode (jpackage derives it from name and version), so each DEV build gets its own, plus a new PackageCode.
    @Test fun everyDevBuildGetsItsOwnProductCodeAndPackageCode() {
        val script = File(root, "scripts/msi-dev-upgrade.ps1").readText()
        assertContains(script, "[guid]::NewGuid()")
        assertContains(script, "SET ``Value``='\$guid' WHERE ``Property``='ProductCode'")
        assertContains(script, "SummaryInformation")
        assertContains(script, "@([int]9,")
        assertContains(script, "KsDevBuild")
        // -Check fails unless the ProductCode is this build's own.
        assertContains(script, "is not this DEV build's own")
        assertFalse("UpgradeCode``='" in script.substringAfter("SET ``Value``"), "the UpgradeCode stays")
        // Production never runs it (see the Gradle test above), and the firewall script never touches the identity.
        assertFalse("ProductCode" in File(root, "scripts/msi-firewall.ps1").readText())
    }

    // PowerShell is not on every build machine, so the scripts' brackets are counted here: a stray ")" only showed on Windows.
    @Test fun theMsiScriptsHaveBalancedBrackets() {
        for (name in listOf("msi-dev-upgrade.ps1", "msi-firewall.ps1")) {
            val code = File(root, "scripts/$name").readText()
                .replace(Regex("(?s)<#.*?#>"), "")
                .replace(Regex("(?m)^\\s*#.*$"), "")
                .replace(Regex("\"(?:[^\"`]|`.)*\""), "\"\"")
                .replace(Regex("'[^']*'"), "''")
                .replace(Regex("(?m)\\s#\\s.*$"), "")
            val stack = ArrayDeque<Char>()
            val pairs = mapOf(')' to '(', '}' to '{', ']' to '[')
            for ((n, c) in code.withIndex()) {
                if (c in "({[") stack.addLast(c)
                if (c in ")}]") assertTrue(stack.removeLastOrNull() == pairs[c], "$name: unbalanced '$c' near: " + code.substring(maxOf(0, n - 60), n + 1))
            }
            assertTrue(stack.isEmpty(), "$name: unclosed ${stack.toList()}")
        }
    }
}
