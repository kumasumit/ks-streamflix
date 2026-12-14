package com.ks.streamflix.client.document

import android.content.Context
import androidx.compose.ui.graphics.asImageBitmap
import com.ks.utility.file.FileResult
import com.ks.utility.file.pdf.android.AndroidPdfDocument
import com.ks.utility.file.pdf.android.AndroidPdfRenderer
import java.io.File

/** Android has no renderer without a context: [AndroidHost][com.ks.streamflix.client.AndroidHost] gives [androidPdfOpener]. */
internal actual fun platformPdfOpener(): PdfOpener? = null

/**
 * Android's own `PdfRenderer` (ks-utility's file-engine-android), created only when a PDF is opened,
 * its pages drawn straight into a bitmap (no PNG round trip). Its scratch files go in the app's cache.
 */
fun androidPdfOpener(context: Context): PdfOpener {
    val app = context.applicationContext
    return EnginePdfOpener(
        { AndroidPdfRenderer(File(app.cacheDir, "pdf").apply { mkdirs() }) },
        { doc, index, width ->
            (doc as? AndroidPdfDocument)?.let {
                when (val bitmap = it.renderBitmap(index, width)) {
                    is FileResult.Success -> FileResult.Success(bitmap.value.asImageBitmap())
                    is FileResult.Failure -> bitmap
                }
            }
        },
    )
}
