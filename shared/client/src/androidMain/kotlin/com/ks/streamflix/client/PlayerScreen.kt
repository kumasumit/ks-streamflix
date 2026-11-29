package com.ks.streamflix.client

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_player_error
import com.ks.streamflix.client.ui.formatTime
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

private const val SEEK_MS = 10_000L
private const val PROGRESS_EVERY_MS = 10_000L
private const val CONTROLS_HIDE_MS = 4_000L

/**
 * The built-in player screen on a [PlaybackEngine]. Remote and keyboard: OK or Space plays and
 * pauses, left and right seek 10 s, Back stops. On a phone a tap shows the controls and pauses.
 */
@Composable
fun PlayerScreen(request: PlayRequest, isTv: Boolean, newEngine: () -> PlaybackEngine, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit) {
    val engine = remember {
        newEngine().apply {
            open(PlaybackSource(
                url = request.url, title = request.title, headers = request.headers, hls = request.hls,
                externalSubtitles = listOfNotNull(request.subtitle?.let { ExternalSubtitle(it.url, it.language, it.label) }),
            ), request.startMs)
        }
    }
    val state by engine.state.collectAsState()
    val playing = state.playing
    val position = state.positionMs
    val duration = state.durationMs
    var controlsShownAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var tick by remember { mutableIntStateOf(0) }
    var exited by remember { mutableStateOf(false) }

    fun exit() {
        if (exited) return
        exited = true
        val p = engine.positionMs
        val d = engine.state.value.durationMs
        engine.release()
        onExit(p, d)
    }

    LaunchedEffect(state.ended) { if (state.ended) exit() }
    DisposableEffect(engine) { onDispose { engine.release() } }
    // The controls are redrawn every half second; the server hears the position every 10 s.
    LaunchedEffect(engine) {
        var lastSaved = System.currentTimeMillis()
        while (true) {
            delay(500)
            tick++
            val s = engine.state.value
            if (s.playing && System.currentTimeMillis() - lastSaved >= PROGRESS_EVERY_MS) {
                lastSaved = System.currentTimeMillis()
                onProgress(s.positionMs, s.durationMs)
            }
        }
    }
    BackHandler { exit() }

    val focus = remember { FocusRequester() }
    fun showControls() { controlsShownAt = System.currentTimeMillis() }
    fun togglePlay() { if (engine.state.value.playing) engine.pause() else engine.play(); showControls() }
    fun seek(by: Long) { engine.seekTo(engine.positionMs + by); showControls() }
    /** The next audio track (films with several languages or a commentary), shown in the controls. */
    fun nextAudio() {
        val tracks = engine.state.value.audioTracks
        if (tracks.size > 1) engine.selectAudioTrack(tracks[(tracks.indexOfFirst { it.selected } + 1) % tracks.size].id)
        showControls()
    }


    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(focus)
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.MediaPlayPause -> { togglePlay(); true }
                    Key.DirectionLeft, Key.MediaRewind -> { seek(-SEEK_MS); true }
                    Key.DirectionRight, Key.MediaFastForward -> { seek(SEEK_MS); true }
                    Key.DirectionUp -> { showControls(); true }
                    Key.DirectionDown -> { nextAudio(); true }
                    else -> false
                }
            }
            .focusable()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                if (isTv) togglePlay() else showControls()
            },
        contentAlignment = Alignment.Center,
    ) {
        engine.VideoSurface(if (state.videoAspect > 0f) Modifier.aspectRatio(state.videoAspect) else Modifier)
        if (state.error != null) Text(stringResource(Res.string.client_player_error), color = Color.White)
        if (state.cues.isNotEmpty()) {
            Text(
                state.cues, color = Color.White, style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (isTv) 96.dp else 72.dp, start = 48.dp, end = 48.dp)
                    .background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        val visible = !playing || System.currentTimeMillis() - controlsShownAt < CONTROLS_HIDE_MS || tick < 0
        if (visible && state.error == null) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = if (isTv) 48.dp else 16.dp, vertical = if (isTv) 27.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(request.title, color = Color.White, style = MaterialTheme.typography.titleMedium)
                LinearProgressIndicator(
                    progress = { if (duration > 0) position.toFloat() / duration else 0f },
                    modifier = Modifier.fillMaxWidth(), color = Color.White, trackColor = Color.White.copy(alpha = 0.25f),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text((if (playing) "▶ " else "❚❚ ") + formatTime(position), color = Color.White)
                    Text(formatTime(duration), color = Color.White)
                }
                if (state.audioTracks.size > 1) {
                    val audio = state.audioTracks.firstOrNull { it.selected }
                    // Down on the remote, or a tap here, picks the next audio track.
                    Text("♪ " + (listOfNotNull(audio?.language, audio?.label).joinToString(" · ").ifEmpty { "–" }) + "  (${state.audioTracks.indexOf(audio) + 1}/${state.audioTracks.size})",
                        color = Color.White, modifier = Modifier.clickable { nextAudio() })
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}
