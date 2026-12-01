package com.ks.streamflix.client

import android.os.Build
import android.content.IntentFilter
import android.content.Intent
import android.content.BroadcastReceiver
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ks.streamflix.api.Item
import com.ks.streamflix.client.playback.LocalPlayerJumps
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_item_episode
import com.ks.streamflix.client.resources.client_player_converting
import com.ks.streamflix.client.resources.client_player_fill
import com.ks.streamflix.client.resources.client_player_fit
import com.ks.streamflix.client.resources.client_player_next_episode
import com.ks.streamflix.client.resources.client_player_notification_channel
import com.ks.streamflix.client.resources.client_player_pause
import com.ks.streamflix.client.resources.client_player_play
import com.ks.streamflix.client.resources.client_remote_searching
import com.ks.utility.playbackengine.player.MediaRef
import com.ks.utility.playbackengine.player.ServerPin
import com.ks.utility.playbackui.PlayerConfig
import com.ks.utility.playbackui.ui.PlayerControlButton
import com.ks.utility.playbackui.PlayerEvent
import com.ks.utility.playbackui.PlayerFormFactor
import com.ks.utility.playbackui.PlayerSlots
import com.ks.utility.playbackui.PlayerStateHolder
import com.ks.utility.playbackui.PlayerTheme
import com.ks.utility.playbackui.SoundStore
import com.ks.utility.playbackui.ui.PlayerScreen as SharedPlayerScreen
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

/** How long an ended video waits for what follows it (the next episode) before the player closes. */
private const val END_WAIT_MS = 700L
/** How long the next video's tracks are waited for, to choose among them as before. */
private const val TRACKS_WAIT_MS = 15_000L

/**
 * The player of the phone and Google TV: ks-utility's shared screen (`playback-ui`: controls, keys,
 * speed and track lists, Skip intro, Next and Previous episode, "Are you still watching?") fed with
 * the server's data. StreamFlix adds its fit or fill button, the conversion after a
 * failure, the media session and Picture-in-Picture.
 *
 * One player lives for as long as videos follow one another: a new [request] (the next episode, or
 * the server's conversion) is opened in the same engine.
 */
