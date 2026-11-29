package com.scanwhirl.app.util

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdfwriter.compress.CompressParameters
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Real PDFBox emissions of the modern object layouts: a compressed xref stream plus one or more
 * `/ObjStm` containers, protected with every standard-handler key length this app supports.
 *
 * PDFBox is a test-only fixture generator and oracle; the decryption under test is the app's own
 * offline [PdfDecryptor]. These fixtures deliberately exercise the parts a hand-built classic
 * table cannot: PNG-predicted xref rows, type-2 compressed-object entries, object-stream members
 * that carry decrypted strings, and an `/Encrypt` dictionary referenced from the xref stream.
 */
class PdfDecryptorModernLayoutTest {

    @get:Rule val tmp = TemporaryFolder()

    private val latin = Charsets.ISO_8859_1

    private data class Case(val name: String, val keyLength: Int, val preferAES: Boolean)

    private val cases = listOf(
        Case("rc4-40", 40, false),
        Case("rc4-128", 128, false),
        Case("aes-128", 128, true),
        Case("aes-256", 256, true)
    )

    private fun protectedPdf(
        file: File,
        keyLength: Int,
        preferAES: Boolean,
        label: String,
        access: AccessPermission = AccessPermission()
    ): ByteArray {
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 14f)
                stream.newLineAtOffset(50f, 700f)
                stream.showText(label)
                stream.endText()
            }
            val policy = StandardProtectionPolicy("owner-secret", "user-secret", access)
            policy.setEncryptionKeyLength(keyLength)
            policy.setPreferAES(preferAES)
            doc.protect(policy)
            doc.save(file, CompressParameters.DEFAULT_COMPRESSION)
        }
        return file.readBytes()
    }

    private fun assertPlain(plain: ByteArray, expectedText: String, label: String) {
        val out = File(tmp.root, "plain-${label}.pdf").apply { writeBytes(plain) }
        Loader.loadPDF(out).use { doc ->
            assertFalse("$label: output is still encrypted", doc.isEncrypted)
            assertEquals("$label: page count", 1, doc.numberOfPages)
            val text = org.apache.pdfbox.text.PDFTextStripper().getText(doc)
            assertTrue("$label: page text survived, was '$text'", text.contains(expectedText))
        }
    }

    @Test
    fun `compressed xref and object stream layouts open across standard revisions`() {
        for (case in cases) {
            val file = File(tmp.root, "modern-${case.name}.pdf")
            val bytes = protectedPdf(file, case.keyLength, case.preferAES, "MODERN-${case.name}")
            val raw = String(bytes, latin)
            assertTrue("${case.name}: fixture has an xref stream", raw.contains("/Type /XRef"))
            assertTrue("${case.name}: fixture has an object stream", raw.contains("/ObjStm"))

            val user = PdfDecryptor.decryptWithAccess(bytes, "user-secret")
            assertFalse("${case.name}: user is not owner", user.owner)
            assertPlain(user.plain, "MODERN-${case.name}", "user-${case.name}")

            val owner = PdfDecryptor.decryptWithAccess(bytes, "owner-secret")
            assertTrue("${case.name}: owner password is authenticated", owner.owner)
            assertPlain(owner.plain, "MODERN-${case.name}", "owner-${case.name}")

            assertThrows("${case.name}: wrong password must fail", PdfDecryptor.WrongPassword::class.java) {
                PdfDecryptor.decrypt(bytes, "not-the-password")
            }
        }
    }

    @Test
    fun `user permission bits survive the compressed layout`() {
        val access = AccessPermission().apply {
            setCanExtractContent(false)
            setCanPrint(false)
            setCanModify(false)
        }
        val file = File(tmp.root, "modern-restricted.pdf")
        val bytes = protectedPdf(file, 256, true, "MODERN-RESTRICTED", access)
        assertTrue(String(bytes, latin).contains("/ObjStm"))

        val user = PdfDecryptor.decryptWithAccess(bytes, "user-secret")
        assertFalse("restricted user is not owner", user.owner)
        assertEquals("extract bit is clear", 0, user.permissions and 0x10)
        assertEquals("print bit is clear", 0, user.permissions and 0x4)
        assertEquals("modify bit is clear", 0, user.permissions and 0x8)
        assertPlain(user.plain, "MODERN-RESTRICTED", "restricted")

        val owner = PdfDecryptor.decryptWithAccess(bytes, "owner-secret")
        assertTrue("owner is authenticated", owner.owner)
        assertPlain(owner.plain, "MODERN-RESTRICTED", "restricted-owner")
    }
}
