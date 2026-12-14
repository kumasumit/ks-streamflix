package com.ks.streamflix.client

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertTrue

/**
 * SF-081: the Android apps leave out every desktop native folder that ks-utility's engines carry
 * (macOS PDF helper, RAR libraries built for the machine that runs the build). A build on Linux CI
 * once put `natives/linux-x64/…` in the APK because only the macOS folder was excluded.
 * The release build's `verifyNoDesktopNatives*` task reads the real APKs; this checks the rule on any computer.
 */
class AndroidPackagingTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() && File(it, "mobile/android").isDirectory }
    private val build = File(root, "build.gradle.kts").readText()

    // issue: SF-081
    @Test fun everyDesktopNativeFolderIsLeftOutOfTheApks() {
        assertContains(build, "excludes += \"natives/**\"")
        assertTrue("excludes += \"natives/macos-arm64/**\"" !in build, "an exclude for one OS only would let the others in")
        assertContains(build, "verifyNoDesktopNatives")
    }
}
