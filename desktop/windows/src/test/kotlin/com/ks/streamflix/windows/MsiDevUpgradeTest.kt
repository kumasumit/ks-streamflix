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
}