@Composable
fun PlayerScreen(
    request: PlayRequest,
    isTv: Boolean,
    newEngine: () -> PlaybackEngine,
    onProgress: (Long, Long) -> Unit,
    onExit: (Long, Long) -> Unit,
    /** Where the Sound panel's choices are kept; without it there is no Sound button. */
    sound: SoundStore? = null,
    onFailure: (PlaybackProblem, Long) -> Boolean = { _, _ -> false },
    /** A media session, and on the phone its notification and Picture-in-Picture (phase 2, train A). */
    system: Boolean = false,
) {
    val engine = remember { newEngine() }
    val scope = rememberCoroutineScope()
    val jumps by rememberUpdatedState(LocalPlayerJumps.current)
    val progress by rememberUpdatedState(onProgress)
    val leave by rememberUpdatedState(onExit)
    val episodes = remember { ServerEpisodes() }
    var fill by remember { mutableStateOf(false) }
    var exited by remember { mutableStateOf(false) }
    /** Another episode was asked for: this video only waits to be replaced. */
    var switching by remember { mutableStateOf(false) }
    // The app is trying another way after a failure (a conversion, another address).
    var retrying by remember { mutableStateOf(false) }
    var media by remember { mutableStateOf<MediaControls?>(null) }

    val holder = remember {
        PlayerStateHolder(
            engine.shared, scope,
            navigator = episodes.navigator { to ->
                val from = episodes.request
                val state = engine.state.value
                if (from == null || switching || exited) return@navigator
                switching = true
                engine.pause()
                jumps?.episode?.invoke(to, engine.positionMs, state.durationMs, from.watched(engine.positionMs, state))
            },
            marks = episodes.marks,
            settings = episodes::settings,
            // Told for the item playing; an episode being left is saved by the app as it is replaced.
            progress = { id, at, length -> if (id == episodes.currentId && !switching) progress(at, length) },
            subtitles = episodes::subtitles,
            sound = sound,
        )
    }

    fun exit() {
        if (exited) return
        exited = true
        // At once: a hidden app does not redraw, so the screen may stay a while.
        media?.close()
        val at = engine.positionMs
        val length = engine.state.value.durationMs
        holder.onEvent(PlayerEvent.Close)
        engine.release()
        leave(at, length)
    }

    LaunchedEffect(request) {
        val sameItem = episodes.request?.item?.id != null && episodes.request?.item?.id == request.item?.id
        // What is heard and read now carries over to the video that takes this one's place.
        val chosen = if (episodes.request == null) null else chosenTracks(engine.shared.state.value)
        val pins = request.serverPins.map(::ServerPin).toSet()
        engine.prepare(request.source())
        episodes.show(request)
        val video = MediaRef(request.url, request.title, pins, if (pins.isEmpty()) emptyMap() else request.headers)
        // Where to start was chosen on the item's page (or is the beginning): the engine opens
        // exactly there. The screen's own resume rules (30 s in, not near the end) do not apply.
        engine.shared.open(video, request.startMs)
        switching = false
        retrying = false
        val picked = request.audio
        // A subtitle that is inside the file is chosen there; a conversion has it only as a file.
        val inFile = request.embeddedSubtitle?.takeIf { !request.hls }
        var chosenInFile = false
        if (chosen != null || picked != null || inFile != null) {
            val opened = withTimeoutOrNull(TRACKS_WAIT_MS) {
                engine.shared.state.first { it.media?.uri == video.uri && it.audioTracks.isNotEmpty() }
            }
            if (opened != null) {
                // What was chosen on this video's own page comes first.
                val heard = if (picked != null) opened.audioTracks.getOrNull(picked.position)?.id else chosen?.audioIn(opened)
                heard?.takeIf { it != opened.audioTrackId }?.let(engine.shared::selectAudioTrack)
                // A subtitle chosen for this very video (below) comes first.
                if (request.subtitle == null) chosen?.subtitleIn(opened)?.let(engine.shared::selectSubtitleTrack)
                inFile?.trackIn(opened.subtitleTracks)?.let { engine.shared.selectSubtitleTrack(it); chosenInFile = true }
            }
        }
        val subtitle = request.subtitle?.takeUnless { chosenInFile } ?: return@LaunchedEffect
        if (sameItem || inFile != null) {
            engine.shared.addSubtitle(subtitle.url)
        } else {
            holder.state.first { state -> state.outsideSubtitles.any { it.uri == subtitle.url } }
            holder.onEvent(PlayerEvent.SelectOutsideSubtitle(subtitle.url))
        }
    }

    val state by engine.state.collectAsState()
    val shown by holder.state.collectAsState()
    DisposableEffect(engine) { onDispose { engine.release() } }
    FullScreen(keepOn = state.playing)
    // The shared screen answers Android’s Back (a list closes, the controls go, or it sends Close).
    // While it is not shown (the wait for a conversion), Back leaves the player here.
    BackHandler(enabled = retrying) { exit() }
    // Away from the app nothing plays: paused at once and the place saved. Only after the app was
    // merely covered (the notification shade) it plays on by itself ([AwayPause]).
    // “At once” is when the app is paused, which the app switcher does too (it does not stop the
    // app). Where there is a small window (Picture-in-Picture), entering it pauses the app as well,
    // so there it is the stop, which the small window does not bring.
    val away = remember { AwayPause(play = engine::play, pause = engine::pause) }
    val host = LocalContext.current.activity() as? ComponentActivity
    // The phone's left-side swipe, on whenever the player is open; not on a TV.
    val brightness = remember(host) { if (isTv) null else host?.windowBrightness() }
    DisposableEffect(brightness) { onDispose { brightness?.restore() } }
    val smallWindow = system && !isTv
    fun leftApp() {
        if (exited) return
        val now = engine.state.value
        away.left(wasPlaying = now.playing || now.buffering, fromSmallWindow = host?.isInPictureInPictureMode == true)
        holder.onEvent(PlayerEvent.Background)
    }
    LifecycleEventEffect(if (smallWindow) Lifecycle.Event.ON_STOP else Lifecycle.Event.ON_PAUSE) { leftApp() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { away.stopped() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (!exited) away.returned() }
    val appContext = LocalContext.current.applicationContext
    DisposableEffect(appContext, away) {
        val receiver = onHomeOrRecents(appContext, away::switchedAway)
        onDispose { appContext.unregisterReceiver(receiver) }
    }
    // The app switcher may leave the app running and only take it out of use. Two apps side by
    // side are both on show, so there the video goes on.
    LaunchedEffect(host) {
        if (smallWindow) return@LaunchedEffect
        (host as? InUse)?.inUse?.collect { used ->
            if (!used && host?.isInMultiWindowMode == false) leftApp() else if (used && !exited) away.returned()
        }
    }
    // Collected, not drawn: a video that finishes loading after the app was left waits too.
    LaunchedEffect(engine) { engine.state.collect { if (!exited) away.playingChanged(it.playing) } }

    // A video with nothing after it, or whose credits were being watched to the end, closes the player.
    LaunchedEffect(state.ended, shown.nextEpisode == null) {
        if (!state.ended || shown.nextEpisode != null) return@LaunchedEffect
        delay(END_WAIT_MS)
        if (engine.state.value.ended && !switching && !holder.state.value.askStillWatching) exit()
    }
    // A failure may be the server refusing this device: saving the position finds that out at once.
    LaunchedEffect(state.error) {
        // After asking for another episode, this one's conversion ends on the server: not a failure.
        if (state.error == null || switching) return@LaunchedEffect
        val at = engine.positionMs
        progress(at, engine.state.value.durationMs)
        state.problem?.let { retrying = onFailure(it, at) }
    }

    val context = LocalContext.current
    // In the small window only the picture shows.
    val small = if (system && !isTv) pictureInPicture(host, engine) else false

    if (system) {
        val words = MediaWords(
            channel = stringResource(Res.string.client_player_notification_channel),
            play = stringResource(Res.string.client_player_play),
            pause = stringResource(Res.string.client_player_pause),
            next = stringResource(Res.string.client_player_next_episode),
        )
        val commands by rememberUpdatedState(
            object : MediaCommands {
                // Once this video is left, the player takes no more orders.
                private fun act(block: () -> Unit) { if (!switching && !exited) { holder.onEvent(PlayerEvent.UserInput); block() } }
                // Nothing starts playing while the app is away.
                override fun play() = act { if (!away.away) engine.play() }
                override fun pause() = act { engine.pause() }
                override fun seekTo(positionMs: Long) = act { engine.seekTo(positionMs) }
                override fun seekBy(byMs: Long) = act { engine.seekTo(engine.positionMs + byMs) }
                override fun next() = act { holder.onEvent(PlayerEvent.Next) }
                override fun stop() = act { exit() }
            },
        )
        DisposableEffect(engine, words, request.title) {
            val controls = MediaControls(
                context, request.title, hasNext = request.next != null, notify = !isTv, words = words,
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

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (retrying) {
            // The server is converting the video, or is being found again away from home (phase 2, train D).
            val message = if (state.problem == PlaybackProblem.NETWORK) Res.string.client_remote_searching else Res.string.client_player_converting
            Text(stringResource(message), Modifier.align(Alignment.Center).padding(48.dp), color = Color.White, textAlign = TextAlign.Center)
        } else {
            val fillTitle = stringResource(if (fill) Res.string.client_player_fill else Res.string.client_player_fit)
            val episodeLine = stringResource(Res.string.client_item_episode, "{season}", "{episode}")
            episodes.detail = { item -> item.season?.let { s -> item.episode?.let { e -> episodeLine.replace("{season}", s.toString()).replace("{episode}", e.toString()) } } }
            SharedPlayerScreen(
                shown,
                onEvent = { event ->
                    if (event == PlayerEvent.Close) exit() else holder.onEvent(event)
                },
                config = PlayerConfig(
                    if (isTv) PlayerFormFactor.Tv else PlayerFormFactor.Phone,
                    // The device's own volume keys do this.
                    volumeControls = false,
                    brightness = brightness,
                    inPictureInPicture = small,
                    // First in the subtitle list: the app’s language (set for this profile) and English.
                    subtitleLanguages = listOf(Locale.getDefault().language, "en"),
                ),
                slots = PlayerSlots(
                    video = { modifier, pinched -> engine.VideoSurface(modifier, pinched || fill) },
                    extras = {
                        PlayerControlButton(FitIcon, fillTitle, { fill = !fill })
                    },
                ),
                theme = PlayerTheme(MaterialTheme.colorScheme, MaterialTheme.typography),
            )
        }
    }
}

private fun PlayRequest.source() = PlaybackSource(
    url = url, title = title, headers = headers, hls = hls,
    externalSubtitles = emptyList(),
    serverPins = serverPins,
)

/** A frame with its corners marked. */
private val FitIcon: ImageVector by lazy {
    ImageVector.Builder("Fit", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(3f, 5f); horizontalLineTo(9f); verticalLineTo(7f); horizontalLineTo(5f); verticalLineTo(10f); horizontalLineTo(3f); close()
            moveTo(15f, 5f); horizontalLineTo(21f); verticalLineTo(10f); horizontalLineTo(19f); verticalLineTo(7f); horizontalLineTo(15f); close()
            moveTo(3f, 14f); horizontalLineTo(5f); verticalLineTo(17f); horizontalLineTo(9f); verticalLineTo(19f); horizontalLineTo(3f); close()
            moveTo(19f, 14f); horizontalLineTo(21f); verticalLineTo(19f); horizontalLineTo(15f); verticalLineTo(17f); horizontalLineTo(19f); close()
        }
    }.build()
}

/**
 * Calls [asked] when Android announces Home or the app switcher ("close the system dialogs", with
 * the reason); the notification shade and the volume panel send neither. The returned receiver is
 * the caller's to unregister.
 */
@Suppress("DEPRECATION") // Deprecated for senders; apps still receive it.
@SuppressLint("UnspecifiedRegisterReceiverFlag") // Before Android 13 there is no flag to give.
private fun onHomeOrRecents(context: Context, asked: () -> Unit): BroadcastReceiver {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val reason = intent.getStringExtra("reason")
            if (reason == "recentapps" || reason == "homekey") asked()
        }
    }
    val filter = IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
    else context.registerReceiver(receiver, filter)
    return receiver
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

private fun Activity.windowBrightness() = WindowBrightness(
    window = { window.attributes.screenBrightness },
    system = { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f },
    apply = { level -> window.attributes = window.attributes.apply { screenBrightness = level } },
)

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
