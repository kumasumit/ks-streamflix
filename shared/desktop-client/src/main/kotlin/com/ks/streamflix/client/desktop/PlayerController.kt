package com.ks.streamflix.client.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import com.ks.streamflix.client.PlayRequest
import com.ks.streamflix.client.PlaySubtitle
import com.ks.streamflix.client.PlaybackProblem
import com.ks.streamflix.client.playback.GuideRun
import com.ks.streamflix.client.playback.GuideStep
import com.ks.streamflix.client.playback.Prompt
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.problemOf
import com.ks.utility.playbackengine.player.MediaRef
import com.ks.utility.playbackengine.player.PlaybackState
import com.ks.utility.playbackengine.player.PlaybackStatus
import com.ks.utility.playbackengine.player.PlayerEngine
import com.ks.utility.playbackengine.player.PlayerError
import com.ks.utility.playbackengine.player.ServerPin
import com.ks.utility.playbackengine.player.playbackSpeeds

/** A list to choose from, over the video. */
enum class PlayerMenu { Audio, Subtitles, Speed }

/**
 * One item in the desktop player: everything it does, apart from the drawing. The screen calls
 * [start], [tick] a few times a second, [key] for the keyboard and [close] when it goes. The engine
 * outlives it (one engine for the app): [close] only stops it.
 *
 * Every request of the engine goes only to the server holding a key of [PlayRequest.serverPins],
 * with the sign-in header; without a pin nothing is played.
 */
