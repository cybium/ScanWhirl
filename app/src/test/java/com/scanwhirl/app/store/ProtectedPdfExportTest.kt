package com.scanwhirl.app.store

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.util.PdfProtection
import com.scanwhirl.app.util.ShareUtils
import com.scanwhirl.app.util.awaitShareChooser
import com.scanwhirl.app.util.WorkIdle
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A protected PDF may leave only when the outgoing bytes are the encrypted PDF.
 * Reading the chooser URI itself proves the recipient receives ciphertext, not the
 * plaintext page JPEGs the reader uses.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ProtectedPdfExportTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)

    @Before fun resetProvider() {
        WorkIdle.install()
        val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        cache.isAccessible = true
        (cache.get(null) as MutableMap<*, *>).clear()
    }

    @After fun resetSeams() = WorkIdle.reset()

    private fun share(doc: com.scanwhirl.app.model.ScanDocument): Intent? {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        return try {
            ShareUtils.share(controller.get(), doc)
            WorkIdle.drain()
            shadowOf(controller.get()).nextStartedActivity
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @After fun tearDown() = Faults.resetAll()

    @Test
    fun `a locked document shares the verified encrypted pdf`() {
        val doc = requireNotNull(
            repo.getDocument(DocFixtures.locked(repo, app, password = "1234", pages = 2))
        )
        val chooser = share(doc)
        assertNotNull("the encrypted PDF is shareable", chooser)
        @Suppress("DEPRECATION")
        val send = chooser!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        @Suppress("DEPRECATION")
        val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        val outgoing = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

        assertArrayEquals("the recipient gets the stored encrypted PDF", doc.pdfFile.readBytes(), outgoing)
        assertFalse(
            "the plaintext page JPEG must never be the outgoing bytes",
            outgoing.contentEquals(doc.pageFiles.first().readBytes())
        )
        val copy = File(app.cacheDir, "export-proof-${System.nanoTime()}.pdf").apply { writeBytes(outgoing) }
        try {
            assertEquals(true, PdfProtection.isEncrypted(copy))
            assertTrue("the complete AESV3 envelope must travel", PdfEncryptionProof.verify(copy))
        } finally {
            copy.delete()
        }
    }

    @Test
    fun `a locked document with no pdf never falls back to plaintext pages`() {
        val doc = requireNotNull(
            repo.getDocument(DocFixtures.locked(repo, app, password = "1234", pages = 2))
        )
        assertTrue(doc.pdfFile.delete())
        val fresh = requireNotNull(repo.getDocument(doc.id))
        assertNull("no chooser and no page JPEG fallback", share(fresh))
    }

    /** Pre-1.2.0 wrote RC4 V2/R3 with the handler inline in the trailer. 1.3.0 shared it. */
    @Test
    fun `a real legacy rc4 lock still shares its verified encrypted bytes`() {
        val doc = requireNotNull(repo.getDocument(DocFixtures.saved(repo, app, pages = 1, name = "Legacy lock")))
        val plain = doc.pdfFile.readBytes()
        val encrypted = File(app.cacheDir, "legacy-${System.nanoTime()}.pdf")
        // Run the actual pre-1.3.0 writer (V2/R3/128, inline /Encrypt), not a patched trailer.
        LegacyRc4Encryptor.encrypt(doc.pdfFile, encrypted, "1234")
        assertFalse("the old writer produced real ciphertext", encrypted.readBytes().contentEquals(plain))
        encrypted.copyTo(doc.pdfFile, overwrite = true)
        encrypted.delete()
        com.scanwhirl.app.util.Durable.atomicWriteText(
            File(doc.pdfFile.parentFile, PdfProtection.LOCK_FILE), "legacy-record"
        )
        val locked = requireNotNull(repo.getDocument(doc.id))
        assertEquals(PdfProtection.State.LOCKED, repo.protectionState(locked.id))
        assertTrue("the real RC4 envelope is complete", PdfEncryptionProof.verify(locked.pdfFile))

        val chooser = share(locked)
        assertNotNull("a legacy lock is still a shareable protected PDF", chooser)
        @Suppress("DEPRECATION")
        val send = chooser!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        @Suppress("DEPRECATION")
        val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        val outgoing = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        assertArrayEquals(locked.pdfFile.readBytes(), outgoing)
        assertFalse(
            "the plaintext source page is not the outgoing bytes",
            outgoing.contentEquals(doc.pageFiles.first().readBytes())
        )
    }

    @Test
    fun `a fake encrypt token in a plain pdf is refused`() {
        val doc = requireNotNull(repo.getDocument(DocFixtures.saved(repo, app, pages = 1, name = "Fake lock")))
        patchTrailer(doc.pdfFile, " /Encrypt << >> ")
        com.scanwhirl.app.util.Durable.atomicWriteText(
            File(doc.pdfFile.parentFile, PdfProtection.LOCK_FILE), "fake-record"
        )
        val fake = requireNotNull(repo.getDocument(doc.id))
        assertTrue("the tail token alone looks encrypted", PdfProtection.isEncrypted(fake.pdfFile) == true)
        assertFalse("but it is not a complete envelope", PdfEncryptionProof.verify(fake.pdfFile))
        val decision = ExportAuthorization.authorize(
            fake, fake.revision, ExportAuthorization.Route.SHARE
        )
        assertTrue(decision is ExportAuthorization.Decision.Refused)
        assertEquals(
            ExportAuthorization.Refusal.UNVERIFIABLE,
            (decision as ExportAuthorization.Decision.Refused).reason
        )
    }

    private fun patchTrailer(pdf: File, addition: String) {
        val raw = String(pdf.readBytes(), Charsets.ISO_8859_1)
        val close = raw.indexOf(">>\nstartxref", raw.lastIndexOf("\ntrailer\n<<"))
        require(close > 0) { "fixture has a trailer" }
        pdf.writeBytes(
            (raw.substring(0, close) + addition + raw.substring(close)).toByteArray(Charsets.ISO_8859_1)
        )
    }

    @Test
    fun `a scratch encrypted pdf still needs an owned path`() {
        val doc = requireNotNull(
            repo.getDocument(DocFixtures.locked(repo, app, password = "1234", pages = 1))
        )
        val outside = File(app.cacheDir.parentFile, "outside-${System.nanoTime()}.pdf")
        outside.writeBytes(doc.pdfFile.readBytes())
        try {
            val decision = ExportAuthorization.authorizeFile(outside, ExportAuthorization.Route.SHARE)
            assertTrue(decision is ExportAuthorization.Decision.Refused)
        } finally {
            outside.delete()
        }
    }
}
