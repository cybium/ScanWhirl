package com.scanwhirl.app.util.pdfengine

import android.graphics.Bitmap
import com.scanwhirl.app.pdf.engine.PdfRect
import java.io.Closeable
import java.io.File

/**
 * What the repository needs to know about an opened digital PDF before it decides
 * whether an operation is allowed. Feature flags are facts, not policy: later slices
 * turn them into refusals (signed/interactive documents are view-only, redaction is
 * its own gate, and so on). No field is inferred from a filename or a preview cache.
 */
data class PdfInspection(
    val pageCount: Int,
    val bytes: Long,
    val version: String,
    val hasText: Boolean,
    val hasAcroForm: Boolean,
    val hasXfa: Boolean,
    val hasEmbeddedFiles: Boolean,
    val hasJavaScript: Boolean,
    val hasSignature: Boolean,
    val hasOpenAction: Boolean,
    /** True when the source bytes looked password-protected; the adapter already opened it. */
    val sourceWasEncrypted: Boolean
)

/** One page of production text extraction; the actual glyph text is kept, not normalised. */
data class PdfTextPage(val index: Int, val text: String)

/**
 * Geometry W7b-2's `pages.v1` manifest needs: page index, media/crop boxes in PDF
 * points, and the normalised clockwise rotation. Boxes are the values PDFBox exposes
 * for the page; the adapter does not re-derive them from a preview.
 */
data class PdfPageInfo(
    val index: Int,
    val mediaBox: PdfRect,
    val cropBox: PdfRect,
    val rotation: Int
) {
    val widthPoints: Float
        get() = if (rotation % 180 == 0) cropBox.width else cropBox.height

    val heightPoints: Float
        get() = if (rotation % 180 == 0) cropBox.height else cropBox.width
}

/**
 * A verified plain-text working PDF and its page count. A handle opened from the
 * library is read-only; [DigitalPdfEngine.beginEdit] returns a writable private copy,
 * so no edit can ever mutate the authoritative canonical bytes by accident.
 */
class DigitalPdfHandle internal constructor(
    val file: File,
    pageCount: Int,
    val writable: Boolean,
    internal val owned: Boolean,
    digest: String = "",
    internal var remoteToken: String? = null,
    internal var release: (() -> Unit)? = null
) : Closeable {

    var pageCount: Int = pageCount
        internal set

    var digest: String = digest
        internal set

    override fun close() {
        release?.invoke()
        if (owned) file.delete()
    }
}

/**
 * Production surface of the W7a engine. It intentionally has no password-writing
 * operation: protection stays in util/PdfEncryptor + util/PdfDecryptor (JCA), and the
 * adapter only ever receives plain bytes after [open] has proved they are plain.
 *
 * Every method is off the UI thread. [cancel] is cooperative: it stops the queue and
 * is checked between pages and immediately before a staged file becomes visible.
 */
interface DigitalPdfEngine : Closeable {

    val caps: DigitalPdfCaps

    /** Cheap bounds, then a full plain open; feature flags come from the verified document. */
    fun inspect(source: File, password: String? = null): PdfInspection

    /** Opens a verified plain handle. A protected source is decrypted by the app JCA path. */
    fun open(source: File, password: String? = null): DigitalPdfHandle

    /** Copies verified canonical bytes into a private writable handle; the source is untouched. */
    fun beginEdit(source: DigitalPdfHandle): DigitalPdfHandle

    /** Creates a fresh, empty page container (no pages) for a later assembly. */
    fun createEmpty(destination: File): DigitalPdfHandle

    /** Fresh page graph containing only [indices], in that order. Text is verified before publish. */
    fun copyPages(source: DigitalPdfHandle, indices: IntArray, destination: File): DigitalPdfHandle

    /** Assembles [sources] in order; every source must already be a verified plain handle. */
    fun merge(sources: List<DigitalPdfHandle>, destination: File): DigitalPdfHandle

    /** In-place working-copy edits; the handle must come from [beginEdit]. */
    fun reorder(handle: DigitalPdfHandle, order: IntArray)

    fun rotate(handle: DigitalPdfHandle, pageIndex: Int, degrees: Int)

    fun delete(handle: DigitalPdfHandle, indices: IntArray)

    /** Appends an image XObject and text; never overwrites the original content stream. */
    fun overlay(
        handle: DigitalPdfHandle,
        pageIndex: Int,
        signaturePng: ByteArray,
        rect: PdfRect,
        text: String,
        date: String
    )

    /** Fresh full rewrite; only the redacted page becomes an image page. */
    fun redact(
        source: DigitalPdfHandle,
        pageIndex: Int,
        boxes: List<PdfRect>,
        destination: File
    ): DigitalPdfHandle

    /** Full save (never incremental) of a verified handle, with text parity before publish. */
    fun saveFull(handle: DigitalPdfHandle, destination: File): DigitalPdfHandle

    /**
     * Fresh page graph for each range, published into [destinationDir] as `part-0.pdf` ...;
     * all parts are verified before the first one becomes visible, and a failure or cancel
     * removes every part this call wrote. W7b-4's repository group transaction seals the
     * documents that contain these PDFs.
     */
    fun split(source: DigitalPdfHandle, ranges: List<IntRange>, destinationDir: File): List<DigitalPdfHandle>

    /** Production extraction; separate from the engine's QA text read. */
    fun extractText(handle: DigitalPdfHandle, pages: IntArray? = null): List<PdfTextPage>

    /** Page count, media/crop boxes and normalised rotation, bounded by the page budget. */
    fun inspectPages(handle: DigitalPdfHandle): List<PdfPageInfo>

    /** Renders one page within the pixel caps; the bitmap is allocated only after the check. */
    fun renderPage(
        handle: DigitalPdfHandle,
        pageIndex: Int,
        maxWidthPx: Int,
        maxHeightPx: Int
    ): Bitmap

    /**
     * Digital image compression is not enabled in this build; W7b-6 owns the pass and
     * its text-parity proof. The capability must refuse, never fall back to a raster
     * rebuild of the whole document.
     */
    fun compressImages(handle: DigitalPdfHandle, destination: File, quality: Int): DigitalPdfHandle

    fun cancel()

    val isCancelled: Boolean
}
