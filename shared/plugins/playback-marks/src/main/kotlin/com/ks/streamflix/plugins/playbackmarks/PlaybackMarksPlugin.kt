package com.ks.streamflix.plugins.playbackmarks

import com.ks.streamflix.server.plugin.StoredDatabase
import com.ks.streamflix.server.plugin.StoredData
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.PlaybackMarks
import com.ks.streamflix.api.PlaybackMarksApi
import com.ks.streamflix.api.Trains
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.http.visibleItem
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.SESSION_AUTH
import com.ks.streamflix.server.plugin.ServerPlugin
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.coroutines.runBlocking

/**
 * Plugin `playback-marks` (specs/plan-skip-intro-next.md, phase 2 train A): where each episode's
 * intro, recap and end credits are. Found on this computer from the file's chapters and by comparing
 * a season's audio, only while nobody is watching; the owner's marks in the dashboard come first.
 * Nothing is sent anywhere, and media files are never written. Without [enabled] it does nothing.
 *
 * [busy] says whether someone is watching; [headMs] and [tailMs] are how much of each end is compared.
 */
class PlaybackMarksPlugin(
    private val ffmpeg: Ffmpeg = Ffmpeg.locate(),
    private val enabled: Boolean = Trains.A,
    private val busy: (Core) -> Boolean = { it.streaming.isActive },
    private val waitMillis: Long = 5_000,
    private val headMs: Long = 10 * 60_000L,
    private val tailMs: Long = 8 * 60_000L,
) : ServerPlugin {
    override val id = "playback-marks"

    override fun storedData(dir: java.nio.file.Path, secrets: com.ks.streamflix.secrets.ProtectedSecrets?) =
        StoredData(databases = listOf(StoredDatabase("playback-marks.db", MarksDb.Schema)))

    @Volatile private var analyzer: Analyzer? = null

    /** True when there is no analysis waiting or running (for tests). */
    internal val idle: Boolean get() = analyzer?.idle != false

    override fun install(context: PluginContext) {
        if (!enabled) return
        val core = context.core
        val store = MarksStore(context.dataDir)
        val marks = MarksService(core.libraries, store)
        val analyzer = Analyzer(core.libraries, store, ffmpeg, { busy(core) }, waitMillis, headMs, tailMs).also { this.analyzer = it }
        core.libraries.onScanned { library, _ -> if (library.kind == LibraryKind.SHOWS) analyzer.request(library.id) }
        // Libraries scanned before are caught up without waiting for a scan.
        context.onStarted {
            runBlocking { core.libraries.libraries() }.filter { it.kind == LibraryKind.SHOWS }.forEach { analyzer.request(it.id) }
        }
        context.onStopped {
            analyzer.close()
            store.close()
        }
        context.addAdminPage("marks.page.title", DashboardPages.HOME)
        val pages = DashboardPages(core, context.strings, marks, ffmpeg)
        // Also away from home (phase 2, train D).
        context.openToRemote("GET ${PlaybackMarksApi.BASE}/items/{id}")
        context.routes {
            authenticate(SESSION_AUTH) {
                route(PlaybackMarksApi.BASE) {
                    get("items/{id}") {
                        val id = call.parameters["id"]?.toLongOrNull() ?: throw DomainException("item.error.notFound", DomainException.Kind.NOT_FOUND)
                        val item = call.visibleItem(core, id)
                        call.respond(PlaybackMarks(id, marks.marks(item)))
                    }
                }
            }
            pages.routes(this)
        }
    }
}
