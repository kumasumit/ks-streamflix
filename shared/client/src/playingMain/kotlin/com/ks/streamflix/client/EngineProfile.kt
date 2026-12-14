package com.ks.streamflix.client

import com.ks.streamflix.api.DeviceProfile
import com.ks.utility.playbackengine.player.PlaybackCapabilities
import com.ks.utility.playbackengine.player.PlayerError

/**
 * The playback engine's [can], in the server's (ffprobe's) names, for its direct / remux / transcode
 * decision. [lateMatroskaTracks]: the engine opens a Matroska file whose track list comes after its
 * media (libVLC on desktop; not Media3 on Android and Google TV, SF-075).
 */
fun deviceProfileOf(can: PlaybackCapabilities, maxHeight: Int, maxBitrate: Long, lateMatroskaTracks: Boolean = false): DeviceProfile {
    // File extensions the server may hold for the module's containers.
    val also = mapOf("mp4" to listOf("m4v", "mov", "3gp"), "ts" to listOf("m2ts"), "ps" to listOf("mpg", "mpeg"))
    val containers = can.containers.filter { it != "hls" }.flatMap { listOf(it) + also[it].orEmpty() }
    val video = can.video.mapNotNull { when (it.codec) { "mpeg2" -> "mpeg2video"; "dolbyvision" -> null; else -> it.codec } }
    val audio = can.audio.flatMap { if (it.codec == "pcm") listOf("pcm_s16le", "pcm_s24le") else listOf(it.codec) }
    return DeviceProfile(containers, video, audio, maxHeight = maxHeight, maxBitrate = maxBitrate, lateMatroskaTracks = lateMatroskaTracks)
}

/**
 * Why the engine could not play, as the app tells it. A Matroska file whose track list stands after
 * its media (`PlaybackState.unsupportedLayout`, ks-utility KU-042) is `Unsupported`, so FORMAT: the
 * server is asked once for its remux (SF-075); when none can be had (no FFmpeg, a local file) the
 * shared player screen says "This file can't be played on this device." (its `error.unsupportedLayout`, English and Hindi).
 */
fun problemOf(error: PlayerError): PlaybackProblem = when (error) {
    PlayerError.Untrusted -> PlaybackProblem.UNTRUSTED
    PlayerError.Unauthorized -> PlaybackProblem.UNAUTHORIZED
    PlayerError.Network -> PlaybackProblem.NETWORK
    PlayerError.CannotOpen, PlayerError.Decoder, PlayerError.Unsupported -> PlaybackProblem.FORMAT
    PlayerError.EngineMissing, PlayerError.Playback -> PlaybackProblem.OTHER
}
