package com.ks.streamflix.plugins.documents

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Tiny documents the tests write themselves: valid, broken and hostile. Nothing here is a real person's file. */
internal object TestDocuments {
    fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private const val RELS_DOC = """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"""

    private const val RELS_SHEET = """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>"""

    /** A Word document with one paragraph per line of [paragraphs]. */
    fun docx(vararg paragraphs: String): ByteArray = zip(
        "_rels/.rels" to RELS_DOC,
        "word/document.xml" to """<?xml version="1.0" encoding="UTF-8"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>${paragraphs.joinToString("") { "<w:p><w:r><w:t>$it</w:t></w:r></w:p>" }}</w:body></w:document>""",
    )

    /** An Excel workbook with one sheet, [name], whose first column holds [cells]. */
    fun xlsx(name: String, vararg cells: String): ByteArray = zip(
        "_rels/.rels" to RELS_SHEET,
        "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="$name" sheetId="1" r:id="rId1"/></sheets></workbook>""",
        "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""",
        "xl/worksheets/sheet1.xml" to """<?xml version="1.0" encoding="UTF-8"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>${cells.mapIndexed { i, c -> """<row r="${i + 1}"><c r="A${i + 1}" t="inlineStr"><is><t>$c</t></is></c></row>""" }.joinToString("")}</sheetData></worksheet>""",
    )

    /** A one-page PDF with a big red square (and no text the engine could find). */
    fun pdf(): ByteArray {
        val content = "1 0 0 rg 20 20 160 160 re f"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R >>",
            "<< /Length ${content.length} >>\nstream\n$content\nendstream",
        )
        val out = ByteArrayOutputStream()
        fun write(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        write("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, body -> out.size().also { write("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = out.size()
        write("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { write("%010d 00000 n \n".format(it)) }
        write("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }

    /** A zip whose one XML entry inflates to [megabytes] MiB from a few KB: a zip bomb for DOCX. */
    fun bombDocx(megabytes: Int): ByteArray = zip(
        "_rels/.rels" to RELS_DOC,
        "word/document.xml" to "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body><w:p><w:r><w:t>" +
            "A".repeat(megabytes * 1024 * 1024) + "</w:t></w:r></w:p></w:body></w:document>",
    )

    /** What a DOCX can hold that must never be followed: an external entity. */
    fun xxeDocx(): ByteArray = zip(
        "_rels/.rels" to RELS_DOC,
        "word/document.xml" to "<?xml version=\"1.0\"?><!DOCTYPE d [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body><w:p><w:r><w:t>&x;</w:t></w:r></w:p></w:body></w:document>",
    )

    /** The files of the tests' main Documents folder (name to bytes). */
    fun folder(root: Path, files: Map<String, ByteArray>): Path {
        files.forEach { (name, bytes) ->
            val file = root.resolve(name)
            Files.createDirectories(file.parent)
            Files.write(file, bytes)
        }
        return root
    }

    fun text(s: String) = s.toByteArray(Charsets.UTF_8)

    /** An old binary Word file: the OLE2 signature and nothing else. */
    fun oldDoc(): ByteArray = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()) + ByteArray(600)
}
