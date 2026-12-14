package com.ks.streamflix.client

import com.ks.utility.playbackengine.player.PlaybackState
import com.ks.utility.playbackengine.player.PlayerError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * ks-utility's KU-042: a Matroska file with its track list after the media fails fast as
 * `Unsupported` with `unsupportedLayout`. The app asks its server for the remux first (FORMAT,
 * SF-075); without one the shared player screen says "This file can't be played on this device."
 */
class UnsupportedLayoutTest {
    // issue: SF-075
    @Test fun aTrackListAfterTheMediaAsksTheServerForItsRemux() {
        assertEquals(PlaybackProblem.FORMAT, problemOf(PlayerError.Unsupported))
        assertFalse(PlaybackState().unsupportedLayout, "an ordinary state claims nothing")
    }
}
