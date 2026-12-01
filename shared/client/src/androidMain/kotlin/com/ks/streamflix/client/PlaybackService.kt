package com.ks.streamflix.client

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Holds the app in the foreground while songs play on the phone, so they go on with the screen off
 * or another app on show (specs/plan-songs-photos.md). It plays nothing itself: the player and its
 * media notification are the screen's; this shows that notification as its own.
 */
class PlaybackService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = pending
        // Started again by the system with nothing playing: there is nothing to hold.
        if (notification == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        runCatching { ServiceCompat.startForeground(this, MEDIA_NOTIFICATION, notification, type) }.onFailure { stopSelf() }
        return START_NOT_STICKY
    }

    /** The app was swiped away: the player went with it. */
    override fun onTaskRemoved(rootIntent: Intent?) = stopSelf()

    companion object {
        private var pending: Notification? = null

        /** Called while the app is on show, which is when Android lets it start. */
        internal fun start(context: Context, notification: Notification) {
            pending = notification
            // Refused (the app is already away): the song plays on as long as Android lets it.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java)) }
        }

        internal fun stop(context: Context) {
            pending = null
            context.stopService(Intent(context, PlaybackService::class.java))
        }
    }
}
