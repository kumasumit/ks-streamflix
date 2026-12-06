package com.ks.streamflix.client.desktop

import com.ks.streamflix.client.devAutoPair
import com.ks.streamflix.client.UpdateMenuBar
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path as DrawPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.ks.streamflix.api.Trains
import com.ks.streamflix.client.DesktopUpdateInstaller
import com.ks.streamflix.client.DesktopVariant
import com.ks.streamflix.client.GitHubUpdater
import com.ks.streamflix.client.PrefsSettings
import com.ks.streamflix.client.plugin.SearchPlugin
import com.ks.streamflix.secrets.SecureStore
import com.ks.streamflix.client.desktopReleaseFile
import com.ks.streamflix.client.plugin.AppUpdatePlugin
import com.ks.streamflix.client.plugin.MediaInfoPlugin
import com.ks.streamflix.client.plugin.MetadataPlugin
import com.ks.streamflix.client.plugin.PhotosPlugin
import com.ks.streamflix.client.plugin.SongsPlugin
import com.ks.streamflix.client.plugin.PlaybackMarksPlugin
import com.ks.streamflix.client.plugin.SubtitlesPlugin
import com.ks.streamflix.client.plugin.TranscodePlugin
import com.ks.streamflix.client.plugin.WatchStatePlugin
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.StreamflixApp
import com.ks.utility.appupdate.UpdatePlatform
import com.ks.utility.playbackengine.vlc.NativeVideoOutput
import com.ks.utility.playbackengine.vlc.VlcLocation
import com.ks.utility.playbackengine.vlc.VlcPlayerEngine
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.nio.file.Path
import kotlinx.coroutines.delay

/** How long a window closed while playing waits for the position to reach the server. */
private const val CLOSE_AFTER_SAVING_MS = 1_500L

/** What each platform's entry point gives the client. */
class ClientConfig(
    /** Where the device credential is kept ([ClientApp.id]'s folder). */
    val dataDir: Path,
    /** The computer's name, suggested when pairing. */
    val deviceName: String,
    val vlcLocations: List<VlcLocation>,
    val vlcArgs: List<String> = emptyList(),
    /** libVLC's hardware decoding option, for the files it can be used with. */
    val hardwareDecoding: String? = null,
    /** The platform's own video output (macOS's layer under the window). */
    val videoOutput: NativeVideoOutput? = null,
    /** Keeps the computer and its display awake while true. */
    val keepAwake: (Boolean) -> Unit = {},
    /** SF-034, DEV client only: the seeded test server's `dev-test-server.json` (`--dev-pair <file>` or STREAMFLIX_DEV_PAIR); a production client ignores it. */
    val devPairFile: java.nio.file.Path? = null,
    /** DEV client only: the profile to open after pairing (`--dev-profile <name>`), its PIN read from the same file. */
    val devProfile: String? = null,
)

/** The plugins the desktop client includes (specs/media-server-plan.md), the update one aside. */
fun clientPlugins() = listOf(
    WatchStatePlugin(), MetadataPlugin(), MediaInfoPlugin(),
    // Subtitles first: the transcode plugin needs the subtitle choice (burn-in).
    SubtitlesPlugin(), TranscodePlugin(),
    PhotosPlugin(), SongsPlugin(), SearchPlugin(),
    PlaybackMarksPlugin(),
)

