package com.scanwhirl.app.store

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.PageBox
import com.scanwhirl.app.model.PageKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.util.Sha256
import com.scanwhirl.app.util.pdfengine.DigitalPdfEngine
import com.scanwhirl.app.util.pdfengine.PdfBoxDigitalEngine
import com.scanwhirl.app.util.pdfengine.PdfImageCompressionPolicy
import com.scanwhirl.app.util.pdfengine.fileDigest
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * W7b-6 harm tests. Each one is named for what it prevents: a text-only file that grows,
 * a photo pass that loses text, a broken shared image/mask, a fake target success, a
 * cancelled estimate that commits, a receipt that does not match the file, and a silent
 * fallback to the raster compressor.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DigitalCompressTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var engine: PdfBoxDigitalEngine
    private val flags get() = app.getSharedPreferences("digital_capabilities", 0)
    private val roots = listOf(
        DigitalStorage.LIVE, DigitalStorage.TRASH, DigitalStorage.ESCROW,
        DigitalStorage.STAGING, DigitalStorage.DRAFTS, "documents", "trash",
        "import_discard", "drafts"
    )

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        engine = PdfBoxDigitalEngine(app)
        roots.forEach { File(app.filesDir, it).deleteRecursively() }
        File(app.cacheDir, "digital_compress_v1").deleteRecursively()
        flags.edit().clear().commit()
        flags.edit().putBoolean("digital_store_read", true)
            .putBoolean("digital_import", true).commit()
        ScanRepository.usableSpace = { Long.MAX_VALUE }
    }

    @After fun tearDown() {
        engine.close()
        OpFaults.reset()
        DigitalStorage.verificationProbe = null
        DigitalStorage.clearVerificationCacheForTests()
        ScanRepository.resetTestSeams()
        roots.forEach { File(app.filesDir, it).deleteRecursively() }
        File(app.cacheDir, "digital_compress_v1").deleteRecursively()
        flags.edit().clear().commit()
    }

    // ------------------------------------------------------------------ fixtures

    private fun pageRefs(doc: PDDocument): List<PageRef> = (0 until doc.numberOfPages).map { index ->
        val page = doc.getPage(index)
        PageRef(
            id = UUID.randomUUID().toString(),
            index = index,
            mediaBox = box(page.mediaBox),
            cropBox = box(page.cropBox),
            rotation = page.rotation,
            kind = PageKind.DIGITAL
        )
    }

    private fun box(rect: PDRectangle) = PageBox(
        rect.lowerLeftX.toDouble(), rect.lowerLeftY.toDouble(),
        rect.upperRightX.toDouble(), rect.upperRightY.toDouble()
    )

    private fun publishPdf(name: String, build: (PDDocument) -> Unit): ScanDocument {
        val fixture = File(app.cacheDir, "fixture-${UUID.randomUUID()}.pdf")
        PDDocument().use { doc ->
            build(doc)
            doc.save(fixture)
        }
        try {
            return repo.digitalTransaction.publish(
                fixture,
                name,
                UUID.randomUUID().toString()
            ) { staged -> PDDocument.load(staged).use(::pageRefs) }
        } finally {
            fixture.delete()
        }
    }

    private fun textPage(doc: PDDocument, marker: String) {
        val page = PDPage(PDRectangle.A4)
        doc.addPage(page)
        PDPageContentStream(doc, page).use { content ->
            content.beginText()
            content.setFont(PDType1Font.HELVETICA, 14f)
            content.newLineAtOffset(72f, 760f)
            content.showText(marker)
            content.endText()
        }
    }

    private fun textOnly(name: String = "Fictional text only"): ScanDocument =
        publishPdf(name) { doc ->
            textPage(doc, "W7B6 TEXT ONLY ONE")
            textPage(doc, "W7B6 TEXT ONLY TWO")
        }

    private fun photoDoc(name: String = "Fictional photo"): ScanDocument =
        publishPdf(name) { doc ->
            val image = PDImageXObject.createFromByteArray(doc, photoJpeg(), "photo.jpg")
            val first = PDPage(PDRectangle.A4)
            doc.addPage(first)
            PDPageContentStream(doc, first).use { content ->
                content.beginText()
                content.setFont(PDType1Font.HELVETICA, 14f)
                content.newLineAtOffset(72f, 780f)
                content.showText("W7B6 PHOTO PAGE ONE")
                content.endText()
                content.drawImage(image, 72f, 260f, 450f, 300f)
            }
            textPage(doc, "W7B6 PHOTO PAGE TWO")
        }

    private fun sharedAndMasked(name: String = "Fictional shared image"): ScanDocument =
        publishPdf(name) { doc ->
            val shared = PDImageXObject.createFromByteArray(doc, photoJpeg(), "shared.jpg")
            val masked = PDImageXObject.createFromByteArray(doc, photoJpeg(), "masked.jpg")
            val mask = PDImageXObject.createFromByteArray(doc, maskPng(), "mask.png")
            masked.cosObject.setItem(COSName.SMASK, mask.cosObject)

            val one = PDPage(PDRectangle.A4)
            doc.addPage(one)
            PDPageContentStream(doc, one).use { content ->
                text(content, "W7B6 SHARED ONE")
                content.drawImage(shared, 72f, 300f, 350f, 240f)
            }
            val two = PDPage(PDRectangle.A4)
            doc.addPage(two)
            PDPageContentStream(doc, two).use { content ->
                text(content, "W7B6 SHARED TWO")
                content.drawImage(shared, 120f, 280f, 350f, 240f)
            }
            val three = PDPage(PDRectangle.A4)
            doc.addPage(three)
            PDPageContentStream(doc, three).use { content ->
                text(content, "W7B6 MASKED THREE")
                content.drawImage(masked, 72f, 300f, 350f, 240f)
            }
        }

    private fun text(content: PDPageContentStream, marker: String) {
        content.beginText()
        content.setFont(PDType1Font.HELVETICA, 14f)
        content.newLineAtOffset(72f, 760f)
        content.showText(marker)
        content.endText()
    }

    private fun textOf(file: File): String = PDDocument.load(file).use { PDFTextStripper().getText(it) }

    private fun liveIds(): Set<String> =
        repo.listDocuments().map { it.id }.toSet()

    private fun imageBytesOn(file: File, page: Int): ByteArray? = PDDocument.load(file).use { doc ->
        val image = firstImage(doc, page) ?: return@use null
        image.cosObject.createInputStream().use { it.readBytes() }
    }

    private fun firstImage(doc: PDDocument, page: Int): PDImageXObject? {
        val resources = doc.getPage(page).resources ?: return null
        return resources.xObjectNames.mapNotNull { resources.getXObject(it) as? PDImageXObject }
            .firstOrNull()
    }

    private data class MaskPixels(val width: Int, val height: Int, val pixels: IntArray) {
        override fun equals(other: Any?): Boolean =
            other is MaskPixels && width == other.width && height == other.height &&
                pixels.contentEquals(other.pixels)
        override fun hashCode(): Int = 31 * (31 * width + height) + pixels.contentHashCode()
    }

    private fun softMaskOf(file: File, page: Int): MaskPixels? = PDDocument.load(file).use { doc ->
        val image = firstImage(doc, page) ?: return@use null
        val softMask = image.softMask ?: return@use null
        val bitmap = softMask.getOpaqueImage()
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            MaskPixels(bitmap.width, bitmap.height, pixels)
        } finally {
            bitmap.recycle()
        }
    }

    // ------------------------------------------------------------------- tests

    @Test fun TextOnlyCannotGrow() = runBlocking {
        val doc = textOnly()
        val sourceBytes = doc.pdfFile.length()
        val sourceHash = Sha256.of(doc.pdfFile)
        val before = liveIds()

        // The real engine resaves the page graph. Whether that is larger or smaller, the
        // product rule is absolute: an equal/larger candidate is never published.
        val result = DigitalCompress(app, repo, engine).compress(doc.id, DigitalCompressLevel.BEST)
        assertEquals(
            "text is only published when the actual bytes are strictly smaller",
            result.published,
            result.outputBytes in 1 until sourceBytes
        )
        if (result.noGain) {
            assertFalse(result.published)
            assertEquals(0L, result.outputBytes)
            assertTrue("the no-gain result reports measured bytes", result.candidateBytes >= sourceBytes)
            assertEquals("a no-gain run creates no document", before, liveIds())
        }

        // Deterministic negative control: a pass that appends bytes must be rejected as
        // "no gain" and must leave the original and the library untouched.
        val growing = DigitalCompress(app, repo, GrowingEngine(engine))
        val rejected = growing.compress(doc.id, DigitalCompressLevel.BEST)
        assertTrue("an equal or larger output is no gain", rejected.noGain)
        assertFalse(rejected.published)
        assertNull(rejected.receipt)
        assertEquals(0L, rejected.outputBytes)
        assertTrue(rejected.candidateBytes >= sourceBytes)
        assertEquals("the original is kept", sourceHash, Sha256.of(doc.pdfFile))
        assertEquals("no copy was added", before, liveIds())
    }

    @Test fun EmbeddedPhotoShrinksWithoutTextLoss() = runBlocking {
        val doc = photoDoc()
        val sourceBytes = doc.pdfFile.length()
        val sourceText = textOf(doc.pdfFile)
        val sourceHash = Sha256.of(doc.pdfFile)

        val result = DigitalCompress(app, repo, engine)
            .compress(doc.id, DigitalCompressLevel.BALANCED)
        assertTrue("a large photo must actually shrink", result.published)
        assertFalse(result.noGain)
        assertTrue("output is smaller than the source", result.outputBytes < sourceBytes)

        val output = requireNotNull(repo.getDocument(requireNotNull(result.outputDocId))) {
            "the compressed copy is in the library"
        }
        assertEquals(com.scanwhirl.app.model.ContentKind.DIGITAL, output.contentKind)
        assertEquals(doc.pageCount, output.pageCount)
        val outputText = textOf(output.pdfFile)
        assertTrue(outputText.contains("W7B6 PHOTO PAGE ONE"))
        assertTrue(outputText.contains("W7B6 PHOTO PAGE TWO"))
        assertEquals("page text is unchanged", sourceText.replace(Regex("\\s+"), " "),
            outputText.replace(Regex("\\s+"), " "))
        assertEquals("the source is untouched", sourceHash, Sha256.of(doc.pdfFile))
        assertEquals(sourceBytes, doc.pdfFile.length())
    }

    @Test fun SharedImageAndMaskStayValid() = runBlocking {
        val doc = sharedAndMasked()
        val sourceShared = imageBytesOn(doc.pdfFile, 0)
        val sourceMask = softMaskOf(doc.pdfFile, 2)
        assertTrue("the fixture has a soft mask", sourceMask != null)

        val result = DigitalCompress(app, repo, engine)
            .compress(doc.id, DigitalCompressLevel.BALANCED)
        assertTrue("the shared photo must shrink", result.published)
        assertEquals("the shared image is encoded once", 1, engine.lastCompressionStats?.encoded ?: -1)
        assertTrue("the masked image is skipped", (engine.lastCompressionStats?.skipped ?: 0) >= 1)

        val output = repo.getDocument(requireNotNull(result.outputDocId))!!
        PDDocument.load(output.pdfFile).use { compressed ->
            val one = requireNotNull(firstImage(compressed, 0))
            val two = requireNotNull(firstImage(compressed, 1))
            assertSame("both pages still share the one image object", one.cosObject, two.cosObject)
            val sharedBytes = one.cosObject.createInputStream().use { it.readBytes() }
            assertTrue("the shared image was actually re-encoded",
                sourceShared == null || !sharedBytes.contentEquals(sourceShared))
            val masked = requireNotNull(firstImage(compressed, 2))
            assertTrue("the masked image keeps its /SMask", masked.cosObject.containsKey(COSName.SMASK))
        }
        assertEquals("the mask pixels survive unchanged", sourceMask, softMaskOf(output.pdfFile, 2))
        assertTrue(textOf(output.pdfFile).contains("W7B6 SHARED ONE"))
        assertTrue(textOf(output.pdfFile).contains("W7B6 SHARED TWO"))
        assertTrue(textOf(output.pdfFile).contains("W7B6 MASKED THREE"))
    }

    @Test fun TargetMissIsHonest() = runBlocking {
        val doc = photoDoc()
        val before = liveIds()
        val target = 10_000L

        val estimate = DigitalCompress(app, repo, engine).estimateTarget(doc.id, target)
        assertFalse("the estimated bytes are above the impossible target", estimate.targetMet)
        assertTrue("the estimate is a measured candidate", estimate.measuredBytes > target)
        assertEquals("an estimate publishes nothing", before, liveIds())

        val missed = DigitalCompress(app, repo, engine).compressToTarget(doc.id, target)
        assertFalse("a miss is never called a success", missed.targetMet)
        assertTrue("the smaller copy is still reported", missed.published)
        assertTrue("the actual bytes are reported", missed.outputBytes > target)
        assertEquals("the candidate bytes are the actual published bytes",
            missed.outputBytes, missed.candidateBytes)
        val output = repo.getDocument(requireNotNull(missed.outputDocId))!!
        assertEquals("the receipt names the actual file length", output.pdfFile.length(), missed.outputBytes)
        val receipt = requireNotNull(missed.receipt)
        assertEquals(target, receipt.targetBytes)
        assertFalse(receipt.targetMet)
        assertEquals(output.pdfFile.length(), receipt.outputBytes)
        assertTrue("the miss is not disguised by a fake target success", missed.outputBytes > target)

        // A feasible target is reported as met, from the same actual measurement.
        val feasible = doc.pdfFile.length() - 1
        val met = DigitalCompress(app, repo, engine).compressToTarget(doc.id, feasible)
        assertTrue("a reachable target is met", met.targetMet)
        assertTrue(met.published)
        assertTrue(met.outputBytes <= feasible)
    }

    @Test fun CancelEstimateCannotCommit() = runBlocking {
        val doc = photoDoc()
        val sourceHash = Sha256.of(doc.pdfFile)
        val before = liveIds()
        val compressor = DigitalCompress(app, repo, engine)
        var job: Job? = null
        job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            compressor.estimate(doc.id, DigitalCompressLevel.BALANCED)
        }
        compressor.beforeCandidate = { job?.cancel() }
        job.start()
        job.join()

        assertTrue("the estimate was really cancelled", requireNotNull(job).isCancelled)
        assertEquals("a cancelled estimate publishes nothing", before, liveIds())
        assertEquals("the source is untouched", sourceHash, Sha256.of(doc.pdfFile))
        assertEquals("no digital staging survives", 0, repo.digitalStorage.dirs(DigitalStorage.STAGING).size)
        assertEquals(
            "no measured candidate survives",
            0,
            File(app.cacheDir, "digital_compress_v1").listFiles()?.size ?: 0
        )

        // The same rule on the publication path: cancel after measuring, before publish.
        val beforeCompress = liveIds()
        val publishing = DigitalCompress(app, repo, engine)
        var publishJob: Job? = null
        publishJob = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            publishing.compress(doc.id, DigitalCompressLevel.BALANCED)
        }
        publishing.beforePublish = { publishJob?.cancel() }
        publishJob.start()
        publishJob.join()
        assertTrue(requireNotNull(publishJob).isCancelled)
        assertEquals("a cancelled compress publishes nothing", beforeCompress, liveIds())
        assertEquals("the source is still untouched", sourceHash, Sha256.of(doc.pdfFile))
        assertEquals("no staging copy is left", 0, repo.digitalStorage.dirs(DigitalStorage.STAGING).size)
    }

    @Test fun ActualOutputBytesMatchReceipt() = runBlocking {
        val doc = photoDoc()
        val result = DigitalCompress(app, repo, engine)
            .compress(doc.id, DigitalCompressLevel.SMALLER)
        assertTrue(result.published)
        val receipt = requireNotNull(result.receipt)
        val output = repo.getDocument(requireNotNull(result.outputDocId))!!

        assertEquals("the receipt's bytes equal the actual output bytes",
            output.pdfFile.length(), receipt.outputBytes)
        assertEquals("the result's bytes equal the actual output bytes",
            output.pdfFile.length(), result.outputBytes)
        assertEquals("the measured candidate is the same bytes",
            result.candidateBytes, receipt.outputBytes)
        assertEquals("the receipt's hash is the actual file hash",
            Sha256.of(output.pdfFile), receipt.outputSha256)
        assertEquals("the result's hash is the actual file hash",
            Sha256.of(output.pdfFile), result.outputSha256)
        assertEquals(doc.id, receipt.sourceId)
        assertEquals(doc.pdfFile.length(), receipt.beforeBytes)
        assertNotEquals("the report is not a copy of the source bytes",
            receipt.beforeBytes, receipt.outputBytes)
    }

    @Test fun NoImplicitRasterFallback() = runBlocking {
        val doc = photoDoc()
        val before = liveIds()
        val sourceHash = Sha256.of(doc.pdfFile)
        val refusing = RefusingEngine(engine)
        val compressor = DigitalCompress(app, repo, refusing)

        val failure = try {
            compressor.compress(doc.id, DigitalCompressLevel.BALANCED)
            null
        } catch (e: PdfEngineError.UnsupportedFeature) {
            e
        }
        assertTrue(
            "an unsupported digital input is a typed refusal, never a raster rebuild",
            failure != null
        )
        assertTrue("the digital image pass was asked and refused", refusing.compressCalls >= 1)
        assertEquals("no raster document was created", before, liveIds())
        assertEquals("the source bytes are untouched", sourceHash, Sha256.of(doc.pdfFile))
        assertEquals(
            "no page JPEGs were invented",
            0,
            File(app.filesDir, "documents").listFiles()?.count { it.isDirectory } ?: 0
        )
    }

    // ------------------------------------------------------------ negative controls

    /** Appends bytes to every measured candidate so "no gain" is provable, not assumed. */
    private class GrowingEngine(private val delegate: DigitalPdfEngine) : DigitalPdfEngine by delegate {
        override fun compressImages(
            handle: com.scanwhirl.app.util.pdfengine.DigitalPdfHandle,
            destination: File,
            policy: PdfImageCompressionPolicy
        ): com.scanwhirl.app.util.pdfengine.DigitalPdfHandle {
            val output = delegate.compressImages(handle, destination, policy)
            destination.appendText("\n% W7B6 no-gain control\n".repeat(64))
            output.digest = fileDigest(destination)
            return output
        }
    }

    /** Refuses the image pass; a raster fallback would show up as a new document. */
    private class RefusingEngine(private val delegate: DigitalPdfEngine) : DigitalPdfEngine by delegate {
        var compressCalls = 0
        override fun compressImages(
            handle: com.scanwhirl.app.util.pdfengine.DigitalPdfHandle,
            destination: File,
            policy: PdfImageCompressionPolicy
        ): com.scanwhirl.app.util.pdfengine.DigitalPdfHandle {
            compressCalls++
            throw PdfEngineError.UnsupportedFeature("a signed PDF")
        }
    }

    private companion object {
        @Volatile private var photoCache: ByteArray? = null
        @Volatile private var maskCache: ByteArray? = null

        fun photoJpeg(): ByteArray {
            photoCache?.let { return it }
            val width = 1800
            val height = 1200
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(width * height)
            var seed = 123456789
            for (y in 0 until height) {
                for (x in 0 until width) {
                    seed = seed * 1103515245 + 12345
                    val noise = (seed ushr 16) and 0x1F
                    val red = ((x * 255) / width + noise).coerceAtMost(255)
                    val green = ((y * 255) / height + noise).coerceAtMost(255)
                    val blue = (((x + y) * 255) / (width + height) + noise).coerceAtMost(255)
                    pixels[y * width + x] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
                }
            }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            val bytes = ByteArrayOutputStream().also {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)
                bitmap.recycle()
            }.toByteArray()
            photoCache = bytes
            return bytes
        }

        fun maskPng(): ByteArray {
            maskCache?.let { return it }
            val size = 96
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint().apply { color = Color.WHITE }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
            paint.color = Color.BLACK
            canvas.drawRect(0f, 0f, size / 2f, size.toFloat(), paint)
            val bytes = ByteArrayOutputStream().also {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                bitmap.recycle()
            }.toByteArray()
            maskCache = bytes
            return bytes
        }
    }
}
