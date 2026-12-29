package com.scanwhirl.app.ui.qr

import android.graphics.BitmapFactory
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.scanwhirl.app.util.FormPresets
import java.io.InputStream

/** Single user-selected image. Never copy the source to the document library. */
internal object QrImageReader {
    private const val MAX_SIDE = 1600
    private const val MAX_BYTES = 12L * 1024 * 1024

    fun read(input: InputStream): String? {
        val bytes = FormPresets.readBounded(input, MAX_BYTES) ?: return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val longest = maxOf(options.outWidth, options.outHeight)
        if (minOf(options.outWidth, options.outHeight) <= 0 || longest > 32768) return null
        while (longest > MAX_SIDE * options.inSampleSize.coerceAtLeast(1)) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        options.inJustDecodeBounds = false
        val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val w = image.width
        val h = image.height
        val pixels = try {
            if (w !in 1..MAX_SIDE || h !in 1..MAX_SIDE) return null
            IntArray(w * h).also { image.getPixels(it, 0, w, 0, 0, w, h) }
        } finally { image.recycle() }
        return decode(w, h, pixels)
    }

    internal fun decode(w: Int, h: Int, pixels: IntArray): String? {
        if (w !in 1..MAX_SIDE || h !in 1..MAX_SIDE || pixels.size != w * h) return null
        val source = RGBLuminanceSource(w, h, pixels)
        for (value in listOf(source, source.invert())) {
            try {
                val result = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(value)),
                    mapOf(DecodeHintType.TRY_HARDER to true))
                return result.text?.takeIf { it.isNotBlank() && it.length <= QrContent.MAX_VALUE }
            } catch (_: ReaderException) {
                // Try the opposite contrast once.
            }
        }
        return null
    }
}
