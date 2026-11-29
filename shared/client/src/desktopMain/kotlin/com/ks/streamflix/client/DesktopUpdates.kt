package com.ks.streamflix.client

import com.ks.streamflix.api.Trains
import com.ks.streamflix.client.plugin.OpenedOn
import com.ks.utility.appupdate.DesktopInstaller
import com.ks.utility.appupdate.UpdatePlatform
import java.io.File

/**
 * macOS and Windows: the verified .dmg or .msi goes to ks-utility's [DesktopInstaller], which marks
 * it as downloaded (Gatekeeper, SmartScreen), opens it and quits the app so it can be replaced
 * (at once on Windows, after a few seconds on macOS). [beforeQuit] stops the server first.
 */
class DesktopUpdateInstaller(
    beforeQuit: () -> Unit,
    appName: String = DesktopVariant.current.displayName,
    private val folder: String = "ks-streamflix-update",
) : UpdateInstaller {
    private val installer = DesktopInstaller(appName = appName, beforeQuit = beforeQuit)

    override fun downloadDir() = File(System.getProperty("java.io.tmpdir"), folder)

    override fun open(file: File): OpenedOn = when (installer.open(file)) {
        DesktopInstaller.Opened.MAC -> OpenedOn.Mac
        DesktopInstaller.Opened.WINDOWS -> OpenedOn.Windows
    }
}

/**
 * The release file of one of the two desktop apps (phase 2, train A): the server's is
 * `ks-streamflix-vX.Y.Z-server-macos-arm64.dmg`, the client's `…-vX.Y.Z-macos-arm64.dmg`, and the
 * same for Windows (`-windows-x64.msi`). Each app takes only its own.
 */
fun desktopReleaseFile(platform: UpdatePlatform, server: Boolean): Regex {
    val end = when (platform) {
        UpdatePlatform.MACOS_ARM64 -> "macos-arm64.dmg"
        UpdatePlatform.WINDOWS_X64 -> "windows-x64.msi"
        // Nothing is released for it.
        else -> return Regex("(?!)")
    }
    return Regex("""ks-streamflix-v\d+\.\d+\.\d+-""" + (if (server) "server-" else "") + Regex.escape(end))
}

/** The server app's updater, or null on a system without installers (Linux). [beforeQuit] stops the server. */
fun desktopUpdater(settings: com.ks.streamflix.client.settings.SettingsStore, version: String, beforeQuit: () -> Unit): GitHubUpdater? {
    val platform = UpdatePlatform.current()?.takeIf { it != UpdatePlatform.ANDROID } ?: return null
    return GitHubUpdater(
        GitHubUpdater.REPO, version, platform, settings, DesktopUpdateInstaller(beforeQuit),
        file = if (Trains.A) desktopReleaseFile(platform, server = true) else null,
    ).also { it.start() }
}
