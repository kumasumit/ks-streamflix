package com.ks.streamflix.client

import kotlin.test.Test
import kotlin.test.assertEquals

class AwayPauseTest {
    private val done = mutableListOf<String>()
    private val away = AwayPause(play = { done += "play" }, pause = { done += "pause" })

    // issue: SF-005
    @Test fun afterTheShadeItPlaysOnByItself() {
        away.left(wasPlaying = true)
        assertEquals(listOf("pause"), done)
        away.returned()
        assertEquals(listOf("pause", "play"), done)
    }

    // issue: SF-015
    @Test fun afterTheAppSwitcherItStaysPaused() {
        // The notice may come before the pause or after it.
        away.switchedAway()
        away.left(wasPlaying = true)
        away.returned()
        assertEquals(listOf("pause"), done)
        away.left(wasPlaying = true)
        away.switchedAway()
        away.returned()
        assertEquals(listOf("pause", "pause"), done)
    }

    @Test fun offTheScreenItStaysPaused() {
        away.left(wasPlaying = true)
        away.stopped()
        away.returned()
        assertEquals(listOf("pause"), done)
        // The next time it is only covered again.
        away.left(wasPlaying = true)
        away.returned()
        assertEquals(listOf("pause", "pause", "play"), done)
    }

    // issue: SF-015
    @Test fun aVideoThatLoadsAfterHomeStaysPaused() {
        away.left(wasPlaying = false)
        away.stopped()
        away.playingChanged(true)
        away.returned()
        assertEquals(listOf("pause", "pause"), done)
    }

    // issue: SF-008
    @Test fun beingToldTwiceStillPlaysOn() {
        away.left(wasPlaying = true)
        away.left(wasPlaying = false)
        away.returned()
        assertEquals(listOf("pause", "pause", "play"), done)
    }

    @Test fun aPausedVideoStaysPaused() {
        away.left(wasPlaying = false)
        away.returned()
        assertEquals(listOf("pause"), done)
    }

    @Test fun aVideoThatStartsWhileAwayWaitsForTheReturn() {
        away.left(wasPlaying = false)
        away.playingChanged(true)
        assertEquals(listOf("pause", "pause"), done)
        away.returned()
        assertEquals(listOf("pause", "pause", "play"), done)
    }

    @Test fun closingTheSmallWindowDoesNotStartItAgain() {
        away.left(wasPlaying = true, fromSmallWindow = true)
        away.returned()
        assertEquals(listOf("pause"), done)
    }

    @Test fun whileTheAppShowsNothingIsPaused() {
        away.returned()
        away.playingChanged(true)
        assertEquals(emptyList(), done)
    }

    @Test fun aSecondReturnDoesNothing() {
        away.left(wasPlaying = true)
        away.returned()
        away.returned()
        assertEquals(listOf("pause", "play"), done)
    }
}
