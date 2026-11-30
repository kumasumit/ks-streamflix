package com.ks.streamflix.client

import com.ks.utility.playbackengine.player.PlaybackState as EngineState
import com.ks.utility.playbackengine.player.Track

/**
 * Tracks by the name [trackNames] gives them (“Hindi”, “Hindi 2”): the same on every episode,
 * unlike their numbers in the file. Empty for a track with nothing to name it.
 */
private fun names(tracks: List<Track>): List<Pair<Int, String>> = tracks.map { it.id }.zip(trackNames(tracks.map { it.language to it.name }))

/** The audio and subtitle chosen on one video, by their names, to choose the same on another. */
data class ChosenTracks(val audio: String?, val subtitle: String?) {
    /** The track of [state] to hear, or null to leave its own choice. */
    fun audioIn(state: EngineState): Int? = names(state.audioTracks).firstOrNull { it.second == audio }?.first?.takeIf { it != state.audioTrackId }

    /** The track of [state] to read, or null for none like it (or none was read). */
    fun subtitleIn(state: EngineState): Int? = names(state.subtitleTracks).firstOrNull { it.second == subtitle }?.first
}

fun chosenTracks(state: EngineState) = ChosenTracks(
    names(state.audioTracks).firstOrNull { it.first == state.audioTrackId }?.second?.ifEmpty { null },
    names(state.subtitleTracks).firstOrNull { it.first == state.subtitleTrackId }?.second?.ifEmpty { null },
)
