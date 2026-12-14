package com.ks.streamflix.client.document

import androidx.compose.ui.graphics.ImageBitmap
import com.ks.utility.file.FileEngineError
import com.ks.utility.file.FileResult
import com.ks.utility.file.pdf.PdfDocument
import com.ks.utility.file.pdf.PdfFailureReason
import com.ks.utility.file.pdf.PdfRenderer
import com.ks.utility.file.pdf.PdfSource
import org.jetbrains.compose.resources.decodeToImageBitmap

/**
 * [PdfOpener] over ks-utility's file-engine renderer: the desktop OS renderers (`PdfEngine.desktop()`)
 * or Android's (`AndroidPdfRenderer`). [renderer] is only called when a PDF is opened. [bitmap]
 * renders a page straight to an image where the platform can (Android), else the PNG is decoded.
 */
class EnginePdfOpener(
    private val renderer: () -> PdfRenderer,
    private val bitmap: ((PdfDocument, Int, Int) -> FileResult<ImageBitmap>?)? = null,
) : PdfOpener {
    override fun open(bytes: ByteArray): PdfOpenResult {
        val r = runCatching { renderer() }.getOrNull() ?: return PdfOpenResult.Failed(PdfProblem.UNAVAILABLE)
        if (!r.isAvailable) return PdfOpenResult.Failed(PdfProblem.UNAVAILABLE)
        return when (val opened = runCatching { r.open(PdfSource.Bytes(bytes)) }.getOrElse { return PdfOpenResult.Failed(PdfProblem.BROKEN) }) {
            is FileResult.Success -> PdfOpenResult.Opened(EnginePdfPages(opened.value, bitmap))
            is FileResult.Failure -> PdfOpenResult.Failed(pdfProblemOf(opened.error))
        }
    }
}

private class EnginePdfPages(
    private val doc: PdfDocument,
    private val bitmap: ((PdfDocument, Int, Int) -> FileResult<ImageBitmap>?)?,
) : PdfPages {
    override val pageCount: Int = doc.pageCount

    override fun aspect(index: Int): Float {
        val size = doc.pageSize(index)
        return if (size.widthPoints > 0f && size.heightPoints > 0f) size.heightPoints / size.widthPoints else PdfSession.DEFAULT_ASPECT
    }

    override fun render(index: Int, widthPx: Int): PdfPageResult {
        bitmap?.invoke(doc, index, widthPx)?.let { direct ->
            return when (direct) {
                is FileResult.Success -> PdfPageResult.Image(direct.value, direct.value.width.toLong() * direct.value.height * 4)
                is FileResult.Failure -> PdfPageResult.Failed(pdfProblemOf(direct.error))
            }
        }
        return when (val page = doc.renderPage(index, widthPx)) {
            is FileResult.Failure -> PdfPageResult.Failed(pdfProblemOf(page.error))
            is FileResult.Success -> runCatching { page.value.png.decodeToImageBitmap() }.fold(
                { PdfPageResult.Image(it, it.width.toLong() * it.height * 4) },
                { PdfPageResult.Failed(PdfProblem.BROKEN) },
            )
        }
    }

    override fun close() = doc.close()
}

/** What the viewer says for each of file-engine's errors. */
fun pdfProblemOf(error: FileEngineError): PdfProblem = when (error) {
    is FileEngineError.SizeLimitExceeded -> PdfProblem.TOO_LARGE
    is FileEngineError.PdfFailure -> when (error.reason) {
        PdfFailureReason.PASSWORD_PROTECTED -> PdfProblem.PASSWORD
        PdfFailureReason.TOO_MANY_PAGES, PdfFailureReason.RENDER_TOO_LARGE -> PdfProblem.TOO_LARGE
        PdfFailureReason.TIMEOUT -> PdfProblem.TIMEOUT
        PdfFailureReason.RENDERER_UNAVAILABLE -> PdfProblem.UNAVAILABLE
        PdfFailureReason.PAGE_OUT_OF_RANGE, PdfFailureReason.RENDER_FAILED, PdfFailureReason.CLOSED -> PdfProblem.BROKEN
    }
    else -> PdfProblem.BROKEN
}
