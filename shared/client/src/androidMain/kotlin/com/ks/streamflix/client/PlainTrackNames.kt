package com.ks.streamflix.client

import com.ks.utility.playbackengine.player.PlaybackState as EngineState
import com.ks.utility.playbackengine.player.Track
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow

/**
 * The engine's state with its audio and subtitle tracks named as [trackNames] names them: the
 * language alone ("Hindi", "Hindi 1"), without what the file calls the track (often a site's name).
 */
fun plainTrackNames(state: EngineState): EngineState =
    if (state.audioTracks.isEmpty() && state.subtitleTracks.isEmpty()) state
    else state.copy(audioTracks = plain(state.audioTracks), subtitleTracks = plain(state.subtitleTracks))

/** A track with nothing to name it keeps neither: the screen numbers it. */
private fun plain(tracks: List<Track>): List<Track> =
    tracks.zip(trackNames(tracks.map { it.language to it.name })) { track, name -> Track(track.id, name.ifEmpty { null }, null) }

/** [engine] seen through [plainTrackNames], with no delay: [value] is always the engine's own, renamed. */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
class PlainNamedState(private val engine: StateFlow<EngineState>) : StateFlow<EngineState> {
    override val value: EngineState get() = plainTrackNames(engine.value)
    override val replayCache: List<EngineState> get() = listOf(value)
    override suspend fun collect(collector: FlowCollector<EngineState>): Nothing = engine.collect { collector.emit(plainTrackNames(it)) }
}

/** The audio and subtitle chosen on one video, by their names, to choose the same on another. */
data class ChosenTracks(val audio: String?, val subtitle: String?) {
    /** The track of [state] to hear, or null to leave its own choice. */
    fun audioIn(state: EngineState): Int? = state.audioTracks.firstOrNull { it.name != null && it.name == audio }?.id?.takeIf { it != state.audioTrackId }

    /** The track of [state] to read, or null for none like it (or none was read). */
    fun subtitleIn(state: EngineState): Int? = state.subtitleTracks.firstOrNull { it.name != null && it.name == subtitle }?.id
}

fun chosenTracks(state: EngineState) = ChosenTracks(
    state.audioTracks.firstOrNull { it.id == state.audioTrackId }?.name,
    state.subtitleTracks.firstOrNull { it.id == state.subtitleTrackId }?.name,
)
