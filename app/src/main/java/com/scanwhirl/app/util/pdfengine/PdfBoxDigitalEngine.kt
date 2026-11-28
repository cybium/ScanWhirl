package com.scanwhirl.app.util.pdfengine

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import com.scanwhirl.app.pdf.engine.PdfBoxEngine
import com.scanwhirl.app.pdf.engine.PdfEngine
import com.scanwhirl.app.pdf.engine.PdfEngineBudgets
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.pdf.engine.PdfHandle
import com.scanwhirl.app.pdf.engine.PdfRect
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.PdfProtection
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionJavaScript
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.min

/**
 * Production adapter over the W7a [PdfBoxEngine].
 *
 * Ordering is deliberate and is the security property this class adds:
 *  1. [DigitalPdfGate.screen] reads at most 1 KiB and enforces byte/page/pixel caps.
 *  2. only then does the W7a engine parse; its probe/post-load recheck own password safety.
 *  3. every output is written to a private staging file, re-opened and compared with the
 *     source text, and only then renamed over the destination (fsync + same-volume rename).
 *
 * One adapter worker serialises all work, so the repository can never run two parses at
 * once. It is a separate queue from the engine's own single worker by construction; no
 * operation is ever submitted to both at the same time.
 */
class PdfBoxDigitalEngine(
    context: Context,
    private val gate: DigitalPdfGate = DigitalPdfGate(),
    workDir: File = File(context.applicationContext.filesDir, "pdf-engine-adapter"),
    private val delegate: PdfEngine = PdfBoxEngine(
        context.applicationContext,
        File(workDir, "box"),
        PdfEngineBudgets(
            maxInputBytes = gate.caps.maxInputBytes,
            maxOutputBytes = gate.caps.maxOutputBytes,
            maxPages = gate.caps.maxPages,
            maxRenderPixels = gate.caps.maxRenderPixels,
            wallTimeMs = gate.caps.wallTimeMs
        ),
        enforceWorkerThread = false
    ),
    private val enforceWorkerThread: Boolean = true
) : DigitalPdfEngine {

    override val caps: DigitalPdfCaps get() = gate.caps

    private val appContext = context.applicationContext
    private val dir = workDir.apply { mkdirs() }
    private val engineId = "${android.os.Process.myPid()}-${System.nanoTime()}"
    private val sequence = AtomicLong(0)
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "scanwhirl-digital-pdf").apply { isDaemon = true }
    }
    private val cancelled = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val ownedTemps = Collections.synchronizedSet(mutableSetOf<File>())

    /**
     * Test seams. They run on the adapter worker at the exact boundary they name, so a
     * test can prove "no allocation happened" and "cancel before publish" rather than
     * infer them from timing.
     */
    internal var beforeBitmapAllocation: (Int, Int) -> Unit = { _, _ -> }
    internal var beforePublish: (() -> Unit)? = null
    internal var beforeDelegateOpen: (() -> Unit)? = null

    override val isCancelled: Boolean get() = cancelled.get() || delegate.isCancelled

    private fun <T> execute(block: () -> T): T {
        if (closed.get()) throw PdfEngineError.Cancelled()
        if (enforceWorkerThread && Looper.myLooper() == Looper.getMainLooper()) {
            throw IllegalStateException("DigitalPdfEngine must not be called on the main thread")
        }
        return try {
            worker.submit(Callable {
                if (isCancelled) throw PdfEngineError.Cancelled()
                try {
                    block()
                } catch (t: Throwable) {
                    throw mapError(t)
                }
            }).get()
        } catch (e: CancellationException) {
            throw PdfEngineError.Cancelled()
        } catch (e: ExecutionException) {
            throw mapError(e.cause ?: e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw PdfEngineError.Cancelled()
        } catch (e: RejectedExecutionException) {
            throw PdfEngineError.Cancelled()
        }
    }

    /** Every failure leaving this adapter is typed; a hostile file never escapes as a crash. */
    private fun mapError(t: Throwable): PdfEngineError = when (t) {
        is PdfEngineError -> t
        is OutOfMemoryError -> PdfEngineError.LimitExceeded("memory")
        is StackOverflowError -> PdfEngineError.MalformedDocument("a recursive PDF structure")
        is Durable.SyncException -> PdfEngineError.Io(t)
        is IOException -> PdfEngineError.MalformedDocument(t.message ?: "unreadable PDF")
        is IllegalArgumentException, is IndexOutOfBoundsException, is ArithmeticException ->
            PdfEngineError.MalformedDocument(t.message ?: "invalid PDF input")
        is SecurityException -> PdfEngineError.UnsupportedFeature("a security restriction")
        is InterruptedException -> PdfEngineError.Cancelled()
        else -> PdfEngineError.Io(t)
    }

    private fun checkCancelled() {
        if (isCancelled) throw PdfEngineError.Cancelled()
    }

    private fun deadline(started: Long) = gate.checkDeadline(started)

    // ---------------------------------------------------------------- handles / staging

    private fun privateTemp(name: String): File {
        val fileName = "swpdf-adapter-$engineId-${sequence.incrementAndGet()}-$name.pdf"
        // MODE_PRIVATE creates 0600; plaintext staging never uses the default umask.
        appContext.openFileOutput(fileName, Context.MODE_PRIVATE).use { }
        val file = File(appContext.filesDir, fileName)
        ownedTemps.add(file)
        return file
    }

    private fun checkHandle(handle: DigitalPdfHandle) {
        if (!handle.file.isFile) {
            throw PdfEngineError.MalformedDocument("the PDF handle is no longer available")
        }
        if (handle.file.length() > caps.maxOutputBytes) {
            throw PdfEngineError.LimitExceeded("output bytes")
        }
        if (handle.pageCount < 0 || handle.pageCount > caps.maxPages) {
            throw PdfEngineError.LimitExceeded("page count")
        }
    }

    private fun checkWritable(handle: DigitalPdfHandle) {
        checkHandle(handle)
        if (!handle.writable) {
            throw PdfEngineError.UnsupportedFeature("an in-place edit of a read-only library PDF")
        }
    }

    private fun openVerified(screened: ScreenedPdf, password: String?): PdfHandle {
        beforeDelegateOpen?.invoke()
        val handle = delegate.open(screened.file, password)
        gate.requirePageCount(handle.pageCount)
        return handle
    }

    /** Moves a verified staging file over the destination without ever deleting it first. */
    private fun publish(staged: File, destination: File) {
        if (!staged.isFile || staged.length() <= 0L) {
            throw PdfEngineError.VerificationFailed("the staged PDF is missing or empty")
        }
        if (staged.length() > caps.maxOutputBytes) {
            throw PdfEngineError.LimitExceeded("output bytes")
        }
        if (destination.isDirectory) {
            throw PdfEngineError.MalformedDocument("the destination is a directory")
        }
        val parent = destination.absoluteFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw PdfEngineError.Io(IOException("Could not create ${parent.name}"))
        }
        checkCancelled()
        beforePublish?.invoke()
        checkCancelled()
        Durable.syncFile(staged)
        if (!Durable.renameSeam(staged, destination)) {
            throw PdfEngineError.Io(IOException("Could not replace ${destination.name} atomically"))
        }
        destination.absoluteFile.parentFile?.let { Durable.syncDir(it) }
        staged.absoluteFile.parentFile?.let { Durable.syncDir(it) }
    }

    private fun pageCountOf(file: File, started: Long): Int {
        deadline(started)
        return PDDocument.load(file).use { doc ->
            if (doc.isEncrypted) {
                throw PdfEngineError.UnsupportedFeature("an encrypted PDF reached a plain path")
            }
            doc.numberOfPages
        }
    }

    private fun textPages(file: File, indices: IntArray, started: Long): List<PdfTextPage> {
        if (indices.isEmpty()) return emptyList()
        return PDDocument.load(file).use { doc ->
            if (doc.isEncrypted) {
                throw PdfEngineError.UnsupportedFeature("an encrypted PDF reached a plain path")
            }
            if (indices.any { it !in 0 until doc.numberOfPages }) {
                throw PdfEngineError.MalformedDocument("a page index is outside the document")
            }
            val stripper = PDFTextStripper()
            indices.map { index ->
                checkCancelled()
                deadline(started)
                stripper.startPage = index + 1
                stripper.endPage = index + 1
                PdfTextPage(index, stripper.getText(doc))
            }
        }
    }

    private fun allPages(handle: DigitalPdfHandle): IntArray = IntArray(handle.pageCount) { it }

    private fun normalise(text: String): String = text.replace(WHITESPACE, " ").trim()

    private fun requireSameText(
        expected: List<PdfTextPage>,
        actual: List<PdfTextPage>,
        what: String
    ) {
        if (expected.size != actual.size) {
            throw PdfEngineError.VerificationFailed("$what page count changed")
        }
        for (i in expected.indices) {
            if (normalise(expected[i].text) != normalise(actual[i].text)) {
                throw PdfEngineError.VerificationFailed("$what changed page ${expected[i].index + 1} text")
            }
        }
    }

    // ------------------------------------------------------------------------- inspect

    override fun inspect(source: File, password: String?): PdfInspection = execute {
        val screened = gate.screen(source)
        val handle = openVerified(screened, password)
        run {
            val started = System.nanoTime()
            PDDocument.load(handle.file).use { doc ->
                if (doc.isEncrypted) {
                    throw PdfEngineError.UnsupportedFeature("an encrypted PDF reached the plain inspector")
                }
                gate.requirePageCount(doc.numberOfPages)
                deadline(started)
                val catalog = doc.documentCatalog
                val cos = catalog.cosObject
                val names = runCatching { catalog.names }.getOrNull()
                val acroForm = runCatching { catalog.acroForm }.getOrNull()
                val openAction = runCatching { catalog.openAction }.getOrNull()

                val hasXfa = runCatching {
                    acroForm?.cosObject?.containsKey(COS_XFA) == true || cos.containsKey(COS_XFA)
                }.getOrDefault(false)
                val hasEmbedded = runCatching {
                    names?.embeddedFiles != null
                }.getOrDefault(false) || cos.containsKey(COS_COLLECTION)
                val hasJavaScript = openAction is PDActionJavaScript ||
                    runCatching { names?.javaScript != null }.getOrDefault(false) ||
                    cos.containsKey(COS_AA) ||
                    doc.pages.any { page -> page.cosObject.containsKey(COS_AA) } ||
                    containsAsciiToken(handle.file, "/JavaScript", started)
                val hasSignature = runCatching { doc.signatureDictionaries.isNotEmpty() }
                    .getOrDefault(false) || cos.getDictionaryObject(COS_PERMS) != null
                val hasText = hasText(doc, started)

                PdfInspection(
                    pageCount = doc.numberOfPages,
                    bytes = screened.bytes,
                    version = screened.version,
                    hasText = hasText,
                    hasAcroForm = acroForm != null,
                    hasXfa = hasXfa,
                    hasEmbeddedFiles = hasEmbedded,
                    hasJavaScript = hasJavaScript,
                    hasSignature = hasSignature,
                    hasOpenAction = cos.containsKey(COS_OPEN_ACTION),
                    sourceWasEncrypted = password != null || PdfProtection.isEncrypted(source) == true
                )
            }
        }
    }

    private fun hasText(doc: PDDocument, started: Long): Boolean {
        val stripper = PDFTextStripper()
        val last = min(doc.numberOfPages, TEXT_SNIFF_PAGES)
        for (page in 1..last) {
            checkCancelled()
            deadline(started)
            stripper.startPage = page
            stripper.endPage = page
            if (stripper.getText(doc).isNotBlank()) return true
        }
        return false
    }

    /**
     * Bounded streaming scan for a literal PDF name. Used only for fail-closed feature
     * detection (a document whose bytes mention JavaScript is treated as scripted).
     */
    private fun containsAsciiToken(file: File, token: String, started: Long): Boolean {
        val needle = token.toByteArray(Charsets.ISO_8859_1)
        if (needle.isEmpty() || file.length() < needle.size) return false
        val buffer = ByteArray(SCAN_WINDOW + needle.size - 1)
        var carry = 0
        file.inputStream().use { input ->
            while (true) {
                checkCancelled()
                deadline(started)
                val read = input.read(buffer, carry, SCAN_WINDOW)
                if (read <= 0) return false
                val total = carry + read
                var i = 0
                val last = total - needle.size
                while (i <= last) {
                    var match = true
                    for (j in needle.indices) {
                        if (buffer[i + j] != needle[j]) {
                            match = false
                            break
                        }
                    }
                    if (match) return true
                    i++
                }
                carry = min(needle.size - 1, total)
                System.arraycopy(buffer, total - carry, buffer, 0, carry)
            }
        }
    }

    // ------------------------------------------------------------------- open / edit

    override fun open(source: File, password: String?): DigitalPdfHandle = execute {
        val screened = gate.screen(source)
        val handle = openVerified(screened, password)
        DigitalPdfHandle(handle.file, handle.pageCount, writable = false, owned = false)
    }

    override fun beginEdit(source: DigitalPdfHandle): DigitalPdfHandle = execute {
        checkHandle(source)
        val started = System.nanoTime()
        val copy = privateTemp("edit")
        Durable.copyFile(source.file, copy)
        val count = pageCountOf(copy, started)
        if (count > 0) gate.requirePageCount(count)
        DigitalPdfHandle(copy, count, writable = true, owned = true)
    }

    override fun createEmpty(destination: File): DigitalPdfHandle = execute {
        val started = System.nanoTime()
        val staged = privateTemp("empty")
        try {
            PDDocument().use { doc ->
                FileOutputStream(staged).use { stream ->
                    doc.save(BoundedOutputStream(stream, started))
                }
            }
            Durable.syncFile(staged)
            publish(staged, destination)
            DigitalPdfHandle(destination.canonicalFile, 0, writable = false, owned = false)
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    // -------------------------------------------------------------------- page graph

    override fun copyPages(
        source: DigitalPdfHandle,
        indices: IntArray,
        destination: File
    ): DigitalPdfHandle = execute {
        checkHandle(source)
        if (indices.isEmpty()) {
            throw PdfEngineError.MalformedDocument("no pages were selected")
        }
        gate.requirePageCount(indices.size)
        val started = System.nanoTime()
        val staged = privateTemp("copy")
        try {
            val result = delegate.copyPages(
                PdfHandle(source.file, source.pageCount),
                indices,
                staged.absolutePath
            )
            deadline(started)
            val before = textPages(source.file, indices, started)
            val after = textPages(staged, IntArray(indices.size) { it }, started)
            requireSameText(before, after, "the page copy")
            publish(staged, destination)
            DigitalPdfHandle(destination.canonicalFile, result.pageCount, false, false)
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    override fun merge(sources: List<DigitalPdfHandle>, destination: File): DigitalPdfHandle = execute {
        if (sources.size < 2) {
            throw PdfEngineError.MalformedDocument("merge needs at least two files")
        }
        sources.forEach { checkHandle(it) }
        val total = sources.sumOf { it.pageCount }
        gate.requirePageCount(total)
        val started = System.nanoTime()
        val staged = privateTemp("merge")
        try {
            val result = delegate.merge(sources.map { it.file }, staged.absolutePath)
            deadline(started)
            val before = ArrayList<PdfTextPage>(total)
            for (source in sources) {
                before += textPages(source.file, allPages(source), started)
            }
            requireSameText(before, textPages(staged, IntArray(total) { it }, started), "the merge")
            publish(staged, destination)
            DigitalPdfHandle(destination.canonicalFile, result.pageCount, false, false)
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    override fun reorder(handle: DigitalPdfHandle, order: IntArray) = execute {
        checkWritable(handle)
        if (order.size != handle.pageCount || order.toSet() != (0 until handle.pageCount).toSet()) {
            throw PdfEngineError.MalformedDocument("reorder needs each page exactly once")
        }
        val started = System.nanoTime()
        delegate.reorder(PdfHandle(handle.file, handle.pageCount), order)
        deadline(started)
        if (pageCountOf(handle.file, started) != handle.pageCount) {
            throw PdfEngineError.VerificationFailed("reorder changed the page count")
        }
        Unit
    }

    override fun rotate(handle: DigitalPdfHandle, pageIndex: Int, degrees: Int) = execute {
        checkWritable(handle)
        if (pageIndex !in 0 until handle.pageCount) {
            throw PdfEngineError.MalformedDocument("page index outside the document")
        }
        val started = System.nanoTime()
        delegate.rotate(PdfHandle(handle.file, handle.pageCount), pageIndex, degrees)
        deadline(started)
        if (pageCountOf(handle.file, started) != handle.pageCount) {
            throw PdfEngineError.VerificationFailed("rotation changed the page count")
        }
        Unit
    }

    override fun delete(handle: DigitalPdfHandle, indices: IntArray) = execute {
        checkWritable(handle)
        val unique = indices.toSet()
        if (unique.isEmpty() || unique.any { it !in 0 until handle.pageCount }) {
            throw PdfEngineError.MalformedDocument("page index outside the document")
        }
        if (unique.size >= handle.pageCount) {
            throw PdfEngineError.MalformedDocument("a PDF needs at least one page")
        }
        val started = System.nanoTime()
        delegate.delete(PdfHandle(handle.file, handle.pageCount), indices)
        deadline(started)
        val count = pageCountOf(handle.file, started)
        if (count != handle.pageCount - unique.size) {
            throw PdfEngineError.VerificationFailed("delete changed the page count unexpectedly")
        }
        handle.pageCount = count
        Unit
    }

    override fun overlay(
        handle: DigitalPdfHandle,
        pageIndex: Int,
        signaturePng: ByteArray,
        rect: PdfRect,
        text: String,
        date: String
    ) = execute {
        checkWritable(handle)
        if (pageIndex !in 0 until handle.pageCount) {
            throw PdfEngineError.MalformedDocument("page index outside the document")
        }
        val started = System.nanoTime()
        delegate.overlay(PdfHandle(handle.file, handle.pageCount), pageIndex, signaturePng, rect, text, date)
        deadline(started)
        if (pageCountOf(handle.file, started) != handle.pageCount) {
            throw PdfEngineError.VerificationFailed("overlay changed the page count")
        }
        Unit
    }

    override fun redact(
        source: DigitalPdfHandle,
        pageIndex: Int,
        boxes: List<PdfRect>,
        destination: File
    ): DigitalPdfHandle = execute {
        checkHandle(source)
        if (pageIndex !in 0 until source.pageCount) {
            throw PdfEngineError.MalformedDocument("page index outside the document")
        }
        if (boxes.isEmpty()) {
            throw PdfEngineError.MalformedDocument("no areas were selected")
        }
        val started = System.nanoTime()
        val staged = privateTemp("redacted")
        try {
            val result = delegate.redact(
                PdfHandle(source.file, source.pageCount),
                pageIndex,
                boxes,
                staged.absolutePath
            )
            deadline(started)
            val hidden = textPages(staged, intArrayOf(pageIndex), started)
            if (hidden.any { it.text.isNotBlank() }) {
                throw PdfEngineError.VerificationFailed("a redacted page still has a text layer")
            }
            val kept = (0 until source.pageCount).filter { it != pageIndex }.toIntArray()
            requireSameText(
                textPages(source.file, kept, started),
                textPages(staged, kept, started),
                "the redaction"
            )
            publish(staged, destination)
            DigitalPdfHandle(destination.canonicalFile, result.pageCount, false, false)
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    override fun saveFull(handle: DigitalPdfHandle, destination: File): DigitalPdfHandle = execute {
        checkHandle(handle)
        val started = System.nanoTime()
        val staged = privateTemp("full")
        try {
            PDDocument.load(handle.file).use { doc ->
                if (doc.isEncrypted) {
                    throw PdfEngineError.UnsupportedFeature("an encrypted PDF reached a plain save")
                }
                if (doc.numberOfPages != handle.pageCount) {
                    throw PdfEngineError.VerificationFailed("the handle page count is stale")
                }
                deadline(started)
                FileOutputStream(staged).use { stream ->
                    doc.save(BoundedOutputStream(stream, started))
                }
            }
            Durable.syncFile(staged)
            requireSameText(
                textPages(handle.file, allPages(handle), started),
                textPages(staged, allPages(handle), started),
                "the full save"
            )
            publish(staged, destination)
            DigitalPdfHandle(destination.canonicalFile, handle.pageCount, false, false)
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    override fun split(
        source: DigitalPdfHandle,
        ranges: List<IntRange>,
        destinationDir: File
    ): List<DigitalPdfHandle> = execute {
        checkHandle(source)
        if (ranges.isEmpty()) throw PdfEngineError.MalformedDocument("no split ranges were given")
        var total = 0L
        for (range in ranges) {
            if (range.isEmpty() || range.first < 0 || range.last >= source.pageCount) {
                throw PdfEngineError.MalformedDocument("split range outside the document")
            }
            total += range.count()
        }
        if (total > caps.maxPages) throw PdfEngineError.LimitExceeded("page count")
        val started = System.nanoTime()
        val staged = ArrayList<Pair<File, IntRange>>(ranges.size)
        try {
            for ((part, range) in ranges.withIndex()) {
                checkCancelled()
                deadline(started)
                val stage = privateTemp("split-$part")
                delegate.copyPages(
                    PdfHandle(source.file, source.pageCount),
                    range.toList().toIntArray(),
                    stage.absolutePath
                )
                val indices = range.toList().toIntArray()
                requireSameText(
                    textPages(source.file, indices, started),
                    textPages(stage, IntArray(indices.size) { it }, started),
                    "split part ${part + 1}"
                )
                staged += stage to range
            }
            if (!destinationDir.exists() && !destinationDir.mkdirs()) {
                throw PdfEngineError.Io(IOException("Could not create the split folder"))
            }
            return@execute staged.mapIndexed { part, (stage, _) ->
                val target = File(destinationDir, "part-${part + 1}.pdf")
                publish(stage, target)
                DigitalPdfHandle(target.canonicalFile, ranges[part].count(), false, false)
            }
        } finally {
            staged.forEach { (file, _) -> if (file.exists()) file.delete() }
        }
    }

    // ------------------------------------------------------------- text / render / save

    override fun extractText(handle: DigitalPdfHandle, pages: IntArray?): List<PdfTextPage> = execute {
        checkHandle(handle)
        val indices = pages ?: allPages(handle)
        if (indices.size > caps.maxPages) throw PdfEngineError.LimitExceeded("page count")
        val started = System.nanoTime()
        textPages(handle.file, indices, started)
    }

    override fun renderPage(
        handle: DigitalPdfHandle,
        pageIndex: Int,
        maxWidthPx: Int,
        maxHeightPx: Int
    ): Bitmap = execute {
        checkHandle(handle)
        if (pageIndex !in 0 until handle.pageCount) {
            throw PdfEngineError.MalformedDocument("page index outside the document")
        }
        val started = System.nanoTime()
        PDDocument.load(handle.file).use { doc ->
            if (doc.isEncrypted) {
                throw PdfEngineError.UnsupportedFeature("an encrypted PDF reached a plain render")
            }
            val page = doc.getPage(pageIndex)
            val box = page.cropBox
            var widthPoints = box.width.toDouble()
            var heightPoints = box.height.toDouble()
            if (page.rotation % 180 != 0) {
                val swap = widthPoints
                widthPoints = heightPoints
                heightPoints = swap
            }
            if (widthPoints <= 0.0 || heightPoints <= 0.0) {
                throw PdfEngineError.MalformedDocument("the page has no drawable area")
            }
            val scale = min(maxWidthPx / widthPoints, maxHeightPx / heightPoints)
            if (scale <= 0.0) {
                throw PdfEngineError.LimitExceeded("render size")
            }
            val widthPx = ceil(widthPoints * scale).toInt()
            val heightPx = ceil(heightPoints * scale).toInt()
            // The cap is checked BEFORE the renderer allocates any pixels.
            gate.requireRenderPixels(widthPx, heightPx)
            deadline(started)
            beforeBitmapAllocation(widthPx, heightPx)
            PDFRenderer(doc).renderImage(pageIndex, scale.toFloat(), ImageType.RGB)
        }
    }

    override fun compressImages(
        handle: DigitalPdfHandle,
        destination: File,
        quality: Int
    ): DigitalPdfHandle = execute {
        checkHandle(handle)
        throw PdfEngineError.UnsupportedFeature(
            "digital image compression, which arrives with W7b-6"
        )
    }

    // ----------------------------------------------------------------------- lifecycle

    override fun cancel() {
        cancelled.set(true)
        delegate.cancel()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancelled.set(true)
        delegate.cancel()
        worker.shutdown()
        try {
            if (!worker.awaitTermination(5, TimeUnit.SECONDS)) worker.shutdownNow()
        } catch (_: InterruptedException) {
            worker.shutdownNow()
            Thread.currentThread().interrupt()
        }
        delegate.close()
        synchronized(ownedTemps) {
            ownedTemps.forEach { it.delete() }
            ownedTemps.clear()
        }
        dir.deleteRecursively()
    }

    private inner class BoundedOutputStream(
        private val delegateStream: OutputStream,
        private val started: Long
    ) : OutputStream() {
        private var written = 0L

        override fun write(byte: Int) {
            count(1)
            delegateStream.write(byte)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            count(length.toLong())
            delegateStream.write(bytes, offset, length)
        }

        private fun count(bytes: Long) {
            written += bytes
            if (written > caps.maxOutputBytes) {
                throw PdfEngineError.LimitExceeded("output bytes")
            }
            gate.checkDeadline(started)
        }

        override fun flush() = delegateStream.flush()
    }

    private companion object {
        const val TEXT_SNIFF_PAGES = 8
        const val SCAN_WINDOW = 64 * 1024
        val WHITESPACE = Regex("\\s+")
        val COS_XFA: COSName = COSName.getPDFName("XFA")
        val COS_COLLECTION: COSName = COSName.getPDFName("Collection")
        val COS_AA: COSName = COSName.getPDFName("AA")
        val COS_PERMS: COSName = COSName.getPDFName("Perms")
        val COS_OPEN_ACTION: COSName = COSName.getPDFName("OpenAction")
    }
}
