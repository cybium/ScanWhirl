package com.scanwhirl.app.ui.tools.form

import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.tools.CompressTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class FormPdfSizeCheckTest {
    @get:Rule val temp = TemporaryFolder()

    private fun fixture(file: File, size: Long): File =
        file.apply { RandomAccessFile(this, "rw").use { it.setLength(size) } }

    private fun doc(file: File, pages: List<File> = emptyList()) = ScanDocument(
        id = "fictional-form", name = "Practice application", createdAt = 0L,
        pageCount = pages.size, pdfFile = file, pageFiles = pages, cachedSize = 1L
    )

    @Test fun exactBoundaryIgnoresDisplayRoundingAndForeignSizes() {
        val page = fixture(temp.newFile("page.jpg"), 10L)
        val pdf = fixture(temp.newFile("saved.pdf"), 500_000L)
        val saved = doc(pdf, listOf(page))
        val same = checkNotNull(FormPdfSizeCheck.measure(saved))
        assertEquals(500_000L, same.bytes)
        assertTrue(same.fits(500_000L))
        assertTrue(same.canCompress)
        fixture(pdf, 500_001L)
        val over = checkNotNull(FormPdfSizeCheck.measure(saved))
        assertEquals(500_001L, over.bytes)
        assertFalse(over.fits(500_000L))
        assertEquals(500_001L, pdf.length())
        assertEquals(10L, page.length())
    }

    @Test fun missingEmptyAndProtectedAreNotMeasurements() {
        val page = fixture(temp.newFile("draft-page.jpg"), 10L)
        val missing = File(temp.root, "not-there.pdf")
        assertNull(FormPdfSizeCheck.measure(null))
        assertNull(FormPdfSizeCheck.measure(doc(missing, listOf(page))))
        val pdf = temp.newFile("committed.pdf")
        assertNull(FormPdfSizeCheck.measure(doc(pdf, listOf(page))))
        fixture(pdf, 7L)
        assertNull(FormPdfSizeCheck.measure(doc(pdf, listOf(page)).copy(isLocked = true)))
        assertNull(FormPdfSizeCheck.measure(doc(pdf, listOf(page)).copy(isVaulted = true)))
        assertEquals(7L, pdf.length())
    }

    @Test fun committedDigitalPdfCanBeMeasuredButNotPassedToRasterCompression() {
        val pdf = fixture(temp.newFile("digital.pdf"), 40L)
        val digital = doc(pdf).copy(contentKind = ContentKind.DIGITAL)
        assertEquals(FormPdfSizeCheck.Measured(40L, false), FormPdfSizeCheck.measure(digital))
        assertFalse(FormPdfSizeCheck.canOfferCompression(digital))
    }

    @Test fun decimalUnitsAndHindiDigitsShareExistingBoundary() {
        listOf("500 KB", "५०० KB", "५००\u202fKB", "500000 B", "500").forEach {
            assertEquals(CompressTarget.Result.Bytes(500_000L), FormPdfSizeCheck.parseLimit(it))
        }
        assertEquals(CompressTarget.Result.Bytes(1_250_000L), FormPdfSizeCheck.parseLimit("१.२५ MB"))
        // The older floating-point path can truncate these by one byte.
        assertEquals(CompressTarget.Result.Bytes(1_001L), FormPdfSizeCheck.parseLimit("1.001 KB"))
        assertEquals(CompressTarget.Result.Bytes(1_000_001L), FormPdfSizeCheck.parseLimit("1.000001 MB"))
        assertEquals(CompressTarget.Result.Bytes(1_001L), FormPdfSizeCheck.parseLimit("1001.9 B"))
        assertEquals(CompressTarget.Result.Blank, FormPdfSizeCheck.parseLimit(""))
        assertEquals(CompressTarget.Result.Zero, FormPdfSizeCheck.parseLimit("०"))
        assertEquals(CompressTarget.Result.Invalid, FormPdfSizeCheck.parseLimit("500 pages"))
        assertEquals(CompressTarget.Result.TooLarge, FormPdfSizeCheck.parseLimit("२१४७४८३६४९ B"))
    }
}
