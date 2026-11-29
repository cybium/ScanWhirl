package com.scanwhirl.app.util.pdfengine

import android.graphics.Bitmap
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.pdf.engine.PdfRect
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A handle owned by the engine process, addressed by a binder token. */
internal data class TransportHandle(
    val token: String?,
    val file: File,
    val pageCount: Int,
    val writable: Boolean,
    val digest: String,
    val imagesEncoded: Int = -1,
    val imagesSkipped: Int = -1
)

/** Transport-level failures. The remote facade maps these to typed PdfEngineError values. */
internal sealed class TransportException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Refused(val kind: String, message: String) : TransportException(message)
    class Crashed(cause: Throwable? = null) : TransportException("the PDF engine process stopped", cause)
    class Timeout(message: String) : TransportException(message)
    class Cancelled : TransportException("cancelled")
}

/**
 * The operation boundary used by the main-process adapter. Implementations are either
 * in-process (tests and the service implementation itself) or the Messenger transport
 * to the `:pdfengine` process.
 */
internal interface PdfEngineTransport : Closeable {
    fun inspect(source: File, password: ByteArray?): PdfInspection
    fun open(source: File, password: ByteArray?): TransportHandle
    fun beginEdit(handle: TransportHandle): TransportHandle
    fun createEmpty(destination: File): TransportHandle
    fun copyPages(handle: TransportHandle, indices: IntArray, destination: File): TransportHandle
    fun merge(handles: List<TransportHandle>, destination: File): TransportHandle
    fun reorder(handle: TransportHandle, order: IntArray)
    fun rotate(handle: TransportHandle, pageIndex: Int, degrees: Int)
    fun delete(handle: TransportHandle, indices: IntArray): Int
    fun overlay(handle: TransportHandle, payload: File)
    fun redact(source: TransportHandle, pageIndex: Int, boxes: List<PdfRect>, destination: File): TransportHandle
    fun saveFull(handle: TransportHandle, destination: File): TransportHandle
    fun compressImages(
        handle: TransportHandle,
        destination: File,
        quality: Int,
        maxImageSide: Int
    ): TransportHandle
    fun extractText(handle: TransportHandle, pages: IntArray?, destination: File)
    fun inspectPages(handle: TransportHandle): List<PdfPageInfo>
    fun renderPage(handle: TransportHandle, pageIndex: Int, maxWidthPx: Int, maxHeightPx: Int, destination: File)
    fun release(handle: TransportHandle)
    fun cancel()
}

/** In-process transport: the real core, used by the service and by unit tests. */
internal class InProcessTransport(private val engine: PdfBoxDigitalEngine) : PdfEngineTransport {

    private val handles = ConcurrentHashMap<String, DigitalPdfHandle>()

    private fun register(handle: DigitalPdfHandle): TransportHandle {
        val token = UUID.randomUUID().toString()
        handles[token] = handle
        return TransportHandle(
            token,
            handle.file,
            handle.pageCount,
            handle.writable,
            handle.digest,
            handle.imagesEncoded,
            handle.imagesSkipped
        )
    }

    private fun resolve(handle: TransportHandle): DigitalPdfHandle {
        val token = handle.token ?: throw TransportException.Crashed(IllegalStateException("a local handle has no token"))
        return handles[token] ?: throw TransportException.Crashed(IllegalStateException("the engine handle is gone"))
    }

    override fun inspect(source: File, password: ByteArray?): PdfInspection =
        engine.inspect(source, password?.toString(Charsets.UTF_8))

    override fun open(source: File, password: ByteArray?): TransportHandle =
        register(engine.open(source, password?.toString(Charsets.UTF_8)))

    override fun beginEdit(handle: TransportHandle): TransportHandle = register(engine.beginEdit(resolve(handle)))

    override fun createEmpty(destination: File): TransportHandle = register(engine.createEmpty(destination))

    override fun copyPages(handle: TransportHandle, indices: IntArray, destination: File): TransportHandle =
        register(engine.copyPages(resolve(handle), indices, destination))

    override fun merge(handles: List<TransportHandle>, destination: File): TransportHandle =
        register(engine.merge(handles.map { resolve(it) }, destination))

    override fun reorder(handle: TransportHandle, order: IntArray) = engine.reorder(resolve(handle), order)

    override fun rotate(handle: TransportHandle, pageIndex: Int, degrees: Int) =
        engine.rotate(resolve(handle), pageIndex, degrees)

    override fun delete(handle: TransportHandle, indices: IntArray): Int {
        val local = resolve(handle)
        engine.delete(local, indices)
        return local.pageCount
    }

    override fun overlay(
        handle: TransportHandle,
        payload: File
    ) {
        val overlay = PdfOverlayFile.read(payload, engine.caps)
        engine.overlay(
            resolve(handle),
            overlay.pageIndex,
            overlay.png,
            overlay.rect,
            overlay.text,
            overlay.date
        )
    }

    override fun redact(
        source: TransportHandle,
        pageIndex: Int,
        boxes: List<PdfRect>,
        destination: File
    ): TransportHandle = register(engine.redact(resolve(source), pageIndex, boxes, destination))

    override fun saveFull(handle: TransportHandle, destination: File): TransportHandle =
        register(engine.saveFull(resolve(handle), destination))

    override fun compressImages(
        handle: TransportHandle,
        destination: File,
        quality: Int,
        maxImageSide: Int
    ): TransportHandle = register(
        engine.compressImages(
            resolve(handle),
            destination,
            PdfImageCompressionPolicy(quality, maxImageSide)
        )
    )

    override fun extractText(handle: TransportHandle, pages: IntArray?, destination: File) {
        PdfTextFile.write(destination, engine.extractText(resolve(handle), pages), engine.caps)
    }

