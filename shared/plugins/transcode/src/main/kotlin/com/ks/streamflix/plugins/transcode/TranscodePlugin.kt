package com.ks.streamflix.plugins.transcode

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.PlayMethod
import com.ks.streamflix.api.PlaybackDecision
import com.ks.streamflix.api.PlaybackRequest
import com.ks.streamflix.api.TranscodeApi
import com.ks.streamflix.api.TranscodeStatus
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.ffmpeg.MatroskaLayout
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.StreamKeys
import com.ks.streamflix.server.http.sessionToken
import io.ktor.server.application.ApplicationCall
import com.ks.streamflix.server.http.SessionPrincipal
import com.ks.streamflix.server.http.browserVisitor
import com.ks.streamflix.server.http.isBrowser
import com.ks.streamflix.server.http.isLocal
import com.ks.streamflix.server.http.isRemote
import com.ks.streamflix.server.http.visibleItem
import io.ktor.server.auth.principal
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.SESSION_AUTH
import com.ks.streamflix.server.plugin.ServerPlugin
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Plugin `transcode`: decides direct play, remux or transcode for each client, and serves the last
 * two as HLS (fMP4 segments of about 4 s). The whole playlist is written at once, as for a normal
 * video, so every player can see the length and seek anywhere: FFmpeg makes the segments in order,
 * and a request far ahead of it restarts FFmpeg at that segment.
 *
 * At most [maxRunning] sessions run at once; a session nobody has asked for anything for
 * [idleMillis] is stopped and its files deleted.
 *
 * A session's ID (random, 128 bits) opens nothing: every playlist and segment request also needs
 * who the conversion was made for. A paired device sends its credential, or the playlist and segment
 * addresses carry a key for that device and conversion, which expires as a stream link does
 * ([com.ks.streamflix.server.domain.StreamKeys]; each request renews it). A browser on the server
 * computer or on the browser listener sends its sign-in's cookie.
 */
