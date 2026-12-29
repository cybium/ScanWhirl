package com.scanwhirl.app.ui.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class QrImageReaderTest {
    private val data = "https://example.org/scan?sample=1"
    private fun pixels(size: Int): IntArray {
        val grid = QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, size, size)
        return IntArray(size * size) { if (grid[it % size, it / size]) 0xff000000.toInt() else -1 }
    }

    @Test fun readsOrdinaryAndInvertedSymbols() {
        val p = pixels(320)
        assertEquals(data, QrImageReader.decode(320, 320, p))
        assertEquals(data, QrImageReader.decode(320, 320, IntArray(p.size) { p[it] xor 0xffffff }))
    }

    @Test fun rejectsBlankAndInvalidSources() {
        assertNull(QrImageReader.decode(60, 80, IntArray(4800) { -1 }))
        assertNull(QrImageReader.decode(4000, 4000, IntArray(1)))
        assertNull(QrImageReader.read(ByteArrayInputStream(byteArrayOf(1, 2, 3))))
    }

    @Test fun decodesPngThroughTheImageStream() {
        for (size in listOf(320, 1800)) {
            val image = android.graphics.Bitmap.createBitmap(pixels(size), size, size, android.graphics.Bitmap.Config.ARGB_8888)
            val out = java.io.ByteArrayOutputStream()
            assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out))
            image.recycle()
            assertEquals(data, QrImageReader.read(ByteArrayInputStream(out.toByteArray())))
        }
    }
}
