package com.scanwhirl.app.util.pdfengine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.util.PdfEncryptor
import org.apache.pdfbox.Loader
import org.apache.pdfbox.contentstream.operator.Operator
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSNumber
import org.apache.pdfbox.cos.COSStream
import org.apache.pdfbox.cos.COSString
import org.apache.pdfbox.pdfparser.PDFStreamParser
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs

/**
 * Harm prevented: a digital overlay must keep the original text and put each mark at the
 * exact display geometry for crop, rotation and UserUnit; a second mark must not move the
 * first; a redaction must not leave the secret in any decoded object (including a shared
 * XObject referenced but not painted by a kept page) and must never publish a failed check.
 * The verification reader here is Apache PDFBox 3.0.8, test-only and independent of the
 * PDFBox-Android 2.0.27.0 producer.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DigitalStampTest {

    private lateinit var root: File
    private lateinit var engine: PdfBoxDigitalEngine

    private val latin: Charset = Charset.forName("ISO-8859-1")

    @Before
    fun setUp() {
        root = File(
            File(System.getProperty("java.io.tmpdir")),
            "w7b5-stamp-${System.nanoTime()}"
        )
        root.mkdirs()
        engine = PdfBoxDigitalEngine(
            ApplicationProvider.getApplicationContext(),
            workDir = File(root, "engine"),
            enforceWorkerThread = false
        )
    }

    @After
    fun tearDown() {
        engine.close()
        root.deleteRecursively()
    }

    private fun write(name: String, bytes: ByteArray): File =
        File(root, name).apply { writeBytes(bytes) }

    private fun newStamp(font: ByteArray? = null) =
        DigitalStamp(EngineStampBackend(engine), File(root, "scratch"), font)

    private fun signaturePng(): ByteArray {
        val bitmap = Bitmap.createBitmap(160, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT)
        canvas.drawRect(4f, 4f, 156f, 60f, Paint().apply { color = Color.rgb(20, 90, 200) })
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    // ---------------------------------------------------------------- overlay

    @Test
    fun overlayKeepsOriginalTextAndCorrectGeometryForCropRotationAndUserUnit() {
        val source = write("overlay.pdf", PdfStampFixtures.overlay())
        val before = source.readBytes()
        val markBox = StampBox(0.10f, 0.50f, 0.50f, 0.60f)
        val dateBox = StampBox(0.55f, 0.10f, 0.90f, 0.18f)
        val out = File(root, "signed.pdf")
        val stamp = newStamp()
        try {
            val receipt = stamp.overlay(
                source,
                listOf(
                    PageStampMarks(
                        0,
                        listOf(
                            StampMark.Text("MARK_ALPHA_111", markBox),
                            StampMark.Date("2026-11-29", dateBox),
                            StampMark.Signature(signaturePng(), StampBox(0.10f, 0.10f, 0.30f, 0.20f))
                        )
                    )
                ),
                out
            )
            assertTrue(receipt.verified)
            assertTrue(receipt.checks.all { it.passed })
            assertArrayEquals("the source must stay byte-identical", before, source.readBytes())

            Loader.loadPDF(out).use { doc ->
                assertEquals(1, doc.numberOfPages)
                val page = doc.getPage(0)
                assertEquals(90, page.rotation)
                assertEquals(2f, page.userUnit, 0.001f)
                val crop = page.cropBox
                assertEquals(50f, crop.lowerLeftX, 0.01f)
                assertEquals(50f, crop.lowerLeftY, 0.01f)
                assertEquals(512f, crop.width, 0.01f)
                assertEquals(692f, crop.height, 0.01f)
                val text = PDFTextStripper().getText(doc)
                assertTrue(text, strip(text).contains("ORIGINALOVERLAYBASE"))
                assertTrue(text, strip(text).contains("MARK_ALPHA_111"))
                assertTrue(text, strip(text).contains("2026-11-29"))
                // The signature is real image content, not a flattened page.
                assertTrue(page.resources.xObjectNames.toList().isNotEmpty())
            }

            val matrices = textMatrices(out)
            val markDisplay = matrices.mapNotNull { displayPoint(out, it) }
                .firstOrNull { markBox.contains(it.first, it.second, 0.03f) }
            assertTrue("the text matrix for the first mark is missing or outside its box", markDisplay != null)
            val dateDisplay = matrices.mapNotNull { displayPoint(out, it) }
                .firstOrNull { dateBox.contains(it.first, it.second, 0.03f) }
            assertTrue("the text matrix for the date is missing or outside its box", dateDisplay != null)
        } finally {
            stamp.close()
        }
    }

    @Test
    fun aSecondBoxDoesNotShiftTheFirstOne() {
        val source = write("shift.pdf", PdfStampFixtures.overlay())
        val boxA = StampBox(0.10f, 0.50f, 0.50f, 0.60f)
        val boxB = StampBox(0.55f, 0.10f, 0.90f, 0.18f)
        val one = File(root, "one.pdf")
        val two = File(root, "two.pdf")
        val reversed = File(root, "reversed.pdf")
        val stamp = newStamp()
        try {
            stamp.overlay(
                source,
                listOf(PageStampMarks(0, listOf(StampMark.Text("MARK_ALPHA_111", boxA)))),
                one
            )
            stamp.overlay(
                source,
                listOf(
                    PageStampMarks(
                        0,
                        listOf(StampMark.Text("MARK_ALPHA_111", boxA), StampMark.Date("2026-11-29", boxB))
                    )
                ),
                two
            )
            stamp.overlay(
                source,
                listOf(
                    PageStampMarks(
                        0,
                        listOf(StampMark.Date("2026-11-29", boxB), StampMark.Text("MARK_ALPHA_111", boxA))
                    )
                ),
                reversed
            )
            val first = matrixInside(one, boxA)
            val second = matrixInside(two, boxA)
            val third = matrixInside(reversed, boxA)
            assertTrue(close(first, second))
            assertTrue(close(first, third))
            // The second mark itself is still where its own box says.
            assertNotNull(matrixInside(two, boxB))
        } finally {
            stamp.close()
        }
    }

    @Test
    fun noSignatureValidityClaimIsMade() {
        val source = write("claim.pdf", PdfStampFixtures.overlay())
        val out = File(root, "claim-out.pdf")
        val stamp = newStamp()
        try {
            val receipt = stamp.overlay(
                source,
                listOf(
                    PageStampMarks(
                        0, listOf(StampMark.Text("VISIBLE INK ONLY", StampBox(0.1f, 0.5f, 0.5f, 0.6f)))
                    )
                ),
                out
            )
            assertEquals(SignatureValidityClaim.NONE, receipt.signatureValidityClaim)
            assertTrue(receipt.verified)
            Loader.loadPDF(out).use { doc ->
                assertTrue(doc.signatureDictionaries.isEmpty())
                assertNull(doc.documentCatalog.acroForm)
                assertNull(doc.documentCatalog.documentOutline)
            }
            val raw = out.readBytes().toString(latin)
            assertFalse(raw.contains("/ByteRange"))
            assertFalse(raw.contains("/Sig"))
            assertFalse(raw.contains("/AcroForm"))
        } finally {
            stamp.close()
        }
    }

    // --------------------------------------------------------------- redaction

    @Test
    fun secretAbsentFromAllDecodedObjects() {
        val source = write("rich.pdf", PdfStampFixtures.rich())
        val before = source.readBytes()
        val out = File(root, "redacted.pdf")
        val stamp = newStamp()
        try {
            val receipt = stamp.redact(
                source, mapOf(0 to listOf(PdfStampFixtures.topBox)), out, PdfStampFixtures.allSecrets
            )
            assertTrue(receipt.checks.filter { !it.passed }.joinToString { it.name + ":" + it.detail },
                receipt.verified)
            assertEquals(listOf(0), receipt.redactedPages)
            assertArrayEquals("the source must stay byte-identical", before, source.readBytes())

            // The independent reader sees no secret anywhere, in text, decoded streams or raw bytes.
            val found = decodedFind(out, PdfStampFixtures.allSecrets)
            assertTrue("the independent decoded-object scan found: $found", found.isEmpty())
            val text = pdfText(out)
            PdfStampFixtures.allSecrets.forEach {
                assertFalse("text extraction leaked $it", text.contains(it))
            }
            // Negative control: the same scan must find the secret in the unredacted source.
            val sourceFound = decodedFind(source, PdfStampFixtures.allSecrets)
            assertTrue(sourceFound.contains(PdfStampFixtures.TEXT_SECRET))
            assertTrue(sourceFound.contains(PdfStampFixtures.SHARED_SECRET))
            assertTrue(sourceFound.contains(PdfStampFixtures.IMAGE_SECRET))
            assertTrue(sourceFound.contains(PdfStampFixtures.FIELD_SECRET))
            assertTrue(sourceFound.contains(PdfStampFixtures.ANNOT_SECRET))
            assertTrue(sourceFound.contains(PdfStampFixtures.METADATA_SECRET))
            assertTrue(sourceFound.contains(PdfStampFixtures.INFO_SECRET))
            assertTrue(sourceFound.contains(PdfStampFixtures.OUTLINE_SECRET))

            Loader.loadPDF(out).use { doc ->
                assertEquals(3, doc.numberOfPages)
                assertEquals(0, doc.getPage(0).resources.fontNames.toList().size)
                assertNull(doc.documentCatalog.acroForm)
                assertNull(doc.documentCatalog.documentOutline)
                assertTrue(doc.signatureDictionaries.isEmpty())
                val pageOne = PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(doc)
                assertTrue(pageOne.trim().isEmpty())
            }
        } finally {
            stamp.close()
        }
    }

    @Test
    fun unredactedPageRemainsSelectable() {
        val source = write("select.pdf", PdfStampFixtures.rich())
        val out = File(root, "select-out.pdf")
        val stamp = newStamp()
        try {
            stamp.redact(
                source, mapOf(0 to listOf(PdfStampFixtures.topBox)), out, PdfStampFixtures.allSecrets
            )
            Loader.loadPDF(out).use { doc ->
                val second = PDFTextStripper().apply { startPage = 2; endPage = 2 }.getText(doc)
                val third = PDFTextStripper().apply { startPage = 3; endPage = 3 }.getText(doc)
                assertTrue(second, second.contains("PUBLIC_KEEP_TWO"))
                assertTrue(third, strip(third).contains("PUBLIC_ROTATED_THREE"))
            }
        } finally {
            stamp.close()
        }
    }

    @Test
    fun sharedXObjectCannotLeakThroughAnUnpaintedKepPageResource() {
        val source = write("shared.pdf", PdfStampFixtures.rich())
        val out = File(root, "shared-out.pdf")
        val stamp = newStamp()
        try {
            val receipt = stamp.redact(
                source, mapOf(0 to listOf(PdfStampFixtures.topBox)), out, listOf(PdfStampFixtures.SHARED_SECRET)
            )
            assertTrue(receipt.checks.filter { !it.passed }.joinToString { it.name + ":" + it.detail },
                receipt.verified)
            Loader.loadPDF(out).use { doc ->
                val pageTwo = doc.getPage(1)
                assertEquals(
                    "the kept page must not keep the unpainted shared XObject",
                    0, pageTwo.resources.xObjectNames.toList().size
                )
            }
            val found = decodedFind(out, listOf(PdfStampFixtures.SHARED_SECRET))
            assertTrue("the shared XObject survived: $found", found.isEmpty())
        } finally {
            stamp.close()
        }
    }

    @Test
    fun redactionRefusesWithoutModifyPermission() {
        val plain = write("permission-source.pdf", PdfStampFixtures.overlay())
        val encrypted = File(root, "permission-user.pdf")
        PdfEncryptor.encrypt(plain, encrypted, "fictional-user-password")
        val handle = engine.open(encrypted, "fictional-user-password")
        val payload = File(root, "permission-redact.bin")
        try {
            assertFalse("the app user credential must not have modify", handle.permissions.canModify)
            PdfStampFile.writeRedact(
                payload, mapOf(0 to listOf(StampBox(0.1f, 0.1f, 0.9f, 0.3f))), emptyList()
            )
            val out = File(root, "permission-must-not-exist.pdf")
            try {
                engine.redactPages(handle, payload, out)
                fail("redaction without modify permission must refuse")
            } catch (e: PdfEngineError.UnsupportedFeature) {
                // typed refusal
            }
            assertFalse("a refused permission created an output", out.exists())
        } finally {
            handle.close()
        }
    }

    @Test
    fun aBlackBoxIsActuallyRenderedAndTheRestOfThePageIsNotBlack() {
        val source = write("pixels.pdf", PdfStampFixtures.rich())
        val out = File(root, "pixels-out.pdf")
        val stamp = newStamp()
        try {
            stamp.redact(source, mapOf(0 to listOf(PdfStampFixtures.topBox)), out)
            val handle = engine.open(out)
            try {
                val info = engine.inspectPages(handle)[0]
                val width = kotlin.math.ceil(info.widthPoints * 2.0).toInt()
                val height = kotlin.math.ceil(info.heightPoints * 2.0).toInt()
                val image = engine.renderPage(handle, 0, width, height)
                try {
                    val bitmap = image.bitmap
                    val box = PdfStampFixtures.topBox
                    for (fx in listOf(0.05f, 0.5f, 0.95f)) for (fy in listOf(0.05f, 0.5f, 0.95f)) {
                        val x = ((box.left + box.width * fx) * bitmap.width).toInt()
                        val y = ((box.top + box.height * fy) * bitmap.height).toInt()
                        val rgb = bitmap.getPixel(x, y)
                        assertTrue(
                            "box pixel ($x,$y) is not black",
                            Color.red(rgb) < 24 && Color.green(rgb) < 24 && Color.blue(rgb) < 24
                        )
                    }
                    // Outside the box the public page background is still white; an all-black
                    // page would falsely pass every box check.
                    val outside = bitmap.getPixel(bitmap.width / 2, bitmap.height - 8)
                    assertTrue("the whole page was painted black", Color.red(outside) > 200)
                } finally {
                    image.close()
                }
            } finally {
                handle.close()
            }
        } finally {
            stamp.close()
        }
    }

    @Test
    fun verificationFailureNeverPublishes() {
        val source = write("fail.pdf", PdfStampFixtures.rich())
        val out = File(root, "must-not-exist.pdf")
        val stamp = newStamp()
        try {
            try {
                // The kept page's public sentinel is supplied as a "secret": a correct
                // decoded-object oracle finds it and refuses, exactly as it would for a
                // shared-resource leak. No destination may be created.
                stamp.redact(
                    source,
                    mapOf(0 to listOf(PdfStampFixtures.topBox)),
                    out,
                    listOf("PUBLIC_KEEP_TWO")
                )
                fail("a failed decoded-object check must throw")
            } catch (_: PdfEngineError.VerificationFailed) {
            }
            assertFalse("a failed verification created an output", out.exists())
        } finally {
            stamp.close()
        }
    }

    // ------------------------------------------------------------------ oracle

    /** PDFBox 3, independent of the producer. */
    private fun pdfText(file: File): String = Loader.loadPDF(file).use { doc ->
        PDFTextStripper().getText(doc)
    }

    private fun decodedFind(file: File, secrets: List<String>): List<String> {
        val found = LinkedHashSet<String>()
        Loader.loadPDF(file).use { doc ->
            val document = doc.document
            val visited = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
            document.xrefTable.keys.forEach { key ->
                val entry = try {
                    document.getObjectFromPool(key)?.getObject()
                } catch (_: Exception) {
                    null
                } ?: return@forEach
                val stack = ArrayDeque<COSBase>()
                stack.add(entry)
                while (stack.isNotEmpty()) {
                    val node = stack.removeLast()
                    if (!visited.add(node)) continue
                    when (node) {
                        is COSStream -> {
                            node.keySet().forEach { name ->
                                secrets.filter { name.name.contains(it) }.forEach { found.add(it) }
                                node.getItem(name)?.let { stack.add(it) }
                            }
                            val bytes = try {
                                node.createInputStream().use { it.readBytes() }
                            } catch (_: Exception) {
                                null
                            }
                            if (bytes != null && bytes.size <= 32 * 1024 * 1024) {
                                findBytes(bytes, secrets).forEach { found.add(it) }
                            }
                        }
                        is COSDictionary -> node.keySet().forEach { name ->
                            secrets.filter { name.name.contains(it) }.forEach { found.add(it) }
                            node.getItem(name)?.let { stack.add(it) }
                        }
                        is COSArray -> node.forEach { if (it != null) stack.add(it) }
                        is COSString -> {
                            findBytes(node.bytes, secrets).forEach { found.add(it) }
                            secrets.filter { node.string.contains(it) }.forEach { found.add(it) }
                        }
                        is COSName -> secrets.filter { node.name.contains(it) }.forEach { found.add(it) }
                        else -> Unit
                    }
                }
            }
        }
        findBytes(file.readBytes(), secrets).forEach { found.add(it) }
        return found.toList()
    }

    private fun findBytes(bytes: ByteArray, secrets: List<String>): List<String> {
        val text = bytes.toString(latin)
        return secrets.filter { secret ->
            text.contains(secret) ||
                text.contains(secret.toByteArray(Charsets.UTF_16BE).toString(latin)) ||
                text.contains(secret.toByteArray(Charsets.UTF_16LE).toString(latin))
        }
    }

    private fun strip(text: String): String = text.replace(Regex("\\s+"), "")

    // -------------------------------------------------------------- geometry

    private data class MatrixAt(val page: Int, val values: FloatArray)

    private fun textMatrices(file: File): List<MatrixAt> = Loader.loadPDF(file).use { doc ->
        (0 until doc.numberOfPages).flatMap { index ->
            val parser = PDFStreamParser(doc.getPage(index))
            val tokens = parser.parse()
            val out = ArrayList<MatrixAt>()
            var operands = ArrayList<Any>(8)
            tokens.forEach { token ->
                if (token is Operator) {
                    if (token.name == "Tm" && operands.size == 6) {
                        val values = operands.mapNotNull { (it as? COSNumber)?.floatValue() }
                        if (values.size == 6) out += MatrixAt(index, values.toFloatArray())
                    }
                    operands = ArrayList(8)
                } else {
                    operands.add(token)
                }
            }
            out
        }
    }

    private fun matrixInside(file: File, box: StampBox): MatrixAt? =
        textMatrices(file).firstOrNull { matrix ->
            displayPoint(file, matrix)?.let { point -> box.contains(point.first, point.second, 0.03f) } == true
        }

    /**
     * Independent inverse of the display transform: the test reads the page's own crop and
     * rotation from PDFBox 3 and converts a PDF-space text origin back to a normalized
     * display point. No engine code is used here.
     */
    private fun displayPoint(file: File, matrix: MatrixAt): Pair<Float, Float>? =
        Loader.loadPDF(file).use { doc ->
            if (matrix.page !in 0 until doc.numberOfPages) return@use null
            val page = doc.getPage(matrix.page)
            val crop = page.cropBox
            val x = matrix.values[4]
            val y = matrix.values[5]
            val displayWidth = if (page.rotation % 180 == 0) crop.width else crop.height
            val displayHeight = if (page.rotation % 180 == 0) crop.height else crop.width
            val display = when (((page.rotation % 360) + 360) % 360) {
                90 -> (y - crop.lowerLeftY) to (x - crop.lowerLeftX)
                180 -> (crop.upperRightX - x) to (y - crop.lowerLeftY)
                270 -> (crop.upperRightY - y) to (crop.upperRightX - x)
                else -> (x - crop.lowerLeftX) to (crop.upperRightY - y)
            }
            (display.first / displayWidth) to (display.second / displayHeight)
        }

    private fun close(left: MatrixAt?, right: MatrixAt?): Boolean {
        if (left == null || right == null) return false
        return left.values.indices.all { abs(left.values[it] - right.values[it]) <= 0.01f }
    }
}
