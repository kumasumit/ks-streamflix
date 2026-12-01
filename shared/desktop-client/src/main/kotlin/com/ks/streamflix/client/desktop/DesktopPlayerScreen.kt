package com.ks.streamflix.client.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ks.streamflix.client.playback.watchingSpeeds
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.client.PlaybackProblem
import com.ks.streamflix.client.playback.Prompt
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_item_episode
import com.ks.streamflix.client.resources.client_player_audio
import com.ks.streamflix.client.resources.client_player_converting
import com.ks.streamflix.client.resources.client_server_looking_yours
import com.ks.streamflix.client.resources.client_player_engine_missing
import com.ks.streamflix.client.resources.client_player_error
import com.ks.streamflix.client.resources.client_player_forward
import com.ks.streamflix.client.resources.client_player_full_screen
import com.ks.streamflix.client.resources.client_player_keep_watching
import com.ks.streamflix.client.resources.client_player_keys
import com.ks.streamflix.client.resources.client_player_leave_full_screen
import com.ks.streamflix.client.resources.client_player_mute
import com.ks.streamflix.client.resources.client_player_network
import com.ks.streamflix.client.resources.client_player_next_episode
import com.ks.streamflix.client.resources.client_player_next_in
import com.ks.streamflix.client.resources.client_player_pause
import com.ks.streamflix.client.resources.client_player_play
import com.ks.streamflix.client.resources.client_player_play_now
import com.ks.streamflix.client.resources.client_player_rewind
import com.ks.streamflix.client.resources.client_player_skip_intro
import com.ks.streamflix.client.resources.client_player_skip_recap
import com.ks.streamflix.client.resources.client_player_speed
import com.ks.streamflix.client.resources.client_player_still_watching
import com.ks.streamflix.client.resources.client_player_stop
import com.ks.streamflix.client.resources.client_player_unauthorized
import com.ks.streamflix.client.resources.client_player_unmute
import com.ks.streamflix.client.resources.client_player_untrusted
import com.ks.streamflix.client.resources.client_player_watch_credits
import com.ks.streamflix.client.resources.client_subtitles_heading
import com.ks.streamflix.client.resources.client_subtitles_off
import com.ks.streamflix.client.resources.common_back
import com.ks.streamflix.client.trackNames
import com.ks.streamflix.client.ui.formatTime
import com.ks.utility.playbackengine.player.PlayerEngine
import com.ks.utility.playbackengine.player.PlayerError
import com.ks.utility.playbackengine.ui.VideoSurface
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

private const val TICK_MS = 200L

private class Choice(val label: String, val selected: Boolean, val choose: () -> Unit)

/**
 * The desktop player on the whole window: the engine's picture with controls for the mouse and the
 * keyboard (specs/desktop-client.md lists the keys). Everything it does is [PlayerController]'s.
 */
