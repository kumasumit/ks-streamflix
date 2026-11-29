package com.ks.streamflix.client

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** [PlaybackEngine] on Media3 ExoPlayer, used directly. */
class Media3Engine(private val context: Context) : PlaybackEngine {
    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state
    private var player: ExoPlayer? = null
    private val scope = CoroutineScope(Dispatchers.Main)

    private val listener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) _state.update { it.copy(videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height) }
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) = _state.update { it.copy(playing = isPlaying) }
        override fun onPlayerError(error: PlaybackException) = _state.update { it.copy(error = error.message ?: error.errorCodeName) }
        override fun onPlaybackStateChanged(state: Int) = _state.update { it.copy(buffering = state == Player.STATE_BUFFERING, ended = state == Player.STATE_ENDED) }
        override fun onCues(cueGroup: CueGroup) = _state.update { s -> s.copy(cues = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n")) }
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = _state.update { it.copy(speed = playbackParameters.speed) }
        override fun onTracksChanged(tracks: Tracks) = _state.update { it.copy(audioTracks = tracks.list(C.TRACK_TYPE_AUDIO), subtitleTracks = tracks.list(C.TRACK_TYPE_TEXT)) }
    }

    override fun open(source: PlaybackSource, startMs: Long) {
        release()
        _state.value = PlaybackState(positionMs = startMs)
        val http = DefaultHttpDataSource.Factory().setDefaultRequestProperties(source.headers)
        // The subtitle files from the server are fetched with the same sign-in header.
        val item = MediaItem.Builder().setUri(source.url).apply {
            if (source.hls) setMimeType(MimeTypes.APPLICATION_M3U8)
            if (source.externalSubtitles.isNotEmpty()) setSubtitleConfigurations(source.externalSubtitles.map { sub ->
                MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(sub.url))
                    .setMimeType(MimeTypes.TEXT_VTT).setLanguage(sub.language).setLabel(sub.label)
                    .setSelectionFlags(if (sub.selected) C.SELECTION_FLAG_DEFAULT else 0).build()
            })
        }.build()
        player = ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(http)).build().apply {
            addListener(listener)
            setMediaItem(item, startMs)
            // Without a chosen subtitle file, no subtitles are shown (as before).
            if (source.externalSubtitles.none { it.selected }) trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            prepare()
            playWhenReady = true
        }
        scope.launch {
            while (isActive) {
                player?.let { p -> _state.update { it.copy(positionMs = p.currentPosition, durationMs = p.duration.coerceAtLeast(0)) } }
                delay(500)
            }
        }
    }

    override fun play() { player?.play() }
    override fun pause() { player?.pause() }
    override fun seekTo(positionMs: Long) {
        val p = player ?: return
        p.seekTo(positionMs.coerceIn(0, p.duration.coerceAtLeast(0)))
    }
    override fun setSpeed(speed: Float) { player?.setPlaybackSpeed(speed) }
    override val positionMs: Long get() = player?.currentPosition ?: _state.value.positionMs

    override fun selectAudioTrack(id: String) = select(C.TRACK_TYPE_AUDIO, id)
    override fun selectSubtitleTrack(id: String?) {
        val p = player ?: return
        if (id == null) p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        else select(C.TRACK_TYPE_TEXT, id)
    }

    private fun select(type: Int, id: String) {
        val p = player ?: return
        val (g, t) = id.split(':').map { it.toInt() }
        val group = p.currentTracks.groups.getOrNull(g)?.takeIf { it.type == type } ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, t)).build()
    }

    @Composable
    override fun VideoSurface(modifier: Modifier) {
        player?.let { PlayerSurface(player = it, surfaceType = SURFACE_TYPE_SURFACE_VIEW, modifier = modifier) }
    }

    override fun release() {
        player?.let { it.removeListener(listener); it.release() }
        player = null
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
    }
}

/** Tracks of one type, with ids "group:track". */
private fun Tracks.list(type: Int): List<PlaybackTrack> = groups.withIndex().filter { it.value.type == type }.flatMap { (g, group) ->
    (0 until group.length).filter { group.isTrackSupported(it) }.map { t ->
        val f = group.getTrackFormat(t)
        PlaybackTrack("$g:$t", f.label, f.language, group.isTrackSelected(t))
    }
}
