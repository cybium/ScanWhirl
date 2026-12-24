package com.scanwhirl.app.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.scanwhirl.app.util.PdfGenerator
import kotlinx.coroutines.CancellationException
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Staging-only witness: production encoders, a test-owned selection/check/sink, synthetic rasters.
 * Nothing enters the Library or leaves TemporaryFolder. Not an app route or a device/UI proof.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class PictureCapStagingProofTest {

    @get:Rule val temp = TemporaryFolder()

    private data class Sheet(
        val number: Int,
        val jpeg: File,
        val pixels: Pair<Int, Int>,
        val points: Pair<Int, Int>
    )

    private data class Checked(val bytes: Long, val ordinals: List<Int>, val fittedPages: Int)

    @Test
    fun `three selected paper rasters fit or refuse the measured cap without changing the original`() {
        val original = temp.newFolder("fictional-original")
        val all = (1..12).map { drawSheet(it, original) }
        val originalPdf = File(original, "fictional-original.pdf")
        val pdfLayers = PdfGenerator.imagesToPdf(all.map { it.jpeg }, originalPdf,
            pageSizes = all.map { it.points })
        assertTrue(pdfLayers.isEmpty())
        val immutable = original.listFiles()!!.associate { it.name to digest(it.readBytes()) }
        assertEquals(13, immutable.values.toSet().size)
        assertEquals((1..12).toList(), inspectPdf(originalPdf.readBytes(), all))

        val chosen = listOf(3, 4, 5).map { all[it - 1] }
        val delivered = mutableListOf<ByteArray>()
        val staged = temp.newFolder("fictional-candidates")
        val cap = 300_000L
        val fit = stageAndCheck(staged, "fit", chosen, cap, save = { delivered.add(it) }) {
            assertTrue("No Save before the staged receipt", delivered.isEmpty())
            assertTrue("The final PDF, not the estimated payload, must fit", it.bytes in 2L..cap)
            true // This is an explicit test-owned Save decision.
        }
        assertTrue("Actually exercise SizeFit's encoding path", fit.fittedPages > 0)
        assertEquals(listOf(3, 4, 5), fit.ordinals)
        assertEquals(1, delivered.size)
        assertEquals(fit.bytes, delivered.single().size.toLong())
        val acceptedBytesHash = digest(delivered.single())
        assertEmptyDirectory(staged)

        val miss = stageAndCheck(staged, "miss", chosen, 1L, save = { delivered.add(it) }) {
            assertTrue("A one-byte cap cannot fit the measured PDF", it.bytes > 1)
            true // Even a requested Save cannot pass the test-owned strict cap.
        }
        assertEquals(listOf(3, 4, 5), miss.ordinals)
        assertEquals(1, delivered.size)
        assertEmptyDirectory(staged)

        val cancelled = stageAndCheck(staged, "cancel", chosen, cap, save = { delivered.add(it) }) {
            assertTrue("Cancel an already reopened candidate that could have been saved", it.bytes <= cap)
            false
        }
        assertEquals(listOf(3, 4, 5), cancelled.ordinals)
        assertEquals(1, delivered.size)
        assertEquals(acceptedBytesHash, digest(delivered.single()))
        assertEmptyDirectory(staged)

        // Production fitter also honors cooperative cancellation on (non fast-path) encodes.
        val input = chosen.first().jpeg.readBytes()
        assertTrue(input.size > 1024)
        var sawCancellationCheck = false
        assertThrows(CancellationException::class.java) {
            SizeFit.fitToShare(input, 1024L, isCancelled = {
                sawCancellationCheck = true
                true
            })
        }
        assertTrue(sawCancellationCheck)
        assertEquals(immutable, original.listFiles()!!.associate { it.name to digest(it.readBytes()) })
        println("Picture cap staging: ordered " + fit.ordinals + ", " + fit.bytes + " / " + cap +
            " B fit, " + miss.bytes + " / 1 B refused, " + cancelled.bytes + " B cancelled.")
    }

    /** Test-owned policy, not ScanWhirl Save/Cancel. Reserve container overhead as the fitter does. */
    private fun stageAndCheck(
        root: File,
        name: String,
        chosen: List<Sheet>,
        cap: Long,
        save: (ByteArray) -> Unit,
        confirmSave: (Checked) -> Boolean
    ): Checked {
        val work = File(root, name)
        check(work.mkdir())
        try {
            val available = (cap - (chosen.size * 600L + 1000L)).coerceAtLeast(2048L)
            val inputTotal = chosen.sumOf { it.jpeg.length() }
            var changed = 0
            val staged = chosen.mapIndexed { slot, sheet ->
                val source = sheet.jpeg.readBytes()
                val share = (available * source.size / inputTotal).coerceAtLeast(1024L)
                val fitted = SizeFit.fitToShare(source, share)
                if (!fitted.contentEquals(source)) changed++
                val copy = File(work, "slot-" + slot + ".jpg").apply { writeBytes(fitted) }
                sheet.copy(jpeg = copy)
            }
            val preview = File(work, "candidate.pdf")
            PdfGenerator.imagesToPdf(staged.map { it.jpeg }, preview, pageSizes = chosen.map { it.points })
            val bytes = preview.readBytes()
            assertEquals(preview.length(), bytes.size.toLong())
            val receipt = Checked(bytes.size.toLong(), inspectPdf(bytes, staged), changed)
            if (name == "fit") {
                // Keep embedded JPEG identity and page boxes correct but claim the wrong printed
                // page at slot 2. The independent raster check, not an outer label, must refuse.
                val wrong = staged.toMutableList().apply { this[1] = this[1].copy(number = 5) }
                val rejected = assertThrows(AssertionError::class.java) { inspectPdf(bytes, wrong) }
                assertTrue(rejected.message.orEmpty().contains("Printed page marker at output slot 1"))
            }
            if (confirmSave(receipt) && receipt.bytes <= cap) save(bytes)
            return receipt
        } finally {
            assertTrue("Discard the test-owned staged JPEGs, temp files and candidate PDF", work.deleteRecursively())
            assertFalse(work.exists())
        }
    }

    private fun assertEmptyDirectory(directory: File) =
        assertEquals(emptyList<String>(), directory.list()!!.toList())

    /** Reopen the same measured bytes; verify both actual drawn digits and embedded JPEG identity. */
    private fun inspectPdf(bytes: ByteArray, expected: List<Sheet>): List<Int> = Loader.loadPDF(bytes).use { pdf ->
        assertEquals(expected.size, pdf.numberOfPages)
        val renderer = PDFRenderer(pdf)
        expected.mapIndexed { index, sheet ->
            val page = pdf.getPage(index)
            assertEquals(sheet.points.first.toFloat(), page.mediaBox.width, 0f)
            assertEquals(sheet.points.second.toFloat(), page.mediaBox.height, 0f)
            val name = page.resources.xObjectNames.single()
            val raster = page.resources.getXObject(name) as PDImageXObject
            assertEquals(sheet.pixels, raster.width to raster.height)
            val embedHash = raster.cosObject.createRawInputStream().use { digest(it.readBytes()) }
            assertEquals(digest(sheet.jpeg.readBytes()), embedHash)

            // AGP compiles against Android (without java.desktop); use the same reflection boundary
            // as CorpusToolsTest for the otherwise independent host PDFBox raster.
            val pageImage = requireNotNull(renderPdfBox.invoke(renderer, index, 1f))
            val width = awtImage.getMethod("getWidth").invoke(pageImage) as Int
            val height = awtImage.getMethod("getHeight").invoke(pageImage) as Int
            assertEquals(sheet.points, width to height)
            val digits = (0..1).joinToString("") { digit ->
                val mask = segments.map { s ->
                    val x = ((digitX[digit] + (s.left + s.right) / 2f) * width).toInt()
                    val y = ((s.top + s.bottom) / 2f * height).toInt()
                    val pixel = getRgb.invoke(pageImage, x, y) as Int
                    val r = Color.red(pixel)
                    val g = Color.green(pixel)
                    val b = Color.blue(pixel)
                    val ink = maxOf(r, g, b) < 80
                    assertTrue("Segment center must still be clearly ink or paper", ink || minOf(r, g, b) > 175)
                    if (ink) '1' else '0'
                }.joinToString("")
                patterns.indexOf(mask).also { assertTrue("Unrecognizable printed raster digit: " + mask, it >= 0) }
                    .toString()
            }
            digits.toInt().also { assertEquals("Printed page marker at output slot " + index, sheet.number, it) }
        }
    }

    // Seven printed segments plus a deterministic high-detail bottom band. The latter prevents
    // the 300,000-byte case being merely a fast-path pass-through; it is not a realism benchmark.
    private fun drawSheet(number: Int, folder: File): Sheet {
        val width = 632 + number * 8
        val height = 736 + number * 8 // Below the fitter's readable floor: don't ask it to resize.
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val file = File(folder, "fictional-page-" + number + ".jpg")
        try {
            bitmap.eraseColor(Color.WHITE)
            val top = height * 2 / 3
            val noise = Random(61419 + number)
            val detail = IntArray(width * (height - top)) {
                val grey = noise.nextInt(256)
                Color.rgb(grey, grey, grey)
            }
            bitmap.setPixels(detail, 0, width, 0, top, width, height - top)
            val canvas = Canvas(bitmap)
            val ink = Paint().apply { color = Color.BLACK }
            listOf(number / 10, number % 10).forEachIndexed { digit, value ->
                segments.forEachIndexed { i, s ->
                    if (patterns[value][i] == '1') {
                        canvas.drawRect((digitX[digit] + s.left) * width, s.top * height,
                            (digitX[digit] + s.right) * width, s.bottom * height, ink)
                    }
                }
            }
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        // Deliberately not the JPEG-to-points default; geometry must survive passed pageSizes.
        return Sheet(number, file, width to height, (318 + number * 5) to (403 + number * 7))
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private data class Segment(val left: Float, val top: Float, val right: Float, val bottom: Float)

    private val segments = listOf(
        Segment(.032f, .12f, .122f, .14f),
        Segment(.126f, .15f, .15f, .228f),
        Segment(.126f, .27f, .15f, .348f),
        Segment(.032f, .36f, .122f, .38f),
        Segment(.004f, .27f, .028f, .348f),
        Segment(.004f, .15f, .028f, .228f),
        Segment(.032f, .24f, .122f, .26f)
    )
    private val digitX = listOf(.22f, .57f)
    private val patterns = listOf(
        "1111110", "0110000", "1101101", "1111001", "0110011",
        "1011011", "1011111", "1110000", "1111111", "1111011"
    )
    private val awtImage by lazy { Class.forName("java.awt.image.BufferedImage") }
    private val intClass = Int::class.javaPrimitiveType!!
    private val getRgb by lazy { awtImage.getMethod("getRGB", intClass, intClass) }
    private val renderPdfBox by lazy {
        PDFRenderer::class.java.getMethod("renderImage", intClass, Float::class.javaPrimitiveType!!)
    }
}
