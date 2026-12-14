package com.ks.streamflix.client

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.ks.streamflix.client.document.EnginePdfOpener
import com.ks.streamflix.client.document.PdfOpenResult
import com.ks.streamflix.client.document.PdfPageResult
import com.ks.streamflix.client.document.PdfPages
import com.ks.streamflix.client.document.PdfProblem
import com.ks.streamflix.client.document.PdfSession
import com.ks.streamflix.client.document.isPdf
import com.ks.streamflix.client.document.pdfProblemOf
import com.ks.streamflix.client.document.previewedInApp
import com.ks.streamflix.client.ui.PDF_CACHE_TV
import com.ks.streamflix.client.ui.PdfViewer
import com.ks.streamflix.client.ui.StreamflixTheme
import com.ks.streamflix.client.ui.nextZoom
import com.ks.streamflix.client.ui.pdfRenderWidth
import com.ks.utility.file.FileEngineError
import com.ks.utility.file.FileType
import com.ks.utility.file.pdf.PdfEngine
import com.ks.utility.file.pdf.PdfFailureReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

/** A PDF of [count] pages that renders nothing real: it counts what it is asked for. */
internal class FakePdf(override val pageCount: Int, private val failPage: Int = -1) : PdfPages {
    val rendered = mutableListOf<Pair<Int, Int>>()
    var closed = false

    override fun aspect(index: Int) = 1.4f

    override fun render(index: Int, widthPx: Int): PdfPageResult {
        check(!closed) { "rendered after close" }
        rendered += index to widthPx
        if (index == failPage) return PdfPageResult.Failed(PdfProblem.BROKEN)
        val height = (widthPx * 1.4f).toInt()
        return PdfPageResult.Image(ImageBitmap(widthPx, height), widthPx.toLong() * height * 4)
    }

    override fun close() { closed = true }
}

/**
 * The Documents viewer's PDFs (specs/plan-homehub.md, section 2, "Stable, fast and pleasant"):
 * pages rendered only when asked, a bounded cache, the renderer closed and opened again, failures
 * in words, and the real OS renderer where this machine has one.
 */
class PdfViewerTest {
    private fun session(doc: FakePdf, cache: Long = Long.MAX_VALUE, reopen: suspend () -> PdfOpenResult = { PdfOpenResult.Failed(PdfProblem.BROKEN) }) =
        PdfSession(doc, cache, Dispatchers.Unconfined, reopen)

    // feature: plan-homehub PDF
    @Test fun pagesAreRenderedOnlyWhenAskedAndThenComeFromTheCache() = runBlocking<Unit> {
        val doc = FakePdf(50)
        val s = session(doc)
        assertEquals(50, s.pageCount)
        assertTrue(doc.rendered.isEmpty(), "opening renders nothing")
        assertIs<PdfPageResult.Image>(s.page(0, 640))
        assertIs<PdfPageResult.Image>(s.page(0, 640))
        assertEquals(listOf(0 to 640), doc.rendered)
        // Another width is another picture.
        s.page(0, 1280)
        assertEquals(2, s.renders)
    }

    // feature: plan-homehub PDF
    @Test fun theCacheStaysUnderItsLimitAndKeepsTheNewestPage() = runBlocking<Unit> {
        val doc = FakePdf(20)
        val onePage = 1000L * 1400 * 4
        val s = session(doc, cache = onePage * 3)
        for (i in 0 until 20) s.page(i, 1000)
        assertTrue(s.cachedBytes <= onePage * 3, "cache ${s.cachedBytes}")
        // The newest pages are kept, the first was dropped and is rendered again.
        s.page(19, 1000)
        assertEquals(20, doc.rendered.size)
        s.page(0, 1000)
        assertEquals(21, doc.rendered.size)
        // A page bigger than the whole cache is still kept (the one shown).
        val tiny = session(FakePdf(2), cache = 1)
        tiny.page(0, 100)
        assertTrue(tiny.cachedBytes > 1)
        assertTrue(PDF_CACHE_TV < 64L * 1024 * 1024)
    }

