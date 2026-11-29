package com.scanwhirl.app.util.pdfengine

import android.graphics.Bitmap
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.pdf.engine.PdfPermissions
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
    val sourceWasEncrypted: Boolean,
    /** Permissions of the authenticated role; owner authentication grants all. */
    val permissions: PdfPermissions = PdfPermissions.ALL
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
 * A verified PDF session. A read handle names only its original input, and a writable
 * handle is opaque. In particular [file] never names a decrypted working copy.
 */
class DigitalPdfHandle internal constructor(
    /** Original input or verified published output; null for a private edit session. */
    val file: File?,
    pageCount: Int,
    val writable: Boolean,
    internal val owned: Boolean,
    digest: String = "",
    internal var remoteToken: String? = null,
    internal var release: (() -> Unit)? = null,
    private val backingFile: File? = file,
    internal val sourceIdentity: File? = file,
    /** Authenticated role permissions, retained for the whole handle lifetime. */
    val permissions: PdfPermissions = PdfPermissions.ALL,
    val sourceWasEncrypted: Boolean = false
) : Closeable {

    /** Only the service engine can use this; remote sessions do not contain a backing file. */
    internal val workingFile: File get() = checkNotNull(backingFile)
    private val closed = java.util.concurrent.atomic.AtomicBoolean()
    internal val isClosed: Boolean get() = closed.get()

    var pageCount: Int = pageCount
        internal set

    var digest: String = digest
        internal set

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            release?.invoke()
        } finally {
            if (owned) backingFile?.delete()
        }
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

    /** Opens a verified read session. JCA-decrypted bytes stay in the service. */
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

    /**
     * W7b-5 service-side overlay: reads a bounded [PdfStampFile] payload (marks/boxes) and
     * builds the result on the authorized working file. Never called in the main process.
     */
    fun overlayMarks(
        handle: DigitalPdfHandle,
        payload: File,
        destination: File
    ): DigitalPdfHandle = throw PdfEngineError.UnsupportedFeature("multi-mark overlay")

    /** W7b-5 service-side redaction: reads a bounded [PdfStampFile] payload. */
    fun redactPages(
        source: DigitalPdfHandle,
        payload: File,
        destination: File
    ): DigitalPdfHandle = throw PdfEngineError.UnsupportedFeature("multi-page redaction")

    /** Full save (never incremental) of a verified handle, with text parity before publish. */
    fun saveFull(handle: DigitalPdfHandle, destination: File): DigitalPdfHandle

    /**
     * Unavailable in W7b-1: the adapter refuses with `UnsupportedFeature` before any
     * staging. W7b-4 owns the crash-durable all-or-nothing group transaction.
     */
    fun split(source: DigitalPdfHandle, ranges: List<IntRange>, destinationDir: File): List<DigitalPdfHandle>

    /**
     * Production extraction as a lazy, one-page-at-a-time cursor. The main process holds
     * at most [DigitalPdfCaps.maxTextCharsPage] characters for the page it just read;
     * close the cursor to delete the bounded result file.
     */
    fun extractText(handle: DigitalPdfHandle, pages: IntArray? = null): PdfTextCursor

    /** Page count, media/crop boxes and normalised rotation, bounded by the page budget. */
    fun inspectPages(handle: DigitalPdfHandle): List<PdfPageInfo>

    /** Renders one page within the pixel caps. Close the result to recycle it and return its budget. */
    fun renderPage(
        handle: DigitalPdfHandle,
        pageIndex: Int,
        maxWidthPx: Int,
        maxHeightPx: Int
    ): PdfRenderedPage

    /**
     * Digital image compression is not enabled in this build; W7b-6 owns the pass and
     * its text-parity proof. The capability must refuse, never fall back to a raster
     * rebuild of the whole document.
     */
    fun compressImages(handle: DigitalPdfHandle, destination: File, quality: Int): DigitalPdfHandle

    fun cancel()

    val isCancelled: Boolean
}

/** A scoped bitmap; retaining or using [bitmap] after close is not supported. */
class PdfRenderedPage internal constructor(
    val bitmap: Bitmap,
    private val release: () -> Unit = {}
) : Closeable {
    private val closed = java.util.concurrent.atomic.AtomicBoolean()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            bitmap.recycle()
        } finally {
            release()
        }
    }
}
