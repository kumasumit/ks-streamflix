package com.ks.streamflix.client

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.ks.streamflix.api.Flags
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.client.playback.LocalPlayerJumps
import com.ks.streamflix.client.playback.endsAt
import com.ks.streamflix.client.playback.watchingSpeeds
import com.ks.streamflix.client.playback.GuideRun
import com.ks.streamflix.client.playback.GuideStep
import com.ks.streamflix.client.playback.Prompt
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_item_episode
import com.ks.streamflix.client.resources.client_item_previous_episode
import com.ks.streamflix.client.resources.client_player_ends_at
import com.ks.streamflix.client.resources.client_player_keep_watching
import com.ks.streamflix.client.resources.client_player_next_episode
import com.ks.streamflix.client.resources.client_player_notification_channel
import com.ks.streamflix.client.resources.client_player_next_in
import com.ks.streamflix.client.resources.client_player_play_now
import com.ks.streamflix.client.resources.client_player_skip_intro
import com.ks.streamflix.client.resources.client_player_skip_recap
import com.ks.streamflix.client.resources.client_player_still_watching
import com.ks.streamflix.client.resources.client_player_stop
import com.ks.streamflix.client.resources.client_player_watch_credits
import com.ks.streamflix.client.resources.client_player_audio
import com.ks.streamflix.client.resources.client_player_error
import com.ks.streamflix.client.resources.client_player_converting
import com.ks.streamflix.client.resources.client_remote_searching
import com.ks.streamflix.client.resources.client_player_untrusted
import com.ks.streamflix.client.resources.client_player_unauthorized
import com.ks.streamflix.client.resources.client_player_network
import com.ks.streamflix.client.resources.client_player_fill
import com.ks.streamflix.client.resources.client_player_fit
import com.ks.streamflix.client.resources.client_player_forward
import com.ks.streamflix.client.resources.client_player_options_hint
import com.ks.streamflix.client.resources.client_player_pause
import com.ks.streamflix.client.resources.client_player_play
import com.ks.streamflix.client.resources.client_player_rewind
import com.ks.streamflix.client.resources.client_player_sound
import com.ks.streamflix.client.resources.client_player_speed
import com.ks.streamflix.client.resources.client_sound_bass
import com.ks.streamflix.client.resources.client_sound_cinema
import com.ks.streamflix.client.resources.client_sound_dialogue
import com.ks.streamflix.client.resources.client_sound_loud
import com.ks.streamflix.client.resources.client_sound_night
import com.ks.streamflix.client.resources.client_sound_original
import com.ks.streamflix.client.resources.client_subtitles_heading
import com.ks.streamflix.client.resources.client_subtitles_off
import com.ks.streamflix.client.resources.common_back
import com.ks.streamflix.client.ui.formatTime
import java.util.Date
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

private const val SEEK_MS = 10_000L
private const val PROGRESS_EVERY_MS = 10_000L
private const val CONTROLS_HIDE_MS = 5_000L
private const val ONE_PRESS_MS = 250L
private const val GUIDE_EVERY_MS = 250L

/** A list to choose from, over the video. */
private enum class Menu { Audio, Subtitles, Speed, Sound }

private class Choice(val label: String, val selected: Boolean, val choose: () -> Unit)

/**
 * The built-in player screen on a [PlaybackEngine], full screen.
 *
 * Phone: a tap shows or hides the controls: back and forward 10 s, play and pause, a bar to drag,
 * and the audio, subtitles, speed, sound and fit or fill choices. Remote and keyboard: OK or Space
 * plays and pauses, left and right seek 10 s, down picks the next audio track, up opens the
 * choices, Back closes them and then stops.
 *
 * With [PlayRequest.guide] (specs/plan-skip-intro-next.md) a Skip button or the Next episode card
 * appears at the bottom right and takes the focus: OK uses it, Back hides it. [onNext] is then
 * called instead of [onExit] when the next episode should follow.
 */