/** The desktop client: one window with the shared app and its own player. Closing it quits. */
fun runDesktopClient(config: ClientConfig) {
    check(Trains.A) { "The desktop client is part of phase 2's train A (-Pstreamflix.trains=A)" }
    // A native video output sits under the window: Compose must draw see-through there.
    if (config.videoOutput != null) System.setProperty("compose.interop.blending", "true")
    val app = ClientApp.current
    val version = System.getProperty("streamflix.version") ?: "0.0.0"
    val engine = VlcPlayerEngine.create(config.vlcLocations, config.vlcArgs, config.hardwareDecoding, config.videoOutput)
    val settings = clientSettings(PrefsSettings(app.settingsNode), config.dataDir, if (Trains.B) SecureStore.system("${app.id}.keys") else null)
    val screen = ClientScreen(config.keepAwake)
    val updates = UpdatePlatform.current()?.takeIf { it != UpdatePlatform.ANDROID }?.let { platform ->
        val installer = DesktopUpdateInstaller({ engine.release() }, app.name, app.updateFolder)
        GitHubUpdater(GitHubUpdater.REPO, version, platform, settings, installer, file = desktopReleaseFile(platform, server = false)).also { it.start() }
    }
    val host = DesktopClientHost(version, settings, engine, config.deviceName, screen)
    val vm = AppViewModel(host, clientPlugins() + listOfNotNull(updates?.let(::AppUpdatePlugin)), watchServer = true)
    // SF-056: a profile's PIN comes from the pair file, so --dev-profile alone cannot work: say so and stop, never do nothing.
    devProfileNeedsPairFile(host.isDev, config.devProfile, config.devPairFile)?.let { System.err.println(it); kotlin.system.exitProcess(2) }
    config.devPairFile?.takeIf { host.isDev && java.nio.file.Files.isRegularFile(it) }?.let { vm.devAutoPair(java.nio.file.Files.readString(it), config.devProfile) }

    application {
        val windowState = rememberWindowState(size = DpSize(1120.dp, 760.dp))
        val state by vm.state.collectAsState()
        var closing by remember { mutableStateOf(false) }
        fun quit() {
            config.keepAwake(false)
            engine.release()
            exitApplication()
        }
        // Closed while playing: the player is left first, so the position is saved, then the app ends.
        LaunchedEffect(closing) {
            if (closing) {
                delay(CLOSE_AFTER_SAVING_MS)
                quit()
            }
        }
        Window(
            visible = !closing,
            onCloseRequest = {
                val playing = vm.state.value.screen as? Screen.Playing
                if (playing == null) {
                    quit()
                } else {
                    val s = engine.state.value
                    vm.playbackStopped(playing.item, s.positionMs, s.durationMs)
                    closing = true
                }
            },
            state = windowState,
            title = app.name,
            // The app's own icon (title bar, Windows taskbar), never the framework's default.
            icon = remember { ClientIcon(app.dev) },
            onPreviewKeyEvent = { e ->
                if (com.ks.streamflix.client.WindowRules.isFullScreenKey(e)) {
                    // F11 is full screen on every screen (SF-025).
                    screen.fullScreen = !screen.fullScreen
                    true
                } else {
                    // The player handles its own keys.
                    e.type == KeyEventType.KeyDown && e.key == Key.Escape && vm.state.value.screen !is Screen.Playing && vm.back()
                }
            },
        ) {
            com.ks.streamflix.client.WindowFrameEffects(window, windowState, screen.fullScreen) { screen.fullScreen = it }
            // Full screen is the player's: leaving it returns the window.
            LaunchedEffect(state.screen is Screen.Playing) { if (state.screen !is Screen.Playing) screen.fullScreen = false }
            // Back in front: what is on screen is loaded again.
            androidx.compose.runtime.DisposableEffect(Unit) {
                val listener = object : WindowFocusListener {
                    override fun windowGainedFocus(e: WindowEvent) { if (e.oppositeWindow == null) vm.onForeground() }
                    override fun windowLostFocus(e: WindowEvent) = Unit
                }
                window.addWindowFocusListener(listener)
                onDispose { window.removeWindowFocusListener(listener) }
            }
            val language = com.ks.streamflix.client.settings.resolveLanguage(state.language, vm.host.preferredLanguages)
            if (com.ks.streamflix.client.drawsOwnMenuBar) {
                // Windows: the Help menu is part of the content (SF-049); no Swing menu bar.
                StreamflixApp(vm, header = { com.ks.streamflix.client.ProvideLanguage(language) { com.ks.streamflix.client.WindowsHelpMenu(vm, updates, screen.fullScreen) } })
            } else {
                UpdateMenuBar(vm, updates, language)
                StreamflixApp(vm)
            }
        }
    }
}

/**
 * The client's icon, as on its installers (packaging/icon.icns, icon.ico): a screen with a play mark
 * on an indigo rounded square (orange in a DEV build). The server's is the play mark alone, on dark.
 */
class ClientIcon(private val dev: Boolean = DesktopVariant.current.dev) : Painter() {
    override val intrinsicSize = Size(256f, 256f)

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        drawRoundRect(Color(if (dev) 0xFFC2410C else 0xFF3730A3), cornerRadius = CornerRadius(w * 0.18f, h * 0.18f))
        val white = Color(0xFFFAFAFA)
        drawRoundRect(white, Offset(w * 0.17f, h * 0.24f), Size(w * 0.66f, h * 0.43f), CornerRadius(w * 0.05f, h * 0.05f), style = Stroke(w * 0.05f))
        drawRoundRect(white, Offset(w * 0.34f, h * 0.75f), Size(w * 0.32f, h * 0.05f), CornerRadius(w * 0.025f, h * 0.025f))
        drawPath(
            DrawPath().apply {
                moveTo(w * 0.43f, h * 0.345f)
                lineTo(w * 0.62f, h * 0.455f)
                lineTo(w * 0.43f, h * 0.565f)
                close()
            },
            white,
        )
    }
}


/** The message when `--dev-profile` is given without `--dev-pair <file>` in a DEV client; null when the arguments are fine. */
internal fun devProfileNeedsPairFile(isDev: Boolean, profile: String?, pairFile: java.nio.file.Path?): String? =
    if (isDev && profile != null && pairFile == null) "--dev-profile needs --dev-pair <file>: the profile's PIN is read from that file." else null
