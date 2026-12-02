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
import android.graphics.Bitmap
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
    fun previous() {}
    fun stop()
}

/** The words of the media notification, in the app's language. */
internal data class MediaWords(val channel: String, val play: String, val pause: String, val next: String, val previous: String)

/** What is playing, for the system: [song] has Previous too, and may name its [artist]. */
internal data class MediaNow(
    val title: String,
    val hasNext: Boolean,
    val song: Boolean = false,
    val artist: String? = null,
)

private const val CHANNEL = "playback"
/** The one media notification; [PlaybackService] holds it too. */
internal const val MEDIA_NOTIFICATION = 1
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
    private var now: MediaNow,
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
    /** The song's cover: on the lock screen, in the notification and on the TV's now-playing card. */
    private var cover: Bitmap? = null
    private val open: PendingIntent? = this.context.packageManager.getLaunchIntentForPackage(this.context.packageName)
        ?.let { PendingIntent.getActivity(this.context, 0, it, PendingIntent.FLAG_IMMUTABLE) }

    /** The notification's buttons before Android 13; later the system uses the session. */
    private val buttons = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getStringExtra("do")) {
                "play" -> commands.play()
                "pause" -> commands.pause()
                "next" -> commands.next()
                "previous" -> commands.previous()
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
                override fun onSkipToNext() { if (this@MediaControls.now.hasNext) commands.next() }
                override fun onSkipToPrevious() { if (this@MediaControls.now.song) commands.previous() }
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

    /** Another song took this one's place. */
    fun show(next: MediaNow) {
        if (closed || next == now) return
        now = next
        val last = told ?: return
        // Told afresh, so the title and the buttons follow.
        told = null
        update(last)
    }

    /** The picture of what plays now (null: none); it replaces the last one. */
    fun setCover(picture: Bitmap?) {
        if (closed || picture === cover) return
        cover = picture
        val state = told ?: return
        publishMetadata(state)
        if (notify) post(state.playing)
    }

    private fun publishMetadata(state: PlaybackState) {
        val builder = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, now.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, now.artist)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, state.durationMs)
        cover?.let { builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it).putBitmap(MediaMetadata.METADATA_KEY_ART, it) }
        session.setMetadata(builder.build())
    }

    /** The notification as it is now: what a foreground service shows. */
    fun notification(): Notification? = if (notify && !closed) build(told?.playing == true) else null

    fun update(state: PlaybackState) {
        if (closed) return
        val old = told
        val time = SystemClock.elapsedRealtime()
        val changed = old == null || old.playing != state.playing || old.buffering != state.buffering || old.error != state.error ||
            old.speed != state.speed || old.durationMs != state.durationMs
        val expected = old?.let { it.positionMs + if (it.playing && !it.buffering) ((time - toldAt) * it.speed).toLong() else 0L }
        if (!changed && expected != null && abs(state.positionMs - expected) < DRIFT_MS) return
        told = state
        toldAt = time
        if (old == null || old.durationMs != state.durationMs) {
            publishMetadata(state)
        }
        var actions = SessionState.ACTION_PLAY or SessionState.ACTION_PAUSE or SessionState.ACTION_PLAY_PAUSE or
            SessionState.ACTION_SEEK_TO or SessionState.ACTION_FAST_FORWARD or SessionState.ACTION_REWIND or SessionState.ACTION_STOP
        if (now.hasNext) actions = actions or SessionState.ACTION_SKIP_TO_NEXT
        if (now.song) actions = actions or SessionState.ACTION_SKIP_TO_PREVIOUS
        val kind = when {
            state.error != null -> SessionState.STATE_ERROR
            state.buffering -> SessionState.STATE_BUFFERING
            state.playing -> SessionState.STATE_PLAYING
            else -> SessionState.STATE_PAUSED
        }
        session.setPlaybackState(
            SessionState.Builder().setActions(actions)
                .setState(kind, state.positionMs, if (kind == SessionState.STATE_PLAYING) state.speed else 0f, time).build(),
        )
        if (notify && (old == null || old.playing != state.playing)) post(state.playing)
    }

    // A media session's notification needs no notification permission; where it is refused anyway,
    // there is simply none.
    @SuppressLint("MissingPermission")
    private fun post(playing: Boolean) {
        runCatching { notifications.notify(MEDIA_NOTIFICATION, build(playing)) }
    }

    private fun build(playing: Boolean): Notification {
        val actions = buildList {
            if (now.song) add(button(android.R.drawable.ic_media_previous, words.previous, "previous", 4))
            add(
                if (playing) button(android.R.drawable.ic_media_pause, words.pause, "pause", 1)
                else button(android.R.drawable.ic_media_play, words.play, "play", 2),
            )
            if (now.hasNext) add(button(android.R.drawable.ic_media_next, words.next, "next", 3))
        }
        val style = Notification.MediaStyle().setMediaSession(session.sessionToken)
            .setShowActionsInCompactView(*IntArray(actions.size) { it })
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_playing)
            .setContentTitle(now.title)
            .setContentText(now.artist)
            .setContentIntent(open)
            .apply { cover?.let(::setLargeIcon) }
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .setStyle(style)
        actions.forEach(builder::addAction)
        return builder.build()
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
            notifications.cancel(MEDIA_NOTIFICATION)
            runCatching { context.unregisterReceiver(buttons) }
        }
        session.isActive = false
        session.release()
    }
}
