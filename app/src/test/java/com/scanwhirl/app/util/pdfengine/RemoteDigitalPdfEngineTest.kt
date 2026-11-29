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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
    fun SplitRunsThroughTheTransportAndReturnsEveryPart() {
        var called = false
        val delegate = InProcessTransport(core())
        val counting = object : PdfEngineTransport by delegate {
            override fun split(
                handle: TransportHandle,
                ranges: List<IntRange>,
                destinationDir: File
            ): List<TransportHandle> {
                called = true
                return delegate.split(handle, ranges, destinationDir)
            }
        }
        val engine = remoteWith(counting)
        val pdf = source("remote-split.pdf", 2)
        engine.open(pdf).use { handle ->
            val parts = engine.split(handle, listOf(0..0, 1..1), File(root, "split"))
            assertTrue("split must use the transport's split operation", called)
            assertEquals(2, parts.size)
            assertEquals(1, parts[0].pageCount)
            assertEquals(1, parts[1].pageCount)
            assertTrue("the first part keeps its page", engine.extractText(parts[0], null).single().text.contains("page 1"))
            assertTrue("the second part keeps its page", engine.extractText(parts[1], null).single().text.contains("page 2"))
            parts.forEach { it.close() }
        }
    }

    @Test
    fun OneOperationCancelDoesNotPoisonTheQueuedOperation() {
        val pdf = source("two-ops.pdf", 1)
        val base = InProcessTransport(core())
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancelSeen = AtomicBoolean(false)
        val blocking = object : PdfEngineTransport by base {
            override fun copyPages(
                handle: TransportHandle,
                indices: IntArray,
                destination: File
            ): TransportHandle {
                started.countDown()
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw AssertionError("the cancel never reached the transport")
                }
                throw TransportException.Cancelled()
            }

            override fun cancel() {
                cancelSeen.set(true)
                release.countDown()
            }
        }
        val engine = remoteWith(blocking)
        val handle = engine.open(pdf)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val submitted = CountDownLatch(2)
            engine.onSubmitted = { submitted.countDown() }
            val first = pool.submit<PdfEngineError?> {
                try {
                    engine.copyPages(handle, intArrayOf(0), File(root, "op1.pdf"))
                    null
                } catch (e: PdfEngineError) {
                    e
                }
            }
            assertTrue("the first op started", started.await(5, TimeUnit.SECONDS))
            val second = pool.submit<PdfInspection> { engine.inspect(pdf, null) }
            assertTrue("both calls were submitted", submitted.await(5, TimeUnit.SECONDS))
            engine.cancel()
            val firstResult = first.get(15, TimeUnit.SECONDS)
            val secondResult = second.get(15, TimeUnit.SECONDS)
            assertTrue("the cancelled op is Cancelled: $firstResult", firstResult is PdfEngineError.Cancelled)
            assertEquals("the queued op still completes", 1, secondResult.pageCount)
            assertTrue("the cancel reached the transport", cancelSeen.get())
            assertFalse("a completed op does not leave the engine cancelled", engine.isCancelled)
        } finally {
            pool.shutdownNow()
            handle.close()
        }
    }

    @Test
    fun OutputHandleOperationsReleaseServiceHandles() {
        val base = InProcessTransport(core())
        val engine = remoteWith(base)
        val pdf = source("handle-accounting.pdf", 1)
        val output = File(root, "handle-accounting-out.pdf")
        val source = engine.open(pdf)
        val copied = engine.copyPages(source, intArrayOf(0), output)
        repeat(5) {
            assertEquals(1, engine.extractText(copied, null).size)
            assertEquals(1, engine.inspectPages(copied).size)
        }
        copied.close()
        source.close()
        assertEquals("every service handle is released", 0, base.liveHandleCount())
    }

    @Test
    fun MismatchedReceiptPathIsRefused() {
        val base = InProcessTransport(core())
        val wrong = File(root, "wrong-receipt.pdf")
        val fake = object : PdfEngineTransport by base {
            override fun copyPages(
                handle: TransportHandle,
                indices: IntArray,
                destination: File
            ): TransportHandle = base.copyPages(handle, indices, destination).copy(file = wrong)
        }
        val engine = remoteWith(fake)
        val pdf = source("receipt.pdf", 1)
        val destination = File(root, "receipt-out.pdf")
        engine.open(pdf).use { handle ->
            val failure = expectTyped("a mismatched receipt") {
                engine.copyPages(handle, intArrayOf(0), destination)
            }
            assertTrue("a mismatched receipt is VerificationFailed", failure is PdfEngineError.VerificationFailed)
            assertFalse("nothing is published from a mismatched receipt", destination.exists())
        }
    }

    @Test
    fun BindDeathDoesNotDeadlock() {
        val transport = ServicePdfEngineTransport(ApplicationProvider.getApplicationContext())
        transport.bindForTests = { _, connection ->
            Thread { connection.onServiceDisconnected(null) }.start()
            true
        }
        try {
            val started = System.nanoTime()
            val failure = try {
                transport.inspect(File(root, "missing.pdf"), null)
                null
            } catch (e: TransportException) {
                e
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            assertTrue("a bind death is a typed bind failure: $failure", failure is TransportException.Crashed)
            assertTrue("the bind callback did not deadlock for the 10 s timeout", elapsedMs < 5_000)
        } finally {
            transport.close()
        }
    }

    @Test
    fun OverlayPayloadUsesFilesAndCaps() {
        val caps = DigitalPdfCaps(maxOverlayPngBytes = 1_024, maxOverlayTextBytes = 64)
        val file = File(root, "overlay.bin")
        val failure = expectTyped("an oversized overlay image") {
            PdfOverlayFile.write(
                file,
                0,
                ByteArray(2_048),
                PdfRect(0f, 0f, 10f, 10f),
                "text",
                "date",
                caps
            )
        }
        assertTrue("the overlay PNG is capped before the binder", failure is PdfEngineError.LimitExceeded)
    }
}
