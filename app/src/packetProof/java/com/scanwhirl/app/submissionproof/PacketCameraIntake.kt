package com.scanwhirl.app.submissionproof

import android.graphics.BitmapFactory
import com.scanwhirl.app.util.ImageTools
import com.scanwhirl.app.util.PageImageFormat
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/** Camera results only. Neither this intake nor its callers write paths. */
internal object PacketCameraIntake {
    const val MAX_GROUP_PAGES = 2
    private const val MAX_ENCODED_INPUT = 6_000_000
    private const val MAX_NORMALIZED_IMAGE = 1_850_000

    fun uprightRaster(input: InputStream, checkRunning: () -> Unit): ByteArray {
        val jpeg = BoundedFolioBytes(MAX_ENCODED_INPUT, checkRunning).use { bytes ->
            val buffer = ByteArray(16 * 1024)
            try {
                while (true) {
                    checkRunning()
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(count > 0)
                    bytes.sink.write(buffer, 0, count)
                }
                bytes.copy()
            } finally { buffer.fill(0) }
        }
        try {
            PageImageFormat.checkJpeg(jpeg)
            checkRunning()
            // The normalizer re-encodes altered pixels. Its fast path retains JPEG metadata,
            // so re-encode that path too; don't put any original byte stream into the PDF.
            val upright = ImageTools.normalizePage(jpeg)
            val raster = if (upright !== jpeg) upright else {
                val image = requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
                try { ImageTools.encodeJpeg(image, 95) } finally { image.recycle() }
            }
            try {
                checkRunning()
                require(raster.size in 1..MAX_NORMALIZED_IMAGE)
                PageImageFormat.checkJpeg(raster)
                return raster
            } catch (e: Throwable) {
                raster.fill(0)
                throw e
            }
        } finally { jpeg.fill(0) }
    }
}

/** Owned JVM buffers are overwritten on close. No guarantee about GC/library/platform copies. */
internal class BoundedFolioBytes(private val max: Int, private val checkRunning: () -> Unit) :
    Closeable {
    private val chunks = mutableListOf<ByteArray>()
    private var size = 0
    private var closed = false

    init { require(max > 0) }

    private fun currentChunk(): ByteArray {
        if (size % CHUNK == 0) chunks.add(ByteArray(minOf(CHUNK, max - size)))
        return chunks.last()
    }

    // A codec may close its stream; the owner snapshots the result before wiping all chunks.
    val sink: OutputStream = object : OutputStream() {
        override fun write(b: Int) {
            checkRunning()
            require(!closed && size < max)
            currentChunk()[size % CHUNK] = b.toByte()
            size++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            checkRunning()
            require(!closed && off in 0..b.size && len in 0..minOf(b.size - off, max - size))
            var copied = 0
            while (copied < len) {
                checkRunning()
                val chunk = currentChunk()
                val inner = size % CHUNK
                val count = minOf(len - copied, chunk.size - inner)
                b.copyInto(chunk, inner, off + copied, off + copied + count)
                copied += count
                size += count
            }
        }
    }

    fun copy(): ByteArray {
        check(!closed)
        val result = ByteArray(size)
        var filled = 0
        for (chunk in chunks) {
            val count = minOf(size - filled, chunk.size)
            chunk.copyInto(result, filled, 0, count)
            filled += count
        }
        return result
    }

    override fun close() {
        chunks.forEach { it.fill(0) }
        chunks.clear()
        size = 0
        closed = true
    }

    private companion object { const val CHUNK = 64 * 1024 }
}
