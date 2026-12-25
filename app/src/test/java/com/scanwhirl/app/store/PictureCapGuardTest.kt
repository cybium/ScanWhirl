package com.scanwhirl.app.store

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.util.ImportFixtures
import com.scanwhirl.app.util.PdfPageRenderer
import com.scanwhirl.app.util.PdfVerifier
import com.scanwhirl.app.util.PrivacySweep
import com.scanwhirl.app.util.Sha256
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.util.UUID

/** Failure policy on the real repository. The JVM render seam only simulates a mounted page. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PictureCapGuardTest {
    @get:Rule val temp = TemporaryFolder()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)
    private val request = PictureCapReview.Request(1, 1, 50_000)
    private val renderer = PdfPageRenderer.rendererFactory

    @Before fun before() {
        PdfPageRenderer.rendererFactory = {
            object : PdfPageRenderer.Renderer {
                override val pageCount = 1
                override fun openPage(index: Int): PdfPageRenderer.Page = object : PdfPageRenderer.Page {
                    override val width = 120
                    override val height = 80
                    override fun render(bitmap: Bitmap, transform: Matrix, mode: Int) = bitmap.eraseColor(Color.WHITE)
                    override fun close() = Unit
                }
                override fun close() = Unit
            }
        }
    }

    @After fun after() {
        PdfPageRenderer.rendererFactory = renderer
        OpFaults.reset()
    }

    @Test fun `a valid same length same timestamp source rewrite refuses after inspection`() = runBlocking {
        val source = committed()
        val review = prepare(source)
        try {
            review.renderPage(1)
            val before = Sha256.of(source.pdfFile)
            val mtime = source.pdfFile.lastModified()
            val bytes = source.pdfFile.readBytes()
            replacePdfComment(source.pdfFile)
            assertTrue(source.pdfFile.setLastModified(mtime))
            assertEquals(source.revision, repo.getDocument(source.id)?.revision)
            assertEquals(bytes.size.toLong(), source.pdfFile.length())
            assertNotEquals(before, Sha256.of(source.pdfFile))
            PdfVerifier.verify(source.pdfFile, expectedImages = source.pageFiles)

            expectRefusal(PictureCapReview.Rejection.CHANGED_SOURCE) { review.save("Must not publish") }
            assertNull(review.observedCommit())
            assertEquals(listOf(source.id), repo.listDocuments().map { it.id })
        } finally {
            assertTrue(review.cancel())
        }
    }

    @Test fun `final rename guard refuses a staged PDF replaced after initial verification`() = runBlocking {
        val source = committed()
        val original = Sha256.of(source.pdfFile)
        val review = prepare(source)
        try {
            review.renderPage(1)
            OpFaults.hook = { step ->
                if (step == "op:before_rename") {
                    val staged = OpStaging.root(app.filesDir).listFiles().orEmpty()
                        .map { File(it, "scan.pdf") }.single { it.isFile }
                    val previous = staged.length()
                    val changed = Sha256.of(staged)
                    replacePdfComment(staged)
                    PdfVerifier.verify(staged, expectedPages = 1)
                    assertEquals(previous, staged.length())
                    assertNotEquals(changed, Sha256.of(staged))
                }
            }
            expectRefusal(PictureCapReview.Rejection.CHANGED_PREVIEW) { review.save("Must not publish") }
            assertNull(review.observedCommit())
            assertEquals(original, Sha256.of(source.pdfFile))
            assertEquals(listOf(source.id), repo.listDocuments().map { it.id })
            assertFalse(OpStaging.root(app.filesDir).listFiles().orEmpty().any { it.isDirectory })
        } finally {
            assertTrue(review.cancel())
        }
    }

    @Test fun `write fault after rename reconciles the copy and does not replay`() = runBlocking {
        val source = committed()
        val original = Sha256.of(source.pdfFile)
        val review = prepare(source)
        try {
            review.renderPage(1)
            OpFaults.hook = { step -> if (step == "op:after_rename") throw IOException("fictional lost receipt") }
            val saved = review.save("Fictional checked copy") as PictureCapReview.Save.Saved
            assertNotEquals(source.id, saved.document.id)
            assertEquals(review.preview.sha256, Sha256.of(saved.document.pdfFile))
            assertEquals(saved.document.id, (review.observedCommit() as PictureCapReview.Save.Saved).document.id)
            expectRefusal(PictureCapReview.Rejection.CLOSED) { review.save("Never duplicate") }
            assertEquals(setOf(source.id, saved.document.id), repo.listDocuments().map { it.id }.toSet())
            assertEquals(original, Sha256.of(source.pdfFile))
        } finally {
            assertTrue(review.cancel())
        }
    }

    @Test fun `a damaged original geometry sidecar is refused without repair or publication`() = runBlocking {
        val source = committed()
        val dir = requireNotNull(source.pdfFile.parentFile)
        val geometry = File(dir, "page_sizes.txt").apply { writeText("fictional damaged geometry") }
        val before = dir.listFiles()!!.associate { it.name to Sha256.of(it) }
        expectRefusal(PictureCapReview.Rejection.UNAVAILABLE_SOURCE) { prepare(source) }
        assertTrue(geometry.isFile)
        assertEquals(before, dir.listFiles()!!.associate { it.name to Sha256.of(it) })
        assertEquals(listOf(source.id), repo.listDocuments().map { it.id })
        assertTrue(File(app.cacheDir, "picture_cap_private").list().orEmpty().isEmpty())
    }

    @Test fun `owned cleanup leaves live and unrelated cache siblings alone`() = runBlocking {
        val source = committed()
        val review = prepare(source)
        val parent = File(app.cacheDir, "picture_cap_private")
        try {
            val live = parent.listFiles()!!.single()
            assertTrue(File(live, "checked.pdf").isFile)
            val orphan = File(parent, "review-" + UUID.randomUUID()).apply { assertTrue(mkdir()) }
            File(orphan, "fictitious leftover.txt").writeText("fake")
            val unrelated = File(parent, "not a review").apply { assertTrue(mkdir()) }
            PrivacySweep.run(app)
            assertFalse(orphan.exists())
            assertTrue(File(live, "checked.pdf").isFile)
            assertTrue(unrelated.isDirectory)
            assertTrue(review.cancel())
            assertFalse(live.exists())
            assertTrue(unrelated.isDirectory)
        } finally {
            assertTrue(review.cancel())
        }
    }

    private suspend fun committed(): ScanDocument {
        val image = temp.newFile("fictional-source.jpg")
        image.writeBytes(ImportFixtures.image(width = 700, height = 800))
        return repo.saveScan(listOf(Uri.fromFile(image)), null, "Fictional worksheet")
    }

    private suspend fun prepare(doc: ScanDocument) = PictureCapReview.prepare(repo, doc.id, doc.revision, request)

    private fun replacePdfComment(file: File) {
        val bytes = file.readBytes()
        assertEquals("%PDF-1.4\n%", bytes.copyOfRange(0, 10).toString(Charsets.US_ASCII))
        // Valid same-length PDF; only a high-bit comment byte changes, no xref/ink changes.
        bytes[10] = (bytes[10].toInt() xor 1).toByte()
        file.writeBytes(bytes)
    }

    private suspend fun expectRefusal(reason: PictureCapReview.Rejection, block: suspend () -> Any?) {
        try {
            block()
            fail("Expected " + reason)
        } catch (refused: PictureCapReview.Refused) {
            assertEquals(reason, refused.reason)
        }
    }
}
