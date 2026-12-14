package com.ks.streamflix.plugins.documents

import com.ks.streamflix.server.details.PictureCache
import com.ks.utility.file.FileResult
import com.ks.utility.file.FileType
import com.ks.utility.file.pdf.PdfEngine
import com.ks.utility.file.pdf.PdfLimits
import com.ks.utility.file.pdf.PdfRenderer
import com.ks.utility.file.pdf.PdfSource
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/**
 * The thumbnails of documents, as JPEG files in the plugin's data folder, at most [cacheBytes] of
 * them (the least recently used go first). A PDF's is its first page, drawn by the server
 * computer's own PDF renderer (ks-utility's `PdfEngine`: macOS CoreGraphics, or Windows.Data.Pdf
 * through one PowerShell process that lives only while the page is drawn; the document is closed
 * as soon as it has been). The thumbnail of a text, Markdown, CSV, Word or Excel document is its first lines of
 * text drawn on a white page, so no client needs to draw anything. Any other file has none.
 *
 * A file is named after the document's id, size and time, so a changed file gets a new thumbnail
 * and the old one ages out. Nothing here is served by a path: the core serves it by item id.
 */
internal class Thumbnails(
    private val dir: Path,
    cacheBytes: Long,
    clock: () -> Long,
    private val pdf: () -> PdfRenderer = { PdfEngine.desktop() },
) {
    private val cache = PictureCache(dir, cacheBytes, clock)

    /** Where the thumbnail of this version of the document is (or would be). */
    fun path(itemId: Long, size: Long, modified: Long): Path {
        val key = MessageDigest.getInstance("SHA-256").digest("$itemId|$size|$modified|v$VERSION".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return dir.resolve("${key.take(2)}/$key.jpg")
    }

    /** The thumbnail if it is made, and counted as used. */
    fun existing(target: Path): Path? = target.takeIf { Files.isRegularFile(it) }?.also(cache::used)

    /** Makes the thumbnail at [target]; false when the document has none (or its renderer cannot make it). Never throws. */
    fun make(file: Path, type: FileType, head: String, target: Path): Boolean = runCatching {
        val image = when {
            type == FileType.PDF -> firstPage(file)
            head.isNotBlank() -> textPage(head)
            else -> null
        } ?: return false
        write(image, target)
        true
    }.getOrDefault(false)

    private fun firstPage(file: Path): BufferedImage? {
        val renderer = pdf()
        if (!renderer.isAvailable) return null
        val limits = PdfLimits(openTimeoutMillis = PDF_TIMEOUT_MILLIS, renderTimeoutMillis = PDF_TIMEOUT_MILLIS)
        val page = (PdfEngine.thumbnail(renderer, PdfSource.File(file), WIDTH, limits) as? FileResult.Success)?.value ?: return null
        val decoded = ImageIO.read(ByteArrayInputStream(page.png)) ?: return null
        return BufferedImage(decoded.width, decoded.height, BufferedImage.TYPE_INT_RGB).apply {
            createGraphics().apply { color = Color.WHITE; fillRect(0, 0, width, height); drawImage(decoded, 0, 0, null); dispose() }
        }
    }

    /** [text]'s first lines on a white page, wrapped to its width. */
    fun textPage(text: String): BufferedImage {
        val image = BufferedImage(WIDTH, TEXT_HEIGHT, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.color = Color.WHITE
            g.fillRect(0, 0, WIDTH, TEXT_HEIGHT)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 15)
            g.color = Color(0x2b2b2b)
            val metrics = g.fontMetrics
            val lineHeight = metrics.height + 3
            val maxWidth = WIDTH - 2 * MARGIN
            var y = MARGIN + metrics.ascent
            outer@ for (paragraph in text.lines()) {
                var line = StringBuilder()
                for (word in paragraph.split(' ').filter { it.isNotEmpty() }) {
                    val longer = if (line.isEmpty()) word else "$line $word"
                    if (metrics.stringWidth(longer) <= maxWidth) {
                        line = StringBuilder(longer)
                        continue
                    }
                    if (line.isNotEmpty()) {
                        if (y > TEXT_HEIGHT - MARGIN) break@outer
                        g.drawString(line.toString(), MARGIN, y)
                        y += lineHeight
                    }
                    line = StringBuilder(fit(word, metrics, maxWidth))
                }
                if (line.isNotEmpty()) {
                    if (y > TEXT_HEIGHT - MARGIN) break
                    g.drawString(line.toString(), MARGIN, y)
                    y += lineHeight
                }
            }
            g.color = Color(0xd0d0d0)
            g.drawRect(0, 0, WIDTH - 1, TEXT_HEIGHT - 1)
        } finally {
            g.dispose()
        }
        return image
    }

    /** A word longer than the page is wide, cut to fit. */
    private fun fit(word: String, metrics: java.awt.FontMetrics, maxWidth: Int): String {
        var end = word.length
        while (end > 1 && metrics.stringWidth(word.substring(0, end)) > maxWidth) end--
        return word.substring(0, end)
    }

    private fun write(image: BufferedImage, target: Path) {
        Files.createDirectories(target.parent)
        val temp = Files.createTempFile(target.parent, "doc", ".tmp")
        try {
            val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
            ImageIO.createImageOutputStream(temp.toFile()).use { stream ->
                writer.output = stream
                val param = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = 0.82f }
                writer.write(null, IIOImage(image, null, null), param)
            }
            writer.dispose()
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            cache.added(target)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    companion object {
        /** Thumbnails are made [WIDTH] pixels wide; the core's image route scales them to what a screen asks. */
        const val WIDTH = 320
        const val TEXT_HEIGHT = 440
        const val MARGIN = 18
        const val PDF_TIMEOUT_MILLIS = 20_000L

        /** Raise when the drawing changes: every thumbnail is then made again. */
        const val VERSION = 1
        const val DEFAULT_CACHE_BYTES = 256L shl 20
    }
}
