package com.ks.streamflix.client.desktop

import androidx.lifecycle.viewModelScope
import com.ks.streamflix.client.ui.AppViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import java.util.concurrent.CopyOnWriteArrayList

/**
 * (The same helper as shared/client's desktopTest `TestApps`: another Gradle module cannot share test code.)
 *
 * The apps a test made, and the only way a test gives the main dispatcher back.
 *
 * An app runs on `Dispatchers.Main` (its view model scope) and goes on looking for a server it cannot
 * reach (specs/reconnect.md). If a test reset Main while an app was still running, a coroutine could read
 * Main while it was being reset: "Dispatchers.Main is used concurrently with setting it", which failed
 * the Windows CI run of 2026-12-14. So every test that sets Main keeps each app it makes with [keep]
 * (every `AppViewModel(...)` is written `apps.keep(AppViewModel(...))`) and ends with
 * `@AfterTest fun tearDown() = apps.release(main)`: each app's work is cancelled and joined first, then
 * Main is reset, then the test's dispatcher is closed, so nothing one test class leaves behind can run
 * into the next.
 */
// issue: SF-092
@OptIn(ExperimentalCoroutinesApi::class)
internal class TestApps {
    private val made = CopyOnWriteArrayList<AppViewModel>()
    fun keep(app: AppViewModel) = app.also { made += it }

    /** Cancels every kept app's work and waits until it has ended. */
    fun stop() = runBlocking { made.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }; made.clear() }

    /** Stops the apps, then gives Main back and closes the test's dispatcher, even if stopping failed. */
    fun release(main: ExecutorCoroutineDispatcher) {
        try { stop() } finally { Dispatchers.resetMain(); main.close() }
    }
}
