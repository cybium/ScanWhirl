package com.scanwhirl.app.util.pdfengine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.store.SafePublish
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.Sha256
import com.tom_roush.pdfbox.contentstream.PDContentStream
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDInlineImage
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min

/**
 * A rectangle on the *displayed* page, origin top-left, values 0..1. The displayed page is
 * the crop box after `/Rotate`; `/UserUnit` changes its physical size, never a normalized
 * coordinate. Keeping marks normalized is what stops a later mark or a different crop box
 * from moving an earlier one.
 */
data class StampBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init {
        require(listOf(left, top, right, bottom).all { it.isFinite() }) { "a stamp box must be finite" }
        require(left in 0f..1f && top in 0f..1f && right in 0f..1f && bottom in 0f..1f) {
            "a stamp box must stay on the page"
        }
        require(right > left && bottom > top) { "a stamp box needs a positive area" }
    }

    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun contains(x: Float, y: Float, tolerance: Float = 0f): Boolean =
        x >= left - tolerance && x <= right + tolerance &&
            y >= top - tolerance && y <= bottom + tolerance
}

/** A mark the person placed. All positions are normalized display coordinates. */
sealed class StampMark {
    abstract val box: StampBox

    /** Transparent ink is drawn as an image XObject; it is never flattened into a page raster. */
    data class Signature(val png: ByteArray, override val box: StampBox) : StampMark()

    /** Selectable text, drawn with an embedded font where one is supplied. */
    data class Text(
        val text: String,
        override val box: StampBox,
        /** Font size as a fraction of the displayed page height, so crop/rotation/UserUnit agree. */
        val sizeFraction: Float = 0.025f
    ) : StampMark()

    /** The date is its own mark so the receipt and review can name it separately. */
    data class Date(
        val text: String,
        override val box: StampBox,
        val sizeFraction: Float = 0.025f
    ) : StampMark()
}

/** The marks one page carries. A page appears at most once in an overlay request. */
data class PageStampMarks(val pageIndex: Int, val marks: List<StampMark>)

/** A named fact proved before a staged stamp file may be published. */
data class StampCheck(val name: String, val passed: Boolean, val detail: String = "")

/** Never claim a cryptographic signature: ScanWhirl only appends visible ink and text. */
enum class SignatureValidityClaim { NONE }

data class OverlayReceipt(
    val staged: File,
    val pdfSha256: String,
    val pdfBytes: Long,
    val pageCount: Int,
    val checks: List<StampCheck>,
    val signatureValidityClaim: SignatureValidityClaim = SignatureValidityClaim.NONE
) {
    val verified: Boolean get() = checks.isNotEmpty() && checks.all { it.passed }
}

data class RedactionReceipt(
    val staged: File,
    val pdfSha256: String,
    val pdfBytes: Long,
    val pageCount: Int,
    val redactedPages: List<Int>,
    val checks: List<StampCheck>
) {
    val verified: Boolean get() = checks.isNotEmpty() && checks.all { it.passed }
}

/** A display-space page rectangle in PDF points, derived from the verified page info. */
internal data class PageFrame(
    val cropLeft: Float,
    val cropBottom: Float,
    val cropWidth: Float,
    val cropHeight: Float,
    val rotation: Int
) {
    val displayWidth: Float get() = if (rotation % 180 == 0) cropWidth else cropHeight
    val displayHeight: Float get() = if (rotation % 180 == 0) cropHeight else cropWidth

    /** display (x right, y down, origin at the crop's top-left) -> PDF user space. */
    fun displayToPdf(): Matrix = when (rotation) {
        90 -> Matrix(0f, 1f, 1f, 0f, cropLeft, cropBottom)
        180 -> Matrix(-1f, 0f, 0f, 1f, cropLeft + cropWidth, cropBottom)
        270 -> Matrix(0f, -1f, -1f, 0f, cropLeft + cropWidth, cropBottom + cropHeight)
        else -> Matrix(1f, 0f, 0f, -1f, cropLeft, cropBottom + cropHeight)
    }

    fun textMatrix(box: StampBox, baseline: Float): Matrix {
        val x = box.left * displayWidth
        val y = baseline
        val m = displayToPdf()
        // Text space has +y up; the display has +y down, so the local d is negated.
        return Matrix(
            m.scaleX, m.shearY, -m.shearX, -m.scaleY,
            m.scaleX * x + m.shearX * y + m.translateX,
            m.shearY * x + m.scaleY * y + m.translateY
        )
    }

    fun imageMatrix(box: StampBox): Matrix {
        val x = box.left * displayWidth
        val w = box.width * displayWidth
        val h = box.height * displayHeight
        val yBottom = box.bottom * displayHeight
        val m = displayToPdf()
        return Matrix(
            m.scaleX * w, m.shearY * w, -m.shearX * h, -m.scaleY * h,
            m.scaleX * x + m.shearX * yBottom + m.translateX,
            m.shearY * x + m.scaleY * yBottom + m.translateY
        )
    }
}

/**
 * Service-side rendering/text backend for the stamp builder. The main process must not
 * parse or render the source; [EngineStampBackend] is for tests and the service-side
 * [DirectStampBackend] owns PDFBox work in `:pdfengine`.
 */
internal interface StampBackend {
    val caps: DigitalPdfCaps
    val isCancelled: Boolean
    fun open(source: File): DigitalPdfHandle
    fun inspectPages(handle: DigitalPdfHandle): List<PdfPageInfo>
    fun textPages(handle: DigitalPdfHandle, pages: IntArray? = null): List<PdfTextPage>
    fun renderPage(
        handle: DigitalPdfHandle,
        pageIndex: Int,
        maxWidthPx: Int,
        maxHeightPx: Int
    ): StampBitmap
}

internal class StampBitmap(val bitmap: Bitmap, private val release: () -> Unit) : java.io.Closeable {
    override fun close() = release()
}

/** Adapter backend: for main-process tests and any in-process caller that already has a handle. */
internal class EngineStampBackend(private val engine: DigitalPdfEngine) : StampBackend {
    override val caps: DigitalPdfCaps get() = engine.caps
    override val isCancelled: Boolean get() = engine.isCancelled

    override fun open(source: File): DigitalPdfHandle = engine.open(source)

    override fun inspectPages(handle: DigitalPdfHandle): List<PdfPageInfo> =
        engine.inspectPages(handle)

