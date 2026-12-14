package com.ks.streamflix.client.document

import com.ks.utility.file.FileEngine
import com.ks.utility.file.doc.DocumentBlock
import com.ks.utility.file.doc.DocumentResult
import com.ks.utility.file.doc.MarkdownBlock
import com.ks.utility.file.doc.MarkdownDocument
import com.ks.utility.file.doc.PlainTextDocument
import com.ks.utility.file.doc.RichDocument
import com.ks.utility.file.doc.TableDocument
import com.ks.utility.file.doc.TextSpan

/** file-engine reads DOCX and XLSX with StAX; Android has none (its release build drops the references). */
internal actual val documentReaderHasOffice: Boolean by lazy {
    runCatching { Class.forName("javax.xml.stream.XMLInputFactory") }.isSuccess
}

/**
 * file-engine does the reading (size, zip-bomb and XXE limits, no macros run, no links followed);
 * this only turns its result into what the screens show. A link keeps its label as plain text.
 */
internal actual fun readDocumentView(bytes: ByteArray, fileName: String): DocumentView {
    if (bytes.size > PREVIEW_MAX_BYTES) return DocumentView.TooLarge
    val result = runCatching { FileEngine.readDocument(bytes, fileName) }.getOrElse { return DocumentView.Broken }
    return when (result) {
        is DocumentResult.UnsupportedLegacyFormat -> DocumentView.Legacy
        is DocumentResult.Failure -> DocumentView.Broken
        is DocumentResult.Success -> when (val doc = result.document) {
            is PlainTextDocument -> DocumentView.Blocks(doc.text.split(Regex("\r?\n\\s*\r?\n")).filter { it.isNotBlank() }.map { DocBlock.Paragraph(it.trimEnd()) })
            is MarkdownDocument -> DocumentView.Blocks(doc.blocks.map(::markdown))
            is RichDocument -> DocumentView.Blocks(doc.blocks.mapNotNull(::rich), macrosIgnored = doc.hasIgnoredMacros)
            is TableDocument -> DocumentView.Sheets(doc.sheets.map { DocSheet(it.name, it.headers, it.rows, it.truncated) })
        }
    }
}

private fun markdown(block: MarkdownBlock): DocBlock = when (block) {
    is MarkdownBlock.Heading -> DocBlock.Heading(block.level, block.text)
    is MarkdownBlock.Paragraph -> DocBlock.Paragraph(block.text)
    is MarkdownBlock.BulletList -> DocBlock.Bullets(block.items.map { it.text })
    is MarkdownBlock.OrderedList -> DocBlock.Numbered(block.start, block.items.map { it.text })
    is MarkdownBlock.BlockQuote -> DocBlock.Quote(block.blocks.map(::markdown))
    is MarkdownBlock.CodeFence -> DocBlock.Code(block.code)
    is MarkdownBlock.Table -> DocBlock.Table(block.headers, block.rows)
    MarkdownBlock.ThematicBreak -> DocBlock.Rule
}

/** An embedded picture is not shown yet: it is left out rather than drawn as a broken box. */
private fun rich(block: DocumentBlock): DocBlock? = when (block) {
    is DocumentBlock.Heading -> DocBlock.Heading(block.level, block.text)
    is DocumentBlock.Paragraph -> block.text.takeIf { it.isNotBlank() }?.let { DocBlock.Paragraph(it) }
    is DocumentBlock.BulletList -> DocBlock.Bullets(block.items.map(::plain))
    is DocumentBlock.OrderedList -> DocBlock.Numbered(1, block.items.map(::plain))
    is DocumentBlock.Table -> block.rows.takeIf { it.isNotEmpty() }?.let { DocBlock.Table(it.first(), it.drop(1)) }
    is DocumentBlock.ImageRef -> null
}

private fun plain(spans: List<TextSpan>) = spans.joinToString("") {
    when (it) {
        is TextSpan.Text -> it.text
        is TextSpan.Link -> it.label
    }
}
