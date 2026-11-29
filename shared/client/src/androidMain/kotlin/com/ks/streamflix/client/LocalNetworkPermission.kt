package com.ks.streamflix.client

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android 17 (API 37) blocks every connection to the home network, discovery broadcasts included,
 * until the user allows `ACCESS_LOCAL_NETWORK` (the "Nearby devices" permission). The app asks
 * before it first looks for or connects to a server. Earlier Android versions need nothing.
 */
object LocalNetworkPermission {
    const val NAME = "android.permission.ACCESS_LOCAL_NETWORK"
    private const val FIRST_VERSION = 37

    /** Shows the system's question; the activity sets it and reports the answer to [answered]. */
    @Volatile var ask: (() -> Unit)? = null
    private var waiting: CompletableDeferred<Boolean>? = null

    fun granted(context: Context): Boolean =
        Build.VERSION.SDK_INT < FIRST_VERSION || context.checkSelfPermission(NAME) == PackageManager.PERMISSION_GRANTED

    /** True when the home network may be used, asking the user if needed. */
    suspend fun ensure(context: Context): Boolean = withContext(Dispatchers.Main) {
        if (granted(context)) return@withContext true
        val show = ask ?: return@withContext false
        // One question at a time; callers arriving while it is open wait for the same answer.
        val answer = waiting ?: CompletableDeferred<Boolean>().also { waiting = it; show() }
        answer.await()
    }

    fun answered(allowed: Boolean) {
        waiting?.complete(allowed)
        waiting = null
    }
}