@Composable
fun PlayerScreen(
    request: PlayRequest,
    isTv: Boolean,
    newEngine: () -> PlaybackEngine,
    onProgress: (Long, Long) -> Unit,
    onExit: (Long, Long) -> Unit,
    sound: Sound = Sound.Original,
    onSound: (Sound) -> Unit = {},
    onFailure: (PlaybackProblem, Long) -> Boolean = { _, _ -> false },
    onNext: (durationMs: Long, viewer: Viewer) -> Unit = { _, _ -> },
    /** A media session, and on the phone its notification and Picture-in-Picture (phase 2, train A). */
    system: Boolean = false,
) {
    // The TV buttons, clock and end time are off: ks-utility's shared player screen replaces them
    // (KS-Suite specs/plan-playback-ui.md).
    val ownControls = isTv && Flags.TV_CONTROLS
    var chosenSound by remember { mutableStateOf(sound) }
    val engine = remember {
        newEngine().apply {
            open(PlaybackSource(
                url = request.url, title = request.title, headers = request.headers, hls = request.hls,
                externalSubtitles = listOfNotNull(request.subtitle?.let { ExternalSubtitle(it.url, it.language, it.label) }),
                serverPins = request.serverPins,
            ), request.startMs)
            setSound(sound)
        }
    }
    val state by engine.state.collectAsState()
    val playing = state.playing
    val position = state.positionMs
    val duration = state.durationMs
    var controlsShownAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var hidden by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    var exited by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<Menu?>(null) }
    // The remote is in the row of choices (the arrows move between them instead of seeking).
    var inOptions by remember { mutableStateOf(false) }
    var fill by remember { mutableStateOf(false) }
    var subtitle by remember { mutableStateOf(request.subtitle?.url) }
    var scrub by remember { mutableFloatStateOf(-1f) }
    var panelHeight by remember { mutableIntStateOf(0) }

    val guide = remember { request.guide?.let(::GuideRun) }
    var step by remember { mutableStateOf(GuideStep()) }
    var asking by remember { mutableStateOf(request.guide?.askStillWatching == true) }
    // The next episode was asked for: this player only waits to be replaced.
    var left by remember { mutableStateOf(false) }
    LaunchedEffect(engine) { if (asking) engine.pause() }

    fun next() {
        if (left || exited || guide == null) return
        left = true
        step = GuideStep()
        engine.pause()
        onNext(engine.state.value.durationMs, guide.viewer)
    }

    var media by remember { mutableStateOf<MediaControls?>(null) }

    fun exit() {
        if (exited) return
        exited = true
        // At once: a hidden app does not redraw, so the screen may stay a while.
        media?.close()
        val p = engine.positionMs
        val d = engine.state.value.durationMs
        engine.release()
        onExit(p, d)
    }

    val jumps = LocalPlayerJumps.current
    /** The Previous or Next episode button: this player only waits to be replaced. */
    fun skipTo(episode: Item) {
        if (left || exited || jumps == null) return
        left = true
        step = GuideStep()
        engine.pause()
        jumps.episode(episode, engine.positionMs, engine.state.value.durationMs)
    }

    LaunchedEffect(state.ended) { if (state.ended && !left) { if (guide?.nextAtEnd() == true) next() else exit() } }
    // The app is trying another way after a failure (a conversion).
    var retrying by remember { mutableStateOf(false) }
    // A failure may be the server refusing this device: saving the position finds that out at once.
    LaunchedEffect(state.error) {
        // After asking for the next episode, this one's conversion ends on the server: not a failure.
        if (state.error == null || left) return@LaunchedEffect
        val at = engine.state.value.positionMs
        onProgress(at, engine.state.value.durationMs)
        state.problem?.let { retrying = onFailure(it, at) }
    }
    DisposableEffect(engine) { onDispose { engine.release() } }
    FullScreen(keepOn = playing)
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

    val root = remember { FocusRequester() }
    val firstOption = remember { FocusRequester() }
    val promptFocus = remember { FocusRequester() }
    val context = LocalContext.current
    // In the small window only the picture shows.
    val small = if (system && !isTv) pictureInPicture(context.activity() as? ComponentActivity, engine) else false
    // Not while a list, the row of choices or the question is on screen.
    val prompt = step.prompt.takeIf { menu == null && !inOptions && !asking && !left && !small && state.error == null }
    fun showControls() { hidden = false; controlsShownAt = System.currentTimeMillis(); guide?.controlsShown() }
    fun togglePlay() { if (engine.state.value.playing) engine.pause() else engine.play(); showControls() }
    fun seek(by: Long) { engine.seekTo(engine.positionMs + by); showControls() }
    fun closeOptions() { inOptions = false; showControls(); runCatching { root.requestFocus() } }
    /** The next audio track (films with several languages or a commentary), shown in the controls. */
    fun nextAudio() {
        val tracks = engine.state.value.audioTracks
        if (tracks.size > 1) engine.selectAudioTrack(tracks[(tracks.indexOfFirst { it.selected } + 1) % tracks.size].id)
        showControls()
    }
    // One Back, one step: the key event and the system's back call can both arrive for one press.
    var backAt by remember { mutableLongStateOf(0L) }
    fun back() {
        val now = System.currentTimeMillis()
        if (now - backAt < ONE_PRESS_MS) return
        backAt = now
        val shown = prompt
        when {
            menu != null -> { menu = null; showControls() }
            inOptions -> closeOptions()
            // Back hides the Skip button, and on the card means "Watch credits".
            shown != null && guide != null -> { guide.dismiss(shown); step = GuideStep() }
            else -> exit()
        }
    }
    BackHandler { back() }

    // `tick` is read so the controls hide by themselves.
    val recent = tick >= 0 && System.currentTimeMillis() - controlsShownAt < CONTROLS_HIDE_MS
    val visible = !asking && !small && (menu != null || inOptions || (!hidden && (!playing || recent)))
    if (guide != null) {
        val controls by rememberUpdatedState(visible)
        LaunchedEffect(engine) {
            var last = System.currentTimeMillis()
            while (true) {
                val now = System.currentTimeMillis()
                val s = engine.state.value
                // Only once the video is open: before that the position is not yet where it starts.
                if (!asking && !left && !exited && s.error == null && s.durationMs > 0) {
                    val running = s.playing && menu == null && !inOptions
                    val new = guide.update(s.positionMs, s.durationMs, running, now - last, controls)
                    new.seekTo?.let(engine::seekTo)
                    step = new
                    if (new.playNext) next()
                }
                last = now
                delay(GUIDE_EVERY_MS)
            }
        }
    }
    fun keepWatching() { guide?.interacted = true; asking = false; engine.play(); showControls() }

    if (system) {
        val words = MediaWords(
            channel = stringResource(Res.string.client_player_notification_channel),
            play = stringResource(Res.string.client_player_play),
            pause = stringResource(Res.string.client_player_pause),
            next = stringResource(Res.string.client_player_next_episode),
        )
        // Named here: inside the object, `next()` would be the command itself.
        val playNext = ::next
        val commands by rememberUpdatedState(
            object : MediaCommands {
                // Once this episode is left, its player takes no more orders.
                private fun act(block: () -> Unit) { if (!left && !exited) { guide?.interacted = true; block() } }
                override fun play() = act { if (asking) keepWatching() else { engine.play(); showControls() } }
                override fun pause() = act { engine.pause(); showControls() }
                override fun seekTo(positionMs: Long) = act { engine.seekTo(positionMs); showControls() }
                override fun seekBy(byMs: Long) = act { seek(byMs) }
                override fun next() = act { playNext() }
                override fun stop() = act { exit() }
            },
        )
        DisposableEffect(engine, words) {
            val controls = MediaControls(
                context, request.title, hasNext = request.guide?.next != null, notify = !isTv, words = words,
                commands = object : MediaCommands {
                    override fun play() = commands.play()
                    override fun pause() = commands.pause()
                    override fun seekTo(positionMs: Long) = commands.seekTo(positionMs)
                    override fun seekBy(byMs: Long) = commands.seekBy(byMs)
                    override fun next() = commands.next()
                    override fun stop() = commands.stop()
                },
            )
            media = controls
            onDispose { controls.close() }
        }
        // Collected, not drawn: it goes on while the app is hidden.
        LaunchedEffect(media) { media?.let { controls -> engine.state.collect(controls::update) } }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(root)
            // Any touch or key counts as someone watching.
            .then(
                if (guide == null) Modifier else Modifier.pointerInput(guide) {
                    awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); guide.interacted = true } }
                },
            )
            // On a focused button Compose takes Back to leave the focus group, so a list or the row
            // of choices is closed here, before the button sees the key.
            .onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown) guide?.interacted = true
                if (e.key != Key.Back || (menu == null && !inOptions && prompt == null && !asking)) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyUp) back()
                true
            }
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                // The question and the card have buttons side by side: left and right move between them.
                if (asking) return@onKeyEvent when (e.key) {
                    Key.MediaPlay, Key.MediaPlayPause -> { keepWatching(); true }
                    Key.DirectionUp, Key.DirectionDown -> true
                    else -> false
                }
                if (prompt is Prompt.Next && (e.key == Key.DirectionLeft || e.key == Key.DirectionRight)) return@onKeyEvent false
                // The remote's own play and seek keys work wherever the focus is.
                when (e.key) {
                    Key.MediaPlayPause -> { togglePlay(); return@onKeyEvent true }
                    Key.MediaPlay -> { engine.play(); showControls(); return@onKeyEvent true }
                    Key.MediaPause -> { engine.pause(); showControls(); return@onKeyEvent true }
                    Key.MediaRewind -> { seek(-SEEK_MS); return@onKeyEvent true }
                    Key.MediaFastForward -> { seek(SEEK_MS); return@onKeyEvent true }
                }
                // In a list or the buttons the arrows and OK belong to the focused button.
                if (menu != null || inOptions) {
                    controlsShownAt = System.currentTimeMillis()
                    return@onKeyEvent false
                }
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar -> { togglePlay(); true }
                    Key.DirectionLeft -> { seek(-SEEK_MS); true }
                    Key.DirectionRight -> { seek(SEEK_MS); true }
                    Key.DirectionUp, Key.Menu -> { showControls(); inOptions = true; true }
                    Key.DirectionDown -> { nextAudio(); true }
                    else -> false
                }
            }
            .focusable()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                when {
                    asking -> Unit
                    menu != null -> menu = null
                    isTv -> togglePlay()
                    visible -> hidden = true
                    else -> showControls()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // With a subtitle on, the picture moves up while the controls show, so they never cover it.
        val subtitled = subtitle != null || state.subtitleTracks.any { it.selected }
        val lift = with(LocalDensity.current) { if (visible && subtitled && menu == null) panelHeight.toDp() else 0.dp }
        engine.VideoSurface(Modifier.padding(bottom = lift), fill)
        if (state.error != null && !small) {
            val message = when {
                // The server is being found again, perhaps away from home (phase 2, train D).
                retrying && state.problem == PlaybackProblem.NETWORK -> Res.string.client_remote_searching
                retrying -> Res.string.client_player_converting
                state.problem == PlaybackProblem.UNTRUSTED -> Res.string.client_player_untrusted
                state.problem == PlaybackProblem.UNAUTHORIZED -> Res.string.client_player_unauthorized
                state.problem == PlaybackProblem.NETWORK -> Res.string.client_player_network
                else -> Res.string.client_player_error
            }
            Text(stringResource(message), color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(48.dp))
        }

        if (visible && state.error == null) {
            if (!isTv && menu == null) {
                // Back and the title sit at the top, so the lower panel stays small on a turned phone.
                Row(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).safeDrawingPadding()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PlayerButton("←", stringResource(Res.string.common_back)) { exit() }
                    Text(request.title, Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                // In the middle of the space above the lower panel.
                val below = with(LocalDensity.current) { panelHeight.toDp() }
                Row(Modifier.align(Alignment.Center).padding(bottom = below), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                    PlayerButton("« 10", stringResource(Res.string.client_player_rewind)) { seek(-SEEK_MS) }
                    PlayerButton(if (playing) "❚❚" else "▶", stringResource(if (playing) Res.string.client_player_pause else Res.string.client_player_play), large = true) { togglePlay() }
                    PlayerButton("10 »", stringResource(Res.string.client_player_forward)) { seek(SEEK_MS) }
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { panelHeight = it.height }
                    .background(Color.Black.copy(alpha = 0.65f)).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(horizontal = if (isTv) 48.dp else 16.dp, vertical = if (isTv) 27.dp else 6.dp),
                verticalArrangement = Arrangement.spacedBy(if (isTv) 8.dp else 2.dp),
            ) {
                if (isTv) Text(request.title, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val shown = if (scrub >= 0f) (scrub * duration).toLong() else position
                if (isTv) {
                    LinearProgressIndicator(
                        progress = { if (duration > 0) position.toFloat() / duration else 0f },
                        modifier = Modifier.fillMaxWidth(), color = Color.White, trackColor = Color.White.copy(alpha = 0.25f),
                    )
                } else {
                    // Dragged to where it is let go.
                    Slider(
                        modifier = Modifier.height(32.dp),
                        value = if (duration > 0) shown.toFloat() / duration else 0f,
                        onValueChange = { scrub = it; showControls() },
                        onValueChangeFinished = { if (scrub >= 0f && duration > 0) engine.seekTo((scrub * duration).toLong()); scrub = -1f; showControls() },
                        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.25f)),
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text((if (playing) "▶ " else "❚❚ ") + formatTime(shown), color = Color.White)
                    // At the speed chosen; while paused it moves on with the clock.
                    val end = if (ownControls && duration > 0) endsAt(System.currentTimeMillis(), shown, duration, state.speed) else null
                    Text(
                        (end?.let { stringResource(Res.string.client_player_ends_at, clockTime(context, it)) + "   ·   " } ?: "") + formatTime(duration),
                        color = Color.White,
                    )
                }
                if (ownControls) {
                    // The remote enters the buttons here, on play and pause.
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlayerButton(if (playing) "❚❚" else "▶", stringResource(if (playing) Res.string.client_player_pause else Res.string.client_player_play), Modifier.focusRequester(firstOption)) { togglePlay() }
                        PlayerButton("« 10", stringResource(Res.string.client_player_rewind)) { seek(-SEEK_MS) }
                        PlayerButton("10 »", stringResource(Res.string.client_player_forward)) { seek(SEEK_MS) }
                        request.previous?.takeIf { jumps != null }?.let { episode ->
                            val label = stringResource(Res.string.client_item_previous_episode)
                            PlayerButton("‹ $label", label) { skipTo(episode) }
                        }
                        request.next?.takeIf { jumps != null }?.let { episode ->
                            val label = stringResource(Res.string.client_player_next_episode)
                            PlayerButton("$label ›", label) { skipTo(episode) }
                        }
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    var first = !ownControls
                    @Composable
                    fun option(text: String, open: () -> Unit) {
                        val modifier = if (first) Modifier.focusRequester(firstOption) else Modifier
                        first = false
                        PlayerButton(text, text, modifier) { open(); showControls() }
                    }
                    if (state.audioTracks.size > 1) {
                        val audio = state.audioTracks.firstOrNull { it.selected }
                        // Short, so the other choices fit beside it; the list shows the full names.
                        option("♪ " + (audio?.language ?: audio?.label?.take(12) ?: stringResource(Res.string.client_player_audio)) +
                            " (${state.audioTracks.indexOf(audio) + 1}/${state.audioTracks.size})") { menu = Menu.Audio }
                    }
                    if (request.subtitles.isNotEmpty() || state.subtitleTracks.isNotEmpty()) option(stringResource(Res.string.client_subtitles_heading)) { menu = Menu.Subtitles }
                    option(stringResource(Res.string.client_player_speed) + " " + speedLabel(state.speed)) { menu = Menu.Speed }
                    option(stringResource(Res.string.client_player_sound) + ": " + soundLabel(chosenSound)) { menu = Menu.Sound }
                    option(stringResource(if (fill) Res.string.client_player_fill else Res.string.client_player_fit)) { fill = !fill }
                }
                if (isTv && !inOptions) Text(stringResource(Res.string.client_player_options_hint), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
            }
        }

        // The time of day, top right, while the controls show; a list takes that place.
        if (ownControls && visible && menu == null && state.error == null) {
            Text(
                clockTime(context, if (tick >= 0) System.currentTimeMillis() else 0),
                Modifier.align(Alignment.TopEnd).padding(horizontal = 48.dp, vertical = 27.dp)
                    .clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 14.dp, vertical = 6.dp),
                color = Color.White, style = MaterialTheme.typography.titleMedium,
            )
        }

        if (prompt != null && guide != null) {
            // Above the controls while they show.
            val above = with(LocalDensity.current) { if (visible) panelHeight.toDp() else 0.dp }
            val place = Modifier.align(Alignment.BottomEnd)
                .then(if (visible) Modifier.padding(bottom = above) else Modifier.safeDrawingPadding())
                .padding(horizontal = if (isTv) 48.dp else 16.dp, vertical = if (visible) 8.dp else if (isTv) 27.dp else 16.dp)
            when (prompt) {
                is Prompt.Skip -> {
                    val label = stringResource(if (prompt.kind == MarkKind.RECAP) Res.string.client_player_skip_recap else Res.string.client_player_skip_intro)
                    PlayerButton(label, label, place.focusRequester(promptFocus)) {
                        engine.seekTo(guide.skip(prompt))
                        step = GuideStep()
                    }
                }
                is Prompt.Next -> NextCard(prompt, promptFocus, place, playNow = { guide.interacted = true; next() }) {
                    guide.dismiss(prompt)
                    step = GuideStep()
                }
            }
        }

        if (asking && !left && !small) StillWatching(request.title, ::keepWatching) { exit() }

        menu?.takeUnless { small }?.let { open ->
            val off = stringResource(Res.string.client_subtitles_off)
            val sounds = Sound.entries.map { it to soundLabel(it) }
            val title = stringResource(
                when (open) {
                    Menu.Audio -> Res.string.client_player_audio
                    Menu.Subtitles -> Res.string.client_subtitles_heading
                    Menu.Speed -> Res.string.client_player_speed
                    Menu.Sound -> Res.string.client_player_sound
                },
            )
            val choices = when (open) {
                Menu.Audio -> state.audioTracks.zip(trackNames(state.audioTracks.map { it.language to it.label })).map { (t, name) ->
                    Choice(name.ifEmpty { t.id }, t.selected) { engine.selectAudioTrack(t.id) }
                }
                Menu.Subtitles -> buildList {
                    // The server's subtitles when it lists them; else the file's own tracks.
                    val server = request.subtitles
                    add(Choice(off, if (server.isNotEmpty()) subtitle == null else state.subtitleTracks.none { it.selected }) { subtitle = null; engine.selectSubtitleTrack(null) })
                    if (server.isNotEmpty()) {
                        server.zip(trackNames(server.map { it.language to it.label })).forEach { (s, name) ->
                            add(Choice(name, subtitle == s.url) { subtitle = s.url; engine.showSubtitle(ExternalSubtitle(s.url, s.language, s.label)) })
                        }
                    } else {
                        state.subtitleTracks.zip(trackNames(state.subtitleTracks.map { it.language to it.label })).forEach { (t, name) ->
                            add(Choice(name.ifEmpty { t.id }, t.selected) { engine.selectSubtitleTrack(t.id) })
                        }
                    }
                }
                Menu.Speed -> watchingSpeeds.map { speed -> Choice(speedLabel(speed), state.speed == speed) { engine.setSpeed(speed) } }
                Menu.Sound -> sounds.map { (value, label) -> Choice(label, chosenSound == value) { chosenSound = value; engine.setSound(value); onSound(value) } }
            }
            ChoiceList(title, choices, isTv, Modifier.align(Alignment.CenterEnd)) { menu = null; showControls() }
        }
    }
    // The remote's focus: the player itself, or the row of choices while it is open.
    // A prompt takes the focus when it appears, so OK uses it.
    val promptShown = when (val p = prompt) { is Prompt.Skip -> p.kind.name; is Prompt.Next -> "next"; null -> null }
    LaunchedEffect(menu, inOptions, promptShown, asking) {
        // The question focuses its own button.
        if (menu == null && !asking) {
            delay(50)
            runCatching { if (inOptions) firstOption.requestFocus() else if (promptShown != null) promptFocus.requestFocus() else root.requestFocus() }
        }
    }
}

/** The time of day, in the device's 12 or 24 hour form. */
private fun clockTime(context: Context, atMs: Long): String = DateFormat.getTimeFormat(context).format(Date(atMs))

private fun speedLabel(speed: Float): String = (if (speed == speed.toInt().toFloat()) speed.toInt().toString() else speed.toString()) + "×"

@Composable
private fun soundLabel(sound: Sound): String = stringResource(
    when (sound) {
        Sound.Original -> Res.string.client_sound_original
        Sound.Dialogue -> Res.string.client_sound_dialogue
        Sound.Loud -> Res.string.client_sound_loud
        Sound.Night -> Res.string.client_sound_night
        Sound.Cinema -> Res.string.client_sound_cinema
        Sound.Bass -> Res.string.client_sound_bass
    },
)

/** A button over the video, for a finger or the remote (white while focused). */
@Composable
private fun PlayerButton(text: String, description: String, modifier: Modifier = Modifier, large: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier.onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(50))
            .background(if (focused) Color.White else Color.Black.copy(alpha = 0.55f))
            .clickable(onClick = onClick)
            .semantics { contentDescription = description }
            .heightIn(min = if (large) 72.dp else 44.dp).widthIn(min = if (large) 72.dp else 44.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (focused) Color.Black else Color.White, style = if (large) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleSmall, maxLines = 1)
    }
}

