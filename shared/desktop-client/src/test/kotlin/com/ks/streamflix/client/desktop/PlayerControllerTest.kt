package com.ks.streamflix.client.desktop

import androidx.compose.ui.input.key.Key
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.api.PlaybackMark
import com.ks.streamflix.client.PlayRequest
import com.ks.streamflix.client.PlaySubtitle
import com.ks.streamflix.client.PlaybackProblem
import com.ks.streamflix.client.playback.PlayGuide
import com.ks.streamflix.client.playback.Prompt
import com.ks.utility.playbackengine.player.MediaRef
import com.ks.utility.playbackengine.player.PlaybackState
import com.ks.utility.playbackengine.player.PlaybackStatus
import com.ks.utility.playbackengine.player.PlayerEngine
import com.ks.utility.playbackengine.player.PlayerError
import com.ks.utility.playbackengine.player.ServerPin
import com.ks.utility.playbackengine.player.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class FakeEngine : PlayerEngine {
    override val state = MutableStateFlow(PlaybackState())
    var opened: Pair<MediaRef, Long>? = null
    var stopped = 0
    var opens = 0
    fun timeOut() = set { copy(status = PlaybackStatus.Error, error = PlayerError.Network, timedOut = true) }
    val subtitles = mutableListOf<String>()

    private fun set(change: PlaybackState.() -> PlaybackState) { state.value = state.value.change() }
    fun playing(position: Long, duration: Long = 600_000) = set { copy(status = PlaybackStatus.Playing, positionMs = position, durationMs = duration) }
    override fun open(media: MediaRef, startPositionMs: Long) {
        opens++
        opened = media to startPositionMs
        set { copy(status = PlaybackStatus.Opening, media = media, positionMs = startPositionMs, error = null) }
    }
    override fun play() = set { copy(status = PlaybackStatus.Playing) }
    override fun pause() = set { copy(status = PlaybackStatus.Paused) }
    override fun seekTo(positionMs: Long) = set { copy(positionMs = positionMs) }
    override fun setVolume(volume: Int) = set { copy(volume = volume) }
    override fun setMuted(muted: Boolean) = set { copy(muted = muted) }
    override fun setSpeed(speed: Float) = set { copy(speed = speed) }
    override fun selectAudioTrack(id: Int) = set { copy(audioTrackId = id) }
    override fun selectSubtitleTrack(id: Int?) = set { copy(subtitleTrackId = id) }
    override fun addSubtitle(uri: String) { subtitles += uri }
    override fun stop() { stopped++; state.value = PlaybackState() }
    override fun release() = Unit
}

/** What the desktop player does with the keyboard and the mouse (the drawing aside). */
class PlayerControllerTest {
    private val pin = "ab".repeat(32)
    private val engine = FakeEngine()
    private val screen = ClientScreen()
    private var now = 0L
    private val progress = mutableListOf<Long>()
    private var exited: Long? = null
    private var failed: PlaybackProblem? = null
    private var nexts = 0

    @Test fun aStreamThatNeverStartsIsOpenedOnceMoreThenReported() {
        val controller = controller(PlayRequest("https://server:8742/stream", emptyMap(), "Film", 5_000, serverPins = setOf(pin)))
        engine.timeOut()
        controller.tick()
        assertEquals(2, engine.opens)
        assertEquals(5_000, engine.opened!!.second)
        assertNull(failed)
        engine.timeOut()
        controller.tick()
        assertEquals(2, engine.opens)
        assertEquals(PlaybackProblem.NETWORK, failed)
    }

    private val episode = Item(id = 2, libraryId = 1, kind = ItemKind.EPISODE, title = "Two", series = "Show", season = 1, episode = 2, container = "mkv", size = 1)

    private fun controller(request: PlayRequest) = PlayerController(
        engine, request, screen,
        onProgress = { p, _ -> progress += p }, onExit = { p, _ -> exited = p },
        onFailure = { problem, _ -> failed = problem; false }, onNext = { _, _ -> nexts++ }, clock = { now },
    ).also { it.start() }

    private fun request(guide: PlayGuide? = null, pins: Set<String> = setOf(pin), subtitle: PlaySubtitle? = null) = PlayRequest(
        "https://server:8742/api/v1/items/1/stream", mapOf("Authorization" to "Bearer x"), "One", 0,
        subtitle = subtitle, serverPins = pins, guide = guide,
    )

    private fun PlayerController.after(ms: Long) { now += ms; tick() }

    @Test fun opensPinnedWithTheSignInHeaderAndNeverWithoutAPin() {
        controller(request())
        assertEquals(setOf(ServerPin(pin)), engine.opened!!.first.serverPins)
        assertEquals("Bearer x", engine.opened!!.first.headers["Authorization"])
        engine.opened = null
        controller(request(pins = emptySet()))
        assertNull(engine.opened)
        assertEquals(PlaybackProblem.UNTRUSTED, failed)
    }

