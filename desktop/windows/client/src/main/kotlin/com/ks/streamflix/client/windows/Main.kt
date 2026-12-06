package com.ks.streamflix.client.windows

import com.ks.streamflix.client.desktop.ClientApp
import com.ks.streamflix.client.desktop.ClientConfig
import com.ks.streamflix.client.desktop.devPairFile
import com.ks.streamflix.client.desktop.devProfileName
import com.ks.streamflix.client.desktop.runDesktopClient
import com.ks.utility.playbackengine.vlc.BundledVlc
import java.nio.file.Paths
import java.util.Base64

/** Windows entry point of the desktop client. It plays through the libVLC bundled in the app. */
fun main(args: Array<String>) {
    // A start in the background is the server app's (its start-at-login value): this app does not open.
    if ("--background" in args) return
    val appData = System.getenv("APPDATA") ?: Paths.get(System.getProperty("user.home"), "AppData", "Roaming").toString()
    val awake = KeepAwake()
    runDesktopClient(
        ClientConfig(
            dataDir = Paths.get(appData, ClientApp.current.id),
            deviceName = System.getenv("COMPUTERNAME")?.ifEmpty { null } ?: "Windows PC",
            // Only the bundled copy: an installed VLC is never used.
            vlcLocations = listOfNotNull(BundledVlc.location()),
            keepAwake = awake::set,
            devPairFile = devPairFile(args),
            devProfile = devProfileName(args),
        ),
    )
}

/**
 * No display or idle sleep while a video plays: `SetThreadExecutionState`, held by a hidden
 * PowerShell process that ends with the app.
 */
private class KeepAwake {
    private var process: Process? = null

    @Synchronized
    fun set(on: Boolean) {
        val running = process?.isAlive == true
        if (on && !running) {
            val script = """
                |${'$'}k = Add-Type -Name Power -Namespace KsStreamflix -PassThru -MemberDefinition '[DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint flags);'
                |[void]${'$'}k::SetThreadExecutionState([uint32]2147483651)
                |Wait-Process -Id ${ProcessHandle.current().pid()} -ErrorAction SilentlyContinue
                |""".trimMargin()
            process = runCatching {
                ProcessBuilder(
                    "powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                    "-EncodedCommand", Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE)),
                ).start()
            }.getOrNull()
        } else if (!on && running) {
            process?.destroy()
            process = null
        }
    }
}
