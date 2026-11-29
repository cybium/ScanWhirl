package com.scanwhirl.app.util.pdfengine

import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater

/**
 * Harm prevented: a small hostile PDF must not make PDFBox allocate an unbounded
 * object graph or decode an unbounded stream. Every fixture is generated here, every
 * refusal is typed, and the pre-scan must run before `beforeDelegateOpen`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 34])
class PdfStructureScanTest {

    private lateinit var root: File
    private var engine: PdfBoxDigitalEngine? = null

    @Before
    fun setUp() {
        root = File(
            File(System.getProperty("java.io.tmpdir")),
            "w7b1-scan-${RuntimeEnvironment.getApiLevel()}-${System.nanoTime()}"
        )
        root.mkdirs()
    }

    @After
    fun tearDown() {
        engine?.close()
        engine = null
        root.deleteRecursively()
    }

    private fun newEngine(caps: DigitalPdfCaps): PdfBoxDigitalEngine {
        engine?.close()
        return PdfBoxDigitalEngine(
            ApplicationProvider.getApplicationContext(),
            DigitalPdfGate(caps),
            File(root, "work-${System.nanoTime()}"),
            enforceWorkerThread = false
        ).also { engine = it }
    }

    private fun raw(name: String, bytes: ByteArray): File =
        File(root, name).apply { writeBytes(bytes) }

    private fun flate(bytes: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_SPEED)
        deflater.setInput(bytes)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (!deflater.finished()) {
            val read = deflater.deflate(buffer)
            out.write(buffer, 0, read)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun pdfWithStream(name: String, compressed: ByteArray): File {
        val out = ByteArrayOutputStream()
        out.write(
            (
                "%PDF-1.7\n" +
                    "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n" +
                    "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n" +
                    "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                    "/Contents 4 0 R >>\nendobj\n" +
                    "4 0 obj\n<< /Length ${compressed.size} /Filter /FlateDecode >>\nstream\n"
                ).toByteArray(Charsets.ISO_8859_1)
        )
        out.write(compressed)
        out.write("\nendstream\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n".toByteArray(Charsets.ISO_8859_1))
        return raw(name, out.toByteArray())
    }

    private fun goodPdf(name: String): File {
        val file = File(root, name)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                cs.newLineAtOffset(50f, 700f)
                cs.showText("W7B1-SCAN-GOOD")
                cs.endText()
            }
            doc.save(file)
        }
        return file
    }

    private fun expectTyped(what: String, block: () -> Unit): PdfEngineError {
        try {
            block()
        } catch (e: PdfEngineError) {
            return e
        } catch (t: Throwable) {
            throw AssertionError("$what escaped as an untyped ${t.javaClass.name}: ${t.message}", t)
        }
        throw AssertionError("$what was accepted but should have been refused")
    }

    @Test
    fun FlateBombIsRefusedBeforeDecodingPastTheCap() {
        val cap = 64L * 1024
        val adapter = newEngine(
            DigitalPdfCaps(
                maxDecodedStreamBytes = cap,
                maxDecodeRatio = 1_000,
                ratioFloorBytes = 0,
                maxInputBytes = 8 * 1024 * 1024
            )
        )
        val bomb = pdfWithStream("flate-bomb.pdf", flate(ByteArray(2 * 1024 * 1024)))
        var parserEntries = 0
        adapter.beforeDelegateOpen = { parserEntries++ }

        val failure = expectTyped("a Flate bomb") { adapter.inspect(bomb) }
        assertTrue("the bomb is a budget refusal: $failure", failure is PdfEngineError.LimitExceeded)
        assertEquals("no PDF parser may run for a pre-scan refusal", 0, parserEntries)
        assertNull("the pre-scan refused before producing facts", adapter.gate.lastFacts)
        assertTrue(
            "decoded bytes stay within one chunk of the cap: ${adapter.gate.peakDecodedBytes}",
            adapter.gate.peakDecodedBytes <= cap + 64 * 1024
        )
    }

    @Test
    fun ObjectTokenFloodIsRefusedBeforeTheParser() {
        val adapter = newEngine(DigitalPdfCaps(maxObjects = 50, maxInputBytes = 4 * 1024 * 1024))
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.7\n".toByteArray(Charsets.ISO_8859_1))
        repeat(60) { index ->
            out.write("${index + 1} 0 obj\n<< >>\nendobj\n".toByteArray(Charsets.ISO_8859_1))
        }
        val flood = raw("object-flood.pdf", out.toByteArray())
        var parserEntries = 0
        adapter.beforeDelegateOpen = { parserEntries++ }
        val failure = expectTyped("an object flood") { adapter.inspect(flood) }
        assertTrue("the flood is a budget refusal: $failure", failure is PdfEngineError.LimitExceeded)
        assertEquals(0, parserEntries)
        assertNull(adapter.gate.lastFacts)
    }

    @Test
    fun DictionaryNestingIsRefusedBeforeTheParser() {
        val adapter = newEngine(DigitalPdfCaps(maxNesting = 3))
        val deep = raw(
            "deep.pdf",
            (
                "%PDF-1.7\n1 0 obj\n<< /A << /B << /C << /D << /E 1 >> >> >> >> >>\nendobj\n"
                ).toByteArray(Charsets.ISO_8859_1)
        )
        var parserEntries = 0
        adapter.beforeDelegateOpen = { parserEntries++ }
        val failure = expectTyped("a deeply nested dictionary") { adapter.inspect(deep) }
        assertTrue("deep nesting is a budget refusal: $failure", failure is PdfEngineError.LimitExceeded)
        assertEquals(0, parserEntries)
        assertNull(adapter.gate.lastFacts)
    }

    @Test
    fun DuplicatePrevEntriesAreRefusedBeforeTheParser() {
        val adapter = newEngine(DigitalPdfCaps())
        val loop = raw(
            "xref-loop.pdf",
            (
                "%PDF-1.7\ntrailer\n<< /Prev 100 >>\ntrailer\n<< /Prev 100 >>\n%%EOF\n"
                ).toByteArray(Charsets.ISO_8859_1)
        )
        var parserEntries = 0
        adapter.beforeDelegateOpen = { parserEntries++ }
        val failure = expectTyped("an xref loop") { adapter.inspect(loop) }
        assertTrue("the loop is a malformed refusal: $failure", failure is PdfEngineError.MalformedDocument)
        assertEquals(0, parserEntries)
        assertNull(adapter.gate.lastFacts)
    }

    @Test
    fun HugePageCountDeclarationIsBoundedByTheActualTree() {
        val adapter = newEngine(DigitalPdfCaps(maxPages = 10))
        val huge = raw(
            "huge-pages.pdf",
            (
                "%PDF-1.7\n1 0 obj\n<< /Type /Pages /Kids [] /Count 100000 >>\nendobj\n" +
                    "trailer\n<< /Root 1 0 R >>\n%%EOF\n"
                ).toByteArray(Charsets.ISO_8859_1)
        )
        var parserEntries = 0
        adapter.beforeDelegateOpen = { parserEntries++ }
        // The declared /Count is only a hint; it no longer refuses before the parser.
        // This fixture has no catalog, so the post-load path is a typed malformed
        // refusal, not an untyped crash.
        val failure = expectTyped("a huge /Count without a catalog") { adapter.open(huge) }
        assertTrue(
            "the post-load refusal is typed: $failure",
            failure is PdfEngineError.MalformedDocument || failure is PdfEngineError.LimitExceeded
        )
        assertEquals(1, parserEntries)
        assertNotNull(adapter.gate.lastFacts)
    }

    @Test
    fun ArrayNestingIsRefusedBeforeTheParser() {
        val adapter = newEngine(DigitalPdfCaps(maxNesting = 3))
        val nested = raw("array-depth.pdf", "%PDF-1.7\n[[[[[[[[\n".toByteArray(Charsets.ISO_8859_1))
        var parserEntries = 0
        adapter.beforeDelegateOpen = { parserEntries++ }
        val failure = expectTyped("an array-nesting flood") { adapter.inspect(nested) }
        assertTrue("array nesting is a budget refusal: $failure", failure is PdfEngineError.LimitExceeded)
        assertEquals(0, parserEntries)
        assertNull(adapter.gate.lastFacts)
    }

    @Test
    fun DictionaryEntriesAreRefusedBeforeTheParser() {
        val adapter = newEngine(DigitalPdfCaps(maxDictionaryEntries = 3))
        val flood = raw(
            "dict-entries.pdf",
            "%PDF-1.7\n1 0 obj\n<< /A 1 /B 2 /C 3 /D 4 /E 5 >>\nendobj\n"
                .toByteArray(Charsets.ISO_8859_1)
        )
        var parserEntries = 0
        adapter.beforeDelegateOpen = { parserEntries++ }
        val failure = expectTyped("a dictionary-entry flood") { adapter.inspect(flood) }
        assertTrue("dictionary entries are a budget refusal: $failure", failure is PdfEngineError.LimitExceeded)
        assertEquals(0, parserEntries)
        assertNull(adapter.gate.lastFacts)
    }

    @Test
    fun DirectContainerFloodIsRefusedBeforeTheParser() {
        val adapter = newEngine(DigitalPdfCaps(maxContainers = 5))
        val flood = raw(
            "containers.pdf",
            "%PDF-1.7\n<<>> <<>> <<>> <<>> <<>> <<>> <<>> <<>>\n".toByteArray(Charsets.ISO_8859_1)
        )
        var parserEntries = 0
        adapter.beforeDelegateOpen = { parserEntries++ }
        val failure = expectTyped("a direct-container flood") { adapter.inspect(flood) }
        assertTrue("direct containers are a budget refusal: $failure", failure is PdfEngineError.LimitExceeded)
        assertEquals(0, parserEntries)
        assertNull(adapter.gate.lastFacts)
    }

    @Test
    fun PrevChainFloodIsRefusedBeforeTheParser() {
        val adapter = newEngine(DigitalPdfCaps(maxPrevEntries = 2))
        val flood = raw(
            "prev-chain.pdf",
            (
                "%PDF-1.7\ntrailer\n<< /Prev 100 >>\ntrailer\n<< /Prev 200 >>\n" +
                    "trailer\n<< /Prev 300 >>\n%%EOF\n"
                ).toByteArray(Charsets.ISO_8859_1)
        )
        var parserEntries = 0
        adapter.beforeDelegateOpen = { parserEntries++ }
        val failure = expectTyped("an xref /Prev chain flood") { adapter.inspect(flood) }
        assertTrue("the /Prev chain is a budget refusal: $failure", failure is PdfEngineError.LimitExceeded)
        assertEquals(0, parserEntries)
        assertNull(adapter.gate.lastFacts)
    }

    @Test
    fun GoodPdfStillWorksAfterHostileRefusals() {
        val adapter = newEngine(DigitalPdfCaps())
        val good = goodPdf("good.pdf")
        val bomb = pdfWithStream("bomb-2.pdf", flate(ByteArray(4 * 1024 * 1024)))
        expectTyped("a hostile file") { adapter.inspect(bomb) }
        adapter.open(good).use { handle ->
            val pages = adapter.inspectPages(handle)
            assertEquals(1, pages.size)
            adapter.extractText(handle).use { cursor ->
                assertTrue(checkNotNull(cursor.next()).text.contains("W7B1-SCAN-GOOD"))
                assertEquals(null, cursor.next())
            }
        }
    }
}
