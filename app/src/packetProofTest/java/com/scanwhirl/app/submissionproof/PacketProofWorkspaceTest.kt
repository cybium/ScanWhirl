package com.scanwhirl.app.submissionproof

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Private debug-target tests, not the unchanged official Gate/Atlas inventory. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PacketProofWorkspaceTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val a1 = PacketPage(PacketFixture.APPLICATION, 0)
    private val a2 = PacketPage(PacketFixture.APPLICATION, 1)
    private val b1 = PacketPage(PacketFixture.DECLARATION, 0)
    private val b2 = PacketPage(PacketFixture.DECLARATION, 1)

    @Test fun actualPacketFollowsAlternatingRunsAndReplacementKeepsOtherSlots() = onWorker {
        PacketProofWorkspace(app).use { workspace ->
            workspace.prepare()
            val files = PacketFixture.entries.map(workspace::sourceForTest)
            val originals = files.map { it.readBytes() }
            val chosen = listOf(a2, b1, a1)
            assertEquals(listOf(listOf(a2), listOf(b1), listOf(a1)),
                PacketProofWorkspace.contiguousRuns(chosen))
            val first = workspace.build(chosen, PacketSizeRule.MAXIMUM_BYTES)
            val oldFile = workspace.outputForTest(first)
            assertOutput(oldFile, chosen)
            assertEquals(oldFile.length(), first.bytes)
            assertTrue(first.fitsLimit)

            // Real measured file and exact thresholds: no rounded/unrelated output may pass.
            assertFalse(PacketSizeRule.fits(first.bytes, first.bytes - 1))
            assertTrue(PacketSizeRule.fits(first.bytes, first.bytes))
            assertTrue(PacketSizeRule.fits(first.bytes, first.bytes + 1))

            val repaired = PacketProofWorkspace.replaceSlot(chosen, 1, b2)
            assertEquals(listOf(a2, b2, a1), repaired)
            assertEquals(listOf(a2, b1, a1), chosen)
            val second = workspace.build(repaired, 1)
            assertFalse("a valid PDF over the entered byte cap must be a miss", second.fitsLimit)
            assertFalse("the prior verified artefact is gone", oldFile.exists())
            assertOutput(workspace.outputForTest(second), repaired)
            for ((file, bytes) in files.zip(originals)) assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test fun renderedPdfPagesRepresentTheSameSelectedSource() = onWorker {
        PacketProofWorkspace(app).use { workspace ->
            workspace.prepare()
            val sources = PacketFixture.entries.map(workspace::sourceForTest)
            val originals = sources.map(File::readBytes)
            // This JVM independently renders the actual source and generated PDFs.
            // Android PdfRenderer itself is exercised with actual screenshot pixels by folio_probe.
            val sourceA2 = independentlyRenderedPixels(workspace.sourceForTest(a2.fixture), a2.index)
            val sourceB2 = independentlyRenderedPixels(workspace.sourceForTest(b2.fixture), b2.index)
            assertNotEquals("wrong-source proof must be distinguishable", sourceA2, sourceB2)
            val draft = listOf(a2, b1, a1)
            val first = workspace.build(draft, 2_000_000)
            assertEquals(sourceA2, independentlyRenderedPixels(workspace.outputForTest(first), 0))
            val moved = listOf(b1, a2, a1)
            val repaired = PacketProofWorkspace.replaceSlot(moved, 1, b2)
            val second = workspace.build(repaired, 2_000_000)
            assertEquals(sourceB2, independentlyRenderedPixels(workspace.outputForTest(second), 1))
            assertEquals(listOf(b1, b2, a1), second.pages)
            assertThrows(PacketProofWorkspace.StalePreview::class.java) {
                workspace.render(first, 0)
            }
            sources.zip(originals).forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
        }
    }

    @Test fun rejectsPagesOutsideTheFixtureCatalogAndChangesToASealedSource() = onWorker {
        PacketProofWorkspace(app).use { workspace ->
            workspace.prepare()
            assertThrows(PacketProofWorkspace.BadSelection::class.java) {
                workspace.build(listOf(a1, b1, b1), 500_000)
            }
            assertThrows(PacketProofWorkspace.BadSelection::class.java) {
                workspace.build(listOf(a1, PacketPage(PacketFixture.DECLARATION, 8)), 500_000)
            }
            assertThrows(PacketProofWorkspace.BadSelection::class.java) {
                workspace.build(listOf(a1, a2), 500_000)
            }
            val proof = workspace.build(listOf(a2, b2), 500_000)
            val old = workspace.outputForTest(proof)
            val kept = workspace.sourceForTest(PacketFixture.APPLICATION)
            val before = kept.readBytes()
            workspace.sourceForTest(PacketFixture.DECLARATION).appendBytes(byteArrayOf(1))
            assertThrows(PacketProofWorkspace.StaleFixture::class.java) { workspace.render(proof, 0) }
            assertFalse("a stale proof is immediately removed", old.exists())
            assertThrows(PacketProofWorkspace.StaleFixture::class.java) {
                workspace.build(listOf(a2, b2), 500_000)
            }
            assertFalse(old.exists())
            assertArrayEquals(before, kept.readBytes())
            assertEquals(setOf("A-fixture.pdf", "B-fixture.pdf"),
                requireNotNull(workspace.directoryForTest().list()).toSet())
        }
    }

    @Test fun cancellationAfterRealFirstRunDiscardsPartialOutputAndCloseDiscardsFixtures() = onWorker {
        lateinit var workspace: PacketProofWorkspace
        var interrupt = true
        workspace = PacketProofWorkspace(app) { run ->
            if (run == 0 && interrupt) workspace.cancelBuild()
        }
        val owned = workspace.directoryForTest()
        workspace.use {
            workspace.prepare()
            val originalA = workspace.sourceForTest(PacketFixture.APPLICATION).readBytes()
            val originalB = workspace.sourceForTest(PacketFixture.DECLARATION).readBytes()
            assertThrows(CancellationException::class.java) {
                workspace.build(listOf(a1, b1), 500_000)
            }
            assertEquals(setOf("A-fixture.pdf", "B-fixture.pdf"), requireNotNull(owned.list()).toSet())
            interrupt = false
            workspace.clearCancellation()
            val retry = workspace.build(listOf(a1, b1), 500_000)
            assertOutput(workspace.outputForTest(retry), listOf(a1, b1))
            assertArrayEquals(originalA, workspace.sourceForTest(PacketFixture.APPLICATION).readBytes())
            assertArrayEquals(originalB, workspace.sourceForTest(PacketFixture.DECLARATION).readBytes())
        }
        assertFalse("closing the private session removes its whole owned workspace", owned.exists())
    }

    @Test fun localizedWholeByteLimitsAreExactAndNoInvalidLimitPasses() {
        assertEquals(500_000L, PacketSizeRule.parse("५०००००"))
        assertEquals(500_000L, PacketSizeRule.parse(" 500000 "))
        for (bad in listOf("", "0", "20000001", "1.5", "500 KB", "1,000", "-1", "1000000000")) {
            assertNull(bad, PacketSizeRule.parse(bad))
        }
        assertFalse(PacketSizeRule.fits(0L, 1))
        assertFalse(PacketSizeRule.fits(500_001, 500_000))
        assertTrue(PacketSizeRule.fits(500_000, 500_000))
    }

    @Test fun humanUnitsNeverRoundTheUsersByteLimit() {
        val kb = PacketLimitUnit.KILOBYTES
        val mb = PacketLimitUnit.MEGABYTES
        assertEquals(500_000L, PacketSizeRule.parse("500", kb))
        assertEquals(1_001L, PacketSizeRule.parse("1.001", kb))
        assertEquals(2_000_001L, PacketSizeRule.parse("२.०००००१", mb))
        assertEquals(1L, PacketSizeRule.parse("0.000001", mb))
        assertEquals(20_000_000L, PacketSizeRule.parse("20", mb))
        assertNull(PacketSizeRule.parse("20.000001", mb))
        assertNull(PacketSizeRule.parse("0.0001", kb))
        assertNull(PacketSizeRule.parse("1,000", kb))
        assertNull(PacketSizeRule.parse("1.1", PacketLimitUnit.BYTES))
        assertTrue(PacketSizeRule.fits(1_001L, requireNotNull(PacketSizeRule.parse("1.001", kb))))
        assertFalse(PacketSizeRule.fits(1_002L, requireNotNull(PacketSizeRule.parse("1.001", kb))))
    }

    private fun onWorker(block: () -> Unit) {
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit(Callable { block() }).get(50, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw (e.cause ?: e)
        } finally {
            executor.shutdownNow()
        }
    }

    // AGP's Kotlin API surface intentionally excludes java.desktop. As in CorpusToolsTest,
    // bridge the same independent PDFBox and host BufferedImage calls at the test-only boundary.
    private fun readIndependentSwatch(source: PDImageXObject): Int {
        val image = requireNotNull(PDImageXObject::class.java.getMethod("getImage").invoke(source))
        val awtImage = Class.forName("java.awt.image.BufferedImage")
        val int = Int::class.javaPrimitiveType!!
        return awtImage.getMethod("getRGB", int, int).invoke(image, 100, 100) as Int
    }

    private fun independentlyRenderedPixels(file: File, index: Int): List<Int> = Loader.loadPDF(file).use { doc ->
        val renderer = PDFRenderer(doc)
        val int = Int::class.javaPrimitiveType!!
        val float = Float::class.javaPrimitiveType!!
        val raster = requireNotNull(PDFRenderer::class.java.getMethod("renderImage", int, float)
            .invoke(renderer, index, 1.0f))
        val awt = Class.forName("java.awt.image.BufferedImage")
        val width = awt.getMethod("getWidth").invoke(raster) as Int
        val height = awt.getMethod("getHeight").invoke(raster) as Int
        val rgb = awt.getMethod("getRGB", int, int)
        listOf(width, height,
            rgb.invoke(raster, width * 3 / 10, height / 7) as Int,
            rgb.invoke(raster, width / 2, height / 4) as Int)
    }

    /** Independent desktop PDFBox parser inspects embedded image pixels, not app recipe labels. */
    private fun assertOutput(file: File, plan: List<PacketPage>) = Loader.loadPDF(file).use { doc ->
        assertEquals(plan.size, doc.numberOfPages)
        plan.forEachIndexed { i, expected ->
            val resources = doc.getPage(i).resources
            val raster = resources.xObjectNames.map { resources.getXObject(it) }
                .filterIsInstance<PDImageXObject>().single()
            val actual = readIndependentSwatch(raster)
            val known = PacketProofWorkspace.swatch(expected)
            for (shift in listOf(16, 8, 0)) {
                val diff = abs((actual shr shift and 0xff) - (known shr shift and 0xff))
                assertTrue("output slot ${i + 1} must have ${expected.marker}'s actual raster", diff <= 20)
            }
        }
    }
}
