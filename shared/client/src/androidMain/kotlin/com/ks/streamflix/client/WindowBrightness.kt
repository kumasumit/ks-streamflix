package com.ks.streamflix.client

import com.ks.utility.playbackui.BrightnessControl

/** A window with no brightness of its own follows the system (`BRIGHTNESS_OVERRIDE_NONE`). */
private const val FOLLOWS_SYSTEM = -1f

/**
 * The phone player's brightness for the left-side swipe (owner, 2026-11-30): the app window's own,
 * never the system setting, and [restore] gives the window back what it had before the player.
 * One instance lasts as long as the player: a new one per recomposition cuts a drag off.
 */
internal class WindowBrightness(
    private val window: () -> Float,
    private val system: () -> Float,
    private val apply: (Float) -> Unit,
) : BrightnessControl {
    private val before = window()

    override fun current(): Float = window().takeIf { it >= 0f } ?: system()

    // Never fully dark: the viewer must still see how to swipe back up.
    override fun set(level: Float) = apply(level.coerceIn(0.02f, 1f))

    fun restore() = apply(if (before < 0f) FOLLOWS_SYSTEM else before)
}