    @Test fun keysPlaySeekChangeSoundSpeedAndTracks() {
        val c = controller(request())
        engine.playing(100_000)
        assertTrue(c.key(Key.Spacebar)); assertEquals(PlaybackStatus.Paused, engine.state.value.status)
        c.key(Key.K); assertEquals(PlaybackStatus.Playing, engine.state.value.status)
        c.key(Key.DirectionRight); assertEquals(110_000, engine.state.value.positionMs)
        c.key(Key.DirectionLeft); c.key(Key.DirectionLeft); assertEquals(90_000, engine.state.value.positionMs)
        c.key(Key.DirectionDown); assertEquals(95, engine.state.value.volume)
        c.key(Key.M); assertTrue(engine.state.value.muted)
        c.key(Key.DirectionUp); assertFalse(engine.state.value.muted); assertEquals(100, engine.state.value.volume)
        c.key(Key.RightBracket); assertEquals(1.25f, engine.state.value.speed)
        c.key(Key.LeftBracket); c.key(Key.LeftBracket); assertEquals(0.75f, engine.state.value.speed)
        c.key(Key.A); assertEquals(PlayerMenu.Audio, c.menu)
        c.key(Key.C); assertEquals(PlayerMenu.Subtitles, c.menu)
        c.key(Key.F); assertTrue(screen.fullScreen)
        // Escape: the list, then full screen, then the player.
        c.key(Key.Escape); assertNull(c.menu); assertTrue(screen.fullScreen)
        c.key(Key.Escape); assertFalse(screen.fullScreen); assertNull(exited)
        c.key(Key.Escape); assertEquals(90_000, exited); assertEquals(1, engine.stopped)
        assertFalse(c.key(Key.Q))
    }

    @Test fun aAndCPressedAgainPickTheNextTrack() {
        val subtitles = listOf(PlaySubtitle("https://server:8742/a.vtt", "en", "A"), PlaySubtitle("https://server:8742/b.vtt", "hi", "B"))
        val c = controller(request().copy(subtitles = subtitles))
        engine.playing(1_000)
        engine.state.value = engine.state.value.copy(audioTracks = listOf(Track(1), Track(2)), audioTrackId = 1)
        c.key(Key.A); assertEquals(1, engine.state.value.audioTrackId)
        c.key(Key.A); assertEquals(2, engine.state.value.audioTrackId)
        c.key(Key.A); assertEquals(1, engine.state.value.audioTrackId)
        c.key(Key.C); assertNull(c.subtitle)
        c.key(Key.C); assertEquals(subtitles[0], c.subtitle)
        c.key(Key.C); assertEquals(subtitles[1], c.subtitle)
        c.key(Key.C); assertNull(c.subtitle)
        assertEquals(subtitles.map { it.url }, engine.subtitles)
    }

    @Test fun sSkipsTheIntroEvenWithItsButtonFaded() {
        val guide = PlayGuide(marks = listOf(PlaybackMark(MarkKind.INTRO, 10_000, 90_000, com.ks.streamflix.api.MarkSource.CHAPTERS)))
        val c = controller(request(guide))
        engine.playing(20_000); c.after(200)
        assertTrue(c.step.prompt is Prompt.Skip)
        // Faded after a while without the mouse.
        repeat(100) { c.after(200) }
        assertNull(c.step.prompt)
        c.key(Key.S)
        assertEquals(90_000, engine.state.value.positionMs)
        // Outside the intro S does nothing.
        c.key(Key.S); assertEquals(90_000, engine.state.value.positionMs)
    }

    @Test fun nAsksForTheNextEpisodeOnce() {
        val c = controller(request(PlayGuide(next = episode)))
        engine.playing(20_000); c.after(200)
        c.key(Key.N); c.key(Key.N)
        assertEquals(1, nexts)
        assertEquals(PlaybackStatus.Paused, engine.state.value.status)
    }

    @Test fun theNextEpisodeCardCountsDownAndTheEndLeadsOn() {
        val c = controller(request(PlayGuide(next = episode)))
        engine.playing(585_000); c.after(200)
        assertTrue(c.step.prompt is Prompt.Next)
        repeat(60) { c.after(200) }
        assertEquals(1, nexts)
    }

    @Test fun stillWatchingHoldsTheVideo() {
        val c = controller(request(PlayGuide(next = episode, askStillWatching = true)))
        engine.playing(500); c.after(200)
        assertTrue(c.asking); assertEquals(PlaybackStatus.Paused, engine.state.value.status)
        c.key(Key.Spacebar); assertFalse(c.asking); assertEquals(PlaybackStatus.Playing, engine.state.value.status)
    }

    @Test fun theChosenSubtitleIsAddedOncePlayingAndTheFilesOwnStayOff() {
        val c = controller(request(subtitle = PlaySubtitle("https://server:8742/s.vtt", "en", "English")))
        c.tick(); assertTrue(engine.subtitles.isEmpty())
        engine.playing(1_000); c.after(200); c.after(200)
        assertEquals(listOf("https://server:8742/s.vtt"), engine.subtitles)
        c.close()
        val plain = controller(request())
        engine.state.value = engine.state.value.copy(subtitleTrackId = 3, subtitleTracks = listOf(Track(3)))
        engine.playing(1_000); plain.after(200)
        assertNull(engine.state.value.subtitleTrackId)
    }

    @Test fun progressEveryTenSecondsFailureAndTheEnd() {
        val c = controller(request())
        engine.playing(1_000); c.after(200)
        engine.playing(12_000); c.after(10_000)
        assertEquals(listOf(12_000L), progress)
        engine.state.value = engine.state.value.copy(status = PlaybackStatus.Error, error = PlayerError.Unsupported)
        c.after(200); c.after(200)
        assertEquals(PlaybackProblem.FORMAT, failed)
        assertEquals(2, progress.size)

        val second = controller(request())
        engine.playing(600_000); engine.state.value = engine.state.value.copy(status = PlaybackStatus.Ended)
        second.tick()
        assertEquals(600_000, exited)
    }
}
