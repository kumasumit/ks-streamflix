package com.ks.streamflix.client

import com.ks.utility.playbackengine.player.Track

/**
 * The engine's track for a subtitle chosen inside the file: the one at the same place, unless it is
 * in another language (the engine then lists other tracks than the server), when there is none.
 */
internal fun EmbeddedSubtitle.trackIn(tracks: List<Track>): Int? {
    val track = tracks.getOrNull(position) ?: return null
    val theirs = track.language ?: return track.id
    val ours = language ?: return track.id
    return track.id.takeIf { languageName(theirs) == languageName(ours) }
}
