package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.DeviceProfile
import com.ks.streamflix.api.DiscoveryApi
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.settings.SettingsStore

/** A server found on the home network. */
data class FoundServer(val name: String, val address: String, val serverId: String = "")

/**
 * Pairing with a server by PIN over TLS (specs/plan-phase1-security.md): the phone and TV apps.
 * The desktop window has none; it runs on the server computer and signs in there.
 */
interface DevicePairing {
    /** Trusts the server whose key hashes to [serverId], for the app's requests and its player. */
    fun trust(serverId: String)

    /** The device's own name, suggested when pairing. */
    val deviceName: String

    /** Accepts [server]'s key (`https://host:port`) for the coming [pair]; it is checked by the pairing itself. */
    suspend fun begin(server: String)

    /** Runs J-PAKE with [pin] against [client]'s server, which lists this device as [name]; on success the server is trusted from then on. */
    suspend fun pair(client: com.ks.streamflix.client.net.StreamflixClient, pin: String, name: String): PairedServer
}

data class PairedServer(val serverId: String, val serverName: String, val credential: String)

/** A subtitle file for the built-in player (WebVTT, fetched with the same headers as the video). */
data class PlaySubtitle(val url: String, val language: String?, val label: String)

/**
 * What the built-in player is asked to play. [subtitle] is the one to show, or null for none.
 * A server-side conversion is an HLS stream ([hls]) with the item's whole length and timeline.
 */
data class PlayRequest(
    val url: String,
    val headers: Map<String, String>,
    val title: String,
    val startMs: Long,
    val subtitle: PlaySubtitle? = null,
    /** A picture subtitle (ffprobe index) to burn in on the server. */
    val burnSubtitleIndex: Int? = null,
    val hls: Boolean = false,
    /** Every text subtitle of the item, for choosing one while watching. */
    val subtitles: List<PlaySubtitle> = emptyList(),
)

/** What each platform gives the shared app. */
interface PlatformHost {
    /** A TV: D-pad layout, overscan margins. */
    val isTv: Boolean
    val settings: SettingsStore
    val transport: HttpTransport
    /** The system's preferred languages (BCP 47), for "Same as the system". */
    val preferredLanguages: List<String>
    val appVersion: String
    /** A DEV build: it uses [DiscoveryApi.DEV_PORT] and connects to DEV servers only. */
    val isDev: Boolean get() = false

    /** Asks for the system's permission to use the home network where there is one (Android 17); false when refused. */
    suspend fun allowLocalNetwork(): Boolean = true

    /** Servers answering on the home network within a moment. */
    suspend fun discover(): List<FoundServer>

    /** What the built-in player plays, for the server's direct play / remux / transcode decision; null without a built-in player. */
    val deviceProfile: DeviceProfile? get() = null

    /** Pairing by PIN (phone and TV); null: sign in on this computer (the desktop window). */
    val pairing: DevicePairing? get() = null

    /** True when the app has its own player screen (Android); otherwise [openExternally] plays. */
    val hasPlayer: Boolean

    /** False when the built-in player cannot send [PlayRequest.headers]: it then gets a stream link (a key in the URL). */
    val playerSendsHeaders: Boolean get() = true

    /** The full-screen player. Calls [onProgress] about every 10 s and [onExit] with the last position. */
    @Composable
    fun Player(request: PlayRequest, onProgress: (positionMs: Long, durationMs: Long) -> Unit, onExit: (positionMs: Long, durationMs: Long) -> Unit)

    /** Keeps the screen on while this is composed (a slideshow). */
    @Composable
    fun KeepScreenOn() {}

    /** Opens a stream link in another player (desktop: KS JaiPlayer if installed, else the browser). */
    fun openExternally(url: String): Boolean
}

/** Applies a language to the Compose resources below it. */
@Composable
expect fun ProvideLanguage(language: String, content: @Composable () -> Unit)
