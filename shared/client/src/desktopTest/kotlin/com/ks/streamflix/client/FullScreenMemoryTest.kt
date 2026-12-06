package com.ks.streamflix.client

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** SF-027: the Windows round-2 findings on F11 and the minimum size, at 125%, 150% and 175%. */
class FullScreenMemoryTest {
    /** A window that must not be resized twice in one event or inside the call that is running (JP-016). */
    private class FakeAccess(bounds: java.awt.Rectangle, override var maximized: Boolean = false) : WindowAccess {
        private val queue = ArrayDeque<() -> Unit>()
        private var resizesThisEvent = 0
        var nudges = 0
        override var bounds: java.awt.Rectangle = bounds
            set(value) { resize(); field = value }
        private fun resize() {
            resizesThisEvent++
            check(resizesThisEvent <= 1) { "Reentry into ignoringRedrawRequests: a second resize in the same event" }
        }
        override fun post(block: () -> Unit) { queue.addLast(block) }
        override fun nudgeUp() { resize(); nudges++ }
        override fun nudgeDown() { resize() }
        fun pump() { while (queue.isNotEmpty()) { resizesThisEvent = 0; queue.removeFirst()() } }
        fun endEvent() { resizesThisEvent = 0 }
    }

    // issue: SF-027
    @Test fun leavingFullScreenOnAFreshWindowPutsTheFrameBackInTheWindowsOwnUnitsAtEveryScale() {
        for (scale in listOf(1.25f, 1.5f, 1.75f)) {
            val state = WindowState(size = DpSize(1120.dp, 760.dp), position = WindowPosition(48.dp, 48.dp))
            val before = java.awt.Rectangle(48, 48, 1120, 760)
            val access = FakeAccess(before)
            val memory = FullScreenMemory()
            memory.enter(state, access)
            assertEquals(WindowPlacement.Fullscreen, state.placement)
            // The system comes back with the frame divided by the scale (the Windows bug).
            access.bounds = java.awt.Rectangle((48 / scale).toInt(), (48 / scale).toInt(), (1120 / scale).toInt(), (760 / scale).toInt())
            memory.leave(state)
            access.endEvent()
            kotlinx.coroutines.test.runTest { memory.settle(state, access) { } }
            access.pump()
            assertEquals(WindowPlacement.Floating, state.placement)
            assertEquals(before, access.bounds, "scale $scale")
            assertEquals(1, access.nudges, "the content is laid out again at scale $scale")
        }
    }

    // issue: SF-027
    @Test fun aMaximisedWindowComesBackMaximisedNotAsASmallFloatingFrame() {
        val state = WindowState(placement = WindowPlacement.Maximized, size = DpSize(900.dp, 600.dp))
        val memory = FullScreenMemory()
        val access = FakeAccess(java.awt.Rectangle(-6, -6, 1550, 830), maximized = true)
        memory.noteNormal(FakeAccess(java.awt.Rectangle(100, 80, 1120, 760)))
        memory.enter(state, access)
        memory.leave(state)
        // Out of full screen the system left a borderless, not maximised frame (1240x664 at -6,-6 on the laptop).
        access.maximized = false
        access.bounds = java.awt.Rectangle(-6, -6, 1240, 664)
        access.endEvent()
        kotlinx.coroutines.test.runTest { memory.settle(state, access) { } }
        access.pump()
        assertEquals(WindowPlacement.Maximized, state.placement)
        assertTrue(access.maximized)
    }

    // issue: SF-027
    @Test fun theMinimumIs480By360DpWhateverTheScale() {
        assertEquals(600 to 450, WindowRules.minimumPixels(1.25f))
        assertEquals(720 to 540, WindowRules.minimumPixels(1.5f))
        assertEquals(840 to 630, WindowRules.minimumPixels(1.75f))
        assertEquals(java.awt.Dimension(600, 450), WindowRules.minimumSize(1.25f))
        assertEquals(DpSize(600.dp, 450.dp), WindowRules.atLeastMinimum(DpSize(480.dp, 360.dp), 1.25f))
        assertEquals(DpSize(840.dp, 630.dp), WindowRules.atLeastMinimum(DpSize(600.dp, 450.dp), 1.75f))
        assertEquals(DpSize(1120.dp, 760.dp), WindowRules.atLeastMinimum(DpSize(1120.dp, 760.dp), 1.25f))
        assertEquals(DpSize(480.dp, 360.dp), WindowRules.atLeastMinimum(DpSize(100.dp, 100.dp), 1f))
    }
}
