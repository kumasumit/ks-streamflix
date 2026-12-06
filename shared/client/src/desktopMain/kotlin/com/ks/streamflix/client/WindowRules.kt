package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import java.awt.Dimension
import java.awt.Window
import kotlin.math.round

/**
 * What every desktop window of the app does (specs/responsive-ui.md, SF-025): a minimum size, and
 * F11 for full screen on every screen. Sizes are in dp: the window system's own units follow the
 * display scale (125%, 150%, 200%), so the same number holds on every display.
 */
object WindowRules {
    const val MIN_WIDTH_DP = 480
    const val MIN_HEIGHT_DP = 360

    /** Set when the window opens and when it moves to a screen with another scale, never from inside a redraw. */
    fun applyMinimumSize(window: Window) {
        window.minimumSize = minimumSize(screenScale(window))
    }

    /**
     * The minimum in the window's own units at a Windows [scale] (SF-027): on Windows one unit is one physical pixel,
     * so 480x360 dp is 600x450 at 125%. At scale 1 (Mac, where units are points) it is 480x360.
     */
    fun minimumSize(scale: Float = 1f) = minimumPixels(scale).let { Dimension(it.first, it.second) }

    fun minimumPixels(scale: Float) = round(MIN_WIDTH_DP * scale).toInt() to round(MIN_HEIGHT_DP * scale).toInt()

    /** The window size raised to the minimum at [scale] (Compose's window size holds the window's own units). */
    fun atLeastMinimum(size: DpSize, scale: Float): DpSize {
        val (w, h) = minimumPixels(scale)
        return DpSize(size.width.coerceAtLeast(w.dp), size.height.coerceAtLeast(h.dp))
    }

    /** The scale of the screen the window is on (1 when unknown). */
    fun screenScale(window: Window): Float =
        runCatching { window.graphicsConfiguration.defaultTransform.scaleX.toFloat() }.getOrDefault(1f).takeIf { it >= 1f } ?: 1f

    fun isFullScreenKey(e: KeyEvent) = isFullScreenKey(e.key, e.type)

    fun isFullScreenKey(key: Key, type: KeyEventType) = type == KeyEventType.KeyDown && key == Key.F11

    fun toggled(placement: WindowPlacement) =
        if (placement == WindowPlacement.Fullscreen) WindowPlacement.Floating else WindowPlacement.Fullscreen
}

/**
 * Remembers where the window was before full screen and puts it back exactly (SF-027, as JaiPlayer's JP-014):
 * on Windows at 125% the frame came back as 1/1.25 of its size and place, and a maximised window came back
 * normal at 1240x664 at (-6,-6), because the restore was left to the window system.
 */
class FullScreenMemory {
    private var placement: WindowPlacement? = null
    private var size = DpSize.Unspecified
    private var position: WindowPosition = WindowPosition.PlatformDefault
    // The window's own frame (the units the window system uses, whatever the Windows scale) before full screen.
    private var frame: java.awt.Rectangle? = null
    // The last normal (not maximised, not full screen) frame, so a maximised window can come back to it.
    private var normal: java.awt.Rectangle? = null

    /** Called while the window is in its normal state. */
    fun noteNormal(access: WindowAccess) { normal = access.bounds }

    /** True from entering full screen until [settle] has put the window back. */
    val isEntered get() = placement != null

    fun enter(state: WindowState, access: WindowAccess? = null) {
        if (state.placement != WindowPlacement.Fullscreen) {
            placement = state.placement
            size = state.size
            position = state.position
            frame = access?.bounds
        }
        state.placement = WindowPlacement.Fullscreen
    }

    fun leave(state: WindowState) {
        // Always step out through the normal placement; a maximised window is maximised again in [settle].
        if (size.isSpecified && placement != WindowPlacement.Maximized) state.size = size
        if (position.isSpecified && placement != WindowPlacement.Maximized) state.position = position
        state.placement = WindowPlacement.Floating
    }

