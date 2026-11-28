package com.scanwhirl.app.util.pdfengine

import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.pdf.engine.PdfRect
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Harm prevented: the main process must never run PDFBox, and a contained engine death,
 * timeout or refusal must surface as a typed error with no partial output. The transport
 * is faked here; the real binder/service path is covered by the minified instrumentation
 * smoke on an emulator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 34])
class RemoteDigitalPdfEngineTest {

    private lateinit var root: File
    private var core: PdfBoxDigitalEngine? = null
    private var remote: RemoteDigitalPdfEngine? = null

    @Before
    fun setUp() {
        root = File(
            File(System.getProperty("java.io.tmpdir")),
            "w7b1-remote-${RuntimeEnvironment.getApiLevel()}-${System.nanoTime()}"
        )
        root.mkdirs()
    }

    @After
    fun tearDown() {
        remote?.close()
        remote = null
        core?.close()
        core = null
        root.deleteRecursively()
    }

    private fun source(name: String, pages: Int): File {
        val file = File(root, name)
        PDDocument().use { doc ->
            repeat(pages) { index ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                    cs.newLineAtOffset(50f, 700f)
                    cs.showText("REMOTE-ENGINE page ${index + 1}")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun remoteWith(transport: PdfEngineTransport): RemoteDigitalPdfEngine {
        val gate = DigitalPdfGate()
        val created = RemoteDigitalPdfEngine(
            ApplicationProvider.getApplicationContext(),
            gate,
            transport,
            File(root, "remote-${System.nanoTime()}"),
            enforceWorkerThread = false
        )
        remote = created
        return created
    }

    private fun core(): PdfBoxDigitalEngine {
        val created = PdfBoxDigitalEngine(
            ApplicationProvider.getApplicationContext(),
            DigitalPdfGate(),
            File(root, "core-${System.nanoTime()}"),
            enforceWorkerThread = false
        )
        core = created
        return created
    }

    private fun expectTyped(what: String, block: () -> Unit): PdfEngineError {
        try {
            block()
        } catch (e: PdfEngineError) {
            return e
        } catch (t: Throwable) {
            throw AssertionError("$what escaped as ${t.javaClass.name}", t)
        }
        throw AssertionError("$what was accepted")
    }

    @Test
    fun InProcessTransportRunsThePublicWorkflow() {
        val engine = remoteWith(InProcessTransport(core()))
        val pdf = source("remote-good.pdf", 2)
        val inspection = engine.inspect(pdf, null)
        assertEquals(2, inspection.pageCount)
        assertTrue(inspection.hasText)
        engine.open(pdf).use { handle ->
            val output = File(root, "remote-copy.pdf")
            val copied = engine.copyPages(handle, intArrayOf(1, 0), output)
            assertEquals(2, copied.pageCount)
            val text = engine.extractText(copied, null)
            assertTrue(text[0].text.contains("page 2"))
            assertTrue(text[1].text.contains("page 1"))
            copied.close()
        }
        assertTrue(File(root, "remote-copy.pdf").isFile)
    }

    @Test
    fun ProcessDeathIsTypedAndLeavesNoStaging() {
        val delegate = InProcessTransport(core())
        val dying = object : PdfEngineTransport by delegate {
            override fun copyPages(
                handle: TransportHandle,
                indices: IntArray,
                destination: File
            ): TransportHandle = throw TransportException.Crashed(IllegalStateException("fictional death"))
        }
        val engine = remoteWith(dying)
        val pdf = source("remote-death.pdf", 1)
        val handle = engine.open(pdf)
        val destination = File(root, "remote-death-out.pdf")
        try {
            val failure = expectTyped("a dead engine") {
                engine.copyPages(handle, intArrayOf(0), destination)
            }
            assertTrue("process death is Crashed: $failure", failure is PdfEngineError.Crashed)
            assertFalse("no partial output is published", destination.exists())
            assertEquals("the failed staging is deleted", 0, engine.stagedPaths().size)
        } finally {
            handle.close()
        }
        // The next call rebinds/works through the same fake.
        engine.open(pdf).use { }
    }

    @Test
    fun TimeoutIsTypedAndLeavesNoOutput() {
        val delegate = InProcessTransport(core())
        val timingOut = object : PdfEngineTransport by delegate {
            override fun inspect(source: File, password: ByteArray?): PdfInspection =
                throw TransportException.Timeout("fictional timeout")
        }
        val engine = remoteWith(timingOut)
        val failure = expectTyped("a timed-out engine") { engine.inspect(source("timeout.pdf", 1), null) }
        assertTrue("timeout is a resource refusal: $failure", failure is PdfEngineError.LimitExceeded)
    }

    @Test
    fun RemoteRefusalMapsToTheSameTypedClass() {
        val delegate = InProcessTransport(core())
        val refusing = object : PdfEngineTransport by delegate {
            override fun open(source: File, password: ByteArray?): TransportHandle =
                throw TransportException.Refused("InvalidPassword", "wrong or missing password")
        }
        val engine = remoteWith(refusing)
        val failure = expectTyped("a refused open") { engine.open(source("refused.pdf", 1), null) }
        assertTrue("the service refusal keeps its class", failure is PdfEngineError.InvalidPassword)
    }

    @Test
    fun PasswordArrayIsWipedAfterTheCall() {
        val delegate = InProcessTransport(core())
        var seen: ByteArray? = null
        val capturing = object : PdfEngineTransport by delegate {
            override fun open(source: File, password: ByteArray?): TransportHandle {
                seen = password
                return delegate.open(source, password)
            }
        }
        val engine = remoteWith(capturing)
        val pdf = source("remote-password.pdf", 1)
        engine.open(pdf, "fictional-password").use { }
        val captured = seen ?: throw AssertionError("the transport saw no password")
        assertTrue("the caller's byte array is wiped after use", captured.all { it == 0.toByte() })
    }

    @Test
    fun SplitIsRefusedBeforeTheTransport() {
        var called = false
        val delegate = InProcessTransport(core())
        val counting = object : PdfEngineTransport by delegate {
            override fun copyPages(
                handle: TransportHandle,
                indices: IntArray,
                destination: File
            ): TransportHandle {
                called = true
                return delegate.copyPages(handle, indices, destination)
            }
        }
        val engine = remoteWith(counting)
        val pdf = source("remote-split.pdf", 2)
        engine.open(pdf).use { handle ->
            val failure = expectTyped("a split request") {
                engine.split(handle, listOf(0..0, 1..1), File(root, "split"))
            }
            assertTrue(failure is PdfEngineError.UnsupportedFeature)
            assertFalse("split must not reach the transport", called)
        }
    }
}