class TranscodePlugin(
    private val ffmpeg: Ffmpeg = Ffmpeg.locate(),
    private val maxRunning: Int = 2,
    private val idleMillis: Long = 10 * 60 * 1000L,
) : ServerPlugin {
    override val id = "transcode"

    private class Session(
        val id: String,
        val dir: Path,
        val plan: Plan,
        val input: Path,
        val starts: List<Double>,
        val playlist: String,
        /** The paired device it was made for (null: a session on the server computer). */
        val deviceId: Long?,
        /** Who asked for it, and for which item. */
        val userId: Long,
        val itemId: Long,
        /** Asked for on the remote listener (phase 2, train D). */
        val remote: Boolean,
        /** The browser sign-in that asked for it on the browser listener, or null. */
        val browser: String?,
    ) {
        @Volatile var lastUsed = System.currentTimeMillis()
        @Volatile var process: Process? = null
        /** The segment the running FFmpeg started at. */
        @Volatile var runStart = 0
        /** Segments known to be complete (FFmpeg lists a segment only once it is written). */
        val done: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val random = SecureRandom()

    override fun install(context: PluginContext) {
        val root = context.dataDir.resolve("sessions")
        // Sessions do not survive a restart: anything left from the last run is removed.
        root.toFile().deleteRecursively()
        Files.createDirectories(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            while (isActive) {
                delay(15_000)
                val now = System.currentTimeMillis()
                sessions.values.filter { now - it.lastUsed > idleMillis }.forEach { stop(it.id) }
            }
        }
        context.onStopped {
            scope.cancel()
            java.util.ArrayList(sessions.keys).forEach(::stop)
        }
        // A revoked device's conversions stop with it (specs/plan-phase1-security.md).
        context.core.auth.onDevicesRevoked { ids -> sessions.values.filter { it.deviceId in ids }.forEach { stop(it.id) } }
        val libraries = context.core.libraries

        // Also away from home (phase 2, train D). A player asks for the files with its credential or their key.
        context.openToRemote("POST ${TranscodeApi.BASE}/items/{id}/playback", "DELETE ${TranscodeApi.BASE}/sessions/{name}")
        context.openToRemote("GET ${TranscodeApi.BASE}/sessions/{name}/{file}") { values, key ->
            sessions[values[0]]?.let { keyDevice(context.core, it, key) }
        }
        // When remote connections end, what was converted for them stops: it would hold a place for nothing.
        context.core.remote?.onEnded { ids ->
            scope.launch { sessions.values.filter { it.remote && (ids == null || it.deviceId in ids) }.forEach { stop(it.id) } }
        }
        // In a browser outside the home too, with the same rule when its sign-in ends.
        context.openToBrowser("POST ${TranscodeApi.BASE}/items/{id}/playback", "DELETE ${TranscodeApi.BASE}/sessions/{name}")
        context.openToBrowser("GET ${TranscodeApi.BASE}/sessions/{name}/{file}")
        context.core.browser?.onEnded { ids ->
            scope.launch { sessions.values.filter { s -> s.browser != null && (ids == null || s.browser in ids) }.forEach { stop(it.id) } }
        }

        context.routes {
            authenticate(SESSION_AUTH) {
                route(TranscodeApi.BASE) {
                    get("status") {
                        call.respond(TranscodeStatus(ffmpeg.ffmpeg != null, if (ffmpeg.ffmpeg != null) ffmpeg.h264Encoder else "", sessions.size, maxRunning))
                    }
                    post("items/{id}/playback") {
                        val id = call.parameters["id"]?.toLongOrNull() ?: throw DomainException("item.error.notFound", DomainException.Kind.NOT_FOUND)
                        val item = call.visibleItem(context.core, id)
                        // A photo or document is never converted.
                        if (item.kind == com.ks.streamflix.api.ItemKind.PHOTO || item.kind == com.ks.streamflix.api.ItemKind.DOCUMENT) {
                            throw DomainException("item.error.notFound", DomainException.Kind.NOT_FOUND)
                        }
                        val song = item.kind == com.ks.streamflix.api.ItemKind.SONG
                        // A song plays from its own file: every player of ours and the browsers read these formats,
                        // except ALAC, which a client that does not list it gets as AAC.
                        val request = if (song) runCatching { call.receive<PlaybackRequest>() }.getOrNull() else call.receive<PlaybackRequest>()
                        val direct = PlaybackDecision(PlayMethod.DIRECT, ApiV1.stream(id))
                        if (request == null) return@post call.respond(direct)
                        val file = libraries.fileOf(id)
                        // Without FFmpeg (or a file it cannot read) the client gets the file as it is,
                        // unless it cannot play it as it is (SF-075): then it is told so, plainly, instead of hanging.
                        val probed = ffmpeg.probe(id, file)
                        if (probed == null && !song && !request.profile.lateMatroskaTracks && MatroskaLayout.tracksAfterClusters(file)) {
                            throw DomainException("transcode.error.noFfmpeg", DomainException.Kind.CONFLICT)
                        }
                        val info = probed?.takeIf { !song || (it.audio.firstOrNull()?.codec == "alac" && "alac" !in request.profile.audioCodecs) }
                            ?: return@post call.respond(direct)
                        val plan = Decision.plan(info, item.container, request.profile, request.burnSubtitleIndex, request.convert, request.audioStreamIndex)
                        val duration = info.durationMs
                        if (plan.method == PlayMethod.DIRECT || duration == null || duration <= 0) {
                            return@post call.respond(PlaybackDecision(PlayMethod.DIRECT, ApiV1.stream(id), durationMs = duration))
                        }
                        // Converting video needs an encoder this computer has; say so plainly instead of failing later.
                        if (!plan.copyVideo && ffmpeg.ffmpeg != null && ffmpeg.videoEncoder == null) {
                            throw DomainException("transcode.error.noEncoder", DomainException.Kind.CONFLICT)
                        }
                        val seconds = duration / 1000.0
                        // Sound has no keyframes to wait for: every 4 s, as a transcode.
                        val keyframes = if (plan.copyVideo && !plan.audioOnly) ffmpeg.keyframes(file) else null
                        val starts = Decision.segmentStarts(seconds, keyframes)
                        val start = request.startMs.coerceIn(0, duration)
                        val viewer = call.principal<SessionPrincipal>()!!
                        val session = startSession(root, plan, file, starts, Decision.playlist(starts, seconds), indexAt(starts, start / 1000.0), viewer.deviceId, viewer.user.id, id, call.isRemote, call.browserVisitor?.session)
                        // A device's player may send no header, so its addresses carry a key; a browser sends its cookie.
                        val key = viewer.deviceId?.let {
                            val holder = StreamKeys.Holder.OfDevice(it, viewer.user.id.takeIf { context.core.deviceViewers != null })
                            "?key=" + context.core.streamKeys.createForConversion(session.id, holder)
                        }.orEmpty()
                        call.respond(
                            PlaybackDecision(plan.method, "${TranscodeApi.session(session.id)}/index.m3u8$key", session.id, start, duration, plan.reasons),
                        )
                    }
                    delete("sessions/{sid}") {
                        val session = sessions[call.parameters["sid"]]
                        val asking = call.principal<SessionPrincipal>()
                        if (session != null && session.deviceId == asking?.deviceId && session.browser == call.browserVisitor?.session) stop(session.id)
                        call.respond(HttpStatusCode.NoContent)
                    }
                }
            }
            // The session's files. A device's answer its credential or its key, only while it is paired,
            // and only from the network; this computer's and a browser's only that sign-in.
            get("${TranscodeApi.BASE}/sessions/{sid}/{file}") {
                val session = sessions[call.parameters["sid"]] ?: throw DomainException("transcode.error.gone", DomainException.Kind.NOT_FOUND)
                val visitor = call.browserVisitor
                val owned = when {
                    // A browser's conversion: only for that sign-in, while it may still see the item.
                    session.browser != null || call.isBrowser ->
                        visitor != null && visitor.session == session.browser && runCatching { context.core.access.item(visitor.user, session.itemId) }.isSuccess
                    session.deviceId != null -> !call.isLocal && isItsDevice(context.core, session, call) && mayWatch(context.core, session.deviceId, session)
                    else -> call.isLocal && isItsUser(context.core, session, call.sessionToken())
                }
                if (!owned) throw DomainException("transcode.error.gone", DomainException.Kind.NOT_FOUND)
                session.lastUsed = System.currentTimeMillis()
                call.response.header(HttpHeaders.CacheControl, "no-cache")
                val name = call.parameters["file"].orEmpty()
                context.core.openStreams.track(session.deviceId) { context.core.streaming.serving { when {
                    name == "index.m3u8" -> {
                        // Asked for with a key: its segment addresses carry it too (a relative address drops the query).
                        val key = call.request.queryParameters["key"]?.takeIf { keyDevice(context.core, session, it) != null }
                        val playlist = if (key == null) session.playlist else Decision.keyed(session.playlist, key)
                        call.respondText(playlist, ContentType("application", "vnd.apple.mpegurl"))
                    }
                    name == "init.mp4" -> {
                        val init = session.dir.resolve(name)
                        waitFor(session) { init.isRegularFile() && Files.size(init) > 0 }
                        call.respond(LocalPathContent(init, ContentType("video", "mp4")))
                    }
                    // For browsers without HLS (Firefox): the init segment and every segment after it, in
                    // order, are one fragmented MP4. `?at=<seconds>` starts at the segment holding that time.
                    name == "stream.mp4" -> {
                        val at = call.request.queryParameters["at"]?.toDoubleOrNull() ?: 0.0
                        val from = indexAt(session.starts, at)
                        val init = session.dir.resolve("init.mp4")
                        segment(session, from)
                        waitFor(session) { init.isRegularFile() && Files.size(init) > 0 }
                        call.respondOutputStream(ContentType("video", "mp4")) {
                            Files.copy(init, this)
                            for (i in from until session.starts.size) {
                                session.lastUsed = System.currentTimeMillis()
                                segment(session, i)
                                Files.copy(session.dir.resolve(Decision.segmentName(i)), this)
                                flush()
                            }
                        }
                    }
                    Regex("""seg_\d{5}\.m4s""").matches(name) -> {
                        val index = name.substring(4, 9).toInt()
                        if (index !in session.starts.indices) throw DomainException("common.error.notFound", DomainException.Kind.NOT_FOUND)
                        segment(session, index)
                        call.respond(LocalPathContent(session.dir.resolve(name), ContentType("video", "iso.segment")))
                    }
                    else -> throw DomainException("common.error.notFound", DomainException.Kind.NOT_FOUND)
                } } }
            }
        }
    }

    /** The device [key] was made for, when it is a good key for [session] and that is the session's device. */
    private fun keyDevice(core: Core, session: Session, key: String?): Long? =
        key?.let { core.streamKeys.holderOfConversion(session.id, it) as? StreamKeys.Holder.OfDevice }
            ?.deviceId?.takeIf { it == session.deviceId }

    /** Asked by the session's device: with its credential, or, with no credential, its key. */
    private suspend fun isItsDevice(core: Core, session: Session, call: ApplicationCall): Boolean {
        // A credential that is sent decides: another device's is refused whatever key comes with it.
        val token = call.sessionToken() ?: return keyDevice(core, session, call.request.queryParameters["key"]) != null
        return core.auth.principal(token)?.deviceId == session.deviceId
    }

    /** Asked by a sign-in, on this computer, of the user who started the session and may still see the item. */
    private suspend fun isItsUser(core: Core, session: Session, token: String?): Boolean {
        val found = token?.let { core.auth.principal(it) } ?: return false
        return found.deviceId == null && found.user.id == session.userId && runCatching { core.access.item(found.user, session.itemId) }.isSuccess
    }

    /**
     * The device is still paired; where it chooses who watches (viewing profiles), it still watches
     * as the one who asked, and that one may still see the item.
     */
    private suspend fun mayWatch(core: Core, deviceId: Long, session: Session): Boolean {
        val viewer = core.deviceViewer(deviceId, session.userId) ?: return false
        return core.deviceViewers == null || runCatching { core.access.item(viewer.user, session.itemId) }.isSuccess
    }

    private fun indexAt(starts: List<Double>, seconds: Double) = starts.indexOfLast { it <= seconds + 0.001 }.coerceAtLeast(0)

    /** Waits until segment [index] is written; restarts FFmpeg there when the running one is behind or past it. */
    private suspend fun segment(session: Session, index: Int) {
        // One decision at a time per session: players fetch several segments at once.
        synchronized(session) {
            refresh(session)
            if (index in session.done) return
            val running = session.process?.isAlive == true
            val produced = session.done.filter { it >= session.runStart }.maxOrNull() ?: (session.runStart - 1)
            // Close ahead of FFmpeg: wait. Behind where it started, or far ahead: start again from there.
            if (!running || index < session.runStart || index > produced + 3) run(session, index)
        }
        waitFor(session) { refresh(session); index in session.done }
    }

    /** Reads FFmpeg's own playlist: every segment it lists is complete. */
    private fun refresh(session: Session) {
        val own = session.dir.resolve("ffmpeg.m3u8")
        if (!own.isRegularFile()) return
        Regex("""seg_(\d{5})\.m4s""").findAll(own.readText()).forEach { session.done += it.groupValues[1].toInt() }
    }

    private suspend fun waitFor(session: Session, ready: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000
        while (!ready()) {
            val p = session.process
            if (p != null && !p.isAlive && !ready()) {
                if (p.exitValue() != 0) throw DomainException("transcode.error.failed", DomainException.Kind.NOT_FOUND)
                // Finished: whatever is not there now will not come.
                if (!ready()) throw DomainException("common.error.notFound", DomainException.Kind.NOT_FOUND)
            }
            if (System.currentTimeMillis() > deadline) throw DomainException("transcode.error.failed", DomainException.Kind.NOT_FOUND)
            delay(50)
        }
    }

    private fun run(session: Session, index: Int) = synchronized(session) {
        session.process?.let { kill(it) }
        // FFmpeg's playlist of the old run is replaced; the segments it finished stay valid.
        Files.deleteIfExists(session.dir.resolve("ffmpeg.m3u8"))
        val encoder = if (session.plan.copyVideo) "copy" else ffmpeg.h264Encoder
        val args = Decision.ffmpegArgs(session.plan, session.input.toString(), index, session.starts[index], com.ks.streamflix.ffmpeg.Ffmpeg.path(session.dir.toString()), encoder, if (session.plan.copyVideo) emptyList() else ffmpeg.videoEncoder?.options.orEmpty())
        session.runStart = index
        session.process = ffmpeg.start(args, session.dir.resolve("ffmpeg.log").toFile())
            ?: throw DomainException("transcode.error.failed", DomainException.Kind.CONFLICT)
    }

    private fun startSession(root: Path, plan: Plan, file: Path, starts: List<Double>, playlist: String, firstIndex: Int, deviceId: Long?, userId: Long, itemId: Long, remote: Boolean, browser: String?): Session {
        if (ffmpeg.ffmpeg == null) throw DomainException("transcode.error.noFfmpeg", DomainException.Kind.CONFLICT)
        synchronized(sessions) {
            if (sessions.size >= maxRunning) {
                // The oldest session gives way when it has been quiet for a minute; otherwise the server is busy.
                val oldest = sessions.values.minByOrNull { it.lastUsed }
                if (oldest != null && System.currentTimeMillis() - oldest.lastUsed > 60_000) stop(oldest.id)
                else throw DomainException("transcode.error.busy", DomainException.Kind.TOO_MANY)
            }
            val id = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            val session = Session(id, Files.createDirectories(root.resolve(id)), plan, file, starts, playlist, deviceId, userId, itemId, remote, browser)
            run(session, firstIndex)
            sessions[id] = session
            return session
        }
    }

    private fun kill(p: Process) {
        p.destroy()
        if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
    }

    private fun stop(id: String) {
        val session = sessions.remove(id) ?: return
        session.process?.let(::kill)
        session.dir.toFile().deleteRecursively()
    }

    /** Running sessions, for tests. */
    val running: Int get() = sessions.size
}