    override fun textPages(handle: DigitalPdfHandle, pages: IntArray?): List<PdfTextPage> =
        engine.extractText(handle, pages).use { cursor ->
            val result = ArrayList<PdfTextPage>()
            while (true) {
                result += cursor.next() ?: break
                if (result.size > caps.maxPages) throw PdfEngineError.LimitExceeded("text pages")
            }
            result
        }

    override fun renderPage(
        handle: DigitalPdfHandle,
        pageIndex: Int,
        maxWidthPx: Int,
        maxHeightPx: Int
    ): StampBitmap {
        val rendered = engine.renderPage(handle, pageIndex, maxWidthPx, maxHeightPx)
        return StampBitmap(rendered.bitmap) { rendered.close() }
    }
}

/**
 * Direct PDFBox backend. Used only inside the `:pdfengine` service (and by its tests), on
 * the service-private working file. It never runs in the main process.
 */
internal class DirectStampBackend(
    override val caps: DigitalPdfCaps,
    private val cancelled: () -> Boolean = { false }
) : StampBackend {
    override val isCancelled: Boolean get() = cancelled()

    override fun open(source: File): DigitalPdfHandle {
        val count = load(source).use { it.numberOfPages }
        return DigitalPdfHandle(source, count, writable = false, owned = false)
    }

    override fun inspectPages(handle: DigitalPdfHandle): List<PdfPageInfo> {
        val file = handle.file ?: throw PdfEngineError.MalformedDocument("the working file is unavailable")
        return load(file).use { doc ->
            (0 until doc.numberOfPages).map { index ->
                val page = doc.getPage(index)
                PdfPageInfo(
                    index,
                    page.mediaBox.toPdfRect(),
                    page.cropBox.toPdfRect(),
                    ((page.rotation % 360) + 360) % 360
                )
            }
        }
    }

    override fun textPages(handle: DigitalPdfHandle, pages: IntArray?): List<PdfTextPage> {
        val file = handle.file ?: throw PdfEngineError.MalformedDocument("the working file is unavailable")
        val indices = pages ?: IntArray(handle.pageCount) { it }
        return load(file).use { doc ->
            indices.map { index ->
                if (index !in 0 until doc.numberOfPages) {
                    throw PdfEngineError.MalformedDocument("page index outside the document")
                }
                val stripper = PDFTextStripper().apply {
                    startPage = index + 1
                    endPage = index + 1
                }
                val text = stripper.getText(doc)
                if (text.length > caps.maxTextCharsPage ||
                    text.toByteArray(Charsets.UTF_8).size > caps.maxTextPageBytes
                ) throw PdfEngineError.LimitExceeded("text page")
                PdfTextPage(index, text)
            }
        }
    }

    override fun renderPage(
        handle: DigitalPdfHandle,
        pageIndex: Int,
        maxWidthPx: Int,
        maxHeightPx: Int
    ): StampBitmap {
        val file = handle.file ?: throw PdfEngineError.MalformedDocument("the working file is unavailable")
        return load(file).use { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) {
                throw PdfEngineError.MalformedDocument("page index outside the document")
            }
            val page = doc.getPage(pageIndex)
            val crop = page.cropBox
            var width = crop.width.toDouble()
            var height = crop.height.toDouble()
            if (page.rotation % 180 != 0) {
                val swap = width
                width = height
                height = swap
            }
            val scale = minOf(maxWidthPx / width, maxHeightPx / height)
            if (scale <= 0.0) throw PdfEngineError.LimitExceeded("render size")
            val w = kotlin.math.ceil(width * scale).toInt()
            val h = kotlin.math.ceil(height * scale).toInt()
            if (w.toLong() * h.toLong() > caps.maxRenderPixels) {
                throw PdfEngineError.LimitExceeded("render pixels")
            }
            StampBitmap(PDFRenderer(doc).renderImage(pageIndex, scale.toFloat(), ImageType.RGB)) {}
        }
    }

    private fun load(file: File): PDDocument = try {
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly())
    } catch (e: IOException) {
        throw PdfEngineError.MalformedDocument(e.message ?: "unreadable PDF")
    } catch (_: OutOfMemoryError) {
        throw PdfEngineError.LimitExceeded("memory")
    }

    private fun PDRectangle.toPdfRect(): com.scanwhirl.app.pdf.engine.PdfRect =
        com.scanwhirl.app.pdf.engine.PdfRect(lowerLeftX, lowerLeftY, width, height)
}

/**
 * Digital J3/J4 producer. It only ever writes a private staged PDF; the caller must run its
 * own independent check and publish through the store's verified transaction.
 *
 * Overlay appends content streams: the original text, images and vectors are untouched.
 * Redaction is a full rewrite: every redacted page becomes a fresh opaque image page with
 * the boxes burned in; every other page is imported into a brand-new object graph, its
 * resources pruned to what its content actually paints, and then imported once more so no
 * orphan object from the source survives. A redacted page is never indexed or OCR'd.
 *
 * The builder is invoked inside `:pdfengine` with [DirectStampBackend]; the main process
 * never parses or renders the source.
 */
