package com.ks.streamflix.client

/**
 * No video or sound goes on while the app is away (owner, 2026-11-30: “Pause at once”). Leaving
 * pauses. A video that was only covered (the notification shade) plays on by itself once it is
 * uncovered; after Home, the app switcher, or anything that took the app off the screen it stays
 * paused (KS-Suite playback-ui U2g). Picture-in-Picture is not away: the app is only left once that
 * window closes or the screen goes off.
 */
internal class AwayPause(private val play: () -> Unit, private val pause: () -> Unit) {
    var away = false
        private set
    private var playOnReturn = false
    /** Home, the app switcher or off the screen since the app was last in use. */
    private var staysPaused = false

    /**
     * The app left the foreground. [wasPlaying] includes a video still loading. After the small
     * window ([fromSmallWindow]) the viewer starts it again themselves.
     */
    fun left(wasPlaying: Boolean, fromSmallWindow: Boolean = false) {
        // Told twice (out of use, then paused): the first telling knows whether it was playing.
        if (away) return pause()
        away = true
        playOnReturn = wasPlaying && !fromSmallWindow
        pause()
    }

    /**
     * Android says Home or the app switcher was asked for, before or after the pause. Some phones
     * (the Pixel) report no more than a loss of focus for the switcher, as for the shade.
     */
    fun switchedAway() {
        staysPaused = true
    }

    /** The app is no longer on the screen. */
    fun stopped() {
        staysPaused = true
    }

    /** Something started playing while away (a video that finished loading): it waits. */
    fun playingChanged(playing: Boolean) {
        if (!away || !playing) return
        playOnReturn = true
        pause()
    }

    fun returned() {
        val playOn = away && playOnReturn && !staysPaused
        away = false
        playOnReturn = false
        staysPaused = false
        if (playOn) play()
    }
}
