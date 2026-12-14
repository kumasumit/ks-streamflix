package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.api.DeviceProfile
import com.ks.streamflix.api.DiscoveryApi
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.playback.PlayGuide
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.settings.SettingsStore

/** A server found on the home network. */
data class FoundServer(
    val name: String,
    val address: String,
    val serverId: String = "",
    /** Which copy of a moved server answered (phase 2, train C); null: never moved. */
    val instance: Long? = null,
)

/**
 * Pairing with a server by PIN over TLS (specs/plan-phase1-security.md): the phone and TV apps.
 * The desktop window has none; it runs on the server computer and signs in there.
 */
interface DevicePairing {
    /** Trusts the server whose key hashes to [serverId], for the app's requests and its player. */
    fun trust(serverId: String)

    /** Trusts [serverId]'s key and no other server's; null trusts none (several servers, phase 2 train B). */
    fun trustOnly(serverId: String?)

    /** The app's requests to the server whose key hashes to [serverId], which reach no other (several servers). */
    fun transport(serverId: String): HttpTransport

    /** [transport], giving up as asked, for trying an address (phase 2, train D). */
    fun probe(serverId: String, connectMillis: Int, readMillis: Int): HttpTransport = transport(serverId)

    /** The device's own name, suggested when pairing. */
    val deviceName: String

    /** Accepts [server]'s key (`https://host:port`) for the coming [pair]; it is checked by the pairing itself. */
    suspend fun begin(server: String)

    /** Runs J-PAKE with [pin] against [client]'s server, which lists this device as [name]; on success the server is trusted from then on. */
    suspend fun pair(client: com.ks.streamflix.client.net.StreamflixClient, pin: String, name: String): PairedServer

    /**
     * Pairs with the server a QR code's or pasted [link] names, listed there as [name] (phase 2,
     * train B; specs/qr-pairing.md). [accept] sees the server before the code's secret is proved and
     * refuses it by throwing; on success the server is trusted from then on.
     */
    suspend fun pairLink(link: com.ks.streamflix.api.PairingLink, name: String, accept: (com.ks.streamflix.api.QrChallenge) -> Unit): LinkedServer =
        throw com.ks.streamflix.client.net.ApiException(0, "client.qr.unsupported")
}

/** The server a link paired with, and the [address] (`https://host:port`) that answered. */
class LinkedServer(val address: String, val paired: PairedServer)

data class PairedServer(val serverId: String, val serverName: String, val credential: String)

/** A subtitle file for the built-in player (WebVTT, fetched with the same headers as the video). */
data class PlaySubtitle(
    val url: String,
    val language: String?,
    val label: String,
    /** The server's copy of a track that is inside the file: played directly, the player has that already. */
    val embedded: Boolean = false,
)

/** A subtitle inside the file, chosen on an item's page: its place among the file's subtitle tracks. */
data class EmbeddedSubtitle(val position: Int, val language: String?)

/** An audio track chosen on an item's page: its ffprobe index, and its place among the file's audio tracks. */
data class ChosenAudio(val streamIndex: Int, val position: Int)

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
    /** The paired server's keys: the player refuses any other server, on every request. Empty: not pinned by the player. */
    val serverPins: Set<String> = emptySet(),
    /** The player failed on what it was given: the server is asked to convert it. */
    val convert: Boolean = false,
    /** Skip buttons and Next episode (phase 2, train A: plugin `playback-marks`); null: none. */
    val guide: PlayGuide? = null,
    /** Which try this is after the server was lost and found again (train D): each gets a new player. */
    val attempt: Int = 0,
    /** The audio chosen on the item's page; null: the player's own choice. */
    val audio: ChosenAudio? = null,
    /** [subtitle] when it is inside the file. */
    val embeddedSubtitle: EmbeddedSubtitle? = null,
    /** The video itself. */
    val item: Item? = null,
    /**
     * For an episode: those that follow one another around it, itself included, in order. For a
     * song: the queue it was started from (itself alone without one).
     */
    val episodes: List<Item> = emptyList(),
    /** What the queued songs' tags say, by item. */
    val songs: Map<Long, SongInfo> = emptyMap(),
) {
    val previous: Item? get() = episodes.getOrNull(episodes.indexOfFirst { it.id == item?.id } - 1)
    val next: Item? get() = episodes.indexOfFirst { it.id == item?.id }.let { at -> if (at < 0) null else episodes.getOrNull(at + 1) }
}