/** The next episode, bottom right: play it now, or watch the credits. */
@Composable
private fun NextCard(prompt: Prompt.Next, focus: FocusRequester, modifier: Modifier, playNow: () -> Unit, watchCredits: () -> Unit) {
    val credits = remember { FocusRequester() }
    Column(
        modifier.widthIn(max = 420.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.85f)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val heading = prompt.secondsLeft?.let { stringResource(Res.string.client_player_next_in, it) } ?: stringResource(Res.string.client_player_next_episode)
        Text(heading, color = Color.White, style = MaterialTheme.typography.titleMedium)
        val item = prompt.item
        val number = if (item.season != null && item.episode != null) stringResource(Res.string.client_item_episode, item.season!!, item.episode!!) + " · " else ""
        Text(number + item.title, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val play = stringResource(Res.string.client_player_play_now)
            val watch = stringResource(Res.string.client_player_watch_credits)
            @OptIn(ExperimentalComposeUiApi::class)
            PlayerButton(play, play, Modifier.focusRequester(focus).focusProperties { left = FocusRequester.Cancel; right = credits }, onClick = playNow)
            @OptIn(ExperimentalComposeUiApi::class)
            PlayerButton(watch, watch, Modifier.focusRequester(credits).focusProperties { left = focus; right = FocusRequester.Cancel }, onClick = watchCredits)
        }
    }
}