    // feature: plan-homehub PDF
    @Test fun closingEndsTheRendererAndALaterPageOpensItAgain() = runBlocking<Unit> {
        val first = FakePdf(3)
        val second = FakePdf(3)
        var reopened = 0
        val s = session(first, reopen = { reopened++; PdfOpenResult.Opened(second) })
        s.page(0, 500)
        s.close()
        assertTrue(first.closed)
        assertFalse(s.isOpen)
        assertEquals(0L, s.cachedBytes)
        s.close() // twice is fine
        assertIs<PdfPageResult.Image>(s.page(1, 500))
        assertEquals(1, reopened)
        assertEquals(listOf(1 to 500), second.rendered)
        // A reopen that fails says why, and nothing crashes.
        val gone = session(FakePdf(1), reopen = { PdfOpenResult.Failed(PdfProblem.TIMEOUT) })
        gone.close()
        assertEquals(PdfProblem.TIMEOUT, assertIs<PdfPageResult.Failed>(gone.page(0, 100)).problem)
    }

    // feature: plan-homehub PDF
    @Test fun aPageThatFailsSaysSoAndTheOthersStillShow() = runBlocking<Unit> {
        val throwing = object : PdfPages by FakePdf(2) {
            override fun render(index: Int, widthPx: Int): PdfPageResult = error("renderer died")
        }
        val s = PdfSession(throwing, Long.MAX_VALUE, Dispatchers.Unconfined) { PdfOpenResult.Failed(PdfProblem.BROKEN) }
        assertEquals(PdfProblem.BROKEN, assertIs<PdfPageResult.Failed>(s.page(0, 100)).problem)
        val doc = FakePdf(3, failPage = 1)
        val t = session(doc)
        assertIs<PdfPageResult.Failed>(t.page(1, 100))
        assertIs<PdfPageResult.Image>(t.page(2, 100))
    }

    // feature: plan-homehub PDF
    @Test fun everyRendererFailureHasItsOwnWords() {
        fun failure(reason: PdfFailureReason) = pdfProblemOf(FileEngineError.PdfFailure(reason, ""))
        assertEquals(PdfProblem.PASSWORD, failure(PdfFailureReason.PASSWORD_PROTECTED))
        assertEquals(PdfProblem.TOO_LARGE, failure(PdfFailureReason.TOO_MANY_PAGES))
        assertEquals(PdfProblem.TOO_LARGE, failure(PdfFailureReason.RENDER_TOO_LARGE))
        assertEquals(PdfProblem.TIMEOUT, failure(PdfFailureReason.TIMEOUT))
        assertEquals(PdfProblem.UNAVAILABLE, failure(PdfFailureReason.RENDERER_UNAVAILABLE))
        assertEquals(PdfProblem.BROKEN, failure(PdfFailureReason.RENDER_FAILED))
        assertEquals(PdfProblem.TOO_LARGE, pdfProblemOf(FileEngineError.SizeLimitExceeded(2, 1)))
        assertEquals(PdfProblem.BROKEN, pdfProblemOf(FileEngineError.MalformedDocument("x", FileType.PDF)))
        // A renderer that cannot even be made is "unavailable", not a crash.
        assertEquals(PdfProblem.UNAVAILABLE, assertIs<PdfOpenResult.Failed>(EnginePdfOpener({ error("no renderer") }).open(ByteArray(10))).problem)
        // PDF is read in the app now, never sent to "no app can open this file".
        assertTrue(isPdf("PDF"))
        assertFalse(previewedInApp("pdf"))
    }

    // feature: plan-homehub PDF
    @Test fun zoomStepsAndRenderWidths() {
        assertEquals(1.25f, nextZoom(1f, up = true))
        assertEquals(4f, nextZoom(4f, up = true))
        assertEquals(1f, nextZoom(1.1f, up = false))
        // Rendered at the shown width, rounded up to 64 px, at the step at or above a pinch.
        assertEquals(832, pdfRenderWidth(800f, 1f, 4096))
        assertEquals(1216, pdfRenderWidth(800f, 1.4f, 4096))
        assertEquals(2048, pdfRenderWidth(1920f, 4f, 2048))
    }

