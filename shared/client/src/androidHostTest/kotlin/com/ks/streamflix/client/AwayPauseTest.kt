package com.ks.streamflix.client

import kotlin.test.Test
import kotlin.test.assertEquals

class AwayPauseTest {
    private val done = mutableListOf<String>()
    private val away = AwayPause(play = { done += "play" }, pause = { done += "pause" })

    @Test fun leavingPausesAtOnceAndReturningPlaysOn() {
        away.left(wasPlaying = true)
        assertEquals(listOf("pause"), done)
        away.returned()
        assertEquals(listOf("pause", "play"), done)
    }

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
