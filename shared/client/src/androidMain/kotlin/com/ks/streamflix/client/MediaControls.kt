package com.ks.streamflix.client

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlin.math.abs
import android.media.session.PlaybackState as SessionState

/** What the system may ask of the player. */
internal interface MediaCommands {
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun seekBy(byMs: Long)
    fun next()
    fun stop()
}

/** The words of the media notification, in the app's language. */
internal data class MediaWords(val channel: String, val play: String, val pause: String, val next: String)

private const val CHANNEL = "playback"
private const val NOTIFICATION = 1
private const val SEEK_STEP_MS = 10_000L
/** The system counts the position on by itself; it is told again when it is this far off. */
private const val DRIFT_MS = 1_500L

/**
 * One player's Android media session (Google TV's now-playing card, headset and remote keys,
 * Picture-in-Picture's buttons) and, with [notify] (the phone), its media notification. Next
 * episode is offered when [hasNext]. Made and used on the main thread; [close] ends both.
 */
internal class MediaControls(
    context: Context,
    private val title: String,
    private val hasNext: Boolean,
    private val notify: Boolean,
    private val words: MediaWords,
    private val commands: MediaCommands,
) {
    private val context = context.applicationContext
    private val session = MediaSession(this.context, "StreamFlix")
    private val notifications = this.context.getSystemService(NotificationManager::class.java)
    private val actionName = this.context.packageName + ".PLAYER"
    private var closed = false
    private var told: PlaybackState? = null
    private var toldAt = 0L
    private val open: PendingIntent? = this.context.packageManager.getLaunchIntentForPackage(this.context.packageName)
        ?.let { PendingIntent.getActivity(this.context, 0, it, PendingIntent.FLAG_IMMUTABLE) }

    /** The notification's buttons before Android 13; later the system uses the session. */
    private val buttons = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getStringExtra("do")) {
                "play" -> commands.play()
                "pause" -> commands.pause()
                "next" -> commands.next()
            }
        }
    }

    init {
        session.setCallback(
            object : MediaSession.Callback() {
                override fun onPlay() = commands.play()
                override fun onPause() = commands.pause()
                override fun onSeekTo(pos: Long) = commands.seekTo(pos)
                override fun onFastForward() = commands.seekBy(SEEK_STEP_MS)
                override fun onRewind() = commands.seekBy(-SEEK_STEP_MS)
                override fun onSkipToNext() { if (hasNext) commands.next() }
                override fun onStop() = commands.stop()
            },
            Handler(Looper.getMainLooper()),
        )
        open?.let(session::setSessionActivity)
        session.isActive = true
        if (notify) {
            // The same id again only renames the channel (a changed language).
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, words.channel, NotificationManager.IMPORTANCE_LOW))
            ContextCompat.registerReceiver(this.context, buttons, IntentFilter(actionName), ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }

    fun update(state: PlaybackState) {
        if (closed) return
        val old = told
        val now = SystemClock.elapsedRealtime()
        val changed = old == null || old.playing != state.playing || old.buffering != state.buffering || old.error != state.error ||
            old.speed != state.speed || old.durationMs != state.durationMs
        val expected = old?.let { it.positionMs + if (it.playing && !it.buffering) ((now - toldAt) * it.speed).toLong() else 0L }
        if (!changed && expected != null && abs(state.positionMs - expected) < DRIFT_MS) return
        told = state
        toldAt = now
        if (old == null || old.durationMs != state.durationMs) {
            session.setMetadata(
                MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, state.durationMs).build(),
            )
        }
        var actions = SessionState.ACTION_PLAY or SessionState.ACTION_PAUSE or SessionState.ACTION_PLAY_PAUSE or
            SessionState.ACTION_SEEK_TO or SessionState.ACTION_FAST_FORWARD or SessionState.ACTION_REWIND or SessionState.ACTION_STOP
        if (hasNext) actions = actions or SessionState.ACTION_SKIP_TO_NEXT
        val kind = when {
            state.error != null -> SessionState.STATE_ERROR
            state.buffering -> SessionState.STATE_BUFFERING
            state.playing -> SessionState.STATE_PLAYING
            else -> SessionState.STATE_PAUSED
        }
        session.setPlaybackState(
            SessionState.Builder().setActions(actions)
                .setState(kind, state.positionMs, if (kind == SessionState.STATE_PLAYING) state.speed else 0f, now).build(),
        )
        if (notify && (old == null || old.playing != state.playing)) post(state.playing)
    }

    // A media session's notification needs no notification permission; where it is refused anyway,
    // there is simply none.
    @SuppressLint("MissingPermission")
    private fun post(playing: Boolean) {
        val style = Notification.MediaStyle().setMediaSession(session.sessionToken)
        if (hasNext) style.setShowActionsInCompactView(0, 1) else style.setShowActionsInCompactView(0)
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_playing)
            .setContentTitle(title)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .setStyle(style)
            .addAction(
                if (playing) button(android.R.drawable.ic_media_pause, words.pause, "pause", 1)
                else button(android.R.drawable.ic_media_play, words.play, "play", 2),
            )
        if (hasNext) builder.addAction(button(android.R.drawable.ic_media_next, words.next, "next", 3))
        runCatching { notifications.notify(NOTIFICATION, builder.build()) }
    }

    private fun button(icon: Int, label: String, command: String, code: Int): Notification.Action {
        val intent = Intent(actionName).setPackage(context.packageName).putExtra("do", command)
        val pending = PendingIntent.getBroadcast(context, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(Icon.createWithResource(context, icon), label, pending).build()
    }

    fun close() {
        if (closed) return
        closed = true
        if (notify) {
            notifications.cancel(NOTIFICATION)
            runCatching { context.unregisterReceiver(buttons) }
        }
        session.isActive = false
        session.release()
    }
}
