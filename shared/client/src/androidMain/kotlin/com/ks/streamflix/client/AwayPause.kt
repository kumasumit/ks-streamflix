package com.ks.streamflix.client

/**
 * No video or sound goes on while the app is away (owner, 2026-11-30: “Pause at once”). Leaving
 * pauses; coming back plays on from there if the video was playing when it was left. Picture-in-Picture
 * is not away: the app is only left once that window closes or the screen goes off.
 */
internal class AwayPause(private val play: () -> Unit, private val pause: () -> Unit) {
    var away = false
        private set
    private var playOnReturn = false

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

    /** Something started playing while away (a video that finished loading): it waits for the return. */
    fun playingChanged(playing: Boolean) {
        if (!away || !playing) return
        playOnReturn = true
        pause()
    }

    fun returned() {
        if (!away) return
        away = false
        if (playOnReturn) play()
        playOnReturn = false
    }
}
