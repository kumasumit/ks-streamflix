package com.ks.streamflix.windows

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertTrue

/**
 * SF-058: the release workflow took the trains only from a manual run, so a tag (trains empty) built the single desktop
 * app with profiles, several servers and the client switched off. A tag now builds from gradle.properties (A and B on),
 * with both desktop apps; a manual run with no trains takes the same path.
 */
class ReleaseTagPathTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, ".github/workflows/release.yml").exists() }
    private val workflow = File(root, ".github/workflows/release.yml").readText()

    // issue: SF-058
    @Test fun gradlePropertiesSwitchOnTheClientAndTrainBAndNothingElse() {
        val props = File(root, "gradle.properties").readLines().filter { !it.trim().startsWith("#") }
        assertTrue("streamflix.trains=A,B" in props, "a tag builds from gradle.properties: trains A and B")
        assertTrue(props.any { it.trim() == "streamflix.flags=" }, "QR stays off")
    }

    // issue: SF-058
    @Test fun aTagAndAManualRunWithNoTrainsBuildBothDesktopApps() {
        val condition = "(github.event_name != 'workflow_dispatch' || inputs.trains == '' || contains(inputs.trains, 'A'))"
        assertContains(workflow, "desktop-apps: \${{ $condition && '[")
        assertContains(workflow, "mac-module: \${{ !$condition && ':desktop:mac'")
        assertContains(workflow, "windows-module: \${{ !$condition && ':desktop:windows'")
        assertContains(workflow, "\"mac-module\":\":desktop:mac:client\"")
        assertContains(workflow, "\"windows-module\":\":desktop:windows:client\"")
    }

    // issue: SF-058
    @Test fun typedTrainsStillOverrideTheFileOnAManualRun() {
        assertContains(workflow, "inputs.trains != '' && format('streamflix.trains={0}', inputs.trains)")
    }
}