internal class DigitalStamp(
    private val backend: StampBackend,
    private val scratchRoot: File,
    private val fontBytes: ByteArray? = null
) {

    private val caps get() = backend.caps
    private val scratchDir = File(scratchRoot, "run-${UUID.randomUUID()}").apply { mkdirs() }

    fun close() {
        scratchDir.deleteRecursively()
    }

    // ------------------------------------------------------------------ overlay

    fun overlay(
        source: File,
        pages: List<PageStampMarks>,
        destination: File
    ): OverlayReceipt {
        if (pages.isEmpty()) throw PdfEngineError.MalformedDocument("no pages were marked")
        if (pages.map { it.pageIndex }.toSet().size != pages.size) {
            throw PdfEngineError.MalformedDocument("a page appears twice in the overlay")
        }
        pages.forEach { group ->
            if (group.marks.isEmpty()) throw PdfEngineError.MalformedDocument("a page has no marks")
            group.marks.forEach { mark ->
                when (mark) {
                    is StampMark.Signature -> if (mark.png.isEmpty() ||
                        mark.png.size > caps.maxOverlayPngBytes) {
                        throw PdfEngineError.LimitExceeded("overlay image bytes")
                    }
                    is StampMark.Text -> checkText(mark.text)
                    is StampMark.Date -> checkText(mark.text)
                }
            }
        }

        val handle = backend.open(source)
        var staged: File? = null
        try {
            val infos = backend.inspectPages(handle)
            pages.forEach {
                if (it.pageIndex !in 0 until handle.pageCount) {
                    throw PdfEngineError.MalformedDocument("page index outside the document")
                }
            }
            val sourceFile = handle.file
                ?: throw PdfEngineError.MalformedDocument("the working file is unavailable")
            val sourceText = backend.textPages(handle).map { it.text }
            val doc = load(sourceFile)
            var stagedFile: File? = null
            val drawn = ArrayList<DrawnMatrix>()
            try {
                val font = loadFont(doc)
                try {
                    pages.sortedBy { it.pageIndex }.forEach { group ->
                        val page = doc.getPage(group.pageIndex)
                        val frame = frameOf(infos[group.pageIndex])
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                            group.marks.forEach { mark ->
                                when (mark) {
                                    is StampMark.Signature -> {
                                        val image = PDImageXObject.createFromByteArray(
                                            doc, mark.png, "ScanWhirlInk${drawn.size}"
                                        )
                                        val matrix = frame.imageMatrix(mark.box)
                                        cs.saveGraphicsState()
                                        cs.drawImage(image, matrix)
                                        cs.restoreGraphicsState()
                                        drawn += DrawnMatrix(group.pageIndex, "image", mark, matrix)
                                    }
                                    is StampMark.Text -> {
                                        val matrix = drawText(cs, font, mark.text, mark.box,
                                            mark.sizeFraction, frame)
                                        drawn += DrawnMatrix(group.pageIndex, "text", mark, matrix)
                                    }
                                    is StampMark.Date -> {
                                        val matrix = drawText(cs, font, mark.text, mark.box,
                                            mark.sizeFraction, frame)
                                        drawn += DrawnMatrix(group.pageIndex, "date", mark, matrix)
                                    }
                                }
                            }
                        }
                    }
                } catch (e: PdfEngineError) {
                    throw e
                } catch (e: IOException) {
                    throw PdfEngineError.Io(e)
                }
                stagedFile = temp("overlay")
                staged = stagedFile
                save(doc, stagedFile)
            } finally {
                doc.close()
            }
            val stagedPdf = stagedFile ?: throw PdfEngineError.VerificationFailed("no staged overlay")
            staged = stagedPdf

            val output = backend.open(stagedPdf)
            val outputText = try {
                backend.textPages(output).map { it.text }
            } finally {
                output.close()
            }
            val checks = ArrayList<StampCheck>()
            checks += StampCheck(
                "page-count",
                outputText.size == sourceText.size,
                "source ${sourceText.size}, output ${outputText.size}"
            )
            sourceText.forEachIndexed { index, text ->
                val before = normalize(text)
                val after = normalize(outputText.getOrNull(index) ?: "")
                val marked = pages.any { it.pageIndex == index }
                val kept = if (marked) after.contains(before) else after == before
                checks += StampCheck(
                    "original-text-preserved:page=${index + 1}",
                    kept,
                    if (kept) "" else "the source text was not preserved on page ${index + 1}"
                )
            }
            pages.forEach { group ->
                group.marks.filterNot { it is StampMark.Signature }.forEach { mark ->
                    val text = when (mark) {
                        is StampMark.Text -> mark.text
                        is StampMark.Date -> mark.text
                        else -> ""
                    }
                    checks += StampCheck(
                        "mark-text-selectable:page=${group.pageIndex + 1}",
                        normalize(outputText.getOrNull(group.pageIndex) ?: "").contains(normalize(text)),
                        "a mark is not selectable text"
                    )
                }
            }
            val matrices = readTextMatrices(stagedPdf)
            drawn.forEach { item ->
                if (item.kind == "image") return@forEach
                checks += StampCheck(
                    "mark-geometry-exact:page=${item.pageIndex + 1}:${item.kind}",
                    matrices.any { it.pageIndex == item.pageIndex && close(it.matrix, item.matrix) },
                    "the mark's text matrix is not the one the geometry produced"
                )
            }
            val raw = stagedPdf.readBytes().toString(Charsets.ISO_8859_1)
            val signatureFree = !raw.contains("/ByteRange") && !raw.contains("/Sig") &&
                !raw.contains("/AcroForm")
            checks += StampCheck(
                "no-signature-validity-claim",
                signatureFree,
                "the overlay must not create a signature dictionary or claim a valid signature"
            )
            if (checks.any { !it.passed }) {
                throw PdfEngineError.VerificationFailed(
                    checks.filter { !it.passed }.joinToString("; ") { "${it.name}: ${it.detail}" }
                )
            }
            val hash = Sha256.of(stagedPdf)
            val bytes = stagedPdf.length()
            SafePublish.publishFileBlocking(
                destination,
                expectedBytes = bytes,
                replace = true,
                isCancelled = { Thread.currentThread().isInterrupted || backend.isCancelled },
                verify = { temp ->
                    if (Sha256.of(temp) != hash) {
                        throw SafePublish.Failure.Verify("the staged overlay changed before publish")
                    }
                }
            ) { temp -> Durable.copyFile(stagedPdf, temp) }
            return OverlayReceipt(destination, hash, bytes, handle.pageCount, checks)
        } finally {
            handle.close()
            staged?.delete()
        }
    }

    // ---------------------------------------------------------------- redaction

    fun redact(
        source: File,
        boxes: Map<Int, List<StampBox>>,
        destination: File,
        secrets: List<String> = emptyList()
    ): RedactionReceipt {
        val effective = boxes.mapValues { (_, value) -> value.distinct() }
            .filterValues { it.isNotEmpty() }
        if (effective.isEmpty()) throw PdfEngineError.MalformedDocument("no areas were selected")
        effective.forEach { (page, pageBoxes) ->
            if (page < 0 || pageBoxes.size > MAX_BOXES_PER_PAGE) {
                throw PdfEngineError.MalformedDocument("page index outside the document")
            }
        }

        val handle = backend.open(source)
        var passA: File? = null
        var passB: File? = null
        var outputHandle: DigitalPdfHandle? = null
        try {
            val infos = backend.inspectPages(handle)
            effective.keys.forEach {
                if (it !in 0 until handle.pageCount) {
                    throw PdfEngineError.MalformedDocument("page index outside the document")
                }
            }
            val redactedPages = effective.keys.sorted()
            val pngs = HashMap<Int, ByteArray>()
            var renderedBytes = 0L
            redactedPages.forEach { page ->
                val png = renderRedactedPage(handle, infos[page], effective.getValue(page))
                renderedBytes += png.size
                if (renderedBytes > caps.maxDecodedAggregateBytes) {
                    throw PdfEngineError.LimitExceeded("redacted page images")
                }
                pngs[page] = png
            }

            val first = temp("redacted-a")
            passA = first
            val sourceFile = handle.file
                ?: throw PdfEngineError.MalformedDocument("the working file is unavailable")
            val sourceDoc = load(sourceFile)
            try {
                buildFirstGraph(sourceDoc, infos, pngs, first)
            } catch (e: PdfEngineError) {
                throw e
            } catch (e: IOException) {
                throw PdfEngineError.Io(e)
            } finally {
                sourceDoc.close()
            }

            val second = temp("redacted-b")
            passB = second
            val intermediate = load(first)
            try {
                buildFreshGraph(intermediate, infos, second)
            } catch (e: PdfEngineError) {
                throw e
            } catch (e: IOException) {
                throw PdfEngineError.Io(e)
            } finally {
                intermediate.close()
            }

            val outHandle = backend.open(second)
            outputHandle = outHandle
            val render: (Int) -> StampBitmap = { page ->
                val (w, h) = renderBounds(infos[page])
                backend.renderPage(outHandle, page, w, h)
            }
            val checks = RedactionOracle(caps).verify(
                second, infos.size, redactedPages.toSet(), effective, secrets, render
            )
            if (checks.any { !it.passed }) {
                throw PdfEngineError.VerificationFailed(
                    checks.filter { !it.passed }.joinToString("; ") { "${it.name}: ${it.detail}" }
                )
            }
            val hash = Sha256.of(second)
            val bytes = second.length()
            SafePublish.publishFileBlocking(
                destination,
                expectedBytes = bytes,
                replace = true,
                isCancelled = { Thread.currentThread().isInterrupted || backend.isCancelled },
                verify = { temp ->
                    if (Sha256.of(temp) != hash) {
                        throw SafePublish.Failure.Verify("the staged redaction changed before publish")
                    }
                }
            ) { temp -> Durable.copyFile(second, temp) }
            return RedactionReceipt(
                destination, hash, bytes, infos.size, redactedPages, checks
            )
        } finally {
            outputHandle?.close()
            handle.close()
            passA?.delete()
            passB?.delete()
        }
    }

    /**
     * Renders the page exactly as the review shows it, burns opaque black over every box,
     * and returns a lossless PNG. The bitmap is already rotated/cropped by the renderer, so
     * normalized display boxes are the only coordinates needed here.
     */
    private fun renderRedactedPage(
        handle: DigitalPdfHandle,
        info: PdfPageInfo,
        boxes: List<StampBox>
    ): ByteArray {
        val (maxW, maxH) = renderBounds(info)
        val rendered = backend.renderPage(handle, info.index, maxW, maxH)
        val bitmap = rendered.bitmap
        try {
            if (!bitmap.isMutable) throw PdfEngineError.VerificationFailed("the render is immutable")
            val canvas = Canvas(bitmap)
            val paint = Paint().apply {
                color = Color.BLACK
                style = Paint.Style.FILL
                isAntiAlias = false
            }
            boxes.forEach { box ->
                canvas.drawRect(
                    box.left * bitmap.width,
                    box.top * bitmap.height,
                    box.right * bitmap.width,
                    box.bottom * bitmap.height,
                    paint
                )
            }
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw PdfEngineError.VerificationFailed("the redacted page did not encode")
            }
            return out.toByteArray()
        } finally {
            rendered.close()
        }
    }

    private fun renderBounds(info: PdfPageInfo): Pair<Int, Int> {
        val w = info.widthPoints.toDouble()
        val h = info.heightPoints.toDouble()
        if (w <= 0.0 || h <= 0.0) throw PdfEngineError.MalformedDocument("the page has no drawable area")
        var scale = 2.0 // 144 dpi
        val pixels = w * h * scale * scale
        if (pixels > caps.maxRenderPixels) {
            scale *= kotlin.math.sqrt(caps.maxRenderPixels / pixels)
        }
        if (scale < 1.0) throw PdfEngineError.LimitExceeded("redaction render resolution")
        val width = ceil(w * scale).toInt().coerceIn(1, caps.maxRenderSide)
        val height = ceil(h * scale).toInt().coerceIn(1, caps.maxRenderSide)
        if (width.toLong() * height.toLong() > caps.maxRenderPixels) {
            throw PdfEngineError.LimitExceeded("render pixels")
        }
        return width to height
    }

    /** Pass A: source pages imported, carriers stripped, resources prune-ready. */
    private fun buildFirstGraph(
        source: PDDocument,
        infos: List<PdfPageInfo>,
        pngs: Map<Int, ByteArray>,
        destination: File
    ) {
        PDDocument().use { out ->
            infos.forEach { info ->
                val png = pngs[info.index]
                if (png != null) {
                    val userUnit = userUnitOf(source.getPage(info.index))
                    out.addPage(newImagePage(out, info, png, userUnit))
                } else {
                    val sourcePage = source.getPage(info.index)
                    materializeResources(sourcePage)
                    val imported = out.importPage(sourcePage)
                    sanitizePage(imported)
                    PdfResourceGraph.prune(imported)
                }
            }
            save(out, destination)
        }
    }

    /**
     * Pass B: importing only from A's page tree is the orphan filter. A's saved file still
     * contains objects A pruned from the page; B never reaches them, so a shared XObject that
     * only page 1 used cannot survive through page 2's stale resource entry.
     */
    private fun buildFreshGraph(
        intermediate: PDDocument,
        infos: List<PdfPageInfo>,
        destination: File
    ) {
        PDDocument().use { out ->
            infos.forEach { info ->
                val imported = out.importPage(intermediate.getPage(info.index))
                sanitizePage(imported)
                PdfResourceGraph.prune(imported)
            }
            save(out, destination)
        }
    }

    private fun newImagePage(
        out: PDDocument,
        info: PdfPageInfo,
        png: ByteArray,
        userUnit: Float
    ): PDPage {
        val width = info.widthPoints * userUnit
        val height = info.heightPoints * userUnit
        if (width <= 0f || height <= 0f) throw PdfEngineError.MalformedDocument("the page has no drawable area")
        val page = PDPage(PDRectangle(width, height))
        val image = PDImageXObject.createFromByteArray(out, png, "ScanWhirlRedacted")
        PDPageContentStream(out, page).use { cs ->
            cs.drawImage(image, 0f, 0f, width, height)
        }
        return page
    }

    private fun userUnitOf(page: PDPage): Float =
        (page.cosObject.getDictionaryObject(COSName.USER_UNIT) as? COSNumber)
            ?.floatValue()?.takeIf { it > 0f } ?: 1f

    private fun drawText(
        cs: PDPageContentStream,
        font: PDFont,
        text: String,
        box: StampBox,
        sizeFraction: Float,
        frame: PageFrame
    ): Matrix {
        val displayHeight = frame.displayHeight
        val displayWidth = frame.displayWidth
        var size = (sizeFraction.coerceIn(0.005f, 0.25f) * displayHeight)
        val maxWidth = box.width * displayWidth * 0.98f
        val maxHeight = box.height * displayHeight * 0.92f
        size = min(size, maxHeight)
        var width = 0f
        var attempts = 0
        while (attempts++ < 64) {
            width = try {
                font.getStringWidth(text) / 1000f * size
            } catch (_: IllegalArgumentException) {
                throw PdfEngineError.UnsupportedFeature("text the bundled font cannot show")
            } catch (e: IOException) {
                throw PdfEngineError.Io(e)
            }
            if (width <= maxWidth && size <= maxHeight) break
            size *= 0.9f
            if (size < 1f) {
                throw PdfEngineError.UnsupportedFeature("text that does not fit its box")
            }
        }
        if (width > maxWidth) throw PdfEngineError.UnsupportedFeature("text that does not fit its box")
        val baseline = box.bottom * displayHeight - size * 0.18f
        if (baseline - size < box.top * displayHeight - 1f) {
            throw PdfEngineError.UnsupportedFeature("text that does not fit its box")
        }
        val matrix = frame.textMatrix(box, baseline)
        try {
            cs.beginText()
            cs.setFont(font, size)
            cs.setTextMatrix(matrix)
            cs.showText(text)
            cs.endText()
        } catch (e: IllegalArgumentException) {
            throw PdfEngineError.UnsupportedFeature("text the bundled font cannot show")
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
        return matrix
    }

    private fun loadFont(doc: PDDocument): PDFont {
        val bytes = fontBytes ?: return PDType1Font.HELVETICA
        try {
            return PDType0Font.load(doc, ByteArrayInputStream(bytes), true)
        } catch (e: IOException) {
            throw PdfEngineError.UnsupportedFeature("a font that could not be embedded")
        }
    }

    private fun checkText(text: String) {
        if (text.isBlank()) throw PdfEngineError.MalformedDocument("blank mark text")
        val bytes = text.toByteArray(Charsets.UTF_8).size
        if (bytes > caps.maxOverlayTextBytes) throw PdfEngineError.LimitExceeded("overlay text bytes")
        if (text.any { it == '\u0000' }) throw PdfEngineError.MalformedDocument("invalid mark text")
    }

    private fun frameOf(info: PdfPageInfo): PageFrame = PageFrame(
        info.cropBox.x, info.cropBox.y, info.cropBox.width, info.cropBox.height,
        ((info.rotation % 360) + 360) % 360
    )

    private fun load(file: File): PDDocument {
        if (!scratchDir.isDirectory && !scratchDir.mkdirs()) {
            throw PdfEngineError.Io(IOException("could not create the stamp scratch folder"))
        }
        val memory = MemoryUsageSetting.setupTempFileOnly()
        memory.setTempDir(scratchDir)
        return try {
            PDDocument.load(file, memory)
        } catch (e: IOException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "unreadable PDF")
        } catch (_: OutOfMemoryError) {
            throw PdfEngineError.LimitExceeded("memory")
        } catch (_: StackOverflowError) {
            throw PdfEngineError.MalformedDocument("a recursive PDF structure")
        }
    }

    private fun save(doc: PDDocument, file: File) {
        try {
            FileOutputStream(file).use { doc.save(it) }
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
        Durable.syncFile(file)
        if (file.length() <= 0L) throw PdfEngineError.VerificationFailed("the staged PDF is empty")
        if (file.length() > caps.maxOutputBytes) throw PdfEngineError.LimitExceeded("output bytes")
    }

    private fun temp(name: String): File {
        if (!scratchDir.isDirectory && !scratchDir.mkdirs()) {
            throw PdfEngineError.Io(IOException("could not create the stamp scratch folder"))
        }
        return File(scratchDir, "$name-${UUID.randomUUID()}.pdf")
    }

    private fun materializeResources(page: PDPage) {
        if (page.cosObject.getDictionaryObject(COSName.RESOURCES) == null) {
            val inherited = page.resources ?: return
            page.cosObject.setItem(COSName.RESOURCES, inherited.cosObject)
        }
    }

    private fun sanitizePage(page: PDPage) {
        val dict = page.cosObject
        PAGE_CARRIERS.forEach { dict.removeItem(COSName.getPDFName(it)) }
    }

    private fun readTextMatrices(file: File): List<PageMatrix> {
        val doc = load(file)
        return try {
            (0 until doc.numberOfPages).flatMap { index ->
                val page = doc.getPage(index)
                val tokens = try {
                    val parser = PDFStreamParser(page as PDContentStream)
                    parser.parse()
                    parser.tokens
                } catch (e: IOException) {
                    throw PdfEngineError.MalformedDocument(e.message ?: "unreadable content stream")
                }
                val result = ArrayList<PageMatrix>()
                var operands = ArrayList<Any>(8)
                tokens.forEach { token ->
                    if (token is Operator) {
                        if (token.name == "Tm" && operands.size == 6) {
                            val values = operands.mapNotNull { (it as? COSNumber)?.floatValue() }
                            if (values.size == 6) {
                                result += PageMatrix(
                                    index,
                                    Matrix(values[0], values[1], values[2], values[3], values[4], values[5])
                                )
                            }
                        }
                        operands = ArrayList(8)
                    } else {
                        operands.add(token)
                    }
                }
                result
            }
        } finally {
            doc.close()
        }
    }

    private fun close(left: Matrix, right: Matrix): Boolean {
        val a = floatArrayOf(
            left.scaleX, left.shearY, left.shearX, left.scaleY, left.translateX, left.translateY
        )
        val b = floatArrayOf(
            right.scaleX, right.shearY, right.shearX, right.scaleY, right.translateX, right.translateY
        )
        return a.indices.all { abs(a[it] - b[it]) <= 0.05f }
    }

    private fun normalize(text: String): String = text.replace(Regex("\\s+"), "")

    private data class DrawnMatrix(
        val pageIndex: Int,
        val kind: String,
        val mark: StampMark,
        val matrix: Matrix
    )

    private data class PageMatrix(val pageIndex: Int, val matrix: Matrix)

    companion object {
        private const val MAX_BOXES_PER_PAGE = 512
        private val PAGE_CARRIERS = listOf(
            "Annots", "Metadata", "PieceInfo", "AA", "Names", "StructParents",
            "B", "Dur", "Trans", "Tabs", "Thumb", "SeparationInfo",
            "TemplateInstantiated", "PresSteps", "VP", "AF"
        )

        /** Remove scratch left by a process death. Scoped to this producer's own prefix. */
        fun sweepStale(scratchRoot: File, now: Long = System.currentTimeMillis()) {
            scratchRoot.listFiles()?.forEach { dir ->
                if (dir.isDirectory && dir.name.startsWith("run-") &&
                    now - dir.lastModified() > 60L * 60 * 1000
                ) {
                    dir.deleteRecursively()
                }
            }
        }
    }
}

