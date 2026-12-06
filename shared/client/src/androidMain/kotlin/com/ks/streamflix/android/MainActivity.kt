package com.ks.streamflix.android

import com.ks.streamflix.client.devAutoPair
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import com.ks.streamflix.client.InUse
import com.ks.streamflix.client.plugin.SearchPlugin
import com.ks.streamflix.client.plugin.WatchNextPlugin
import com.ks.streamflix.client.TvWatchNextRow
import com.ks.streamflix.client.EXTRA_ITEM_ID
import com.ks.streamflix.client.EXTRA_SERVER
import com.ks.streamflix.client.EXTRA_SERVER_ITEM_ID
import com.ks.streamflix.api.Trains
import com.ks.streamflix.api.PairingLink
import androidx.compose.runtime.LaunchedEffect
import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.collectAsState
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.ks.streamflix.client.AndroidHost
import com.ks.streamflix.client.AndroidSettings
import com.ks.streamflix.client.GitHubUpdater
import com.ks.streamflix.client.LocalNetworkPermission
import com.ks.streamflix.client.androidUpdater
import com.ks.streamflix.client.plugin.AppUpdatePlugin
import com.ks.streamflix.client.plugin.MediaInfoPlugin
import com.ks.streamflix.client.plugin.MetadataPlugin
import com.ks.streamflix.client.plugin.PhotosPlugin
import com.ks.streamflix.client.plugin.PlaybackMarksPlugin
import com.ks.streamflix.client.plugin.SongsPlugin
import com.ks.streamflix.client.plugin.SubtitlesPlugin
import com.ks.streamflix.client.plugin.TranscodePlugin
import com.ks.streamflix.client.plugin.WatchStatePlugin
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.StreamflixApp

/** The one activity of both apps; the TV app's build (its manifest) chooses the TV layout ([isTvBuild]). */
/** SF-034: the DEV-only intent extra holding the seeded test server's `dev-test-server.json`. */
private const val EXTRA_DEV_PAIR = "dev_pair"
private const val EXTRA_DEV_PROFILE = "dev_profile"

class MainActivity : ComponentActivity(), InUse {
    private val used = MutableStateFlow(true)
    override val inUse: StateFlow<Boolean> = used

    private var topResumed = true
    private var focused = true

    // The app switcher does not always pause the app: on some phones another activity becomes the
    // top one (Android 10 and later), on others only the window's focus is taken.
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumed = isTopResumedActivity
        used.value = topResumed && focused
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        focused = hasFocus
        used.value = topResumed && focused
    }

    private var updater: GitHubUpdater? = null
    private var model: AppViewModel? = null

    override fun onResume() {
        super.onResume()
        updater?.onForeground()
        model?.onForeground()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openAskedItem(intent)
        openPairingLink(intent)
        devPair(intent)
    }

    /**
     * A pairing link the camera app (or another app) opened (phase 2, train B; phones only). The app
     * asks before it contacts anything. Taken out of the intent, which the activity keeps.
     */
    private fun openPairingLink(intent: Intent) {
        if (!Trains.B || intent.action != Intent.ACTION_VIEW) return
        val link = intent.dataString?.takeIf { it.startsWith(PairingLink.scheme(packageName.endsWith(".dev")) + ":") } ?: return
        intent.data = null
        model?.openPairingLink(link)
    }

    /**
     * SF-034, DEV build only (the application ID ends in `.dev`): `adb shell am start -n <package>/.android.MainActivity --es dev_pair '<dev-test-server.json>'`
     * pairs with the seeded test server with no typing. A production build never reads the extra.
     */
    private fun devPair(intent: Intent) {
        if (!packageName.endsWith(".dev")) return
        val text = intent.getStringExtra(EXTRA_DEV_PAIR) ?: return
        val profile = intent.getStringExtra(EXTRA_DEV_PROFILE)
        intent.removeExtra(EXTRA_DEV_PAIR)
        intent.removeExtra(EXTRA_DEV_PROFILE)
        model?.devAutoPair(text, profile)
    }

    /** An entry of the TV's Watch Next row (phase 2, train A): it opens the item's page. */
    private fun openAskedItem(intent: Intent) {
        // With several servers (train B) the entry also names its saved server.
        val server = if (Trains.B) intent.getStringExtra(EXTRA_SERVER) else null
        val id = intent.getLongExtra(if (server != null) EXTRA_SERVER_ITEM_ID else EXTRA_ITEM_ID, -1)
        if (Trains.A && id >= 0) model?.openFromOutside(id, server)
    }

    override fun onDestroy() {
        LocalNetworkPermission.ask = null
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Android 17's local network question (before the view model first uses the network).
        val localNetwork = registerForActivityResult(ActivityResultContracts.RequestPermission()) { LocalNetworkPermission.answered(it) }
        LocalNetworkPermission.ask = { localNetwork.launch(LocalNetworkPermission.NAME) }
        val app = applicationContext
        val vm = ViewModelProvider(this, viewModelFactory {
            initializer {
                val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "0.0.0"
                val tv = isTvBuild(app)
                val updates = androidUpdater(app, AndroidSettings(app), version, updatePlatformOf(tv)).also { updater = it }
                AppViewModel(
                    AndroidHost(app, tv, version),
                    // The plugins this app includes (specs/media-server-plan.md).
                    listOfNotNull(
                        WatchStatePlugin(), MetadataPlugin(), MediaInfoPlugin(),
                        // Subtitles first: the transcode plugin needs the subtitle choice (burn-in).
                        SubtitlesPlugin(), TranscodePlugin(),
                        PhotosPlugin(), SongsPlugin(), SearchPlugin(),
                        PlaybackMarksPlugin(),
                        AppUpdatePlugin(updates),
                        if (tv) WatchNextPlugin(TvWatchNextRow(app)) else null,
                    ),
                    watchServer = true,
                )
            }
        })[AppViewModel::class.java]
        model = vm
        // Not again when the activity is rebuilt, or reopened from the list of recent apps.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            openAskedItem(intent)
            openPairingLink(intent)
            devPair(intent)
        }
        // Back goes back one screen; at the first screen it leaves the app. The player handles Back itself.
        onBackPressedDispatcher.addCallback(this) {
            if (!vm.back()) finish()
        }
        setContent {
            // The player uses the whole screen; every other screen keeps clear of the system bars.
            val playing = vm.state.collectAsState().value.screen is Screen.Playing
            // Playback ended in the small window: the rest of the app does not belong in it.
            LaunchedEffect(playing) { if (!playing && isInPictureInPictureMode) moveTaskToBack(false) }
            Box(Modifier.fillMaxSize().then(if (playing) Modifier else Modifier.safeDrawingPadding())) { StreamflixApp(vm) }
        }
    }
}
