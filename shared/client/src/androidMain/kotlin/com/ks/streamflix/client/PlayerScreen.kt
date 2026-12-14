package com.ks.streamflix.client

import org.jetbrains.compose.resources.StringResource
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import com.ks.streamflix.client.ui.LocalPlayRequests
import com.ks.streamflix.client.ui.LocalCardImage
import com.ks.streamflix.client.resources.client_player_repeat_one
import com.ks.streamflix.client.resources.client_player_repeat_off
import com.ks.streamflix.client.resources.client_player_repeat_all
import com.ks.streamflix.client.resources.client_player_previous_song
import com.ks.streamflix.client.resources.client_player_next_song
import com.ks.streamflix.api.ItemKind
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.produceState
import androidx.compose.foundation.Image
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
import com.ks.streamflix.client.resources.client_player_next_episode
import com.ks.streamflix.client.resources.client_player_notification_channel
import com.ks.streamflix.client.resources.client_player_pause
import com.ks.streamflix.client.resources.client_player_play
import com.ks.streamflix.client.resources.client_server_looking_yours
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
import com.ks.utility.playbackui.rotation.ScreenRotation
import com.ks.utility.playbackui.rotation.rememberPlayerRotation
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
 * the server's data. StreamFlix adds the conversion after a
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
    /** The phone's choice in Settings, Playback, Screen rotation; null on a TV (always landscape, never turns). */
    screenRotation: ScreenRotation? = null,
) {
    val engine = remember { newEngine() }
    val scope = rememberCoroutineScope()
    val jumps by rememberUpdatedState(LocalPlayerJumps.current)
    val progress by rememberUpdatedState(onProgress)
    val leave by rememberUpdatedState(onExit)
    val episodes = remember { ServerEpisodes() }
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

    val appContext = LocalContext.current.applicationContext

    fun exit() {
        if (exited) return
        exited = true
        // At once: a hidden app does not redraw, so the screen may stay a while.
        PlaybackService.stop(appContext)
        media?.close()
        val at = engine.positionMs
        val length = engine.state.value.durationMs
        holder.onEvent(PlayerEvent.Close)
        engine.release()
        leave(at, length)
    }

    // A song on the phone goes on when the app is hidden; a video and a TV do not.
    var current by remember { mutableStateOf(request) }
    fun playsHidden() = !isTv && current.item?.kind == ItemKind.SONG
    var repeat by remember { mutableStateOf(Repeat.Off) }

    suspend fun load(request: PlayRequest) {
        current = request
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
        val subtitle = request.subtitle?.takeUnless { chosenInFile } ?: return
        if (sameItem || inFile != null) {
            engine.shared.addSubtitle(subtitle.url)
        } else {
            holder.state.first { state -> state.outsideSubtitles.any { it.uri == subtitle.url } }
            holder.onEvent(PlayerEvent.SelectOutsideSubtitle(subtitle.url))
        }
    }

    // Read as the app asks, not as the screen is drawn: the next song loads while the app is hidden.
    val asked = LocalPlayRequests.current
    val given by rememberUpdatedState(request)
    LaunchedEffect(engine, asked) { (asked ?: snapshotFlow { given }).collectLatest { load(it) } }

    val state by engine.state.collectAsState()
    val shown by holder.state.collectAsState()
    DisposableEffect(engine) { onDispose { engine.release() } }
    val host = LocalContext.current.activity() as? ComponentActivity
    // Phone: the player turns (ks-utility's rotation: the setting, the Rotate and Lock buttons, Back from full screen).
    // Paused in the small Picture-in-Picture window, which leaves the orientation alone.
    val songNow = current.item?.kind == ItemKind.SONG
    val turning = if (screenRotation == null || isTv) null else rememberPlayerRotation(host, screenRotation, video = !songNow, paused = host?.isInPictureInPictureMode == true)
    // A song's screen may turn off: it plays on. The system bars stay while the phone is upright
    // (the picture is on top of the details); sideways the picture fills the screen.
    FullScreen(keepOn = state.playing && !(!isTv && songNow), immersive = turning?.state?.fullScreen ?: true)
    // The shared screen answers Android’s Back (a list closes, the controls go, or it sends Close).
    // While it is not shown (the wait for a conversion), Back leaves the player here.
    BackHandler(enabled = retrying) { exit() }
    // Away from the app nothing plays: paused at once and the place saved. Only after the app was
    // merely covered (the notification shade) it plays on by itself ([AwayPause]).
    // “At once” is when the app is paused, which the app switcher does too (it does not stop the
    // app). Where there is a small window (Picture-in-Picture), entering it pauses the app as well,
    // so there it is the stop, which the small window does not bring.
    val away = remember { AwayPause(play = engine::play, pause = engine::pause) }
    // The phone's left-side swipe, on whenever the player is open; not on a TV.
    val brightness = remember(host) { if (isTv) null else host?.windowBrightness() }
    DisposableEffect(brightness) { onDispose { brightness?.restore() } }
    val smallWindow = system && !isTv
    fun leftApp() {
        if (exited || playsHidden()) return
        val now = engine.state.value
        away.left(wasPlaying = now.playing || now.buffering, fromSmallWindow = host?.isInPictureInPictureMode == true)
        holder.onEvent(PlayerEvent.Background)
    }
    LifecycleEventEffect(if (smallWindow) Lifecycle.Event.ON_STOP else Lifecycle.Event.ON_PAUSE) { leftApp() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { away.stopped() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (!exited) away.returned() }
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

    // A video with nothing after it, or whose credits were being watched to the end, closes the
    // player; a song may repeat. Collected, not drawn: songs end while the app is hidden.
    LaunchedEffect(engine) {
        combine(engine.state.map { it.ended }, holder.state.map { it.nextEpisode == null }) { ended, last -> ended to last }
            .distinctUntilChanged()
            .collectLatest { (ended, noCard) ->
                if (!ended) return@collectLatest
                val song = current.item?.isSong == true
                if (song && repeat == Repeat.One) {
                    engine.seekTo(0)
                    engine.play()
                    return@collectLatest
                }
                // A song with another after it: the shared screen moves on.
                if (!noCard || (song && current.next != null)) return@collectLatest
                delay(END_WAIT_MS)
                if (!engine.state.value.ended || switching || holder.state.value.askStillWatching) return@collectLatest
                val first = current.episodes.firstOrNull()
                if (song && repeat == Repeat.All && first != null) {
                    if (first.id == current.item?.id) {
                        engine.seekTo(0)
                        engine.play()
                    } else {
                        holder.onEvent(PlayerEvent.PlayEpisode(first.id.toString()))
                    }
                } else {
                    exit()
                }
            }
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

    // Songs always have their media session (lock screen, headset and remote keys).
    val session = system || request.item?.isSong == true
    if (session) {
        val words = MediaWords(
            channel = stringResource(Res.string.client_player_notification_channel),
            play = stringResource(Res.string.client_player_play),
            pause = stringResource(Res.string.client_player_pause),
            next = stringResource(if (request.item?.isSong == true) Res.string.client_player_next_song else Res.string.client_player_next_episode),
            previous = stringResource(Res.string.client_player_previous_song),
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
                override fun previous() = act { holder.onEvent(PlayerEvent.Previous) }
                override fun stop() = act { exit() }
            },
        )
        // A song's session stays from one song to the next; a video's is its own.
        val song = request.item?.isSong == true
        DisposableEffect(engine, words, if (song) Unit else request.title) {
            val controls = MediaControls(
                context, mediaNow(current), notify = !isTv, words = words,
                commands = object : MediaCommands {
                    override fun play() = commands.play()
                    override fun pause() = commands.pause()
                    override fun seekTo(positionMs: Long) = commands.seekTo(positionMs)
                    override fun seekBy(byMs: Long) = commands.seekBy(byMs)
                    override fun next() = commands.next()
                    override fun previous() = commands.previous()
                    override fun stop() = commands.stop()
                },
            )
            media = controls
            onDispose {
                PlaybackService.stop(context.applicationContext)
                controls.close()
            }
        }
        // A song's cover goes to the session when its song starts, and is dropped with it.
        val loadCover = LocalCardImage.current
        val coverOf = current.item?.takeIf { it.isSong }
        LaunchedEffect(media, coverOf?.id) {
            val controls = media ?: return@LaunchedEffect
            controls.setCover(null)
            if (coverOf != null) controls.setCover(runCatching { loadCover(coverOf, COVER_PIXELS)?.asAndroidBitmap() }.getOrNull())
        }
        // Collected, not drawn: it goes on while the app is hidden.
        LaunchedEffect(media) {
            val controls = media ?: return@LaunchedEffect
            var held = false
            engine.state.collect { now ->
                if (exited) return@collect
                controls.show(mediaNow(current))
                controls.update(now)
                val hidden = playsHidden()
                if (hidden != held && (!hidden || now.playing)) {
                    held = hidden
                    engine.stayAwake(hidden)
                    val notification = controls.notification()
                    if (hidden && notification != null) PlaybackService.start(context.applicationContext, notification)
                    else PlaybackService.stop(context.applicationContext)
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (retrying) {
            // The server is converting the video, or is being found again away from home (phase 2, train D).
            val message = if (state.problem == PlaybackProblem.NETWORK) Res.string.client_server_looking_yours else Res.string.client_player_converting
            Text(stringResource(message), Modifier.align(Alignment.Center).padding(48.dp), color = Color.White, textAlign = TextAlign.Center)
        } else {
            val episodeLine = stringResource(Res.string.client_item_episode, "{season}", "{episode}")
            episodes.detail = { item -> item.season?.let { s -> item.episode?.let { e -> episodeLine.replace("{season}", s.toString()).replace("{episode}", e.toString()) } } }
            SharedPlayerScreen(
                shown,
                onEvent = onEvent@{ event ->
                    // The turn buttons, and Back from a sideways screen that was upright before.
                    if (turning?.handle(event) == true) return@onEvent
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
                    // A song keeps its full-screen cover; a video turns.
                    rotation = turning?.state?.takeIf { !songNow },
                ),
                slots = PlayerSlots(
                    video = { modifier, pinched -> engine.VideoSurface(modifier, pinched) },
                    extras = {
                        if (request.item?.isSong == true) PlayerControlButton(
                            repeat.icon(),
                            stringResource(repeat.label),
                            {
                                repeat = Repeat.entries[(repeat.ordinal + 1) % Repeat.entries.size]
                                episodes.repeatOne = repeat == Repeat.One
                            },
                        )
                    },
                    // Upright, under the picture: what is playing.
                    details = {
                        val item = current.item
                        Text(item?.series ?: current.title, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.titleLarge)
                        val line = listOfNotNull(
                            if (item?.series != null) current.title else null,
                            item?.year?.toString(),
                        ).joinToString(" · ")
                        item?.let { episodes.detail(it) }?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
                        if (line.isNotEmpty()) Text(line, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    },
                    // A song's cover, in place of the picture it does not have.
                    artwork = if (request.item?.isSong != true) null else { episode, modifier ->
                        SongArtwork(current.episodes.firstOrNull { it.id.toString() == episode.id }, modifier)
                    },
                ),
                theme = PlayerTheme(MaterialTheme.colorScheme, MaterialTheme.typography),
            )
        }
    }
}

/** What repeats when songs play; its button's arrows are faint while nothing does. */
private enum class Repeat(val label: StringResource, val icon: () -> ImageVector) {
    Off(Res.string.client_player_repeat_off, { RepeatOffIcon }),
    All(Res.string.client_player_repeat_all, { RepeatIcon }),
    One(Res.string.client_player_repeat_one, { RepeatOneIcon }),
}

private fun mediaNow(request: PlayRequest): MediaNow {
    val song = request.item?.isSong == true
    return MediaNow(request.title, hasNext = request.next != null, song = song, artist = request.item?.let { request.songs[it.id]?.artist })
}

/** [item]'s cover, from the server, as large as it is shown. */
@Composable
private fun SongArtwork(item: Item?, modifier: Modifier) {
    val load = LocalCardImage.current
    val picture by produceState<ImageBitmap?>(null, item?.id) {
        value = item?.let { runCatching { load(it, COVER_PIXELS) }.getOrNull() }
    }
    picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = modifier) }
}

private const val COVER_PIXELS = 640

/** Two arrows going round. */
private fun repeatIcon(name: String, one: Boolean, strength: Float = 1f) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.White), fillAlpha = strength) {
        moveTo(7f, 7f); lineTo(17f, 7f); lineTo(17f, 10f); lineTo(21f, 6f); lineTo(17f, 2f); lineTo(17f, 5f)
        lineTo(5f, 5f); lineTo(5f, 11f); lineTo(7f, 11f); close()
        moveTo(17f, 17f); lineTo(7f, 17f); lineTo(7f, 14f); lineTo(3f, 18f); lineTo(7f, 22f); lineTo(7f, 19f)
        lineTo(19f, 19f); lineTo(19f, 13f); lineTo(17f, 13f); close()
        if (one) {
            moveTo(13f, 15f); lineTo(13f, 9f); lineTo(12f, 9f); lineTo(10f, 10f); lineTo(10f, 11f)
            lineTo(11.5f, 11f); lineTo(11.5f, 15f); close()
        }
    }
}.build()

private val RepeatOffIcon: ImageVector by lazy { repeatIcon("RepeatOff", one = false, strength = 0.4f) }
private val RepeatIcon: ImageVector by lazy { repeatIcon("Repeat", one = false) }
private val RepeatOneIcon: ImageVector by lazy { repeatIcon("RepeatOne", one = true) }

private fun PlayRequest.source() = PlaybackSource(
    url = url, title = title, headers = headers, hls = hls,
    externalSubtitles = emptyList(),
    serverPins = serverPins,
)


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
private fun FullScreen(keepOn: Boolean, immersive: Boolean = true) {
    val view = LocalView.current
    val window = LocalContext.current.activity()?.window
    DisposableEffect(window, immersive) {
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (immersive) bars?.hide(WindowInsetsCompat.Type.systemBars()) else bars?.show(WindowInsetsCompat.Type.systemBars())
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
