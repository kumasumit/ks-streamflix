package com.ks.streamflix.client

import kotlin.test.Test
import kotlin.test.assertEquals

class WindowBrightnessTest {
    private var window = -1f
    private fun control() = WindowBrightness({ window }, { 0.4f }, { window = it })

    @Test fun aWindowFollowingTheSystemReadsTheSystemsBrightness() {
        assertEquals(0.4f, control().current())
    }

    @Test fun theSwipeSetsTheWindowAndLeavingGivesItBack() {
        val brightness = control()
        brightness.set(0.8f)
        assertEquals(0.8f, brightness.current())
        brightness.set(0f)
        assertEquals(0.02f, window)
        brightness.set(2f)
        assertEquals(1f, window)
        brightness.restore()
        assertEquals(-1f, window)
    }

    @Test fun aBrightnessTheWindowAlreadyHadComesBack() {
        window = 0.6f
        val brightness = control()
        brightness.set(0.1f)
        brightness.restore()
        assertEquals(0.6f, window)
    }
}
