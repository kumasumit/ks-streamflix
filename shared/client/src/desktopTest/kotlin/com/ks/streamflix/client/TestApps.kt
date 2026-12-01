package com.ks.streamflix.client

import androidx.lifecycle.viewModelScope
import com.ks.streamflix.client.ui.AppViewModel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The apps a test made. An app goes on looking for a server it cannot reach (specs/reconnect.md),
 * so each is stopped before the test gives the main dispatcher back.
 */
internal class TestApps {
    private val made = CopyOnWriteArrayList<AppViewModel>()
    fun keep(app: AppViewModel) = app.also { made += it }
    fun stop() = runBlocking { made.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
}