/**
 * A bounded content-stream usage walk. It proves two things before a redaction may be
 * published: every kept page's resources are exactly those its content paints (an unused
 * shared XObject cannot leak), and a redacted page's resources contain one image and
 * nothing else (no font, form or annotation can carry the old text).
 */
internal object PdfResourceGraph {

    class Used {
        val xobjects = LinkedHashSet<String>()
        val fonts = LinkedHashSet<String>()
        val extGStates = LinkedHashSet<String>()
        val colorSpaces = LinkedHashSet<String>()
        val patterns = LinkedHashSet<String>()
        val shadings = LinkedHashSet<String>()
        val properties = LinkedHashSet<String>()

        fun setFor(key: COSName): Set<String> = when (key) {
            COSName.XOBJECT -> xobjects
            COSName.FONT -> fonts
            COSName.EXT_G_STATE -> extGStates
            COSName.COLORSPACE -> colorSpaces
            COSName.PATTERN -> patterns
            COSName.SHADING -> shadings
            COSName.PROPERTIES -> properties
            else -> emptySet()
        }
    }

    private val CATEGORIES = listOf(
        COSName.XOBJECT, COSName.FONT, COSName.EXT_G_STATE, COSName.COLORSPACE,
        COSName.PATTERN, COSName.SHADING, COSName.PROPERTIES
    )

