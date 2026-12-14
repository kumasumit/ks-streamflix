package com.ks.streamflix.client.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ks.streamflix.api.DeviceProfile
import com.ks.streamflix.client.DesktopVariant
import com.ks.streamflix.client.DevicePairing
import com.ks.streamflix.client.PinPairing
import com.ks.streamflix.client.PlatformHost
import com.ks.streamflix.client.PlayRequest
import com.ks.streamflix.client.PlaybackProblem
import com.ks.streamflix.client.deviceProfileOf
import com.ks.streamflix.client.discoverServers
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.utility.playbackengine.player.PlayerEngine
import java.util.Locale

/** What the player asks of the window and the computer. */
class ClientScreen(private val keepOn: (Boolean) -> Unit = {}) {
    var fullScreen by mutableStateOf(false)

    /** Keeps the computer and its display awake while [on]. */
    fun keepAwake(on: Boolean) = keepOn(on)
}

/** The macOS and Windows client: paired by PIN like the phone, with its own player on [engine]. */
class DesktopClientHost(
    override val appVersion: String,
    override val settings: SettingsStore,
    val engine: PlayerEngine,
    deviceName: String,
    val screen: ClientScreen = ClientScreen(),
    private val server: PinnedServer = PinnedServer(),
    /** What the server's direct / remux / transcode decision is told; tests narrow it. */
    private val profile: () -> DeviceProfile = { desktopProfile(engine) },
) : PlatformHost {
    override val isTv = false
    override val focusesFirstField = true
    override val transport: HttpTransport = server.transport
    override val preferredLanguages: List<String> = listOf(Locale.getDefault().toLanguageTag())
    override val isDev = DesktopVariant.current.dev
    override val pairing: DevicePairing = PinPairing(deviceName.take(64), server)
    override val hasPlayer = true
    override val pinnedPlayback = true
    override val deviceProfile: DeviceProfile get() = profile()

    override suspend fun discover() = discoverServers(port = DesktopVariant.current.port)

    @Composable
    override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) {
        val controller = remember { PlayerController(engine, request, screen, onProgress, onExit, onFailure, onNext) }
        DisposableEffect(controller) {
            controller.start()
            onDispose { controller.close() }
        }
        DesktopPlayerScreen(controller, engine)
    }

    @Composable
    override fun KeepScreenOn() {
        DisposableEffect(Unit) {
            screen.keepAwake(true)
            onDispose { screen.keepAwake(false) }
        }
    }

    override fun openExternally(url: String) = false
}

/**
 * What the bundled libVLC plays, for the server. Its software decoders have no size limit and a
 * desktop window scales any picture, so the height asked for does not follow the screen.
 */
fun desktopProfile(engine: PlayerEngine): DeviceProfile =
    deviceProfileOf(engine.capabilities(), maxHeight = 4320, maxBitrate = 200_000_000, lateMatroskaTracks = true)
