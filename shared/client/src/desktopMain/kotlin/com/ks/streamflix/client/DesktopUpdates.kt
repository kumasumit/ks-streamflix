package com.ks.streamflix.client

import com.ks.streamflix.api.Trains
import com.ks.streamflix.client.plugin.OpenedOn
import com.ks.utility.appupdate.DesktopInstaller
import com.ks.utility.appupdate.UpdatePlatform
import java.io.File

/**
 * macOS and Windows: the verified .dmg or .msi goes to ks-utility's [DesktopInstaller]. With a
 * release signed by the suite's key, the Mac app replaces itself and opens again; otherwise the
 * file is marked as downloaded (Gatekeeper, SmartScreen) and opened, and the app quits so it can
 * be replaced (at once on Windows, after a few seconds on macOS). [beforeQuit] stops the server
 * first. [bundleId] is the Mac app's own: an update that is another app is refused.
 */
class DesktopUpdateInstaller(
    beforeQuit: () -> Unit,
    appName: String = DesktopVariant.current.displayName,
    private val folder: String = "ks-streamflix-update",
    private val bundleId: String = "com.ks.streamflix" + if (DesktopVariant.current.dev) ".dev" else "",
    private val version: String = "",
) : UpdateInstaller {
    private val installer = DesktopInstaller(appName = appName, beforeQuit = beforeQuit)

    override fun downloadDir() = File(System.getProperty("java.io.tmpdir"), folder)

    override fun open(file: File): OpenedOn = openedOn(installer.open(file))

    override val checksSignature = version.isNotEmpty()

    override fun install(file: File, signed: SignedSums): OpenedOn = try {
        when (val result = installer.install(file, signed.sums, signed.signature, DesktopInstaller.Trust(bundleId, version))) {
            DesktopInstaller.Installation.Installing -> OpenedOn.MacInstalling
            is DesktopInstaller.Installation.Handed -> handedOn(result.how, result.why)
        }
    } catch (e: DesktopInstaller.RefusedException) {
        throw UpdateRefused(e.reason.name)
    }

    /** KU-038: an update that could not be cleared of macOS's quarantine mark says so, with what to do. */
    internal fun handedOn(how: DesktopInstaller.Opened, why: DesktopInstaller.Why) =
        if (why == DesktopInstaller.Why.QUARANTINE_REMAINS) OpenedOn.MacQuarantined else openedOn(how)

    private fun openedOn(how: DesktopInstaller.Opened) = when (how) {
        DesktopInstaller.Opened.MAC -> OpenedOn.Mac
        DesktopInstaller.Opened.WINDOWS -> OpenedOn.Windows
    }
}

/**
 * The release file of one of the two desktop apps (phase 2, train A): the server's is
 * `ks-streamflix-vX.Y.Z-server-macos-arm64.dmg`, the client's `…-vX.Y.Z-macos-arm64.dmg`, and the
 * same for Windows (`-windows-x64.msi`). Each app takes only its own.
 *
 * SF-072: the files will be named `ks-homehub-…` after the KS HomeHub rename (specs/plan-homehub.md),
 * so both prefixes are taken. Releases keep the `ks-streamflix-` name until one with this matcher
 * has shipped, or every desktop app installed before it would stop finding updates.
 */
fun desktopReleaseFile(platform: UpdatePlatform, server: Boolean): Regex {
    val end = when (platform) {
        UpdatePlatform.MACOS_ARM64 -> "macos-arm64.dmg"
        UpdatePlatform.WINDOWS_X64 -> "windows-x64.msi"
        // Nothing is released for it.
        else -> return Regex("(?!)")
    }
    return Regex("""ks-(?:streamflix|homehub)-v\d+\.\d+\.\d+-""" + (if (server) "server-" else "") + Regex.escape(end))
}

/** The server app's updater, or null on a system without installers (Linux). [beforeQuit] stops the server. */
fun desktopUpdater(settings: com.ks.streamflix.client.settings.SettingsStore, version: String, beforeQuit: () -> Unit): GitHubUpdater? {
    val platform = UpdatePlatform.current()?.takeIf { it != UpdatePlatform.ANDROID } ?: return null
    return GitHubUpdater(
        GitHubUpdater.REPO, version, platform, settings, DesktopUpdateInstaller(beforeQuit, version = version),
        file = if (Trains.A) desktopReleaseFile(platform, server = true) else null,
    ).also { it.start() }
}