@Composable
fun DesktopPlayerScreen(controller: PlayerController, engine: PlayerEngine) {
    val state by engine.state.collectAsState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(controller) { while (true) { controller.tick(); delay(TICK_MS) } }
    LaunchedEffect(controller) { runCatching { focus.requestFocus() } }
    val visible = controller.controlsVisible || state.status != com.ks.utility.playbackengine.player.PlaybackStatus.Playing

    Box(
        Modifier.fillMaxSize().background(Color.Black).focusRequester(focus)
            // Before any button sees it, so Space and the arrows always mean the player.
            .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown) controller.key(e.key) else false }
            .focusable()
            .pointerInput(controller) {
                awaitPointerEventScope {
                    while (true) {
                        val type = awaitPointerEvent(PointerEventPass.Initial).type
                        if (type == PointerEventType.Move || type == PointerEventType.Press || type == PointerEventType.Scroll) {
                            controller.interacted()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        VideoSurface(engine, Modifier.fillMaxSize())
        // A click on the picture plays or pauses, a double click is full screen.
        Box(
            Modifier.fillMaxSize().pointerInput(controller) {
                detectTapGestures(
                    onTap = { if (controller.menu != null) controller.closeMenu() else controller.togglePlay(); focus.requestFocus() },
                    onDoubleTap = { controller.toggleFullScreen(); focus.requestFocus() },
                )
            },
        )

        val problem = controller.problem
        val missing = state.error == PlayerError.EngineMissing
        if (problem != null || missing) {
            val message = when {
                missing -> Res.string.client_player_engine_missing
                // The server is being found again, perhaps away from home (phase 2, train D).
                controller.retrying && problem == PlaybackProblem.NETWORK -> Res.string.client_server_looking_yours
                controller.retrying -> Res.string.client_player_converting
                problem == PlaybackProblem.UNTRUSTED -> Res.string.client_player_untrusted
                problem == PlaybackProblem.UNAUTHORIZED -> Res.string.client_player_unauthorized
                problem == PlaybackProblem.NETWORK -> Res.string.client_player_network
                else -> Res.string.client_player_error
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(message), color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 48.dp))
                val back = stringResource(Res.string.common_back)
                PlayerButton(back, back) { controller.exit() }
            }
            return@Box
        }

        if (visible) {
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PlayerButton("←", stringResource(Res.string.common_back)) { controller.exit() }
                Text(controller.request.title, Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            var scrub by remember { mutableFloatStateOf(-1f) }
            val duration = state.durationMs
            val shown = if (scrub >= 0f) (scrub * duration).toLong() else state.positionMs
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Slider(
                    value = if (duration > 0) (shown.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                    onValueChange = { scrub = it; controller.interacted() },
                    onValueChangeFinished = {
                        if (scrub >= 0f && duration > 0) controller.seekTo((scrub * duration).toLong())
                        scrub = -1f
                        focus.requestFocus()
                    },
                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.25f)),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatTime(shown), color = Color.White)
                    Text(formatTime(duration), color = Color.White)
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    @Composable
                    fun button(text: String, description: String = text, action: () -> Unit) =
                        PlayerButton(text, description) { action(); focus.requestFocus() }
                    button(if (state.isPlaying) "❚❚" else "▶", stringResource(if (state.isPlaying) Res.string.client_player_pause else Res.string.client_player_play)) { controller.togglePlay() }
                    button("« 10", stringResource(Res.string.client_player_rewind)) { controller.seekBy(-10_000) }
                    button("10 »", stringResource(Res.string.client_player_forward)) { controller.seekBy(10_000) }
                    if (state.audioTracks.size > 1) button(stringResource(Res.string.client_player_audio)) { controller.open(PlayerMenu.Audio) }
                    if (controller.request.subtitles.isNotEmpty() || state.subtitleTracks.isNotEmpty()) {
                        button(stringResource(Res.string.client_subtitles_heading)) { controller.open(PlayerMenu.Subtitles) }
                    }
                    button(stringResource(Res.string.client_player_speed) + " " + speedLabel(state.speed)) { controller.open(PlayerMenu.Speed) }
                    button(stringResource(if (state.muted) Res.string.client_player_unmute else Res.string.client_player_mute) + " · ${state.volume}%") { controller.toggleMute() }
                    if (controller.request.guide?.next != null) button(stringResource(Res.string.client_player_next_episode)) { controller.playNextNow() }
                    button(stringResource(if (controller.fullScreen) Res.string.client_player_leave_full_screen else Res.string.client_player_full_screen)) { controller.toggleFullScreen() }
                }
                Text(stringResource(Res.string.client_player_keys), color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall)
            }
        }

        val prompt = controller.step.prompt.takeIf { controller.menu == null && !controller.asking }
        if (prompt != null) {
            // Above the controls while they show.
            val place = Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = if (visible) 176.dp else 32.dp)
            when (prompt) {
                is Prompt.Skip -> {
                    val label = stringResource(if (prompt.kind == MarkKind.RECAP) Res.string.client_player_skip_recap else Res.string.client_player_skip_intro)
                    PlayerButton(label, label, place) { controller.skip(); focus.requestFocus() }
                }
                is Prompt.Next -> Card(place) {
                    val heading = prompt.secondsLeft?.let { stringResource(Res.string.client_player_next_in, it) } ?: stringResource(Res.string.client_player_next_episode)
                    Text(heading, color = Color.White, style = MaterialTheme.typography.titleMedium)
                    val item = prompt.item
                    val number = if (item.season != null && item.episode != null) stringResource(Res.string.client_item_episode, item.season!!, item.episode!!) + " · " else ""
                    Text(number + item.title, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val play = stringResource(Res.string.client_player_play_now)
                        val watch = stringResource(Res.string.client_player_watch_credits)
                        PlayerButton(play, play) { controller.playNextNow() }
                        PlayerButton(watch, watch) { controller.dismissPrompt(); focus.requestFocus() }
                    }
                }
            }
        }

        if (controller.asking) {
            Card(Modifier) {
                Text(stringResource(Res.string.client_player_still_watching), color = Color.White, style = MaterialTheme.typography.titleLarge)
                Text(controller.request.title, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val yes = stringResource(Res.string.client_player_keep_watching)
                    val no = stringResource(Res.string.client_player_stop)
                    PlayerButton(yes, yes) { controller.keepWatching(); focus.requestFocus() }
                    PlayerButton(no, no) { controller.exit() }
                }
            }
        }

        controller.menu?.let { open ->
            val off = stringResource(Res.string.client_subtitles_off)
            val title = stringResource(
                when (open) {
                    PlayerMenu.Audio -> Res.string.client_player_audio
                    PlayerMenu.Subtitles -> Res.string.client_subtitles_heading
                    PlayerMenu.Speed -> Res.string.client_player_speed
                },
            )
            val choices = when (open) {
                PlayerMenu.Audio -> state.audioTracks.zip(trackNames(state.audioTracks.map { it.language to it.name })).map { (t, name) ->
                    Choice(name.ifEmpty { t.id.toString() }, t.id == state.audioTrackId) { controller.selectAudio(t.id) }
                }
                PlayerMenu.Subtitles -> buildList {
                    // The server's subtitles when it lists them; else the file's own tracks.
                    val server = controller.request.subtitles
                    val none = if (server.isNotEmpty()) controller.subtitle == null else (state.subtitleTrackId ?: -1) < 0
                    add(Choice(off, none) { if (server.isNotEmpty()) controller.showSubtitle(null) else controller.selectSubtitleTrack(null) })
                    if (server.isNotEmpty()) {
                        server.zip(trackNames(server.map { it.language to it.label })).forEach { (s, name) ->
                            add(Choice(name, controller.subtitle?.url == s.url) { controller.showSubtitle(s) })
                        }
                    } else {
                        state.subtitleTracks.zip(trackNames(state.subtitleTracks.map { it.language to it.name })).forEach { (t, name) ->
                            add(Choice(name.ifEmpty { t.id.toString() }, t.id == state.subtitleTrackId) { controller.selectSubtitleTrack(t.id) })
                        }
                    }
                }
                PlayerMenu.Speed -> watchingSpeeds.map { speed -> Choice(speedLabel(speed), state.speed == speed) { controller.setSpeed(speed) } }
            }
            Column(
                Modifier.align(Alignment.CenterEnd).padding(16.dp).widthIn(min = 220.dp, max = 360.dp)
                    .clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.85f))
                    // A click inside the list is not a click on the picture.
                    .clickable(remember { MutableInteractionSource() }, indication = null) {}
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium)
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(choices) { choice ->
                        PlayerButton((if (choice.selected) "✓ " else "") + choice.label, choice.label, Modifier.fillMaxWidth()) {
                            choice.choose()
                            controller.closeMenu()
                            focus.requestFocus()
                        }
                    }
                }
            }
        }
    }
}

private fun speedLabel(speed: Float): String = (if (speed == speed.toInt().toFloat()) speed.toInt().toString() else speed.toString()) + "×"

@Composable
private fun Card(modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.widthIn(max = 420.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.85f)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@Composable
private fun PlayerButton(text: String, description: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.14f)).clickable(onClick = onClick)
            .semantics { contentDescription = description }
            .heightIn(min = 40.dp).widthIn(min = 40.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1)
    }
}
