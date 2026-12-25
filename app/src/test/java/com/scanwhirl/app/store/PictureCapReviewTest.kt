package com.scanwhirl.app.store

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.util.PdfPageRenderer
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.Sha256
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Actual repository plus review/save service, fictional inputs only. Desktop PDFBox is the raster
 * witness; Robolectric's renderer seam never stands in for a claim about Android PdfRenderer.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PictureCapReviewTest {

    @get:Rule val temp = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val repo get() = ScanRepository(app)
    private lateinit var originalRenderer: (android.os.ParcelFileDescriptor) -> PdfPageRenderer.Renderer

    @Before
    fun rememberRenderer() {
        originalRenderer = PdfPageRenderer.rendererFactory
    }

    @After
    fun restoreSeams() {
        PdfPageRenderer.rendererFactory = originalRenderer
        OpFaults.reset()
    }

    @Test
    fun `review the exact private pages and save one verified copy even with competing taps`() = runBlocking {
        val store = repo
        val original = savedFixture(store, pages = 12)
        val originalHashes = fingerprints(original)
        val oldIds = documentIds(store)
        val chosen = listOf(3, 4, 5)
        val source = proof(original.pdfFile.readBytes())
        assertEquals((1..12).toList(), source.map { it.number })
        val request = PictureCapReview.Request(3, 5, 300_000L)
        val review = PictureCapReview.prepare(store, original.id, original.revision, request)
        try {
            assertTrue(review.preview.fits)
            assertTrue(review.preview.actualBytes in 2L..request.maxBytes)
            assertEquals(oldIds, documentIds(store))
            val refused = runCatching { review.save("No inspection") }.exceptionOrNull()
            assertEquals(PictureCapReview.Rejection.NOT_INSPECTED, (refused as? PictureCapReview.Refused)?.reason)
            assertEquals(oldIds, documentIds(store))

            val witness = witnessPreview(review, chosen)
            assertEquals(chosen.map { source[it - 1].box }, witness.papers.map { it.box })
            assertEquals(oldIds, documentIds(store))

            val outcomes = coroutineScope {
                val first = async { runCatching { review.save("Fictional checked range") } }
                val second = async { runCatching { review.save("Fictional checked range") } }
                listOf(first.await(), second.await())
            }
            val saved = outcomes.mapNotNull { it.getOrNull() as? PictureCapReview.Save.Saved }.single()
            val refusal = outcomes.mapNotNull { it.exceptionOrNull() }.single()
            assertEquals(PictureCapReview.Rejection.CLOSED, (refusal as? PictureCapReview.Refused)?.reason)
            val reopened = requireNotNull(store.getDocument(saved.document.id))
            assertNotEquals(original.id, reopened.id)
            assertEquals("Fictional checked range", reopened.name)
            assertEquals(oldIds + reopened.id, documentIds(store))
            assertEquals(witness.bytes, saved.actualBytes)
            assertEquals(witness.hash, saved.sha256)
            assertEquals(witness.hash, Sha256.of(reopened.pdfFile))
            assertEquals(witness.bytes, reopened.pdfFile.length())
            assertEquals(witness.papers, proof(reopened.pdfFile.readBytes()))
            val observed = review.observedCommit() as PictureCapReview.Save.Saved
            assertEquals(reopened.id, observed.document.id)
            assertEquals(oldIds + reopened.id, documentIds(store))
            assertWorkspacesEmpty(app)
            assertEquals(originalHashes, fingerprints(original))

            // Exercise the real automatic PDF refresh with an actual complete OCR sidecar. An
            // ordinary control must change under the same setting; do not merely turn OCR off.
            Prefs.setMakeSearchable(app, true)
            assertTrue(Prefs.makeSearchable(app))
            DocFixtures.withOcr(store, reopened.id)
            assertEquals(reopened.pageFiles.size, store.ocrStore.readGeo(reopened.id).size)
            store.refreshPdfAfterIndex(reopened.id)
            assertEquals(witness.hash, Sha256.of(reopened.pdfFile))
            assertEquals(witness.bytes, reopened.pdfFile.length())
            assertFalse(requireNotNull(store.getDocument(reopened.id)).isSearchable)
            assertEquals(originalHashes, fingerprints(original))

            val ordinaryId = DocFixtures.saved(store, app, pages = 1, name = "Fictional indexing control")
            val ordinary = requireNotNull(store.getDocument(ordinaryId))
            val ordinaryHash = Sha256.of(ordinary.pdfFile)
            DocFixtures.withOcr(store, ordinaryId)
            store.refreshPdfAfterIndex(ordinaryId)
            assertTrue(requireNotNull(store.getDocument(ordinaryId)).isSearchable)
            assertNotEquals(ordinaryHash, Sha256.of(ordinary.pdfFile))
            assertEquals(originalHashes, fingerprints(original))
        } finally {
            review.cancel()
        }
    }

    @Test
    fun `one byte miss and cancelling a fitting inspected preview publish nothing`() = runBlocking {
        val store = repo
        val original = savedFixture(store, pages = 5)
        val sourceHashes = fingerprints(original)
        val ids = documentIds(store)

        val miss = PictureCapReview.prepare(store, original.id, original.revision, PictureCapReview.Request(3, 5, 1L))
        try {
            val actual = witnessPreview(miss, listOf(3, 4, 5))
            assertFalse(miss.preview.fits)
            assertTrue(actual.bytes > 1L)
            assertEquals(PictureCapReview.Save.OverLimit, miss.save("Do not publish this"))
            assertNull(miss.observedCommit())
            assertEquals(ids, documentIds(store))
        } finally {
            miss.cancel()
        }
        assertWorkspacesEmpty(app)

        val fitting = PictureCapReview.prepare(store, original.id, original.revision,
            PictureCapReview.Request(3, 5, 300_000L))
        try {
            assertTrue(fitting.preview.fits)
            witnessPreview(fitting, listOf(3, 4, 5))
        } finally {
            fitting.cancel()
        }
        val cancelled = runCatching { fitting.save("Do not publish this either") }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertNull(fitting.observedCommit())
        assertEquals(ids, documentIds(store))
        assertEquals(sourceHashes, fingerprints(original))
        assertWorkspacesEmpty(app)
    }

    @Test
    fun `pre-rename failure leaves no partial output or retryable spent preview`() = runBlocking {
        val store = repo
        val original = savedFixture(store, pages = 5)
        val sourceHashes = fingerprints(original)
        val ids = documentIds(store)
        val review = PictureCapReview.prepare(store, original.id, original.revision,
            PictureCapReview.Request(3, 5, 300_000L))
        val faultMessage = "Fictional pre-commit failure"
        val fired = AtomicBoolean()
        try {
            witnessPreview(review, listOf(3, 4, 5))
            OpFaults.hook = { phase ->
                if (phase == "op:before_rename") {
                    fired.set(true)
                    throw IOException(faultMessage)
                }
            }
            val failure = runCatching { review.save("Must not appear") }.exceptionOrNull()
            assertTrue("Reached the actual publish rename hook", fired.get())
            assertTrue(failure is IOException)
            assertEquals(faultMessage, failure?.message)
            OpFaults.reset()
            val second = runCatching { review.save("Still must not appear") }.exceptionOrNull()
            assertEquals(PictureCapReview.Rejection.CLOSED, (second as? PictureCapReview.Refused)?.reason)
            assertNull(review.observedCommit())
            assertEquals(ids, documentIds(store))
            assertEquals(sourceHashes, fingerprints(original))
            assertWorkspacesEmpty(app)
        } finally {
            OpFaults.reset()
            review.cancel()
        }
    }

    private suspend fun savedFixture(store: ScanRepository, pages: Int): ScanDocument {
        val folder = temp.newFolder()
        val uris = (1..pages).map { number ->
            val file = File(folder, "fictional-" + number + ".jpg")
            val width = 220 + 6 * number
            val height = 280 + 8 * number
            val raster = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                raster.eraseColor(Color.WHITE)
                val canvas = Canvas(raster)
                val ink = Paint().apply { color = Color.BLACK }
                // Four asymmetric black/white bit positions painted into the page, not metadata.
                repeat(4) { bit ->
                    if ((number and (1 shl bit)) != 0) {
                        val x = markerX(bit)
                        canvas.drawRect((x - .04f) * width, .22f * height,
                            (x + .04f) * width, .36f * height, ink)
                    }
                }
                canvas.drawRect(.08f * width, .65f * height, .61f * width, .68f * height, ink)
                file.outputStream().use { assertTrue(raster.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            } finally {
                raster.recycle()
            }
            Uri.fromFile(file)
        }
        return store.saveScan(uris, null, "Fictional paper source")
    }

    private data class Paper(val number: Int, val box: Pair<Float, Float>)
    private data class Witness(val hash: String, val bytes: Long, val papers: List<Paper>)

    private suspend fun witnessPreview(review: PictureCapReview, expected: List<Int>): Witness {
        // Only the single review-owned stage is read. This uses the real file instead of relying
        // on fd.dup's Linux/JDK behavior under Robolectric. The seam positively receives a
        // correctly sized open descriptor; actual byte proof uses the exact owned file snapshot.
        val folder = File(app.cacheDir, "picture_cap_private").listFiles()!!.single()
        val exactFile = File(folder, "checked.pdf")
        val seen = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val snapshot = exactFile.readBytes()
        val hash = Sha256.of(snapshot)
        assertEquals(review.preview.sha256, hash)
        assertEquals(review.preview.actualBytes, snapshot.size.toLong())
        val pages = proof(snapshot)
        assertEquals(expected, pages.map { it.number })
        val old = PdfPageRenderer.rendererFactory
        PdfPageRenderer.rendererFactory = { fd ->
            assertTrue(fd.fileDescriptor.valid())
            assertEquals(snapshot.size.toLong(), fd.statSize)
            val actual = exactFile.readBytes()
            assertEquals(hash, Sha256.of(actual))
            BoxRenderer(Loader.loadPDF(actual), seen)
        }
        try {
            expected.forEachIndexed { i, number ->
                val jpeg = review.renderPage(i + 1)
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
                try {
                    assertEquals(number, readMarker(bitmap.width, bitmap.height, bitmap::getPixel))
                } finally {
                    bitmap.recycle()
                }
            }
            assertEquals(expected.indices.toList(), seen.toList())
        } finally {
            PdfPageRenderer.rendererFactory = old
        }
        return Witness(hash, snapshot.size.toLong(), pages)
    }

    private fun proof(bytes: ByteArray): List<Paper> = Loader.loadPDF(bytes).use { document ->
        val renderer = PDFRenderer(document)
        (0 until document.numberOfPages).map { index ->
            val raster = renderBox(renderer, index)
            val box = document.getPage(index).mediaBox
            Paper(readMarker(raster.width, raster.height, raster::pixel), box.width to box.height)
        }
    }

    private class BoxRenderer(
        private val pdf: PDDocument,
        private val seen: MutableList<Int>
    ) : PdfPageRenderer.Renderer {
        private val renderer = PDFRenderer(pdf)
        override val pageCount: Int get() = pdf.numberOfPages
        override fun openPage(index: Int): PdfPageRenderer.Page {
            seen += index
            val size = pdf.getPage(index).mediaBox
            return object : PdfPageRenderer.Page {
                override val width = size.width.toInt()
                override val height = size.height.toInt()
                override fun render(bitmap: Bitmap, transform: Matrix, mode: Int) {
                    val image = renderBox(renderer, index)
                    val composed = Bitmap.createBitmap(image.rgb, image.width, image.height, Bitmap.Config.ARGB_8888)
                    try {
                        Canvas(bitmap).drawBitmap(composed, null, Rect(0, 0, bitmap.width, bitmap.height), null)
                    } finally {
                        composed.recycle()
                    }
                }
                override fun close() = Unit
            }
        }
        override fun close() = pdf.close()
    }

    private fun documentIds(store: ScanRepository) = store.listDocuments().map { it.id }.toSet()
    private fun fingerprints(doc: ScanDocument) = (listOf(doc.pdfFile) + doc.pageFiles).map {
        it.name to Sha256.of(it)
    }
    private fun assertWorkspacesEmpty(application: Application) {
        assertTrue(File(application.cacheDir, "picture_cap_private").listFiles().orEmpty().isEmpty())
        assertTrue(OpStaging.root(application.filesDir).listFiles().orEmpty().isEmpty())
    }

    private companion object {
        fun markerX(bit: Int) = .17f + .20f * bit
        fun readMarker(width: Int, height: Int, rgb: (Int, Int) -> Int): Int {
            var ordinal = 0
            repeat(4) { bit ->
                val pixel = rgb((markerX(bit) * width).toInt(), (.29f * height).toInt())
                val r = Color.red(pixel)
                val g = Color.green(pixel)
                val b = Color.blue(pixel)
                val dark = maxOf(r, g, b) < 75
                assertTrue("Printed marker must still resolve to ink or paper", dark || minOf(r, g, b) > 180)
                if (dark) ordinal = ordinal or (1 shl bit)
            }
            return ordinal
        }

        data class HostRaster(val width: Int, val height: Int, val rgb: IntArray) {
            fun pixel(x: Int, y: Int) = rgb[y * width + x]
        }

        // AGP's Android API surface does not include java.desktop. Use the test-only AWT
        // reflection boundary established by CorpusToolsTest, not android.graphics.pdf.PdfRenderer.
        private val intClass = Int::class.javaPrimitiveType!!
        private val render by lazy {
            PDFRenderer::class.java.getMethod("renderImage", intClass, Float::class.javaPrimitiveType!!)
        }
        private val awt by lazy { Class.forName("java.awt.image.BufferedImage") }

        fun renderBox(renderer: PDFRenderer, index: Int): HostRaster {
            val image = requireNotNull(render.invoke(renderer, index, 1f))
            val width = awt.getMethod("getWidth").invoke(image) as Int
            val height = awt.getMethod("getHeight").invoke(image) as Int
            val pixels = awt.getMethod("getRGB", intClass, intClass, intClass, intClass,
                IntArray::class.java, intClass, intClass)
                .invoke(image, 0, 0, width, height, null, 0, width) as IntArray
            return HostRaster(width, height, pixels)
        }
    }
}
