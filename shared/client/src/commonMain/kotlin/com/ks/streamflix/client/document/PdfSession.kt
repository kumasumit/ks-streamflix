package com.ks.streamflix.client.document

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Why a PDF is not shown, as the viewer tells it (ks-utility's `PdfFailureReason` and file errors,
 * grouped by what the user can do about it).
 */
enum class PdfProblem {
    /** It needs a password. */
    PASSWORD,
    /** Over the preview limit: bytes, pages or a page's picture. */
    TOO_LARGE,
    /** Malformed, truncated or a page the renderer refused. */
    BROKEN,
    /** This device has no PDF renderer it may use (on Windows: PowerShell locked down). */
    UNAVAILABLE,
    /** The renderer did not answer in time and was stopped. */
    TIMEOUT,
}

/** One page as the viewer gets it. */
sealed interface PdfPageResult {
    class Image(val bitmap: ImageBitmap, val bytes: Long) : PdfPageResult
    class Failed(val problem: PdfProblem) : PdfPageResult
}

/**
 * An open PDF as the viewer needs it, over the platform's renderer (ks-utility's file-engine).
 * Calls block and are made one at a time; [close] ends the renderer (on Windows its PowerShell process).
 */
interface PdfPages {
    val pageCount: Int

    /** Height / width of page [index] (0-based). */
    fun aspect(index: Int): Float

    /** Page [index] [widthPx] pixels wide. */
    fun render(index: Int, widthPx: Int): PdfPageResult

    fun close()
}

sealed interface PdfOpenResult {
    class Opened(val pages: PdfPages) : PdfOpenResult
    class Failed(val problem: PdfProblem) : PdfOpenResult
}

/** The platform's PDF renderer: nothing starts until [open] is called, when a PDF is opened. */
fun interface PdfOpener {
    fun open(bytes: ByteArray): PdfOpenResult
}

/**
 * One PDF in the Documents viewer (specs/plan-homehub.md, section 2, "Stable, fast and pleasant"):
 * pages are rendered only when asked for (as they come into view), at the asked width, one at a
 * time on [dispatcher], and kept in a cache of at most [cacheBytes] (always at least the newest
 * page). [close] ends the renderer and empties the cache; a page asked for after that opens the
 * document again through [reopen] (the screen came back, for example after a rotation).
 */
class PdfSession(
    first: PdfPages,
    private val cacheBytes: Long,
    private val dispatcher: CoroutineDispatcher,
    private val reopen: suspend () -> PdfOpenResult,
) {
    val pageCount: Int = first.pageCount
    private val aspects = FloatArray(pageCount) { i -> runCatching { first.aspect(i) }.getOrNull()?.takeIf { it.isFinite() && it > 0f } ?: DEFAULT_ASPECT }
    private var pages: PdfPages? = first
    private var rendering: PdfPages? = null
    private var closePending: PdfPages? = null
    private val lock = Mutex()
    private val stateLock = Any()
    /** Least recently used first. */
    private val cache = LinkedHashMap<Pair<Int, Int>, PdfPageResult.Image>()
    private var cached = 0L

    /** The page the viewer was on, kept for its return (rotation, a screen on top). */
    var lastPage: Int = 0

    /** How many pages the renderer was asked for, for tests. */
    var renders: Int = 0
        private set

    /** True while the renderer is open. */
    val isOpen: Boolean get() = synchronized(stateLock) { pages != null }

    /** The cache's size in bytes now. */
    val cachedBytes: Long get() = synchronized(stateLock) { cached }

    fun aspect(index: Int): Float = aspects.getOrElse(index) { DEFAULT_ASPECT }

    /** Page [index] at [widthPx]: from the cache, else rendered now. Never throws. */
    suspend fun page(index: Int, widthPx: Int): PdfPageResult = lock.withLock {
        val key = index to widthPx
        synchronized(stateLock) {
            cache.remove(key)?.let { hit ->
                cache[key] = hit
                return@withLock hit
            }
        }
        val doc = synchronized(stateLock) { pages } ?: when (val again = runCatching { reopen() }.getOrElse { PdfOpenResult.Failed(PdfProblem.BROKEN) }) {
            is PdfOpenResult.Opened -> synchronized(stateLock) { again.pages.also { pages = it } }
            is PdfOpenResult.Failed -> return@withLock PdfPageResult.Failed(again.problem)
        }
        val canRender = synchronized(stateLock) {
            if (pages !== doc) {
                false
            } else {
                rendering = doc
                renders++
                true
            }
        }
        if (!canRender) return@withLock PdfPageResult.Failed(PdfProblem.BROKEN)
        val result = withContext(dispatcher) {
            try {
                runCatching { doc.render(index, widthPx) }.getOrElse { PdfPageResult.Failed(PdfProblem.BROKEN) }
            } finally {
                val deferredClose = synchronized(stateLock) {
                    if (rendering === doc) rendering = null
                    closePending.takeIf { it === doc }?.also { closePending = null }
                }
                if (deferredClose != null) runCatching { deferredClose.close() }
            }
        }
        synchronized(stateLock) {
            if (result is PdfPageResult.Image && pages === doc) {
                cache[key] = result
                cached += result.bytes
                trim()
            }
        }
        result
    }

    private fun trim() {
        while (cached > cacheBytes && cache.size > 1) {
            val oldest = cache.keys.first()
            cached -= cache.remove(oldest)?.bytes ?: 0
        }
    }

    /** Ends the renderer and empties the cache, deferring close if a render is active (`SF-100`). Safe to call more than once. */
    fun close() {
        val immediateClose = synchronized(stateLock) {
            val doc = pages
            pages = null
            cache.clear()
            cached = 0
            if (doc != null && rendering === doc) {
                closePending = doc
                null
            } else {
                doc
            }
        }
        if (immediateClose != null) runCatching { immediateClose.close() }
    }

    companion object {
        /** A4 portrait, until a page says otherwise. */
        const val DEFAULT_ASPECT = 297f / 210f
    }
}

/** The platform's PDF renderer for [com.ks.streamflix.client.PlatformHost.pdf]; Android's needs a context, so its host gives it. */
internal expect fun platformPdfOpener(): PdfOpener?