    override fun inspectPages(handle: TransportHandle): List<PdfPageInfo> =
        engine.inspectPages(resolve(handle))

    override fun renderPage(
        handle: TransportHandle,
        pageIndex: Int,
        maxWidthPx: Int,
        maxHeightPx: Int,
        destination: File
    ) {
        val bitmap = engine.renderPage(resolve(handle), pageIndex, maxWidthPx, maxHeightPx)
        try {
            FileOutputStream(destination).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }

    override fun release(handle: TransportHandle) {
        val token = handle.token ?: return
        handles.remove(token)?.close()
    }

    internal fun liveHandleCount(): Int = handles.size

    override fun cancel() = engine.cancel()

    override fun close() {
        handles.values.forEach { it.close() }
        handles.clear()
        engine.close()
    }
}

/** Overlay payload over a file; no PNG or long text crosses the binder. */
internal object PdfOverlayFile {
    data class Payload(
        val pageIndex: Int,
        val png: ByteArray,
        val rect: PdfRect,
        val text: String,
        val date: String
    )

    fun write(
        file: File,
        pageIndex: Int,
        png: ByteArray,
        rect: PdfRect,
        text: String,
        date: String,
        caps: DigitalPdfCaps
    ) {
        if (png.size > caps.maxOverlayPngBytes) {
            throw PdfEngineError.LimitExceeded("overlay image bytes")
        }
        val textBytes = text.toByteArray(Charsets.UTF_8)
        val dateBytes = date.toByteArray(Charsets.UTF_8)
        if (textBytes.size > caps.maxOverlayTextBytes || dateBytes.size > caps.maxOverlayTextBytes) {
            throw PdfEngineError.LimitExceeded("overlay text bytes")
        }
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            out.writeInt(pageIndex)
            out.writeInt(png.size)
            out.write(png)
            out.writeFloat(rect.x)
            out.writeFloat(rect.y)
            out.writeFloat(rect.width)
            out.writeFloat(rect.height)
            out.writeInt(textBytes.size)
            out.write(textBytes)
            out.writeInt(dateBytes.size)
            out.write(dateBytes)
        }
    }

    fun read(file: File, caps: DigitalPdfCaps): Payload {
        if (file.length() > caps.maxOverlayPngBytes + caps.maxOverlayTextBytes * 2L + 1024L) {
            throw PdfEngineError.LimitExceeded("overlay file bytes")
        }
        DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
            val page = input.readInt()
            val pngLength = input.readInt()
            if (pngLength < 0 || pngLength > caps.maxOverlayPngBytes) {
                throw PdfEngineError.LimitExceeded("overlay image bytes")
            }
            val png = ByteArray(pngLength)
            input.readFully(png)
            val rect = PdfRect(input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat())
            val textLength = input.readInt()
            if (textLength < 0 || textLength > caps.maxOverlayTextBytes) {
                throw PdfEngineError.LimitExceeded("overlay text bytes")
            }
            val textBytes = ByteArray(textLength)
            input.readFully(textBytes)
            val dateLength = input.readInt()
            if (dateLength < 0 || dateLength > caps.maxOverlayTextBytes) {
                throw PdfEngineError.LimitExceeded("overlay text bytes")
            }
            val dateBytes = ByteArray(dateLength)
            input.readFully(dateBytes)
            return Payload(
                page,
                png,
                rect,
                textBytes.toString(Charsets.UTF_8),
                dateBytes.toString(Charsets.UTF_8)
            )
        }
    }
}
/** Page text over a file, so large extractions never hit the binder transaction limit. */
internal object PdfTextFile {
    fun write(file: File, pages: List<PdfTextPage>, caps: DigitalPdfCaps) {
        if (pages.size > caps.maxPages) throw PdfEngineError.LimitExceeded("text page count")
        var total = 0L
        val encoded = ArrayList<Pair<Int, ByteArray>>(pages.size)
        for (page in pages) {
            val bytes = page.text.toByteArray(Charsets.UTF_8)
            if (bytes.size.toLong() > caps.maxTextPageBytes) {
                throw PdfEngineError.LimitExceeded("text page bytes")
            }
            total += bytes.size
            if (total > caps.maxTextBytes) {
                throw PdfEngineError.LimitExceeded("text result bytes")
            }
            encoded += page.index to bytes
        }
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            out.writeInt(encoded.size)
            for ((index, bytes) in encoded) {
                out.writeInt(index)
                out.writeInt(bytes.size)
                out.write(bytes)
            }
        }
    }

    fun read(file: File, caps: DigitalPdfCaps): List<PdfTextPage> {
        val maxFileBytes = caps.maxTextBytes + 16L * 1024 * 1024
        if (file.length() > maxFileBytes) {
            throw PdfEngineError.LimitExceeded("text result file")
        }
        DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
            val count = input.readInt()
            if (count < 0 || count > caps.maxPages) {
                throw PdfEngineError.LimitExceeded("text page count")
            }
            val pages = ArrayList<PdfTextPage>(count)
            var total = 0L
            repeat(count) {
                val index = input.readInt()
                val length = input.readInt()
                if (length < 0 || length.toLong() > caps.maxTextPageBytes) {
                    throw PdfEngineError.LimitExceeded("text page bytes")
                }
                total += length
                if (total > caps.maxTextBytes) {
                    throw PdfEngineError.LimitExceeded("text result bytes")
                }
                val bytes = ByteArray(length)
                input.readFully(bytes)
                pages += PdfTextPage(index, bytes.toString(Charsets.UTF_8))
            }
            return pages
        }
    }
}