    /**
     * After the system has left full screen: puts the frame back in the window's own units, maximises again if it was
     * maximised, and nudges the size by one pixel and back so the content is laid out at the real scale. Each resize
     * is its own later event: one made while Compose draws throws "Reentry into ignoringRedrawRequests" (JP-016).
     */
    suspend fun settle(state: WindowState, access: WindowAccess, pause: suspend () -> Unit = { kotlinx.coroutines.delay(150) }) {
        val wasMaximized = placement == WindowPlacement.Maximized
        val target = if (wasMaximized) normal else frame
        placement = null
        pause()
        if (target != null && access.bounds != target) access.bounds = target
        if (wasMaximized) {
            state.placement = WindowPlacement.Maximized
            pause()
            if (!access.maximized) access.maximized = true
        } else if (target != null) {
            access.post { access.nudgeUp(); access.post { access.nudgeDown() } }
        }
    }
}

/** The part of a window the full-screen restore reads and sets, in the window system's own units. */
interface WindowAccess {
    var bounds: java.awt.Rectangle
    var maximized: Boolean
    /** Runs [block] later, as a separate event, never inside the call that is running now. */
    fun post(block: () -> Unit)
    fun nudgeUp()
    fun nudgeDown()
}

class FrameAccess(private val frame: java.awt.Frame) : WindowAccess {
    override var bounds: java.awt.Rectangle
        get() = frame.bounds
        set(value) { frame.bounds = value }
    override var maximized: Boolean
        get() = frame.extendedState and java.awt.Frame.MAXIMIZED_BOTH == java.awt.Frame.MAXIMIZED_BOTH
        set(value) {
            frame.extendedState = if (value) frame.extendedState or java.awt.Frame.MAXIMIZED_BOTH
            else frame.extendedState and java.awt.Frame.MAXIMIZED_BOTH.inv()
        }
    override fun post(block: () -> Unit) = javax.swing.SwingUtilities.invokeLater(block)
    private var nudged: java.awt.Rectangle? = null
    override fun nudgeUp() { val b = frame.bounds; nudged = b; frame.setSize(b.width + 1, b.height) }
    override fun nudgeDown() { nudged?.let { frame.setSize(it.width, it.height) }; nudged = null }
}

/**
 * The frame rules every desktop window shares (SF-025, SF-027), called inside the window: the minimum size at the
 * screen's scale, the last normal frame remembered, and full screen entered and left through [FullScreenMemory].
 * F11 and the player's button set [fullScreen]; the system's own button is followed back through [onFullScreen].
 */
@Composable
fun WindowFrameEffects(window: Window, state: WindowState, fullScreen: Boolean, onFullScreen: (Boolean) -> Unit) {
    val memory = remember { FullScreenMemory() }
    val access = remember(window) { (window as? java.awt.Frame)?.let(::FrameAccess) }
    LaunchedEffect(Unit) {
        WindowRules.applyMinimumSize(window)
        snapshotFlow { Triple(state.placement, state.size, state.position) }.collect { (placement, size, position) ->
            if (placement != WindowPlacement.Floating || !size.isSpecified || !position.isSpecified) return@collect
            // The window system's own minimum is not scaled the same way at every Windows scale: keep 480x360 dp here.
            WindowRules.applyMinimumSize(window)
            val least = WindowRules.atLeastMinimum(size, WindowRules.screenScale(window))
            if (least != size) { state.size = least; return@collect }
            access?.let(memory::noteNormal)
        }
    }
    LaunchedEffect(fullScreen) {
        if (fullScreen) memory.enter(state, access)
        else if (state.placement == WindowPlacement.Fullscreen || memory.isEntered) {
            memory.leave(state)
            if (access != null) memory.settle(state, access)
        }
    }
    LaunchedEffect(Unit) { snapshotFlow { state.placement }.collect { onFullScreen(it == WindowPlacement.Fullscreen) } }
}
