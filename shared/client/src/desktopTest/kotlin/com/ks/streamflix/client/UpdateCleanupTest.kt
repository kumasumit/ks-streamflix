package com.ks.streamflix.client

import com.ks.streamflix.client.plugin.OpenedOn
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.utility.appupdate.DesktopInstaller
import com.ks.utility.appupdate.UpdatePlatform
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** SF-026: old installers are removed at start (ks-utility KU-037); a quarantined update says so (KU-038). */
class UpdateCleanupTest {
    private fun folder(vararg names: String): File = Files.createTempDirectory("upd").toFile().also { d -> names.forEach { File(d, it).writeText("x") } }

    private fun updater(version: String, dir: File) = GitHubUpdater(
        GitHubUpdater.REPO, version, UpdatePlatform.MACOS_ARM64, MemorySettings(),
        object : UpdateInstaller {
            override fun downloadDir() = dir
            override fun open(file: File) = OpenedOn.Mac
        },
        fetch = { "[]" },
    )

    // issue: SF-026
    @Test fun installersOfTheRunningVersionAndOlderAreRemovedAtStartAndNewerOnesStay() {
        val dir = folder("ks-streamflix-v1.7.0-macos-arm64.dmg", "ks-streamflix-v1.8.0-macos-arm64.dmg", "ks-streamflix-v1.9.0-macos-arm64.dmg", "notes.txt")
        assertEquals(2, updater("1.8.0", dir).cleanUp())
        assertEquals(setOf("ks-streamflix-v1.9.0-macos-arm64.dmg", "notes.txt"), dir.list()!!.toSet())
    }

    // issue: SF-026
    @Test fun aDevBuildRemovesNothing() {
        val dir = folder("ks-streamflix-v1.7.0-macos-arm64.dmg")
        assertEquals(0, updater("1.8.0-dev+abc1234", dir).cleanUp())
        assertEquals(1, dir.list()!!.size)
    }

    // issue: SF-026
    @Test fun anUpdateThatKeepsItsQuarantineMarkIsToldApartFromOtherHandOffs() {
        val installer = DesktopUpdateInstaller({})
        assertEquals(OpenedOn.MacQuarantined, installer.handedOn(DesktopInstaller.Opened.MAC, DesktopInstaller.Why.QUARANTINE_REMAINS))
        assertEquals(OpenedOn.Mac, installer.handedOn(DesktopInstaller.Opened.MAC, DesktopInstaller.Why.NOT_SIGNED))
        assertEquals(OpenedOn.Windows, installer.handedOn(DesktopInstaller.Opened.WINDOWS, DesktopInstaller.Why.NOT_MAC))
        assertTrue(OpenedOn.values().contains(OpenedOn.MacQuarantined))
    }
}
