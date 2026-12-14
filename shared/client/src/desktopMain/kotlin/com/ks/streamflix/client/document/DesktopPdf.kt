package com.ks.streamflix.client.document

import com.ks.utility.file.pdf.PdfEngine

/** macOS CoreGraphics or Windows.Data.Pdf (one PowerShell process per open document), started only on open. */
private val desktopOpener = EnginePdfOpener({ PdfEngine.desktop() })

internal actual fun platformPdfOpener(): PdfOpener? = desktopOpener