/** After several episodes without any input: the next one waits for an answer. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun StillWatching(title: String, keep: () -> Unit, stop: () -> Unit) {
    val first = remember { FocusRequester() }
    val second = remember { FocusRequester() }
    Column(
        Modifier.padding(24.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.9f)).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(Res.string.client_player_still_watching), color = Color.White, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(title, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val yes = stringResource(Res.string.client_player_keep_watching)
            val no = stringResource(Res.string.client_player_stop)
            PlayerButton(yes, yes, Modifier.focusRequester(first).focusProperties { left = FocusRequester.Cancel; right = second }, onClick = keep)
            PlayerButton(no, no, Modifier.focusRequester(second).focusProperties { left = first; right = FocusRequester.Cancel }, onClick = stop)
        }
    }
    LaunchedEffect(Unit) { delay(50); runCatching { first.requestFocus() } }
}

// `exit` of the focus properties is marked experimental in this Compose version.
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ChoiceList(title: String, choices: List<Choice>, isTv: Boolean, modifier: Modifier, close: () -> Unit) {
    val chosen = choices.indexOfFirst { it.selected }.coerceAtLeast(0)
    val focus = remember { FocusRequester() }
    // The chosen line is in view with the two above it, so a short list starts at its top.
    val list = rememberLazyListState((chosen - 2).coerceAtLeast(0))
    Column(
        modifier.safeDrawingPadding().padding(16.dp).widthIn(min = 220.dp, max = 360.dp)
            .clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.85f)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium)
        // The remote stays in the list: Down on its last line must not reach the buttons behind it.
        val inside = Modifier.focusProperties { exit = { FocusRequester.Cancel } }.focusGroup()
        LazyColumn(Modifier.weight(1f, fill = false).then(inside), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(choices) { i, choice ->
                PlayerButton((if (choice.selected) "✓ " else "") + choice.label, choice.label, (if (i == chosen) Modifier.focusRequester(focus) else Modifier).fillMaxWidth()) {
                    choice.choose()
                    close()
                }
            }
        }
    }
    LaunchedEffect(Unit) { if (isTv) { delay(50); runCatching { focus.requestFocus() } } }
}

/** While the player shows: no system bars (a swipe brings them back for a moment), and the screen stays on while playing. */
@Composable
private fun FullScreen(keepOn: Boolean) {
    val view = LocalView.current
    val window = LocalContext.current.activity()?.window
    DisposableEffect(window) {
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    DisposableEffect(keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
