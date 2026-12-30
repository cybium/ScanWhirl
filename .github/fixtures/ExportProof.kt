package com.scanwhirl.app.proof

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import com.scanwhirl.app.store.ScanRepository
import java.io.File
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.xml.sax.SAXException
import kotlin.math.abs

/** Post-recognition export proof on an emulator whose network is disabled by the test host. */
class ExportProof {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val expectedText = listOf(
        listOf("Field notes: café & <cedar>", "0042"),
        listOf("नमूना: \"River\" > 'Stone'", "42")
    )
    private val pageWidths = listOf(320, 360)
    private val pageColors = listOf(Color.CYAN, Color.YELLOW)

    @Test
    fun inspect() {
        val output = File(context.cacheDir, "export-proof")
        check(output.isDirectory || output.mkdirs()) { "Could not create export proof directory" }
        val report = File(output, "report.txt")
        report.writeText("POST-RECOGNITION OFFICE EXPORTS\n")
        assertEquals(
            "The test host must enable airplane mode and disable network transports",
            1, Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0)
        )
        report.appendText("AIRPLANE_MODE 1\n")

        val repository = ScanRepository(context)
        val inputs = mutableListOf<File>()
        val saved = try {
            pageWidths.forEachIndexed { index, width ->
                val file = File.createTempFile("export-proof-", ".jpg", context.cacheDir)
                inputs += file
                val bitmap = Bitmap.createBitmap(width, PAGE_HEIGHT, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(pageColors[index])
                    file.outputStream().use {
                        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "Could not encode page" }
                    }
                } finally {
                    bitmap.recycle()
                }
            }
            runBlocking { repository.saveScan(inputs.map { Uri.fromFile(it) }, null, "Office export proof") }
        } finally {
            inputs.forEach { it.delete() }
        }

        try {
            assertEquals("saved page count", expectedText.size, saved.pageFiles.size)
            // Supply the exact page text in the repository's OCR store; no model or OCR timing is
            // part of this proof. This exercises Excel's all-text path (not table detection).
            val ocr = saved.pageFiles.mapIndexed { index, page ->
                page.name to expectedText[index].joinToString("\n")
            }.toMap()
            assertEquals("seeded OCR", ocr, repository.updateOcrPages(saved.id, ocr))
            val original = checkNotNull(repository.getDocument(saved.id))
            val originalPdf = original.pdfFile.readBytes()
            assertTrue(
                "saved source PDF is missing its header",
                originalPdf.size > 5 && originalPdf.decodeToString(0, 5) == "%PDF-"
            )
            val originalPages = original.pageFiles.map { it.readBytes() }

            fun verifyOriginal(format: String) {
                val reopened = checkNotNull(repository.getDocument(saved.id)) { "$format lost the original" }
                assertEquals("$format changed document title", original.name, reopened.name)
                assertEquals("$format changed source revision", original.revision, reopened.revision)
                assertEquals("$format changed page files or order", original.pageFiles, reopened.pageFiles)
                assertArrayEquals("$format rewrote the PDF", originalPdf, reopened.pdfFile.readBytes())
                reopened.pageFiles.forEachIndexed { index, page ->
                    assertArrayEquals("$format rewrote source page ${index + 1}", originalPages[index], page.readBytes())
                }
                assertEquals("$format changed stored OCR", ocr, repository.ocrDoc(saved.id))
            }

            val word = File(output, "sample.docx")
            assertEquals(word, runBlocking {
                repository.exportWord(saved.id, word, includePictures = true) { unread ->
                    assertTrue("Word reported unread pages: $unread", unread.isEmpty())
                }
            })
            inspectWord(word)
            verifyOriginal("Word")
            report.appendText("PASS WORD ${word.name} ${word.length()} bytes; original unchanged\n")

            val excel = File(output, "sample.xlsx")
            val workbook = runBlocking { repository.exportExcel(saved.id, excel, tablesOnly = false) }
            assertEquals(excel, workbook.file)
            assertEquals(expectedText.size, workbook.totalPages)
            assertEquals(0, workbook.tablePages)
            assertTrue("Excel reported unread pages: ${workbook.unreadPages}", workbook.unreadPages.isEmpty())
            inspectExcel(excel)
            verifyOriginal("Excel")
            report.appendText("PASS EXCEL ${excel.name} ${excel.length()} bytes; original unchanged\n")

            val powerPoint = File(output, "sample.pptx")
            assertEquals(powerPoint, runBlocking { repository.exportPowerPoint(saved.id, powerPoint) })
            inspectPowerPoint(powerPoint)
            verifyOriginal("PowerPoint")
            report.appendText("PASS POWERPOINT ${powerPoint.name} ${powerPoint.length()} bytes; original unchanged\n")
        } finally {
            repository.deleteDocument(saved.id)
        }
        report.appendText("FINISHED\n")
    }

    private fun inspectWord(file: File) {
        val parts = readPackage(file, "word/document.xml", "wordprocessingml.document")
        val document = parts.xml("word/document.xml")
        val content = document.elements(WORD_NS, "*")
            .filter { it.localName == "t" || it.localName == "br" }
            .map { it.localName to it.textContent }
        assertEquals(
            "Word text and page break in document order",
            expectedText[0].map { "t" to it } + ("br" to "") + expectedText[1].map { "t" to it },
            content
        )
        assertEquals("page", document.elements(WORD_NS, "br").single().getAttributeNS(WORD_NS, "type"))
        val images = document.elements(DRAWING_NS, "blip")
        assertEquals(pageWidths.size, images.size)
        val rels = parts.xml("word/_rels/document.xml.rels")
        pageWidths.indices.forEach { index ->
            val target = String.format(Locale.ROOT, "media/page_%03d.jpg", index)
            assertEquals(rels.relationship("image", target), images[index].getAttributeNS(OFFICE_REL_NS, "embed"))
            verifyJpeg(parts, "word/$target", index)
        }
    }

    private fun inspectExcel(file: File) {
        val parts = readPackage(file, "xl/workbook.xml", "spreadsheetml.sheet")
        val sheets = parts.xml("xl/workbook.xml").elements(SHEET_NS, "sheet")
        assertEquals(listOf("Page 1", "Page 2"), sheets.map { it.getAttribute("name") })
        val rels = parts.xml("xl/_rels/workbook.xml.rels")
        rels.relationship("styles", "styles.xml")
        assertEquals("styleSheet", parts.xml("xl/styles.xml").localName)
        sheets.forEachIndexed { index, sheet ->
            val target = "worksheets/sheet${index + 1}.xml"
            assertEquals(rels.relationship("worksheet", target), sheet.getAttributeNS(OFFICE_REL_NS, "id"))
            val cells = parts.xml("xl/$target").elements(SHEET_NS, "c")
            val actual = cells.map { cell ->
                val type = cell.getAttribute("t")
                val valueTag = if (type == "inlineStr") "t" else "v"
                Triple(cell.getAttribute("r"), type, cell.elements(SHEET_NS, valueTag).single().textContent)
            }
            val expected = listOf(
                Triple("A1", "inlineStr", expectedText[index][0]),
                Triple("A2", if (index == 0) "inlineStr" else "", expectedText[index][1])
            )
            assertEquals("Excel cells on sheet ${index + 1}", expected, actual)
        }
    }

    private fun inspectPowerPoint(file: File) {
        val parts = readPackage(file, "ppt/presentation.xml", "presentationml.presentation")
        val slides = parts.xml("ppt/presentation.xml").elements(PRESENTATION_NS, "sldId")
        assertEquals(expectedText.size, slides.size)
        val rels = parts.xml("ppt/_rels/presentation.xml.rels")
        slides.forEachIndexed { index, slide ->
            val number = index + 1
            assertEquals(rels.relationship("slide", "slides/slide$number.xml"), slide.getAttributeNS(OFFICE_REL_NS, "id"))
            val slideXml = parts.xml("ppt/slides/slide$number.xml")
            val image = slideXml.elements(PRESENTATION_NS, "pic").single().elements(DRAWING_NS, "blip").single()
            val slideRels = parts.xml("ppt/slides/_rels/slide$number.xml.rels")
            val imageTarget = "media/image$number.jpeg"
            assertEquals(slideRels.relationship("image", "../$imageTarget"), image.getAttributeNS(OFFICE_REL_NS, "embed"))
            verifyJpeg(parts, "ppt/$imageTarget", index)
            slideRels.relationship("notesSlide", "../notesSlides/notesSlide$number.xml")
            val notes = parts.xml("ppt/notesSlides/notesSlide$number.xml")
            assertEquals("speaker notes for slide $number", expectedText[index], notes.elements(DRAWING_NS, "t").map { it.textContent })
            parts.xml("ppt/notesSlides/_rels/notesSlide$number.xml.rels")
                .relationship("slide", "../slides/slide$number.xml")
        }
    }

    private fun readPackage(file: File, mainPart: String, officeType: String): Map<String, ByteArray> {
        assertTrue("${file.name} was not produced", file.isFile && file.length() > 0)
        val parts = ZipFile(file).use { zip ->
            val entries = zip.entries().toList().filterNot { it.isDirectory }
            assertEquals("duplicate ZIP parts in ${file.name}", entries.size, entries.map { it.name }.distinct().size)
            entries.associate { entry ->
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                assertEquals("uncompressed size of ${entry.name}", entry.size, bytes.size.toLong())
                assertEquals("CRC of ${entry.name}", entry.crc, CRC32().apply { update(bytes) }.value)
                entry.name to bytes
            }
        }
        assertTrue("missing main part $mainPart", mainPart in parts)
        val mainType = parts.xml("[Content_Types].xml").elements(CONTENT_TYPES_NS, "Override")
            .single { it.getAttribute("PartName") == "/$mainPart" }
        assertEquals(
            "content type for $mainPart",
            "application/vnd.openxmlformats-officedocument.$officeType.main+xml",
            mainType.getAttribute("ContentType")
        )
        parts.xml("_rels/.rels").relationship("officeDocument", mainPart)
        return parts
    }

    private fun Map<String, ByteArray>.part(name: String): ByteArray =
        checkNotNull(this[name]) { "Missing OOXML part: $name" }

    private fun Map<String, ByteArray>.xml(name: String): Element {
        val builder = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw SAXException("External entity in $name") }
        return part(name).inputStream().use { builder.parse(it).documentElement }
    }

    private fun Element.relationship(kind: String, target: String): String =
        elements(PACKAGE_REL_NS, "Relationship").single {
            it.getAttribute("Type") == "$OFFICE_REL_NS/$kind" && it.getAttribute("Target") == target
        }.getAttribute("Id").also { assertTrue("missing relationship ID for $target", it.isNotBlank()) }

    private fun Element.elements(namespace: String, name: String): List<Element> {
        val nodes = getElementsByTagNameNS(namespace, name)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun verifyJpeg(parts: Map<String, ByteArray>, name: String, pageIndex: Int) {
        val bytes = parts.part(name)
        val image = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "Unreadable image: $name" }
        try {
            assertEquals("$name page width", pageWidths[pageIndex], image.width)
            assertEquals("$name page height", PAGE_HEIGHT, image.height)
            val pixel = image.getPixel(image.width / 2, image.height / 2)
            val expected = pageColors[pageIndex]
            // The page is JPEG-encoded twice, so allow small channel differences.
            assertTrue(
                "$name does not match the source page color",
                abs(Color.red(pixel) - Color.red(expected)) <= 8 &&
                    abs(Color.green(pixel) - Color.green(expected)) <= 8 &&
                    abs(Color.blue(pixel) - Color.blue(expected)) <= 8
            )
        } finally {
            image.recycle()
        }
    }

    private companion object {
        const val PAGE_HEIGHT = 420
        const val WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        const val SHEET_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        const val PRESENTATION_NS = "http://schemas.openxmlformats.org/presentationml/2006/main"
        const val DRAWING_NS = "http://schemas.openxmlformats.org/drawingml/2006/main"
        const val PACKAGE_REL_NS = "http://schemas.openxmlformats.org/package/2006/relationships"
        const val OFFICE_REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        const val CONTENT_TYPES_NS = "http://schemas.openxmlformats.org/package/2006/content-types"
    }
}
