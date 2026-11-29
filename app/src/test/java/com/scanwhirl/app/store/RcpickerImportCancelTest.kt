package com.scanwhirl.app.store

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ScanRepository.ImportDecision
import com.scanwhirl.app.util.PdfImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import java.io.File
import java.io.InputStream

/**
 * RCPICKER: Cancel on the device-PDF picker must cancel the real import Job and publish
 * nothing. The audit (RELEASE-INVARIANT-AUDIT #8) found Cancel only set a UI Boolean, so the
 * PDF still landed in the ordinary Library after the person cancelled. These tests cancel at
 * every boundary the import crosses (before the copy, mid-copy, immediately before the rename)
 * and assert the three lies are impossible: no document, no leftover staging, no Library row.
 * The uncancelled control proves the fixture really reaches the publish rename.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], shadows = [RcpickerImportCancelTest.FlatRenderer::class, RcpickerImportCancelTest.FlatPage::class])
class RcpickerImportCancelTest {

    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    /** A small valid-looking PDF body; the renderer is shadowed so no parser runs. */
    private val pdfBytes: ByteArray =
        "%PDF-1.4\n".toByteArray(Charsets.US_ASCII) + ByteArray(300_000) { 0x20.toByte() }

    @Before
    fun setUp() {
        PdfImport.pageCountSeam = { 1 }
    }

    @After
    fun tearDown() {
        PdfImport.resetForTests()
        ScanRepository.resetTestSeams()
    }

    @Test
    fun `cancel before the copy starts leaves no document and no staging`() = runBlocking {
        val repo = ScanRepository(app)
        // Created before the coroutine so the fault can cancel it with no assignment race.
        val cancelled = Job()
        ScanRepository.importFault = { stage ->
            if (stage == ScanRepository.Companion.ImportStage.BEFORE_COPY) {
                assertTrue(
                    "the test reached the before-copy boundary",
                    stagingRoot().listFiles()?.isNotEmpty() == true
                )
                cancelled.cancel()
            }
        }
        launch(Dispatchers.IO + cancelled) {
            repo.importPdfAsScanPlanned(
                streamUri(StreamingInput(pdfBytes)),
                "Cancel before copy",
                onPlan = { ImportDecision.All }
            )
        }
        cancelled.join()
        assertTrue("the real job is cancelled", cancelled.isCancelled)
        assertNothingPublished(repo)
    }

    @Test
    fun `cancel mid-copy stops the copy and leaves no document and no staging`() = runBlocking {
        val repo = ScanRepository(app)
        val cancelled = Job()
        val uri = streamUri(
            StreamingInput(pdfBytes, cancelAfterReads = 3) { cancelled.cancel() }
        )
        async(Dispatchers.IO + cancelled) {
            repo.importPdfAsScanPlanned(uri, "Cancel mid-copy", onPlan = { ImportDecision.All })
        }
        cancelled.join()
        assertTrue("the real job is cancelled", cancelled.isCancelled)
        assertNothingPublished(repo)
    }

    @Test
    fun `cancel immediately before the rename publishes nothing`() = runBlocking {
        val repo = ScanRepository(app)
        val cancelled = Job()
        ScanRepository.importFault = { stage ->
            // The last reversible instant: the name is already resolved, only the
            // atomic rename is left.
            if (stage == ScanRepository.Companion.ImportStage.BEFORE_RENAME) {
                val staged = stagingRoot().listFiles()?.singleOrNull()
                assertTrue(
                    "the test reached the real last boundary with a full staged document",
                    staged != null && File(staged, "scan.pdf").isFile &&
                        File(staged, "meta.txt").isFile
                )
                cancelled.cancel()
            }
        }
        async(Dispatchers.IO + cancelled) {
            repo.importPdfAsScanPlanned(
                streamUri(StreamingInput(pdfBytes)),
                "Cancel at rename",
                onPlan = { ImportDecision.All }
            )
        }
        cancelled.join()
        assertTrue("the real job is cancelled", cancelled.isCancelled)
        assertNothingPublished(repo)
    }

    @Test
    fun `cancel after the rename keeps the committed document and reports it`() = runBlocking {
        val repo = ScanRepository(app)
        val cancelled = Job()
        val committed = java.util.concurrent.atomic.AtomicReference<ScanDocument?>(null)
        ScanRepository.importFault = { stage ->
            if (stage == ScanRepository.Companion.ImportStage.POST_RENAME) {
                // The rename has already happened; this is the user's Cancel landing
                // during the post-commit sync/load.
                cancelled.cancel()
            }
        }
        async(Dispatchers.IO + cancelled) {
            repo.importPdfAsScanPlanned(
                streamUri(StreamingInput(pdfBytes)),
                "Cancel after rename",
                onPlan = { ImportDecision.All },
                onCommitted = { committed.set(it) }
            )
        }
        cancelled.join()
        val doc = requireNotNull(committed.get()) {
            "the store must report the committed document after a post-rename cancel"
        }
        assertNotNull("the committed document is a real Library row", repo.getDocument(doc.id))
        assertEquals("exactly one Library row", 1, repo.listDocuments().size)
        assertTrue("no staging left behind", stagingRoot().listFiles().isNullOrEmpty())
    }

    @Test
    fun `an uncancelled import still publishes exactly one document`() = runBlocking {
        val repo = ScanRepository(app)
        val doc = repo.importPdfAsScanPlanned(
            streamUri(StreamingInput(pdfBytes)),
            "Control import",
            onPlan = { ImportDecision.All }
        )
        assertNotNull("the control fixture reaches the publish rename", doc)
        assertEquals("exactly one Library row", 1, repo.listDocuments().size)
        assertTrue("the staging folder is empty", stagingRoot().listFiles().isNullOrEmpty())
    }

    /** No document, no staging and no row after startup recovery would run. */
    private fun assertNothingPublished(repo: ScanRepository) {
        assertTrue("no Library row", repo.listDocuments(includeVaulted = true).isEmpty())
        assertTrue("no staging left behind", stagingRoot().listFiles().isNullOrEmpty())
        repo.recoverImports(now = System.currentTimeMillis() + ScanRepository.STALE_IMPORT_MS + 60_000)
        assertTrue(
            "startup recovery must never publish a cancelled import",
            repo.listDocuments(includeVaulted = true).isEmpty()
        )
    }

    private fun stagingRoot(): File = File(app.filesDir, "import_staging")

    private fun streamUri(stream: InputStream): Uri {
        val uri = Uri.parse("content://rcpicker.test/${System.nanoTime()}.pdf")
        shadowOf(app.contentResolver).registerInputStream(uri, stream)
        return uri
    }

    /** Fictional streamed provider; optionally cancels the importing job after N reads. */
    private class StreamingInput(
        private val bytes: ByteArray,
        private val cancelAfterReads: Int = -1,
        private val onRead: () -> Unit = {}
    ) : InputStream() {
        private var pos = 0
        private var reads = 0

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= bytes.size) return -1
            reads++
            if (reads == cancelAfterReads) onRead()
            val n = minOf(len, 8 * 1024, bytes.size - pos)
            System.arraycopy(bytes, pos, b, off, n)
            pos += n
            return n
        }
    }

    @Implements(PdfRenderer::class)
    class FlatRenderer {
        @Implementation fun __constructor__(fd: ParcelFileDescriptor) = Unit
        @Implementation fun getPageCount(): Int = 1
        @Implementation fun openPage(index: Int): PdfRenderer.Page =
            Shadow.newInstanceOf(PdfRenderer.Page::class.java)
        @Implementation fun close() = Unit
    }

    @Implements(PdfRenderer.Page::class)
    class FlatPage {
        @Implementation fun getWidth(): Int = 80
        @Implementation fun getHeight(): Int = 100
        @Implementation fun render(bitmap: Bitmap, clip: Rect?, matrix: Matrix?, mode: Int) {
            bitmap.eraseColor(Color.WHITE)
        }
        @Implementation fun close() = Unit
    }
}