    fun prune(page: PDPage) {
        val analysis = analyze(page)
        val seen = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
        analysis.dicts.forEach { resources ->
            val dict = resources.cosObject
            if (!seen.add(dict)) return@forEach
            CATEGORIES.forEach { key ->
                val sub = dict.getCOSDictionary(key) ?: return@forEach
                val used = analysis.used.setFor(key)
                val copy = COSDictionary()
                sub.keySet().forEach { name ->
                    if (name.name in used) copy.setItem(name, sub.getItem(name))
                }
                dict.setItem(key, copy)
            }
        }
    }

    fun assertEveryResourceIsPainted(page: PDPage, pageNumber: Int): String? {
        val analysis = try {
            analyze(page)
        } catch (e: PdfEngineError) {
            return e.message ?: "an unreadable page content stream"
        }
        val seen = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
        for (resources in analysis.dicts) {
            val dict = resources.cosObject
            if (!seen.add(dict)) continue
            for (key in CATEGORIES) {
                val sub = dict.getCOSDictionary(key) ?: continue
                val used = analysis.used.setFor(key)
                for (name in sub.keySet()) {
                    if (name.name !in used) {
                        return "page $pageNumber keeps an unused ${key.name} resource '${name.name}'"
                    }
                }
            }
        }
        return null
    }

