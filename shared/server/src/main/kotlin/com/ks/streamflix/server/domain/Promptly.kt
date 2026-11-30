package com.ks.streamflix.server.domain

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Threads of their own: one waiting for an answer on the computer's screen cannot be stopped.
private val files = Executors.newCachedThreadPool { task -> Thread(task, "media-file").apply { isDaemon = true } }

private const val OPEN_WAIT_MS = 5_000L

/**
 * [open]s a media file, or says that the computer is holding it back: macOS keeps the call waiting
 * while it asks whether the app may read the folder (after an update, for example), and the app
 * playing would only report that the server cannot be reached.
 */
internal suspend fun <T> promptly(waitMs: Long = OPEN_WAIT_MS, open: () -> T): T = withContext(Dispatchers.IO) {
    val result = files.submit(open)
    try {
        result.get(waitMs, TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
        throw DomainException("item.error.folderWaiting", DomainException.Kind.CONFLICT)
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }
}
