package com.ks.streamflix.client

import com.ks.streamflix.client.document.DocBlock
import com.ks.streamflix.client.document.DocumentView
import com.ks.streamflix.client.document.isLegacyOffice
import com.ks.streamflix.client.document.previewedInApp
import com.ks.streamflix.client.document.readDocumentView
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The Documents library's in-app reader (specs/plan-homehub.md, section 2): what each format shows, and that bad files fail safely. */
class DocumentViewTest {
    @Test fun markdownShowsHeadingsListsAndTables() {
        val md = "# Groceries\n\nWeekly list.\n\n- rice\n- dal\n\n| item | kg |\n|---|---|\n| rice | 5 |\n\n[site](https://example.com)\n"
        val view = assertIs<DocumentView.Blocks>(readDocumentView(md.toByteArray(), "list.md"))
        assertEquals(DocBlock.Heading(1, "Groceries"), view.blocks.first())
        assertTrue(DocBlock.Bullets(listOf("rice", "dal")) in view.blocks)
        val table = view.blocks.filterIsInstance<DocBlock.Table>().single()
        assertEquals(listOf("item", "kg"), table.headers)
        assertEquals(listOf(listOf("rice", "5")), table.rows)
        // A link is shown by its label; nothing is fetched.
        assertTrue(view.blocks.filterIsInstance<DocBlock.Paragraph>().any { "site" in it.text })
    }

    @Test fun plainTextShowsItsParagraphs() {
        val view = assertIs<DocumentView.Blocks>(readDocumentView("first line\nstill first\n\nsecond".toByteArray(), "notes.txt"))
        assertEquals(2, view.blocks.size)
    }

    @Test fun csvIsOneSheet() {
        val view = assertIs<DocumentView.Sheets>(readDocumentView("name,qty\n\"rice, basmati\",5\ndal,2\n".toByteArray(), "stock.csv"))
        val sheet = view.sheets.single()
        val cells = (sheet.headers + sheet.rows.flatten())
        assertTrue("rice, basmati" in cells && "dal" in cells, cells.toString())
    }

    @Test fun docxShowsItsText() {
        val docx = zip(
            "[Content_Types].xml" to """<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="xml" ContentType="application/xml"/></Types>""",
            "word/document.xml" to """<?xml version="1.0"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Hello from Word</w:t></w:r></w:p></w:body></w:document>""",
        )
        val view = assertIs<DocumentView.Blocks>(readDocumentView(docx, "letter.docx"))
        assertTrue(view.blocks.any { it is DocBlock.Paragraph && "Hello from Word" in it.text }, view.blocks.toString())
    }

    @Test fun oldOfficeFilesAreListedNotPreviewed() {
        val ole = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()) + ByteArray(504)
        assertEquals(DocumentView.Legacy, readDocumentView(ole, "old.doc"))
        assertTrue(isLegacyOffice("XLS") && isLegacyOffice("doc") && !isLegacyOffice("docx"))
    }

    @Test fun brokenAndHostileFilesFailSafely() {
        assertEquals(DocumentView.Broken, readDocumentView(ByteArray(300) { (it * 37).toByte() }, "broken.docx"))
        val xxe = zip(
            "[Content_Types].xml" to """<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>""",
            "word/document.xml" to """<?xml version="1.0"?><!DOCTYPE d [<!ENTITY x SYSTEM "file:///etc/passwd">]><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>&x;</w:t></w:r></w:p></w:body></w:document>""",
        )
        assertEquals(DocumentView.Broken, readDocumentView(xxe, "evil.docx"))
    }

    @Test fun pdfAndOtherFilesGoToTheSystemViewer() {
        assertFalse(previewedInApp("pdf"))
        assertFalse(previewedInApp("zip"))
        assertTrue(listOf("txt", "MD", "csv", "docx", "xlsx", "doc", "xls").all { previewedInApp(it) })
    }

    // issue: SF-073
    @Test fun wordAndExcelArePreviewedInTheAppOnEveryPlatform() {
        assertTrue(listOf("docx", "xlsx", "DOCX", "XLSX").all { previewedInApp(it) })
        assertTrue(listOf("txt", "md", "csv", "doc", "xls").all { previewedInApp(it) })
    }

    // issue: SF-073
    @Test fun noClientSourceReliesOnStaxWhichAndroidLacks() {
        val dirs = java.io.File("src").listFiles { f -> f.isDirectory && f.name.endsWith("Main") }.orEmpty()
        val offenders = dirs.flatMap { it.walkTopDown().filter { f -> f.isFile && f.extension == "kt" && "javax.xml.stream" in f.readText() }.toList() }
        assertTrue(dirs.isNotEmpty() && offenders.isEmpty(), "javax.xml.stream referenced in: $offenders")
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (name, text) -> z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() } }
    }.toByteArray()
}
