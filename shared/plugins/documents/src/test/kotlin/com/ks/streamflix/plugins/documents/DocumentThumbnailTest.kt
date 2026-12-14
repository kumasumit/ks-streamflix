package com.ks.streamflix.plugins.documents

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.ItemList
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.server.TestServer
import com.ks.utility.file.FileEngineError
import com.ks.utility.file.FileResult
import com.ks.utility.file.FileType
import com.ks.utility.file.pdf.PdfDocument
import com.ks.utility.file.pdf.PdfEngine
import com.ks.utility.file.pdf.PdfFailureReason
import com.ks.utility.file.pdf.PdfLimits
import com.ks.utility.file.pdf.PdfPageImage
import com.ks.utility.file.pdf.PdfPageSize
import com.ks.utility.file.pdf.PdfRenderer
import com.ks.utility.file.pdf.PdfSource
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** First-page and text thumbnails, served by item id through the core's image route. */
class DocumentThumbnailTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)

    private fun library(s: TestServer, folder: Path, plugin: DocumentsPlugin): Library = runBlocking {
        s.server.ensureLibrary("Docs", LibraryKind.DOCUMENTS, folder.toString()).also {
            s.server.libraries.scan(it.id)
            plugin.index.await()
        }
    }

    private fun TestServer.itemId(library: Library, name: String): Long =
        send("${ApiV1.ITEMS}?library=${library.id}").body().decode<ItemList>().items.first { "${it.title}.${it.container}" == name }.id

    private fun TestServer.poster(id: Long, width: Int = 160) = bytes("${ApiV1.ITEMS}/$id/image/poster?width=$width")

    private fun image(bytes: ByteArray): BufferedImage = ImageIO.read(ByteArrayInputStream(bytes))

    /** Drawing text needs a font: a bare Linux machine has none (macOS and Windows always do). */
    private fun fonts(): Boolean = runCatching {
        java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.isNotEmpty() &&
            Thumbnails(Files.createTempDirectory("sf-fonts"), 1L shl 20, System::currentTimeMillis).textPage("x").width > 0
    }.getOrDefault(false)

    private fun isJpeg(bytes: ByteArray) = bytes.size > 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()

    /** Whether any pixel is clearly dark: text on a white page. */
    private fun hasText(image: BufferedImage) = (0 until image.height).any { y -> (0 until image.width).any { x -> (image.getRGB(x, y) and 0xff) < 100 } }

    private fun hasRed(image: BufferedImage) = (0 until image.height).any { y ->
        (0 until image.width).any { x -> image.getRGB(x, y).let { ((it shr 16) and 0xff) > 200 && ((it shr 8) and 0xff) < 80 && (it and 0xff) < 80 } }
    }

    private val folder = mapOf(
        "notes.txt" to TestDocuments.text("The quarterly budget review mentions zebra stripes.\nSecond line of the note.\n\nA third paragraph with several words in it."),
        "Annual Report.docx" to TestDocuments.docx("Annual report", "Revenue grew because of pineapple exports."),
        "Sheet.xlsx" to TestDocuments.xlsx("Groceries", "Mangoes", "Lentils"),
        "table.csv" to TestDocuments.text("city,population\nPune,7400000\n"),
        "hindi.txt" to TestDocuments.text("नमस्ते दुनिया, यह एक परीक्षण दस्तावेज़ है।"),
        "old.doc" to TestDocuments.oldDoc(),
        "empty.txt" to ByteArray(0),
        "broken.docx" to byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3, 4),
        "image.bin" to ByteArray(300) { it.toByte() },
    )

    // issue: SF-077
    @Test fun textDocumentsGetAThumbnailOfTheirFirstLinesServedByItemId() {
        if (!fonts()) return println("skipped: no fonts on this computer")
        val plugin = DocumentsPlugin()
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val library = library(s, TestDocuments.folder(Files.createTempDirectory("sf-docs"), folder), plugin)
            for (name in listOf("notes.txt", "Annual Report.docx", "Sheet.xlsx", "table.csv", "hindi.txt")) {
                val r = s.poster(s.itemId(library, name))
                assertEquals(200, r.statusCode(), name)
                assertTrue(isJpeg(r.body()), name)
                val picture = image(r.body())
                assertEquals(160, picture.width, name)
                assertTrue(picture.height > picture.width, "a page is taller than wide: $name")
                assertTrue(hasText(picture), "$name has text drawn")
            }
            // A bigger screen asks for a bigger picture of the same page.
            assertEquals(320, image(s.poster(s.itemId(library, "notes.txt"), 320).body()).width)
            // Files with nothing to draw have no thumbnail: the client shows its own icon.
            for (name in listOf("old.doc", "empty.txt", "broken.docx", "image.bin")) {
                assertEquals(404, s.poster(s.itemId(library, name)).statusCode(), name)
            }
            // Only by item id: a path is not an item.
            assertEquals(404, s.send("${ApiV1.ITEMS}/../../etc/passwd/image/poster").statusCode())
        }
    }

    // issue: SF-077
    @Test fun aPdfGetsItsFirstPageFromTheComputersOwnRenderer() {
        if (!PdfEngine.desktop().isAvailable) return println("skipped: no PDF renderer on this computer")
        val plugin = DocumentsPlugin()
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val library = library(s, TestDocuments.folder(Files.createTempDirectory("sf-docs"), mapOf("scan.pdf" to TestDocuments.pdf())), plugin)
            val r = s.poster(s.itemId(library, "scan.pdf"), 160)
            assertEquals(200, r.statusCode())
            assertTrue(isJpeg(r.body()))
            val page = image(r.body())
            assertEquals(160, page.width)
            assertTrue(hasRed(page), "the red square of the page is there")
        }
    }

    // issue: SF-077
    @Test fun brokenAndHostilePdfsHaveNoThumbnailAndNeverBreakTheScan() {
        val plugin = DocumentsPlugin()
        TestServer(plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val good = TestDocuments.pdf()
            val library = library(
                s,
                TestDocuments.folder(
                    Files.createTempDirectory("sf-docs"),
                    mapOf(
                        "garbage.pdf" to ByteArray(2000) { (it * 7).toByte() },
                        "header-only.pdf" to TestDocuments.text("%PDF-1.7\n"),
                        "truncated.pdf" to good.copyOf(good.size / 2),
                        "empty.pdf" to ByteArray(0),
                        "text.txt" to TestDocuments.text("still fine"),
                    ),
                ),
                plugin,
            )
            for (name in listOf("garbage.pdf", "header-only.pdf", "empty.pdf")) assertEquals(404, s.poster(s.itemId(library, name)).statusCode(), name)
            // A truncated PDF is repaired by one OS and refused by another: a picture or nothing, never an error.
            assertTrue(s.poster(s.itemId(library, "truncated.pdf")).statusCode() in setOf(200, 404))
            assertEquals(200, s.poster(s.itemId(library, "text.txt")).statusCode())
        }
    }

    /** Counts what the plugin asks of the renderer. */
    private class FakePdf(val fails: Boolean = false) : PdfRenderer {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        override val platform = "fake"
        override val isAvailable = true

        override fun open(source: PdfSource, limits: PdfLimits): FileResult<PdfDocument> {
            opened.incrementAndGet()
            if (fails) return FileResult.Failure(FileEngineError.PdfFailure(PdfFailureReason.PASSWORD_PROTECTED, "locked"))
            return FileResult.Success(object : PdfDocument {
                override val pageCount = 1
                override fun pageSize(index: Int) = PdfPageSize(100f, 100f)
                override fun renderPage(index: Int, targetWidthPx: Int): FileResult<PdfPageImage> {
                    val img = BufferedImage(targetWidthPx, targetWidthPx, BufferedImage.TYPE_INT_RGB)
                    val png = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
                    return FileResult.Success(PdfPageImage(targetWidthPx, targetWidthPx, png))
                }
                override fun close() { closed.incrementAndGet() }
            })
        }
    }

    // issue: SF-077
    @Test fun eachPdfIsOpenedOnceAndClosedAtOnceAndAFailureIsNotTriedAgain() {
        val ok = FakePdf()
        val locked = FakePdf(fails = true)
        for ((fake, expected) in listOf(ok to 200, locked to 404)) {
            val plugin = DocumentsPlugin(pdf = { fake })
            TestServer(plugins = listOf(plugin)).use { s ->
                s.setupOwner()
                val library = library(s, TestDocuments.folder(Files.createTempDirectory("sf-docs"), mapOf("a.pdf" to TestDocuments.pdf())), plugin)
                val id = s.itemId(library, "a.pdf")
                repeat(3) { assertEquals(expected, s.poster(id).statusCode()) }
                // At the scan, and never again: the thumbnail is kept, or the failure is.
                assertEquals(1, fake.opened.get())
                assertEquals(fake.opened.get() - if (fake === locked) 1 else 0, fake.closed.get())
            }
        }
    }

    // issue: SF-077
    @Test fun aThumbnailThatWasRemovedFromTheCacheIsMadeAgainWhenAsked() {
        if (!fonts()) return println("skipped: no fonts on this computer")
        val dataDir = Files.createTempDirectory("sf-data")
        val plugin = DocumentsPlugin()
        TestServer(dataDir = dataDir, plugins = listOf(plugin)).use { s ->
            s.setupOwner()
            val library = library(s, TestDocuments.folder(Files.createTempDirectory("sf-docs"), folder), plugin)
            val id = s.itemId(library, "notes.txt")
            assertEquals(200, s.poster(id).statusCode())
            val cached = Files.walk(dataDir).use { it.filter { p -> p.toString().contains("thumbnails") && p.toString().endsWith(".jpg") }.toList() }
            assertTrue(cached.size >= 5, "one per document with text: ${cached.size}")
            cached.forEach(Files::delete)
            // The resized copy is the core's own cache; ask for a width not asked before.
            assertEquals(200, s.poster(id, 480).statusCode())
            assertTrue(Files.walk(dataDir).use { it.anyMatch { p -> p.toString().contains("thumbnails") && p.toString().endsWith(".jpg") } })
        }
    }

    // issue: SF-077
    @Test fun theThumbnailFolderStaysUnderItsLimit() {
        if (!fonts()) return println("skipped: no fonts on this computer")
        val dir = Files.createTempDirectory("sf-thumbs")
        val cap = 60_000L
        val thumbnails = Thumbnails(dir, cap, System::currentTimeMillis)
        var made = 0
        repeat(40) { i ->
            val target = thumbnails.path(i.toLong(), 100, 1)
            if (thumbnails.make(Path.of("unused"), FileType.TXT, "Line $i of a document\nwith words to draw", target)) made++
        }
        assertEquals(40, made)
        val size = Files.walk(dir).use { it.filter { p -> p.toString().endsWith(".jpg") }.mapToLong { p -> Files.size(p) }.sum() }
        assertTrue(size <= cap, "$size bytes under $cap")
        assertTrue(size > 0)
    }

    // issue: SF-077
    @Test fun aWordTooLongForThePageAndALotOfTextStillDraw() {
        if (!fonts()) return println("skipped: no fonts on this computer")
        val thumbnails = Thumbnails(Files.createTempDirectory("sf-thumbs"), 1L shl 20, System::currentTimeMillis)
        val page = thumbnails.textPage("x".repeat(500) + "\n" + (1..400).joinToString(" ") { "word$it" })
        assertEquals(Thumbnails.WIDTH, page.width)
        assertEquals(Thumbnails.TEXT_HEIGHT, page.height)
        assertNotNull(page)
    }
}
