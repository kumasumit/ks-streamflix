package com.ks.streamflix.client

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private fun params(autoEnter: Boolean): PictureInPictureParams = PictureInPictureParams.Builder()
    .setAspectRatio(Rational(16, 9))
    .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(autoEnter) }
    .build()

/**
 * Picture-in-Picture on the phone: leaving the app while [engine] plays shrinks the video into a
 * small window, whose buttons come from the media session. Closing that window pauses. True while
 * the video is in the small window. The activity declares support only in a build with train A.
 */
@Composable
internal fun pictureInPicture(activity: ComponentActivity?, engine: PlaybackEngine): Boolean {
    val host = activity?.takeIf { it.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }
    var small by remember { mutableStateOf(host?.isInPictureInPictureMode == true) }
    if (host == null) return false
    DisposableEffect(host, engine) {
        val mode = Consumer<PictureInPictureModeChangedInfo> {
            small = it.isInPictureInPictureMode
            // Closed rather than opened again: the activity is stopped.
            if (!it.isInPictureInPictureMode && !host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) engine.pause()
        }
        val stopped = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && host.isInPictureInPictureMode) engine.pause() }
        // Before Android 12 the app asks for the small window as it is left.
        val leaving = Runnable {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && engine.state.value.playing) runCatching { host.enterPictureInPictureMode(params(false)) }
        }
        host.addOnPictureInPictureModeChangedListener(mode)
        host.addOnUserLeaveHintListener(leaving)
        host.lifecycle.addObserver(stopped)
        onDispose {
            host.removeOnPictureInPictureModeChangedListener(mode)
            host.removeOnUserLeaveHintListener(leaving)
            host.lifecycle.removeObserver(stopped)
            // No other screen goes into the small window.
            runCatching { host.setPictureInPictureParams(params(false)) }
        }
    }
    LaunchedEffect(host, engine) {
        engine.state.map { it.playing && it.error == null }.distinctUntilChanged()
            .collect { runCatching { host.setPictureInPictureParams(params(it)) } }
    }
    return small
}
