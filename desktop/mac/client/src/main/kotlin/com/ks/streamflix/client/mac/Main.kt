package com.ks.streamflix.client.mac

import com.ks.streamflix.client.desktop.ClientApp
import com.ks.streamflix.client.desktop.ClientConfig
import com.ks.streamflix.client.desktop.devPairFile
import com.ks.streamflix.client.desktop.devProfileName
import com.ks.streamflix.client.desktop.runDesktopClient
import com.ks.utility.playbackengine.mac.MacVideoLayer
import com.ks.utility.playbackengine.vlc.BundledVlc
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

/** macOS entry point of the desktop client. It plays through the libVLC bundled in the app. */
fun main(args: Array<String>) {
    // Before the server app was renamed, its start-at-login item named "KS StreamFlix.app", which is
    // now this app's name: a start in the background is the server's, so this app does not open.
    if ("--background" in args) return
    System.setProperty("apple.awt.application.name", ClientApp.current.name)
    val awake = KeepAwake()
    runDesktopClient(
        ClientConfig(
            dataDir = Paths.get(System.getProperty("user.home"), "Library", "Application Support", ClientApp.current.id),
            deviceName = computerName(),
            // Only the bundled copy: an installed VLC is never used.
            vlcLocations = listOfNotNull(BundledVlc.location()),
            // As KS JaiPlayer on the same Mac: software decoding by default, VideoToolbox for the
            // files the engine can use it with, and the system's video layer (HDR).
            vlcArgs = listOf("--codec=avcodec,all", "--avcodec-hw=none"),
            hardwareDecoding = ":codec=videotoolbox,avcodec,all",
            videoOutput = MacVideoLayer.load(),
            keepAwake = awake::set,
            devPairFile = devPairFile(args),
            devProfile = devProfileName(args),
        ),
    )
}

/** No display or idle sleep while a video plays: `caffeinate`, which ends with the app (`-w`). */
private class KeepAwake {
    private var process: Process? = null

    @Synchronized
    fun set(on: Boolean) {
        val running = process?.isAlive == true
        if (on && !running) {
            process = runCatching {
                ProcessBuilder("/usr/bin/caffeinate", "-d", "-i", "-w", ProcessHandle.current().pid().toString()).start()
            }.getOrNull()
        } else if (!on && running) {
            process?.destroy()
            process = null
        }
    }
}

/** The name in System Settings ("Study MacBook"), else the host's name. */
private fun computerName(): String = runCatching {
    val p = ProcessBuilder("/usr/sbin/scutil", "--get", "ComputerName").start()
    val name = p.inputStream.bufferedReader().readText().trim()
    p.waitFor(2, TimeUnit.SECONDS)
    name
}.getOrNull()?.ifEmpty { null } ?: runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrDefault("Mac")
