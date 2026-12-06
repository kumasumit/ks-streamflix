package com.ks.streamflix.client

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.window.WindowPlacement
import java.awt.Dimension
import java.awt.Window

/**
 * What every desktop window of the app does (specs/responsive-ui.md, SF-025): a minimum size, and
 * F11 for full screen on every screen. Sizes are in dp: the window system's own units follow the
 * display scale (125%, 150%, 200%), so the same number holds on every display.
 */
object WindowRules {
    const val MIN_WIDTH_DP = 480
    const val MIN_HEIGHT_DP = 360

    /** Set once when the window opens, never from inside a redraw. */
    fun applyMinimumSize(window: Window) {
        window.minimumSize = minimumSize()
    }

    fun minimumSize() = Dimension(MIN_WIDTH_DP, MIN_HEIGHT_DP)

    fun isFullScreenKey(e: KeyEvent) = isFullScreenKey(e.key, e.type)

    fun isFullScreenKey(key: Key, type: KeyEventType) = type == KeyEventType.KeyDown && key == Key.F11

    fun toggled(placement: WindowPlacement) =
        if (placement == WindowPlacement.Fullscreen) WindowPlacement.Floating else WindowPlacement.Fullscreen
}