    fun assertImageOnly(page: PDPage, pageNumber: Int): String? {
        val resources = page.resources ?: return "page $pageNumber has no image resources"
        val xobjects = resources.xObjectNames.toList()
        if (xobjects.size != 1) {
            return "page $pageNumber has ${xobjects.size} XObjects, not one burned image"
        }
        if (resources.fontNames.iterator().hasNext()) {
            return "page $pageNumber still has a font"
        }
        if (resources.patternNames.iterator().hasNext() ||
            resources.shadingNames.iterator().hasNext() ||
            resources.extGStateNames.iterator().hasNext()
        ) {
            return "page $pageNumber still has a paint resource"
        }
        if (resources.colorSpaceNames.iterator().hasNext()) {
            return "page $pageNumber still has a named colour space"
        }
        return null
    }

    private class Analysis(val used: Used, val dicts: List<PDResources>)

    private fun analyze(page: PDPage): Analysis {
        val used = Used()
        val dicts = ArrayList<PDResources>()
        val visitedContent = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val resources = page.resources ?: return Analysis(used, dicts)
        walk(resources, page, used, dicts, visitedContent, 0)
        return Analysis(used, dicts)
    }

    private fun walk(
        resources: PDResources,
        content: PDContentStream,
        used: Used,
        dicts: MutableList<PDResources>,
        visitedContent: MutableSet<Any>,
        depth: Int
    ) {
        if (depth > 24) throw PdfEngineError.MalformedDocument("recursive form resources")
        if (visitedContent.add(content)) dicts += resources
        val tokens = try {
            val parser = PDFStreamParser(content)
            parser.parse()
            parser.tokens
        } catch (e: IOException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "unreadable content stream")
        } catch (e: RuntimeException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "unreadable content stream")
        }
        var operands = ArrayList<Any>(8)
        var sawInlineImage = false
        tokens.forEach { token ->
            when (token) {
                is PDInlineImage -> sawInlineImage = true
                is Operator -> {
                    use(token.name, operands, resources, used, dicts, visitedContent, depth)
                    if (token.name == "BI") sawInlineImage = true
                    operands = ArrayList(8)
                }
                else -> operands.add(token)
            }
        }
        if (sawInlineImage) {
            // Inline image dictionaries can name a page colour space. Keeping every colour
            // space is safe: none can carry text, and the decoded-object scan still looks
            // inside every profile stream.
            resources.colorSpaceNames.forEach { used.colorSpaces += it.name }
        }
    }

    private fun use(
        operator: String,
        operands: List<Any>,
        resources: PDResources,
        used: Used,
        dicts: MutableList<PDResources>,
        visitedContent: MutableSet<Any>,
        depth: Int
    ) {
        val names = operands.filterIsInstance<COSName>()
        when (operator) {
            "Do" -> {
                val name = names.lastOrNull() ?: return
                used.xobjects += name.name
                val xobject = try {
                    resources.getXObject(name)
                } catch (e: IOException) {
                    throw PdfEngineError.Io(e)
                } ?: throw PdfEngineError.MalformedDocument("a painted XObject is missing")
                if (xobject is PDFormXObject) {
                    val formResources = xobject.resources ?: resources
                    walk(formResources, xobject, used, dicts, visitedContent, depth + 1)
                }
            }
            "Tf" -> names.firstOrNull()?.let { used.fonts += it.name }
            "gs" -> names.lastOrNull()?.let { used.extGStates += it.name }
            "sh" -> names.lastOrNull()?.let { used.shadings += it.name }
            "cs", "CS" -> names.lastOrNull()?.let { used.colorSpaces += it.name }
            "scn", "SCN" -> names.lastOrNull()?.let { used.patterns += it.name }
            "BDC", "DP" -> names.lastOrNull()?.let { used.properties += it.name }
            "BI", "ID", "EI",
            "q", "Q", "cm", "w", "J", "j", "M", "d", "ri", "i",
            "m", "l", "c", "v", "y", "h", "re",
            "S", "s", "f", "F", "f*", "B", "B*", "b", "b*", "n", "W", "W*",
            "BT", "ET", "Tc", "Tw", "Tz", "TL", "Tr", "Ts", "Td", "TD", "Tm", "T*",
            "Tj", "TJ", "'", "\"",
            "G", "g", "RG", "rg", "K", "k", "SC", "sc",
            "d0", "d1", "MP", "BMC", "EMC", "BX", "EX" -> Unit
            else -> throw PdfEngineError.UnsupportedFeature("the content operator '$operator'")
        }
    }
}

