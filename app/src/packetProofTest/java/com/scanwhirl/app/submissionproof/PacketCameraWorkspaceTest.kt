package com.scanwhirl.app.submissionproof

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Synthetic data enters the worker boundary directly. This is not a real Android camera test. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PacketCameraWorkspaceTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val a = PacketFixture.APPLICATION
    private val b = PacketFixture.DECLARATION

    @Test fun freshGroupsBuildRealOrderedPdfWithNoSourceMetadataAndExactLimit() = onWorker {
        val sourceA = taggedJpeg(Color.RED)
        val sourceB = taggedJpeg(Color.BLUE)
        val sourceB2 = taggedJpeg(Color.GREEN)
        val untouched = listOf(sourceA, sourceB, sourceB2).map(ByteArray::copyOf)
        val named = namedPacketFiles()
        val workspace = PacketProofWorkspace(app, cameraTrial = true)
        workspace.use {
            assertThrows(IllegalStateException::class.java) { workspace.prepare() }
            val first = workspace.sealCameraGroup(a, listOf(sourceA::inputStream))
            assertEquals(listOf(PacketPage(a, 0)), first)
            assertThrows(PacketProofWorkspace.BadSelection::class.java) {
                workspace.build(listOf(first.single(), PacketPage(b, 0)), 2_000_000)
            }
            val second = workspace.sealCameraGroup(b, listOf(sourceB::inputStream, sourceB2::inputStream))
            assertEquals(listOf(PacketPage(b, 0), PacketPage(b, 1)), second)
            val recipe = listOf(second[1], first.single(), second[0])
            val proof = workspace.build(recipe, 2_000_000)
            val output = workspace.cameraOutputForTest(proof)
            assertEquals(recipe, proof.pages)
            assertTrue(proof.fitsLimit)
            assertEquals(output.size.toLong(), proof.bytes)
            assertFalse(output.toString(Charsets.ISO_8859_1).contains(PRIVATE_COMMENT))
            assertFalse(PacketSizeRule.fits(proof.bytes, proof.bytes - 1))
            assertTrue(PacketSizeRule.fits(proof.bytes, proof.bytes))
            assertTrue(PacketSizeRule.fits(proof.bytes, proof.bytes + 1))
            assertRasterOrder(output, listOf(Color.GREEN, Color.RED, Color.BLUE))
            workspace.dropPreview()
            assertThrows(PacketProofWorkspace.StalePreview::class.java) {
                workspace.cameraOutputForTest(proof)
            }
        }
        assertTrue(workspace.isDisposed())
        assertEquals(named, namedPacketFiles())
        listOf(sourceA, sourceB, sourceB2).zip(untouched).forEach { (actual, prior) ->
            assertArrayEquals(prior, actual)
        }
    }

    @Test fun failedSecondImageCannotPartiallyReplaceKnownSourcesAndRetryCanSucceed() = onWorker {
        val valid = taggedJpeg(Color.RED)
        PacketProofWorkspace(app, cameraTrial = true).use { workspace ->
            workspace.sealCameraGroup(a, listOf(valid::inputStream))
            assertThrows(IllegalStateException::class.java) {
                workspace.sealCameraGroup(a, listOf(valid::inputStream))
            }
            assertThrows(IllegalArgumentException::class.java) {
                workspace.sealCameraGroup(b, listOf<() -> InputStream>(valid::inputStream, { byteArrayOf(0).inputStream() }))
            }
            assertTrue(workspace.cameraSourcePresentForTest(a))
            assertFalse(workspace.cameraSourcePresentForTest(b))
            val retry = workspace.sealCameraGroup(b, listOf(valid::inputStream)).single()
            assertEquals(PacketPage(b, 0), retry)
            // The UI may cancel after worker commit, but before it accepts the returned page list.
            workspace.discardCameraGroup(b)
            assertTrue(workspace.cameraSourcePresentForTest(a))
            assertFalse(workspace.cameraSourcePresentForTest(b))
            workspace.sealCameraGroup(b, listOf(valid::inputStream))
            val proof = workspace.build(listOf(PacketPage(b, 0), PacketPage(a, 0)), 2_000_000)
            assertTrue(proof.fitsLimit)
            assertRasterOrder(workspace.cameraOutputForTest(proof), listOf(Color.RED, Color.RED))
        }
    }

    @Test fun cancelDuringBoundedReadClosesStreamAndLeavesNoPartialGroup() = onWorker {
        val valid = taggedJpeg(Color.BLUE)
        var cancelled = false
        var closed = false
        val input = object : InputStream() {
            private val delegate = valid.inputStream()
            override fun read(): Int = delegate.read()
            override fun read(dst: ByteArray, off: Int, len: Int): Int {
                cancelled = true
                return delegate.read(dst, off, len)
            }
            override fun close() { closed = true; delegate.close() }
        }
        PacketProofWorkspace(app, cameraTrial = true).use { workspace ->
            assertThrows(CancellationException::class.java) {
                workspace.sealCameraGroup(a, listOf({ input }), { cancelled })
            }
            assertTrue(closed)
            assertFalse(workspace.cameraSourcePresentForTest(a))
            assertFalse(workspace.cameraSourcePresentForTest(b))
            workspace.sealCameraGroup(a, listOf(valid::inputStream))
        }
    }

    @Test fun discardingAnActivityInstanceDoesNotAllowASecondInstanceToResumeItsPaper() = onWorker {
        val start = namedPacketFiles()
        val valid = taggedJpeg(Color.BLUE)
        val old = PacketProofWorkspace(app, cameraTrial = true)
        val proof = old.use {
            old.sealCameraGroup(a, listOf(valid::inputStream))
            old.sealCameraGroup(b, listOf(valid::inputStream))
            old.build(listOf(PacketPage(a, 0), PacketPage(b, 0)), 2_000_000)
        }
        assertTrue(old.isDisposed())
        assertThrows(PacketProofWorkspace.StalePreview::class.java) { old.cameraOutputForTest(proof) }
        PacketProofWorkspace(app, cameraTrial = true).use { fresh ->
            assertFalse(fresh.cameraSourcePresentForTest(a))
            assertFalse(fresh.cameraSourcePresentForTest(b))
            assertThrows(PacketProofWorkspace.StalePreview::class.java) { fresh.cameraOutputForTest(proof) }
        }
        assertEquals(start, namedPacketFiles())
    }

    private fun namedPacketFiles(): Set<String> =
        requireNotNull(app.cacheDir.list()).filter { it.startsWith("packet-") }.toSet()

    private fun taggedJpeg(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(96, 124, Bitmap.Config.ARGB_8888)
        val jpeg = java.io.ByteArrayOutputStream()
        try {
            bitmap.eraseColor(color)
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, jpeg))
        } finally { bitmap.recycle() }
        val bytes = jpeg.toByteArray()
        val comment = PRIVATE_COMMENT.toByteArray(Charsets.US_ASCII)
        return bytes.copyOfRange(0, 2) +
            byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0, (comment.size + 2).toByte()) +
            comment + bytes.copyOfRange(2, bytes.size)
    }

    private fun assertRasterOrder(pdf: ByteArray, expected: List<Int>) = Loader.loadPDF(pdf).use { doc ->
        assertEquals(expected.size, doc.numberOfPages)
        for ((index, color) in expected.withIndex()) {
            val page = doc.getPage(index).resources
            val x = page.xObjectNames.map { page.getXObject(it) }.filterIsInstance<PDImageXObject>().single()
            val image = requireNotNull(PDImageXObject::class.java.getMethod("getImage").invoke(x))
            val int = Int::class.javaPrimitiveType!!
            val rgb = Class.forName("java.awt.image.BufferedImage").getMethod("getRGB", int, int)
                .invoke(image, 44, 60) as Int
            for (shift in listOf(16, 8, 0)) {
                assertTrue("Wrong independently decoded pixels in output slot ${index + 1}",
                    abs((color shr shift and 0xff) - (rgb shr shift and 0xff)) < 20)
            }
        }
    }

    private fun onWorker(block: () -> Unit) {
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit(Callable { block() }).get(50, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw (e.cause ?: e)
        } finally { executor.shutdownNow() }
    }

    private companion object {
        const val PRIVATE_COMMENT = "PRIVATE TEST MARKER THAT MUST NOT BE EMBEDDED"
    }
}