/** A song's artist and album, for the player. */
data class SongInfo(val artist: String? = null, val album: String? = null)

/** A song or a music video: it plays with the song controls. */
val Item.isSong: Boolean get() = kind == ItemKind.SONG || kind == ItemKind.MUSIC_VIDEO

/** Why the built-in player could not play. */
enum class PlaybackProblem {
    /** The server's key is not the paired one. */
    UNTRUSTED,
    /** The server refused the request. */
    UNAUTHORIZED,
    /** The server cannot be reached. */
    NETWORK,
    /** This device cannot play what it was given; a conversion may help. */
    FORMAT,
    /** Anything else. */
    OTHER,
}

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

    /** The first field or button of a screen takes the keyboard focus by itself: a TV (remote) and a desktop window (SF-042: with no focus owner macOS accessibility and VoiceOver find nothing to read or type into). */
    val focusesFirstField: Boolean get() = isTv

    /** Asks for the system's permission to use the home network where there is one (Android 17); false when refused. */
    suspend fun allowLocalNetwork(): Boolean = true

    /** Whether the home network may be used now, without asking (SF-023: the search starts by itself only when it may). */
    fun localNetworkAllowed(): Boolean = true

    /** Servers answering on the home network within a moment. */
    suspend fun discover(): List<FoundServer>

    /** What the built-in player plays, for the server's direct play / remux / transcode decision; null without a built-in player. */
    val deviceProfile: DeviceProfile? get() = null

    /** Pairing by PIN (phone and TV); null: sign in on this computer (the desktop window). */
    val pairing: DevicePairing? get() = null

    /** The lists an item's page opens to choose audio and subtitles. */
    val trackLists: TrackLists get() = PlainTrackLists

    /** True when the app has its own player screen (Android); otherwise [openExternally] plays. */
    val hasPlayer: Boolean

    /**
     * Opens PDFs for the Documents viewer (the OS's own renderer, ks-utility's file-engine); null
     * where there is none. Nothing starts until a PDF is opened.
     */
    val pdf: com.ks.streamflix.client.document.PdfOpener? get() = com.ks.streamflix.client.document.platformPdfOpener()

    /** The built-in player stays when another video takes its place, instead of a new one for each. */
    val keepsPlayer: Boolean get() = false

    /** The phone's player turns with the phone (Settings, Playback, Screen rotation). False on a TV and on a computer. */
    val turnsWithPhone: Boolean get() = false

    /** False when the built-in player cannot send [PlayRequest.headers]: it then gets a stream link (a key in the URL). */
    val playerSendsHeaders: Boolean get() = true

    /** The built-in player checks the paired server's key itself, and gets [PlayRequest.serverPins] (phase 2, train A). */
    val pinnedPlayback: Boolean get() = false

    /**
     * The full-screen player. Calls [onProgress] about every 10 s and [onExit] with the last position.
     * [onFailure] is told when it cannot play; true means the app is trying another way.
     * [onNext] asks for the request's next episode instead of leaving (only with [PlayRequest.guide]).
     */
    @Composable
    fun Player(
        request: PlayRequest,
        onProgress: (positionMs: Long, durationMs: Long) -> Unit,
        onExit: (positionMs: Long, durationMs: Long) -> Unit,
        onFailure: (problem: PlaybackProblem, positionMs: Long) -> Boolean,
        onNext: (durationMs: Long, viewer: Viewer) -> Unit,
    )

    /** Keeps the screen on while this is composed (a slideshow). */
    @Composable
    fun KeepScreenOn() {}

    /** Opens a stream link in another player (desktop: KS JaiPlayer if installed, else the browser). */
    fun openExternally(url: String): Boolean
}

/** Applies a language to the Compose resources below it. */
@Composable
expect fun ProvideLanguage(language: String, content: @Composable () -> Unit)