internal class RedactionOracle(private val caps: DigitalPdfCaps) {

    fun verify(
        output: File,
        expectedPages: Int,
        redactedPages: Set<Int>,
        boxes: Map<Int, List<StampBox>>,
        secrets: List<String>,
        render: (Int) -> StampBitmap
    ): List<StampCheck> {
        val checks = ArrayList<StampCheck>()
        var doc: PDDocument? = null
        try {
            doc = PDDocument.load(output, MemoryUsageSetting.setupTempFileOnly())
            val pageCount = doc.numberOfPages
            checks += StampCheck("page-count", pageCount == expectedPages, "$pageCount pages")
            if (pageCount != expectedPages) return checks

            boxes.forEach { (index, pageBoxes) ->
                val rendered = try {
                    render(index)
                } catch (e: PdfEngineError) {
                    checks += StampCheck(
                        "redaction-box-rendered-black:page=${index + 1}", false,
                        e.message ?: "render failed"
                    )
                    return@forEach
                }
                try {
                    pageBoxes.forEach { box ->
                        checks += blackBoxCheck(rendered.bitmap, box, index)
                    }
                } finally {
                    rendered.close()
                }
            }

            checks += structuralChecks(doc, redactedPages)
            val raw = output.readBytes()
            checks += rawChecks(raw)
            if (secrets.isNotEmpty()) {
                val found = PdfObjectScan.findInDocument(doc, secrets, caps) +
                    PdfObjectScan.findInBytes(raw, secrets)
                checks += StampCheck(
                    "decoded-objects-do-not-contain-the-secret",
                    found.isEmpty(),
                    "the secret survived in: " + found.distinct().joinToString(", ")
                )
            }
        } catch (e: PdfEngineError) {
            checks += StampCheck("output-reopen", false, e.message ?: "reopen failed")
        } catch (e: IOException) {
            checks += StampCheck("output-reopen", false, e.message ?: "reopen failed")
        } catch (_: OutOfMemoryError) {
            checks += StampCheck("output-reopen", false, "memory")
        } finally {
            doc?.close()
        }
        return checks
    }

