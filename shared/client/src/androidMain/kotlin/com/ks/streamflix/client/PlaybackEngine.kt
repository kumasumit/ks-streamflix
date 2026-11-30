package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.ks.utility.playbackengine.player.PlayerEngine
import kotlinx.coroutines.flow.StateFlow

/**
 * The engine under the built-in player on the phone and Google TV. StreamFlix's player screen
 * ([PlayerScreen]) drives it; resume, watch progress, the choice of subtitles and the server's
 * direct / remux / transcode decision stay in StreamFlix. One engine plays one item and is
 * [release]d when the screen closes.
 */
interface PlaybackEngine {
    val state: StateFlow<PlaybackState>

    /** The engine in the form ks-utility's player screen drives. */
    val shared: PlayerEngine

    /** What the next video opened through [shared] needs besides its address: the headers and keys for its subtitle files. */
    fun prepare(source: PlaybackSource)

    /** Opens [source] at [startMs] and starts playing. */
    fun open(source: PlaybackSource, startMs: Long)
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setSpeed(speed: Float)

    /** Picks an audio track from [PlaybackState.audioTracks]. */
    fun selectAudioTrack(id: String)

    /** Picks a subtitle track from [PlaybackState.subtitleTracks]; null turns subtitles off. */
    fun selectSubtitleTrack(id: String?)

    /** Fetches [subtitle] and shows it in place of the one shown. */
    fun showSubtitle(subtitle: ExternalSubtitle)

    /** Changes how the sound is processed. */
    fun setSound(sound: Sound)

    /** The current position, read now (the state is updated about twice a second). */
    val positionMs: Long

    /** The video in [modifier]'s space: whole (bars where its shape differs), or filling it with the edges cut off ([fill]). */
    @Composable
    fun VideoSurface(modifier: Modifier, fill: Boolean)

    fun release()
}

/** How the sound is processed: [Original] leaves it untouched. */
enum class Sound { Original, Dialogue, Loud, Night, Cinema, Bass }

/** What to play: a URL with the sign-in headers, and any subtitle files from the server. */
data class PlaybackSource(
    val url: String,
    /** Shown in the media session (the TV's now-playing card, Bluetooth). */
    val title: String = "",
    val headers: Map<String, String> = emptyMap(),
    /** The server's conversion: an HLS playlist. */
    val hls: Boolean = false,
    val externalSubtitles: List<ExternalSubtitle> = emptyList(),
    /** The server's keys: every request, subtitles included, goes only to a server holding one. */
    val serverPins: Set<String> = emptySet(),
)

/** A subtitle file (WebVTT) beside the stream, fetched with the same headers. */
data class ExternalSubtitle(val url: String, val language: String?, val label: String?, val selected: Boolean = true)

data class PlaybackTrack(val id: String, val label: String?, val language: String?, val selected: Boolean)

data class PlaybackState(
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val ended: Boolean = false,
    /** A playback error's message; the item can't play. */
    val error: String? = null,
    /** Why, where the engine says. */
    val problem: PlaybackProblem? = null,
    /** Width / height of the shown picture, 0 until known. */
    val videoAspect: Float = 0f,
    /** The subtitle text shown now, empty when none. */
    val cues: String = "",
    val speed: Float = 1f,
    val audioTracks: List<PlaybackTrack> = emptyList(),
    val subtitleTracks: List<PlaybackTrack> = emptyList(),
)
