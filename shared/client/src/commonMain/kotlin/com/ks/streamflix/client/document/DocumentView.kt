package com.ks.streamflix.client.document

/**
 * What a client shows of a file from a Documents library (specs/plan-homehub.md, section 2): the
 * client reads TXT, MD, CSV, DOCX and XLSX itself with ks-utility's file-engine, and shows PDFs with
 * the OS's own renderer through it; every other file opens in the system's own viewer.
 */
sealed interface DocumentView {
    /** Text documents: plain text, Markdown and DOCX. */
    data class Blocks(val blocks: List<DocBlock>, val macrosIgnored: Boolean = false) : DocumentView

    /** Tables: CSV (one sheet) and XLSX (one tab per sheet). Read-only. */
    data class Sheets(val sheets: List<DocSheet>) : DocumentView

    /** Old binary Office files (DOC, XLS): listed and downloadable, never previewed. */
    data object Legacy : DocumentView

    /** Over [PREVIEW_MAX_BYTES]: not fetched for a preview. */
    data object TooLarge : DocumentView

    /** Malformed or hostile: the reader refused it, and the app goes on. */
    data object Broken : DocumentView

    /** An open PDF: pages are rendered as they come into view. The view model closes it when the screen goes. */
    class Pdf(val session: PdfSession) : DocumentView

    /** A PDF that could not be opened, and why. */
    data class PdfFailed(val problem: PdfProblem) : DocumentView
}

sealed interface DocBlock {
    data class Heading(val level: Int, val text: String) : DocBlock
    data class Paragraph(val text: String) : DocBlock
    data class Bullets(val items: List<String>) : DocBlock
    data class Numbered(val start: Int, val items: List<String>) : DocBlock
    data class Code(val text: String) : DocBlock
    data class Quote(val blocks: List<DocBlock>) : DocBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : DocBlock
    data object Rule : DocBlock
}

data class DocSheet(val name: String, val headers: List<String>, val rows: List<List<String>>, val truncated: Boolean = false)

/** The plan's preview limit per document. */
const val PREVIEW_MAX_BYTES: Long = 200L * 1024 * 1024

private val PREVIEWED = setOf("txt", "text", "md", "markdown", "csv")
private val OFFICE = setOf("docx", "xlsx")
private val LEGACY = setOf("doc", "xls")

/** A PDF: shown in the app with the OS's renderer. */
fun isPdf(container: String): Boolean = container.equals("pdf", ignoreCase = true)

/** True when the client reads this file itself (PDF is [isPdf]); false sends it to the system's viewer. */
fun previewedInApp(container: String): Boolean =
    container.lowercase().let { it in PREVIEWED || it in OFFICE || it in LEGACY }

/** True for the old binary Office formats, which are never fetched for a preview. */
fun isLegacyOffice(container: String): Boolean = container.lowercase() in LEGACY

/** Reads [bytes] as the document [fileName] names; never throws. */
internal expect fun readDocumentView(bytes: ByteArray, fileName: String): DocumentView