    private fun blackBoxCheck(bitmap: Bitmap, box: StampBox, page: Int): StampCheck {
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            return StampCheck("redaction-box-rendered-black:page=${page + 1}", false, "empty render")
        }
        val steps = listOf(0.02f, 0.2f, 0.5f, 0.8f, 0.98f)
        for (fx in steps) for (fy in steps) {
            val x = ((box.left + (box.right - box.left) * fx) * bitmap.width)
                .toInt().coerceIn(0, bitmap.width - 1)
            val y = ((box.top + (box.bottom - box.top) * fy) * bitmap.height)
                .toInt().coerceIn(0, bitmap.height - 1)
            val color = bitmap.getPixel(x, y)
            val r = Color.red(color)
            val g = Color.green(color)
            val b = Color.blue(color)
            val luminance = 0.299 * r + 0.587 * g + 0.114 * b
            if (luminance > 24.0) {
                return StampCheck(
                    "redaction-box-rendered-black:page=${page + 1}", false,
                    "a pixel inside the box is not black (luminance ${luminance.toInt()})"
                )
            }
        }
        return StampCheck("redaction-box-rendered-black:page=${page + 1}", true)
    }

    private fun structuralChecks(doc: PDDocument, redactedPages: Set<Int>): List<StampCheck> {
        val checks = ArrayList<StampCheck>()
        val catalog = doc.documentCatalog.cosObject
        val forbiddenCatalog = listOf(
            "AcroForm", "Outlines", "Names", "OpenAction", "AA", "Metadata",
            "StructTreeRoot", "OCProperties", "AF", "Perms", "OutputIntents"
        )
        val catalogLeaks = forbiddenCatalog.filter { catalog.containsKey(COSName.getPDFName(it)) }
        checks += StampCheck(
            "no-document-carriers",
            catalogLeaks.isEmpty(),
            "the catalog still carries " + catalogLeaks.joinToString(", ")
        )
        val trailer = doc.document.trailer
        checks += StampCheck(
            "no-document-info",
            trailer.getDictionaryObject(COSName.INFO) == null,
            "the trailer still has an Info dictionary"
        )
        checks += StampCheck(
            "no-signature-dictionary",
            !doc.document.isEncrypted && doc.signatureDictionaries.isEmpty(),
            "the output carries a signature"
        )
        (0 until doc.numberOfPages).forEach { index ->
            val page = doc.getPage(index)
            val dict = page.cosObject
            val forbidden = listOf(
                "Annots", "Metadata", "PieceInfo", "AA", "Names", "StructParents",
                "AF", "B", "VP", "Thumb"
            ).filter { dict.containsKey(COSName.getPDFName(it)) }
            checks += StampCheck(
                "no-page-carriers:page=${index + 1}",
                forbidden.isEmpty(),
                "page ${index + 1} still carries " + forbidden.joinToString(", ")
            )
            if (index in redactedPages) {
                val imageOnly = PdfResourceGraph.assertImageOnly(page, index + 1)
                checks += StampCheck(
                    "redacted-page-is-image-only:page=${index + 1}",
                    imageOnly == null,
                    imageOnly ?: ""
                )
            } else {
                val unused = PdfResourceGraph.assertEveryResourceIsPainted(page, index + 1)
                checks += StampCheck(
                    "no-unused-resources:page=${index + 1}",
                    unused == null,
                    unused ?: ""
                )
            }
        }
        return checks
    }

    private fun rawChecks(raw: ByteArray): List<StampCheck> {
        val text = raw.toString(Charsets.ISO_8859_1)
        val eofs = Regex("%%EOF").findAll(text).count()
        val history = text.contains("/Prev")
        return listOf(
            StampCheck(
                "no-historical-revision",
                eofs == 1 && !history,
                "the output has $eofs EOF markers or an incremental /Prev"
            ),
            StampCheck(
                "no-raw-annotation-or-form-token",
                !text.contains("/Annots") && !text.contains("/AcroForm") &&
                    !text.contains("/Outlines") && !text.contains("/Metadata") &&
                    !text.contains("/EmbeddedFiles") && !text.contains("/OpenAction"),
                "a serialized carrier token survived"
            )
        )
    }

    private fun normalize(text: String): String = text.replace(Regex("\\s+"), "")
}

/** Bounded decoded-object scan shared by the runtime gate and the negative-control test. */
internal object PdfObjectScan {

    fun findInBytes(bytes: ByteArray, secrets: List<String>): List<String> {
        val haystack = bytes.toString(Charsets.ISO_8859_1)
        val found = ArrayList<String>()
        secrets.forEach { secret ->
            if (secret.isEmpty()) return@forEach
            if (haystack.contains(secret)) found += secret
            if (haystack.contains(secret.toByteArray(Charsets.UTF_16BE).toString(Charsets.ISO_8859_1)))
                found += secret
            if (haystack.contains(secret.toByteArray(Charsets.UTF_16LE).toString(Charsets.ISO_8859_1)))
                found += secret
        }
        return found
    }

    fun findInDocument(
        doc: PDDocument,
        secrets: List<String>,
        caps: DigitalPdfCaps
    ): List<String> {
        val patterns = secrets.filter { it.isNotEmpty() }
        if (patterns.isEmpty()) return emptyList()
        val found = LinkedHashSet<String>()
        val visited = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
        var decodedBytes = 0L
        var objects = 0
        doc.document.objects.forEach { objectEntry ->
            if (++objects > caps.maxObjects) throw PdfEngineError.LimitExceeded("decoded objects")
            val base = try {
                objectEntry.getObject()
            } catch (_: IOException) {
                null
            } ?: return@forEach
            val streamBytes = ArrayList<ByteArray>()
            val pending = ArrayDeque<Pair<COSBase, Int>>()
            pending.add(base to 0)
            while (pending.isNotEmpty()) {
                val (node, depth) = pending.removeFirst()
                if (depth > 64) throw PdfEngineError.MalformedDocument("a recursive object graph")
                if (!visited.add(node)) continue
                when (node) {
                    is COSObject -> node.getObject()?.let { pending.add(it to depth + 1) }
                    is COSStream -> {
                        node.keySet().forEach { key ->
                            patterns.filter { key.name.contains(it) }.forEach { found += it }
                            node.getItem(key)?.let { pending.add(it to depth + 1) }
                        }
                        val bytes = decode(node)
                        decodedBytes += bytes.size
                        if (decodedBytes > caps.maxDecodedAggregateBytes) {
                            throw PdfEngineError.LimitExceeded("decoded stream bytes")
                        }
                        streamBytes += bytes
                    }
                    is COSDictionary -> node.keySet().forEach { key ->
                        patterns.filter { key.name.contains(it) }.forEach { found += it }
                        node.getItem(key)?.let { pending.add(it to depth + 1) }
                    }
                    is COSArray -> node.forEach { value ->
                        if (value != null) pending.add(value to depth + 1)
                    }
                    is COSString -> {
                        node.bytes?.let { bytes ->
                            findInBytes(bytes, patterns).forEach { found += it }
                            decodedBytes += bytes.size
                        }
                        patterns.filter { node.string.contains(it) }.forEach { found += it }
                    }
                    is COSName -> patterns.filter { node.name.contains(it) }.forEach { found += it }
                    else -> Unit
                }
                if (decodedBytes > caps.maxDecodedAggregateBytes) {
                    throw PdfEngineError.LimitExceeded("decoded stream bytes")
                }
            }
            streamBytes.forEach { bytes ->
                findInBytes(bytes, patterns).forEach { found += it }
            }
        }
        return found.toList()
    }

    private fun decode(stream: COSStream): ByteArray {
        return try {
            stream.createInputStream().use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > 32L * 1024 * 1024) {
                        throw PdfEngineError.VerificationFailed(
                            "a decoded stream exceeds the object-scan budget"
                        )
                    }
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (e: PdfEngineError) {
            throw e
        } catch (e: IOException) {
            throw PdfEngineError.VerificationFailed(
                "a stream could not be decoded for the object scan: ${e.message ?: "unreadable"}"
            )
        } catch (e: RuntimeException) {
            throw PdfEngineError.VerificationFailed(
                "a stream could not be decoded for the object scan: ${e.message ?: "unreadable"}"
            )
        }
    }
}


