package com.ks.streamflix.client

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.ks.streamflix.api.Trains
import com.ks.utility.playbackengine.android.ExoPlayerEngine
import com.ks.utility.playbackengine.net.PinnedHttp
import com.ks.utility.playbackengine.player.MediaRef
import com.ks.utility.playbackengine.player.PlaybackStatus
import com.ks.utility.playbackengine.player.PlayerEngine
import com.ks.utility.playbackengine.player.ServerPin
import com.ks.utility.playbackengine.ui.VideoSurface
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [PlaybackEngine] on ks-utility's playback engine (`com.ks:playback-engine`, from KS JaiPlayer): Media3 with
 * JaiPlayer's decoder fallback, its FFmpeg AC-3 / E-AC-3 decoder and its subtitle drawing.
 *
 * With the server's pins (phase 2, train A) the module sends every request, ranges and HLS segments
 * included, only to the server holding that key, with the sign-in header. Without pins it sends no
 * headers, so the stream URL must work alone (a stream link's key, or a conversion's: its playlist
 * carries it to every segment). Subtitle files are fetched here, the same way, and handed over as
 * local files.
 */
class JaiPlayerEngine(private val context: Context, private val detailed: Boolean = Trains.A) : PlaybackEngine {
    private val engine = ExoPlayerEngine(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override val state: StateFlow<PlaybackState> = engine.state.map { s ->
        PlaybackState(
            positionMs = s.positionMs,
            durationMs = s.durationMs,
            playing = s.isPlaying,
            buffering = s.buffering,
            ended = s.status == PlaybackStatus.Ended,
            error = s.error?.name,
            problem = s.error?.takeIf { detailed }?.let(::problemOf),
            speed = s.speed,
            audioTracks = s.audioTracks.map { PlaybackTrack(it.id.toString(), it.name, it.language, it.id == s.audioTrackId) },
            subtitleTracks = s.subtitleTracks.map { PlaybackTrack(it.id.toString(), it.name, it.language, it.id == s.subtitleTrackId) },
        )
    }.stateIn(scope, SharingStarted.Eagerly, PlaybackState())

    /** The engine as ks-utility's player screen drives it: its subtitle files are fetched here. */
    override val shared: PlayerEngine = object : PlayerEngine by engine {
        override fun open(media: MediaRef, startPositionMs: Long) {
            chosenAudio = null
            engine.open(media, startPositionMs)
            // No subtitles unless one is chosen (the file's own text tracks stay off).
            engine.selectSubtitleTrack(null)
        }

        override fun addSubtitle(uri: String) =
            if (uri.startsWith("http", ignoreCase = true)) showSubtitle(ExternalSubtitle(uri, null, null)) else addFile(uri)

        override fun selectAudioTrack(id: Int) {
            chosenAudio = id
            engine.selectAudioTrack(id)
        }

        override fun release() = this@JaiPlayerEngine.release()
    }

    override fun prepare(source: PlaybackSource) {
        headers = source.headers
        pins = source.serverPins.map(::ServerPin).toSet()
    }

    override fun open(source: PlaybackSource, startMs: Long) {
        chosenAudio = null
        prepare(source)
        engine.open(MediaRef(source.url, source.title, pins, if (pins.isEmpty()) emptyMap() else headers), startMs)
        // No subtitles unless one was chosen (the file's own text tracks stay off).
        val chosen = source.externalSubtitles.firstOrNull { it.selected }
        if (chosen == null) engine.selectSubtitleTrack(null) else showSubtitle(chosen)
    }

    private var headers: Map<String, String> = emptyMap()
    private var pins: Set<ServerPin> = emptySet()
    private var subtitleFiles = 0

    override fun showSubtitle(subtitle: ExternalSubtitle) {
        val number = subtitleFiles++
        scope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { download(subtitle.url, headers, number) }.getOrNull() } ?: return@launch
            addFile(file.toURI().toString())
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun stayAwake(on: Boolean) {
        engine.player.setWakeMode(if (on) androidx.media3.common.C.WAKE_MODE_NETWORK else androidx.media3.common.C.WAKE_MODE_NONE)
    }

    /** The audio chosen for the video that is open; null: the engine's own choice. */
    private var chosenAudio: Int? = null

    /** The engine opens the video again to add a subtitle file, and forgets the audio chosen: it is chosen again. */
    private fun addFile(uri: String) {
        val before = engine.state.value.subtitleTracks.size
        engine.addSubtitle(uri)
        val audio = chosenAudio ?: return
        scope.launch {
            val reopened = withTimeoutOrNull(REOPEN_WAIT_MS) {
                engine.state.first { it.subtitleTracks.size > before && it.audioTracks.isNotEmpty() }
            }
            if (reopened != null && chosenAudio == audio) engine.selectAudioTrack(audio)
        }
    }

    /** The subtitle file, fetched with the sign-in header, in the app's cache (replaced on each play). */
    private fun download(url: String, headers: Map<String, String>, index: Int): File {
        val connection: HttpURLConnection = if (pins.isNotEmpty()) {
            PinnedHttp(pins).get(url, headers, connectMs = 10_000, readMs = 20_000)
        } else {
            (URL(url).openConnection() as HttpURLConnection).also {
                it.connectTimeout = 10_000
                it.readTimeout = 20_000
                headers.forEach(it::setRequestProperty)
            }
        }
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) { "subtitle ${connection.responseCode}" }
            val file = File(context.cacheDir, "subtitles/play-$index.vtt").apply { parentFile?.mkdirs() }
            connection.inputStream.use { input -> file.outputStream().use(input::copyTo) }
            return file
        } finally {
            connection.disconnect()
        }
    }

    override fun play() = engine.play()
    override fun pause() = engine.pause()
    override fun seekTo(positionMs: Long) {
        val duration = engine.state.value.durationMs
        engine.seekTo(if (duration > 0) positionMs.coerceIn(0, duration) else positionMs.coerceAtLeast(0))
    }
    override fun setSpeed(speed: Float) = engine.setSpeed(speed)
    override fun selectAudioTrack(id: String) { id.toIntOrNull()?.let(engine::selectAudioTrack) }
    override fun selectSubtitleTrack(id: String?) = engine.selectSubtitleTrack(id?.toIntOrNull())
    override val positionMs: Long get() = engine.player.currentPosition.coerceAtLeast(0)

    /** The module fits the picture to its own aspect ratio (or fills the space) and draws the subtitles over it. */
    @Composable
    override fun VideoSurface(modifier: Modifier, fill: Boolean) = VideoSurface(engine, modifier.fillMaxSize(), fill)

    private var released = false
    override fun release() {
        if (released) return
        released = true
        scope.cancel()
        engine.release()
    }
}

private const val REOPEN_WAIT_MS = 15_000L