class PlayerController(
    private val engine: PlayerEngine,
    val request: PlayRequest,
    private val screen: ClientScreen,
    private val onProgress: (Long, Long) -> Unit,
    private val onExit: (Long, Long) -> Unit,
    private val onFailure: (PlaybackProblem, Long) -> Boolean,
    private val onNext: (Long, Viewer) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val guide = request.guide?.let(::GuideRun)

    var step by mutableStateOf(GuideStep())
        private set
    var menu by mutableStateOf<PlayerMenu?>(null)
        private set
    /** "Are you still watching?" is on screen; the video waits. */
    var asking by mutableStateOf(request.guide?.askStillWatching == true)
        private set
    /** The app is trying another way after a failure (a conversion). */
    var retrying by mutableStateOf(false)
        private set
    var problem by mutableStateOf<PlaybackProblem?>(null)
        private set
    var controlsVisible by mutableStateOf(true)
        private set
    /** The server's subtitle shown, null for none. */
    var subtitle by mutableStateOf(request.subtitle)
        private set

    /** The next episode was asked for: this player only waits to be replaced. */
    private var left = false
    private var closed = false
    private var failed = false
    private var subtitlePending = true
    private var shownAt = clock()
    private var lastTick = clock()
    private var savedAt = clock()
    private var awake = false

    val fullScreen: Boolean get() = screen.fullScreen

    private val state: PlaybackState get() = engine.state.value
    /** The engine's state is this item's (not what played before it). */
    private val mine: Boolean get() = state.media?.uri == request.url

    fun start() {
        // A pinned player is never given a server it has no key for.
        if (request.serverPins.isEmpty()) {
            fail(PlaybackProblem.UNTRUSTED, request.startMs)
            return
        }
        engine.open(MediaRef(request.url, request.title, request.serverPins.map(::ServerPin).toSet(), request.headers), request.startMs)
    }

    fun tick() {
        if (closed) return
        val now = clock()
        val passed = now - lastTick
        lastTick = now
        val s = state
        if (s.error == PlayerError.EngineMissing) return
        if (!mine || left) return
        // The question holds the video, also when it starts after the question appeared.
        if (asking && s.status == PlaybackStatus.Playing) engine.pause()
        keepAwake(s.isPlaying)
        if (s.status == PlaybackStatus.Error) {
            if (!failed) fail(s.error?.let(::problemOf) ?: PlaybackProblem.OTHER, s.positionMs)
            return
        }
        // Once playing: the chosen subtitle is added; the file's own text tracks stay off otherwise.
        if (subtitlePending && s.status == PlaybackStatus.Playing && s.positionMs > request.startMs) {
            subtitlePending = false
            val chosen = subtitle
            if (chosen != null) engine.addSubtitle(chosen.url) else engine.selectSubtitleTrack(null)
        }
        if (s.status == PlaybackStatus.Ended) {
            if (guide?.nextAtEnd() == true) next() else exit()
            return
        }
        if (s.isPlaying && now - savedAt >= PROGRESS_EVERY_MS) {
            savedAt = now
            onProgress(s.positionMs, s.durationMs)
        }
        controlsVisible = !asking && (menu != null || !s.isPlaying || now - shownAt < CONTROLS_HIDE_MS)
        // Only once the video is open: before that the position is not yet where it starts.
        if (guide != null && !asking && s.durationMs > 0) {
            val new = guide.update(s.positionMs, s.durationMs, s.isPlaying && menu == null, passed, controlsVisible)
            new.seekTo?.let(engine::seekTo)
            step = new
            if (new.playNext) next()
        }
    }

    /** Stops the engine; the screen is gone. */
    fun close() {
        if (closed) return
        closed = true
        keepAwake(false)
        engine.stopSafely()
    }

    private fun keepAwake(on: Boolean) {
        if (awake == on) return
        awake = on
        screen.keepAwake(on)
    }

    private fun fail(why: PlaybackProblem, atMs: Long) {
        failed = true
        problem = why
        keepAwake(false)
        // A failure may be the server refusing this device: saving the position finds that out at once.
        onProgress(atMs, state.durationMs)
        retrying = onFailure(why, atMs)
    }

    // ---- What the viewer does -----------------------------------------------------------------

    /** The mouse moved or a key was pressed: someone is watching. */
    fun interacted() {
        guide?.interacted = true
        shownAt = clock()
        if (!asking) controlsVisible = true
        guide?.controlsShown()
    }

    fun togglePlay() {
        if (asking) return keepWatching()
        if (state.isPlaying) engine.pause() else engine.play()
        interacted()
    }

    fun seekTo(positionMs: Long) {
        val duration = state.durationMs
        engine.seekTo(if (duration > 0) positionMs.coerceIn(0, duration) else positionMs.coerceAtLeast(0))
        interacted()
    }

    fun seekBy(byMs: Long) = seekTo(state.positionMs + byMs)

    fun volumeBy(by: Int) {
        engine.setMuted(false)
        engine.setVolume((state.volume + by).coerceIn(0, 100))
        interacted()
    }

    fun toggleMute() {
        engine.setMuted(!state.muted)
        interacted()
    }

    fun open(list: PlayerMenu) {
        menu = if (menu == list) null else list
        interacted()
    }

    fun closeMenu() {
        menu = null
        interacted()
    }

    fun setSpeed(speed: Float) {
        engine.setSpeed(speed)
        interacted()
    }

    /** The next slower ([by] -1) or faster ([by] 1) speed. */
    fun stepSpeed(by: Int) {
        val speeds = playbackSpeeds.sorted()
        val now = state.speed
        val next = if (by > 0) speeds.firstOrNull { it > now + 0.001f } else speeds.lastOrNull { it < now - 0.001f }
        if (next != null) setSpeed(next) else interacted()
    }

    fun selectAudio(id: Int) {
        engine.selectAudioTrack(id)
        interacted()
    }

    /** A server subtitle, or none. */
    fun showSubtitle(chosen: PlaySubtitle?) {
        subtitle = chosen
        subtitlePending = false
        if (chosen == null) engine.selectSubtitleTrack(null) else engine.addSubtitle(chosen.url)
        interacted()
    }

    /** One of the file's own tracks (when the server lists no subtitles). */
    fun selectSubtitleTrack(id: Int?) {
        subtitlePending = false
        engine.selectSubtitleTrack(id)
        interacted()
    }

    fun toggleFullScreen() {
        screen.fullScreen = !screen.fullScreen
        interacted()
    }

    /** Skips the intro or recap playing now, its button faded or not. */
    fun skip() {
        val run = guide ?: return
        if (asking) return
        interacted()
        val s = state
        val prompt = step.prompt as? Prompt.Skip
            ?: run.update(s.positionMs, s.durationMs, s.isPlaying, 0, controlsVisible = true).prompt as? Prompt.Skip
            ?: return
        engine.seekTo(run.skip(prompt))
        step = GuideStep()
    }

    /** "Watch credits": the card goes and the next episode does not follow by itself. */
    fun dismissPrompt() {
        val prompt = step.prompt ?: return
        guide?.dismiss(prompt)
        step = GuideStep()
    }

    /** The next episode, if there is one. */
    fun next() {
        val run = guide ?: return
        if (left || closed || run.guide.next == null) return
        left = true
        step = GuideStep()
        engine.pause()
        onNext(state.durationMs, run.viewer)
    }

    /** The N key and "Play now": the viewer asked. */
    fun playNextNow() {
        guide?.interacted = true
        asking = false
        next()
    }

    fun keepWatching() {
        asking = false
        engine.play()
        interacted()
    }

    fun exit() {
        if (closed) return
        val s = state
        // Nothing of this item was played: the position it was to start at stays.
        val position = if (mine && s.status != PlaybackStatus.Error) s.positionMs else request.startMs
        val duration = if (mine) s.durationMs else 0
        close()
        onExit(position, duration)
    }

    /** Escape, one step at a time: the list, the Skip button or card, full screen, then the player. */
    fun back() {
        when {
            menu != null -> closeMenu()
            !asking && step.prompt != null && problem == null -> dismissPrompt()
            screen.fullScreen -> toggleFullScreen()
            else -> exit()
        }
    }

    /** The A key: shows the audio tracks; pressed again, picks the next one. */
    fun audioKey() {
        if (menu != PlayerMenu.Audio) return open(PlayerMenu.Audio)
        val tracks = state.audioTracks
        if (tracks.isNotEmpty()) selectAudio(tracks[(tracks.indexOfFirst { it.id == state.audioTrackId } + 1) % tracks.size].id)
        else interacted()
    }

    /** The C key: shows the subtitles; pressed again, picks the next choice, "Off" included. */
    fun subtitleKey() {
        if (menu != PlayerMenu.Subtitles) return open(PlayerMenu.Subtitles)
        val server = request.subtitles
        if (server.isNotEmpty()) {
            // -1 (Off) → the first; after the last → Off.
            showSubtitle(server.getOrNull(server.indexOfFirst { it.url == subtitle?.url } + 1))
        } else {
            val tracks = state.subtitleTracks.filter { it.id >= 0 }
            selectSubtitleTrack(tracks.getOrNull(tracks.indexOfFirst { it.id == state.subtitleTrackId } + 1)?.id)
        }
    }

    /** The keyboard; true when the key was used. */
    fun key(key: Key): Boolean {
        when (key) {
            Key.Escape -> back()
            Key.Spacebar, Key.K, Key.MediaPlayPause -> togglePlay()
            Key.DirectionLeft -> seekBy(-SEEK_MS)
            Key.DirectionRight -> seekBy(SEEK_MS)
            Key.DirectionUp -> volumeBy(VOLUME_STEP)
            Key.DirectionDown -> volumeBy(-VOLUME_STEP)
            Key.M -> toggleMute()
            Key.A -> audioKey()
            Key.C -> subtitleKey()
            Key.LeftBracket -> stepSpeed(-1)
            Key.RightBracket -> stepSpeed(1)
            Key.F -> toggleFullScreen()
            Key.S -> skip()
            Key.N -> playNextNow()
            else -> return false
        }
        return true
    }

    private companion object {
        const val SEEK_MS = 10_000L
        const val VOLUME_STEP = 5
        const val PROGRESS_EVERY_MS = 10_000L
        const val CONTROLS_HIDE_MS = 4_000L
    }
}

/** Not a media address: the engine ends what plays and then cannot open this. */
internal const val NOTHING = "stopped:"

/**
 * Ends playback without [PlayerEngine.stop], which frees the picture's buffers on the caller's thread
 * while libVLC's decoder may still be writing them: where the app draws the frames itself (Windows),
 * that crashes. Opening something else ends the old media first and frees them afterwards, in order.
 * To go once ks-utility's engine does the same in `stop` (specs/desktop-client.md).
 */
internal fun PlayerEngine.stopSafely() = open(MediaRef(NOTHING, ""))