    // feature: plan-homehub PDF
    @OptIn(ExperimentalTestApi::class)
    @Test fun theViewerRendersOnlyThePagesInViewAndStepsByPage() = runDesktopComposeUiTest(900, 700) {
        val doc = FakePdf(40)
        val s = session(doc)
        setContent { StreamflixTheme(isTv = true) { PdfViewer(s, isTv = true) } }
        waitUntil(timeoutMillis = 5_000) { doc.rendered.isNotEmpty() }
        waitForIdle()
        onNodeWithText("Page 1 of 40").assertIsDisplayed()
        assertTrue(doc.rendered.map { it.first }.distinct().size <= 3, "rendered ${doc.rendered}")
        onNodeWithTag("pdfNext").performClick()
        waitForIdle()
        onNodeWithText("Page 2 of 40").assertIsDisplayed()
        assertTrue(doc.rendered.map { it.first }.max() < 10, "only pages near the one shown: ${doc.rendered}")
        onNodeWithTag("pdfZoomIn").performClick()
        waitForIdle()
        onNodeWithText("125%").assertIsDisplayed()
        // The remote's Down steps one page, Up goes back.
        onNodeWithTag("pdfPages").requestFocus()
        onNodeWithTag("pdfPages").performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        onNodeWithText("Page 3 of 40").assertIsDisplayed()
        onNodeWithTag("pdfPages").performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        onNodeWithText("Page 2 of 40").assertIsDisplayed()
    }

    // feature: plan-homehub PDF
    @Test fun theOsRendererOpensAndRendersARealPdfWhereThereIsOne() {
        val renderer = PdfEngine.desktop()
        val opened = EnginePdfOpener({ renderer }).open(TestPdf.twoPages())
        if (!renderer.isAvailable) {
            assertEquals(PdfProblem.UNAVAILABLE, assertIs<PdfOpenResult.Failed>(opened).problem)
            return
        }
        val pages = assertIs<PdfOpenResult.Opened>(opened).pages
        try {
            assertEquals(2, pages.pageCount)
            val image = assertIs<PdfPageResult.Image>(pages.render(0, 300))
            assertEquals(300, image.bitmap.width)
        } finally {
            pages.close()
        }
        assertEquals(PdfProblem.BROKEN, assertIs<PdfOpenResult.Failed>(EnginePdfOpener({ renderer }).open("not a pdf".toByteArray())).problem)
    }

    // issue: SF-100
    @Test fun closingDuringAnActiveRenderDefersCloseUntilRenderFinishes() = runBlocking<Unit> {
        val renderStarted = java.util.concurrent.CountDownLatch(1)
        val allowFinish = java.util.concurrent.CountDownLatch(1)
        val overlappingClose = java.util.concurrent.atomic.AtomicBoolean(false)
        val closeCount = java.util.concurrent.atomic.AtomicInteger(0)
        val inRender = java.util.concurrent.atomic.AtomicBoolean(false)

        val slowDoc = object : PdfPages {
            override val pageCount = 2
            override fun aspect(index: Int) = 1.4f
            override fun render(index: Int, widthPx: Int): PdfPageResult {
                inRender.set(true)
                renderStarted.countDown()
                allowFinish.await(5, java.util.concurrent.TimeUnit.SECONDS)
                val height = (widthPx * 1.4f).toInt()
                inRender.set(false)
                return PdfPageResult.Image(ImageBitmap(widthPx, height), widthPx.toLong() * height * 4)
            }
            override fun close() {
                if (inRender.get()) overlappingClose.set(true)
                closeCount.incrementAndGet()
            }
        }
        val session = PdfSession(slowDoc, Long.MAX_VALUE, Dispatchers.IO) { PdfOpenResult.Failed(PdfProblem.BROKEN) }
        val job = async(Dispatchers.Default) { session.page(0, 400) }
        assertTrue(renderStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
        session.close()
        assertFalse(session.isOpen)
        assertEquals(0, closeCount.get(), "close() must not close mid-render")
        allowFinish.countDown()
        job.await()
        assertFalse(overlappingClose.get(), "render() and close() must never overlap")
        assertEquals(1, closeCount.get(), "deferred close() runs once right after render()")
    }
}

/** A small valid PDF, written here so the tests need no file. */
internal object TestPdf {
    fun twoPages(): ByteArray {
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 280] >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 280] >>",
        )
        val out = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, body ->
            val at = out.length
            out.append("${i + 1} 0 obj\n$body\nendobj\n")
            at
        }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { out.append(String.format("%010d 00000 n \n", it)) }
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().toByteArray(Charsets.US_ASCII)
    }
}
