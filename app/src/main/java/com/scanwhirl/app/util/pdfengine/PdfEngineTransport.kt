package com.scanwhirl.app.util.pdfengine

import android.graphics.Bitmap
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.pdf.engine.PdfPermissions
import com.scanwhirl.app.pdf.engine.PdfRect
import com.scanwhirl.app.util.Durable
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
    val token: String,
    val pageCount: Int,
    val writable: Boolean,
    val permissions: PdfPermissions,
    val sourceWasEncrypted: Boolean
)

/** No path or descriptor: the receiver verifies its own requested staging file. */
internal data class PdfArtifactReceipt(val bytes: Long, val digest: String, val pageCount: Int = 0) {
    companion object {
        fun seal(file: File, limit: Long, pageCount: Int = 0): PdfArtifactReceipt {
            val bytes = file.length()
            if (bytes <= 0L || bytes > limit) throw PdfEngineError.LimitExceeded("artifact bytes")
            Durable.syncFile(file)
            return PdfArtifactReceipt(bytes, fileDigest(file, limit), pageCount)
        }
    }
}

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
    fun createEmpty(destination: File): PdfArtifactReceipt
    fun copyPages(handle: TransportHandle, indices: IntArray, destination: File): PdfArtifactReceipt
    fun merge(handles: List<TransportHandle>, destination: File): PdfArtifactReceipt
    fun reorder(handle: TransportHandle, order: IntArray)
    fun rotate(handle: TransportHandle, pageIndex: Int, degrees: Int)
    fun delete(handle: TransportHandle, indices: IntArray): Int
    fun overlay(handle: TransportHandle, payload: File)
    fun redact(source: TransportHandle, pageIndex: Int, boxes: List<PdfRect>, destination: File): PdfArtifactReceipt
    fun overlayMarks(handle: TransportHandle, payload: File, destination: File): PdfArtifactReceipt =
        throw PdfEngineError.UnsupportedFeature("multi-mark overlay")
    fun redactPages(source: TransportHandle, payload: File, destination: File): PdfArtifactReceipt =
        throw PdfEngineError.UnsupportedFeature("multi-page redaction")
    fun saveFull(handle: TransportHandle, destination: File): PdfArtifactReceipt
    fun extractText(handle: TransportHandle, pages: IntArray?, destination: File): PdfArtifactReceipt
    fun inspectPages(handle: TransportHandle): List<PdfPageInfo>
    fun renderPage(handle: TransportHandle, pageIndex: Int, maxWidthPx: Int, maxHeightPx: Int, destination: File): PdfArtifactReceipt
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
            handle.pageCount,
            handle.writable,
            handle.permissions,
            handle.sourceWasEncrypted
        )
    }

    private fun resolve(handle: TransportHandle): DigitalPdfHandle {
        return handles[handle.token] ?: throw TransportException.Crashed(IllegalStateException("the engine handle is gone"))
    }

    override fun inspect(source: File, password: ByteArray?): PdfInspection =
        engine.inspect(source, password?.toString(Charsets.UTF_8))

    override fun open(source: File, password: ByteArray?): TransportHandle =
        register(engine.open(source, password?.toString(Charsets.UTF_8)))

    override fun beginEdit(handle: TransportHandle): TransportHandle = register(engine.beginEdit(resolve(handle)))

    override fun createEmpty(destination: File): PdfArtifactReceipt = seal(engine.createEmpty(destination), destination)

    override fun copyPages(handle: TransportHandle, indices: IntArray, destination: File): PdfArtifactReceipt =
        seal(engine.copyPages(resolve(handle), indices, destination), destination)

    override fun merge(handles: List<TransportHandle>, destination: File): PdfArtifactReceipt =
        seal(engine.merge(handles.map { resolve(it) }, destination), destination)

    private fun seal(handle: DigitalPdfHandle, file: File): PdfArtifactReceipt =
        handle.use { PdfArtifactReceipt.seal(file, engine.caps.maxOutputBytes, it.pageCount) }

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
    ): PdfArtifactReceipt = seal(engine.redact(resolve(source), pageIndex, boxes, destination), destination)

    override fun overlayMarks(
        handle: TransportHandle,
        payload: File,
        destination: File
    ): PdfArtifactReceipt = seal(engine.overlayMarks(resolve(handle), payload, destination), destination)

    override fun redactPages(
        source: TransportHandle,
        payload: File,
        destination: File
    ): PdfArtifactReceipt = seal(engine.redactPages(resolve(source), payload, destination), destination)

    override fun saveFull(handle: TransportHandle, destination: File): PdfArtifactReceipt =
        seal(engine.saveFull(resolve(handle), destination), destination)

    override fun extractText(handle: TransportHandle, pages: IntArray?, destination: File): PdfArtifactReceipt {
        engine.writeText(resolve(handle), pages, destination)
        return PdfArtifactReceipt.seal(destination, engine.caps.textFileLimit())
    }

    override fun inspectPages(handle: TransportHandle): List<PdfPageInfo> =
        engine.inspectPages(resolve(handle))

    override fun renderPage(
        handle: TransportHandle,
        pageIndex: Int,
        maxWidthPx: Int,
        maxHeightPx: Int,
        destination: File
    ): PdfArtifactReceipt {
        engine.renderPage(resolve(handle), pageIndex, maxWidthPx, maxHeightPx).use { rendered ->
            writeRender(rendered, destination)
        }
        return PdfArtifactReceipt.seal(destination, engine.caps.renderFileLimit())
    }

    override fun release(handle: TransportHandle) {
        handles.remove(handle.token)?.close()
    }

    internal fun liveHandleCount(): Int = handles.size

    override fun cancel() = engine.cancel()

    override fun close() {
        handles.values.forEach { it.close() }
        handles.clear()
        engine.close()
    }
}

internal fun writeRender(rendered: PdfRenderedPage, file: File) {
    FileOutputStream(file).use {
        if (!rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) {
            throw PdfEngineError.VerificationFailed("the rendered page could not be encoded")
        }
    }
}

internal fun DigitalPdfCaps.renderFileLimit(): Long = maxRenderPixels * 4L + 1024 * 1024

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
        var chars = 0L
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            out.writeInt(pages.size)
            for (page in pages) {
                if (page.text.length > caps.maxTextCharsPage) {
                    throw PdfEngineError.LimitExceeded("text page characters")
                }
                val bytes = page.text.toByteArray(Charsets.UTF_8)
                if (bytes.size.toLong() > caps.maxTextPageBytes) {
                    throw PdfEngineError.LimitExceeded("text page bytes")
                }
                total += bytes.size
                chars += page.text.length
                if (total > caps.maxTextBytes) {
                    throw PdfEngineError.LimitExceeded("text result bytes")
                }
                if (chars > caps.maxTextChars) {
                    throw PdfEngineError.LimitExceeded("text result characters")
                }
                out.writeInt(page.index)
                out.writeInt(bytes.size)
                out.writeInt(page.text.length)
                out.write(bytes)
            }
        }
    }
}
