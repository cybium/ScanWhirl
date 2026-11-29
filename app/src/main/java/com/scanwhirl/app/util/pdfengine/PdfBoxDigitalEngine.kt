package com.scanwhirl.app.util.pdfengine

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import com.scanwhirl.app.pdf.engine.PdfBoxEngine
import com.scanwhirl.app.pdf.engine.PdfEngine
import com.scanwhirl.app.pdf.engine.PdfEngineBudgets
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.pdf.engine.PdfHandle
import com.scanwhirl.app.pdf.engine.PdfRect
import com.scanwhirl.app.util.Durable
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.IdentityHashMap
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
import kotlin.math.max
import kotlin.math.min

private const val ADAPTER_DIR_PREFIX = "pdf-engine-adapter-"
private val PROCESS_START_TOKEN: Long = SystemClock.elapsedRealtime()

private fun defaultMemoryUsage(dir: File, caps: DigitalPdfCaps): MemoryUsageSetting {
    val scratch = File(dir, "scratch").apply { mkdirs() }
    val setting = MemoryUsageSetting.setupTempFileOnly(caps.maxScratchBytes)
    setting.setTempDir(scratch)
    return setting
}

/** SHA-256 of a file, used to bind a handle to the exact bytes that were validated. */
internal fun fileDigest(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { byte ->
        (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
    }
}


/**
 * Production adapter over the W7a [PdfBoxEngine].
 *
 * Ordering is deliberate and is the security property this class adds:
 *  1. [DigitalPdfGate.screen] reads at most 1 KiB and enforces byte caps.
 *  2. [DigitalPdfGate.scanStructure] runs a bounded lexical scan before PDFBox: object
 *     count, dictionary depth, page-tree `/Count`, `/Prev` loops and a streaming Flate
 *     decode budget/ratio.
 *  3. the W7a engine parses (its probe/post-load recheck own password safety).
 *  4. [DigitalPdfGate.validateDocument] re-opens the verified plain bytes, checks the
 *     page count from the root Pages dictionary, then walks the COS graph and decodes
 *     every stream through a counting reader (per-stream, ratio and aggregate) before
 *     any text or render.
 *  5. every output is written to a private staging file, re-opened and text-compared,
 *     fsynced, cancelled-checked again, and only then renamed over the destination.
 *
 * Staging lives in an adapter-owned directory and is swept at construction; a handle
 * that owns a decrypted temp deletes it when the handle closes.
 */
class PdfBoxDigitalEngine(
    context: Context,
    internal val gate: DigitalPdfGate = DigitalPdfGate(),
    workDir: File = File(
        context.applicationContext.filesDir,
        "$ADAPTER_DIR_PREFIX" + "main-${android.os.Process.myPid()}-$PROCESS_START_TOKEN-${System.nanoTime()}"
    ),
    role: String = "main",
    memoryFactory: (() -> MemoryUsageSetting)? = null,
    delegateEngine: PdfEngine? = null,
    private val enforceWorkerThread: Boolean = true
) : DigitalPdfEngine {

    override val caps: DigitalPdfCaps get() = gate.caps

    private val appContext = context.applicationContext
    private val dir = workDir
    private val memory: () -> MemoryUsageSetting = memoryFactory ?: { defaultMemoryUsage(dir, gate.caps) }
    private val sequence = AtomicLong(0)
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "scanwhirl-digital-pdf").apply { isDaemon = true }
    }
    private val cancelled = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val delegate: PdfEngine

    /**
     * Test seams. They run on the adapter worker at the exact boundary they name, so a
     * test can prove "no allocation happened", "cancel during fsync" and "free space
     * refused before staging" rather than infer them from timing.
     */
    internal var beforeBitmapAllocation: (Int, Int) -> Unit = { _, _ -> }
    internal var beforePublish: (() -> Unit)? = null
    internal var beforeDelegateOpen: (() -> Unit)? = null
    internal var beforeDelegateOperation: (() -> Unit)? = null
    internal var freeSpaceProbe: (File) -> Long = { it.usableSpace }

    init {
        gate.memoryUsage = memory
        synchronized(LIVE_LOCK) {
            liveAdapterDirs.add(dir.absolutePath)
            sweepStaleAdapterDirsLocked(role)
            dir.mkdirs()
        }
        delegate = delegateEngine ?: PdfBoxEngine(
            appContext,
            File(dir, "box"),
            PdfEngineBudgets(
                maxInputBytes = gate.caps.maxInputBytes,
                maxOutputBytes = gate.caps.maxOutputBytes,
                maxPages = gate.caps.maxPages,
                maxRenderPixels = gate.caps.maxRenderPixels,
                maxTextContentBytes = gate.caps.maxTextContentBytes,
                maxTextPageBytes = gate.caps.maxTextPageBytes,
                maxTextBytes = gate.caps.maxTextBytes,
                maxTextGlyphs = gate.caps.maxTextGlyphs,
                wallTimeMs = gate.caps.wallTimeMs
            ),
            enforceWorkerThread = false,
            memoryUsage = memory
        )
    }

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
        is VirtualMachineError, is ThreadDeath -> throw t
        else -> PdfEngineError.Io(t)
    }

    private fun checkCancelled() {
        if (isCancelled) throw PdfEngineError.Cancelled()
    }

    private fun deadline(started: Long) = gate.checkDeadline(started)

    private inline fun <T> io(block: () -> T): T = try {
        block()
    } catch (e: PdfEngineError) {
        throw e
    } catch (e: IOException) {
        throw PdfEngineError.Io(e)
    }

    private fun canonical(file: File): String = try {
        file.canonicalPath
    } catch (e: IOException) {
        throw PdfEngineError.Io(e)
    }

    private fun samePath(left: File, right: File): Boolean = canonical(left) == canonical(right)

    private fun requireDistinct(destination: File, sources: List<File>) {
        val target = canonical(destination)
        for (source in sources) {
            if (canonical(source) == target) {
                throw PdfEngineError.UnsupportedFeature("publishing over the source PDF")
            }
        }
    }

    // ---------------------------------------------------------------- handles / staging

    private fun sweepStaleAdapterDirsLocked(role: String) {
        val prefix = "$ADAPTER_DIR_PREFIX$role-"
        appContext.filesDir.listFiles { file ->
            file.isDirectory && file.name.startsWith(prefix) &&
                file.absolutePath !in liveAdapterDirs
        }?.forEach { it.deleteRecursively() }
        if (role == "main") {
            // Prefix owned by the adapter before staging moved into its own directory.
            appContext.filesDir.listFiles { file ->
                !file.isDirectory && file.name.startsWith("swpdf-adapter-")
            }?.forEach { it.delete() }
        }
    }

    private fun privateTemp(name: String): File {
        val file = File(dir, "stage-${sequence.incrementAndGet()}-$name.pdf")
        io { FileOutputStream(file).use { } }
        return file
    }

    internal fun stagedPaths(): List<File> =
        dir.listFiles { file -> file.isFile && file.name.startsWith("stage-") }
            ?.sortedBy { it.name }
            .orEmpty()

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
        if (handle.digest.isNotEmpty() && fileDigest(handle.file) != handle.digest) {
            throw PdfEngineError.MalformedDocument("the PDF changed after it was opened")
        }
    }

    private fun checkWritable(handle: DigitalPdfHandle) {
        checkHandle(handle)
        if (!handle.writable) {
            throw PdfEngineError.UnsupportedFeature("an in-place edit of a read-only library PDF")
        }
    }

    private fun loadPlainDocument(file: File, started: Long): PDDocument {
        deadline(started)
        val length = file.length()
        if (length <= 0L) throw PdfEngineError.MalformedDocument("the PDF is empty")
        if (length > caps.maxInputBytes) throw PdfEngineError.LimitExceeded("input bytes")
        val doc = try {
            PDDocument.load(file, memory())
        } catch (e: IOException) {
            throw PdfEngineError.MalformedDocument(e.message ?: "unreadable PDF")
        } catch (e: OutOfMemoryError) {
            throw PdfEngineError.LimitExceeded("memory")
        } catch (e: StackOverflowError) {
            throw PdfEngineError.MalformedDocument("a recursive PDF structure")
        }
        if (doc.isEncrypted || doc.document.trailer?.containsKey(COSName.ENCRYPT) == true) {
            doc.close()
            throw PdfEngineError.UnsupportedFeature("an encrypted PDF reached a plain path")
        }
        return doc
    }

    private class Opened(
        val handle: PdfHandle,
        val doc: PDDocument,
        val decrypted: Boolean,
        val sourceEncrypted: Boolean,
        val pageCount: Int,
        val digest: String
    )

    private fun openValidated(screened: ScreenedPdf, password: String?, started: Long): Opened {
        // Caps, loops and structural floods are final. A closure/stream-end violation is
        // only a fast-path miss: PDFBox may repair it, and the post-load walk still owns
        // every cap and the /Encrypt recheck.
        val repairablePreScan = try {
            gate.scanStructure(screened.file, started)
            false
        } catch (e: PdfEngineError.MalformedDocument) {
            if (!e.repairable) throw e
            true
        }
        beforeDelegateOpen?.invoke()
        val handle = try {
            if (repairablePreScan) delegate.openLenient(screened.file, password)
            else delegate.open(screened.file, password)
        } catch (e: PdfEngineError) {
            if (e is PdfEngineError.MalformedDocument || e is PdfEngineError.UnsupportedFeature) {
                delegate.openLenient(screened.file, password)
            } else {
                throw e
            }
        }
        val decrypted = !samePath(handle.file, screened.file)
        try {
            // The post-load walk re-opens the (plain) bytes and rechecks /Encrypt before
            // touching the page tree, so a lenient parse cannot smuggle encrypted bytes
            // or a page bomb into text/render work.
            val validated = gate.validateDocument(handle.file, started)
            if (validated.pageCount > caps.maxPages) {
                throw PdfEngineError.LimitExceeded("page count")
            }
            val digest = fileDigest(handle.file)
            return Opened(
                handle,
                validated.doc,
                decrypted,
                handle.sourceEncrypted,
                validated.pageCount,
                digest
            )
        } catch (t: Throwable) {
            if (decrypted) handle.file.delete()
            throw t
        }
    }

    private fun usableSpace(destination: File): Long {
        var parent = destination.absoluteFile.parentFile
        while (parent != null && !parent.exists()) parent = parent.parentFile
        return try {
            parent?.let { freeSpaceProbe(it) } ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun preflight(
        destination: File,
        inputBytes: Long,
        candidateCount: Int,
        candidateBytes: Long
    ) {
        gate.requireWorkSpace(inputBytes, candidateCount, candidateBytes, 0L, usableSpace(destination))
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
        gate.requireFreeSpace(staged.length() + caps.reserveBytes, usableSpace(destination), "publish")
        io { Durable.syncFile(staged) }
        // A cancel delivered during a long fsync must not publish.
        checkCancelled()
        if (!Durable.renameSeam(staged, destination)) {
            throw PdfEngineError.Io(IOException("Could not replace ${destination.name} atomically"))
        }
        parent?.let { Durable.syncDir(it) }
        staged.absoluteFile.parentFile?.let { Durable.syncDir(it) }
    }

    private fun pageCountOf(file: File, started: Long): Int = loadPlainDocument(file, started).use { doc ->
        val count = doc.numberOfPages
        if (count <= 0) throw PdfEngineError.MalformedDocument("the PDF has no pages")
        if (count > caps.maxPages) throw PdfEngineError.LimitExceeded("page count")
        count
    }

    private fun textPages(file: File, indices: IntArray, started: Long): List<PdfTextPage> {
        if (indices.isEmpty()) return emptyList()
        return loadPlainDocument(file, started).use { doc ->
            if (indices.any { it !in 0 until doc.numberOfPages }) {
                throw PdfEngineError.MalformedDocument("a page index is outside the document")
            }
            var totalBytes = 0L
            indices.map { index ->
                checkCancelled()
                deadline(started)
                if (pageContentBytes(doc, index, started) > caps.maxTextContentBytes) {
                    throw PdfEngineError.LimitExceeded("text content bytes")
                }
                // A fresh stripper per page releases the previous page's TextPosition
                // list; reusing one lets PDFBox 2 hold every glyph of a long document.
                val stripper = BoundedTextStripper(caps.maxTextGlyphs, started)
                stripper.startPage = index + 1
                stripper.endPage = index + 1
                val text = stripper.getText(doc)
                val bytes = text.toByteArray(Charsets.UTF_8).size.toLong()
                if (bytes > caps.maxTextPageBytes) {
                    throw PdfEngineError.LimitExceeded("text page bytes")
                }
                totalBytes += bytes
                if (totalBytes > caps.maxTextBytes) {
                    throw PdfEngineError.LimitExceeded("text result bytes")
                }
                PdfTextPage(index, text)
            }
        }
    }

    private fun pageContentBytes(doc: PDDocument, pageIndex: Int, started: Long): Long {
        val page = doc.getPage(pageIndex)
        var total = 0L
        val streams = page.contentStreams
        while (streams.hasNext()) {
            streams.next().createInputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled()
                    deadline(started)
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > caps.maxTextContentBytes) return total
                }
            }
        }
        return total
    }

    /** One page of text, refusing before PDFTextStripper retains an unbounded glyph list. */
    private inner class BoundedTextStripper(
        private val maxGlyphs: Long,
        private val started: Long
    ) : PDFTextStripper() {
        private var glyphs = 0L
        override fun processTextPosition(text: TextPosition) {
            glyphs += 1
            if (glyphs > maxGlyphs) {
                throw PdfEngineError.LimitExceeded("text glyphs")
            }
            if (glyphs % 1024L == 0L) deadline(started)
            super.processTextPosition(text)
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
        val started = System.nanoTime()
        val screened = gate.screen(source)
        val opened = openValidated(screened, password, started)
        try {
            val doc = opened.doc
            val catalog = doc.documentCatalog
            val cos = catalog.cosObject
            val names = feature("document name tree") { catalog.names }
            val acroForm = feature("AcroForm") { catalog.acroForm }
            val namesCos = names?.cosObject
            val hasAcroForm = acroForm != null || cos.containsKey(COS_ACRO_FORM)

            val hasXfa = feature("XFA") {
                acroForm?.cosObject?.containsKey(COS_XFA) == true || cos.containsKey(COS_XFA)
            }
            val hasEmbedded = feature("embedded-file tree") {
                names?.embeddedFiles != null
            } || namesCos?.containsKey(COS_EMBEDDED_FILES) == true || cos.containsKey(COS_COLLECTION)
            val hasJavaScript = feature("action scan") {
                scanActions(cos, 0, actionSeen(), started)
            } || namesCos?.containsKey(COS_JAVASCRIPT) == true ||
                cos.containsKey(COS_AA) ||
                containsAsciiToken(opened.handle.file, "/JavaScript", started)
            val hasSignature = feature("signature list") {
                doc.signatureDictionaries.isNotEmpty()
            } || cos.getDictionaryObject(COS_PERMS) != null
            val hasText = feature("text extraction") { hasText(doc, opened.pageCount, started) }

            PdfInspection(
                pageCount = opened.pageCount,
                bytes = screened.bytes,
                version = screened.version,
                hasText = hasText,
                hasAcroForm = hasAcroForm,
                hasXfa = hasXfa,
                hasEmbeddedFiles = hasEmbedded,
                hasJavaScript = hasJavaScript,
                hasSignature = hasSignature,
                hasOpenAction = cos.containsKey(COS_OPEN_ACTION),
                sourceWasEncrypted = opened.sourceEncrypted
            )
        } finally {
            opened.doc.close()
            if (opened.decrypted) opened.handle.file.delete()
        }
    }

    private fun <T> feature(name: String, read: () -> T): T = try {
        read()
    } catch (e: PdfEngineError) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw PdfEngineError.LimitExceeded("memory while reading the $name")
    } catch (e: StackOverflowError) {
        throw PdfEngineError.MalformedDocument("a recursive $name")
    } catch (t: Throwable) {
        if (t is VirtualMachineError || t is ThreadDeath) throw t
        throw PdfEngineError.MalformedDocument("the $name could not be inspected safely")
    }

    /** Test seam proving feature reads fail closed rather than reporting "absent". */
    internal fun <T> featureForTests(name: String, read: () -> T): T = feature(name, read)

    private fun actionSeen(): MutableSet<COSBase> =
        Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())

    /**
     * Bounded action traversal: /Names /JavaScript, /OpenAction, page/annotation /A and
     * /AA, form field actions and outline items. Anything that looks like JavaScript is
     * a fail-closed positive, even if it is not a type we can execute.
     */
    private fun scanActions(
        base: COSBase?,
        depth: Int,
        seen: MutableSet<COSBase>,
        started: Long
    ): Boolean {
        if (base == null) return false
        if (depth > caps.maxNesting) throw PdfEngineError.LimitExceeded("action nesting")
        if (!seen.add(base)) return false
        if (seen.size > caps.maxObjects) throw PdfEngineError.LimitExceeded("action objects")
        checkCancelled()
        deadline(started)
        when (base) {
            is COSObject -> {
                val resolved = try {
                    base.getObject()
                } catch (e: IOException) {
                    throw PdfEngineError.MalformedDocument(e.message ?: "a dangling action reference")
                }
                return scanActions(resolved, depth, seen, started)
            }
            is COSArray -> {
                for (index in 0 until base.size()) {
                    if (scanActions(base.get(index), depth + 1, seen, started)) return true
                }
            }
            is COSDictionary -> {
                val subtype = base.getDictionaryObject(COSName.getPDFName("S")) as? COSName
                if (subtype?.name == "JavaScript" || base.containsKey(COSName.getPDFName("JS"))) {
                    return true
                }
                for (key in ACTION_KEYS) {
                    val name = COSName.getPDFName(key)
                    if (base.containsKey(name) &&
                        scanActions(base.getDictionaryObject(name), depth + 1, seen, started)
                    ) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun hasText(doc: PDDocument, pageCount: Int, started: Long): Boolean {
        for (page in 1..pageCount) {
            checkCancelled()
            deadline(started)
            val stripper = BoundedTextStripper(caps.maxTextGlyphs, started)
            stripper.startPage = page
            stripper.endPage = page
            if (pageContentBytes(doc, page - 1, started) > caps.maxTextContentBytes) {
                throw PdfEngineError.LimitExceeded("text content bytes")
            }
            val text = stripper.getText(doc)
            if (text.toByteArray(Charsets.UTF_8).size.toLong() > caps.maxTextPageBytes) {
                throw PdfEngineError.LimitExceeded("text page bytes")
            }
            if (text.isNotBlank()) return true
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
        val started = System.nanoTime()
        val screened = gate.screen(source)
        val opened = openValidated(screened, password, started)
        opened.doc.close()
        DigitalPdfHandle(
            opened.handle.file,
            opened.pageCount,
            writable = false,
            owned = opened.decrypted,
            digest = opened.digest
        )
    }

    /**
     * Byte-oriented entry used by the contained service. The password is decoded to a
     * String only here, at the W7a/PdfDecryptor boundary (their API requires String),
     * and the caller's byte array is wiped before returning. No String is created in the
     * service process itself; this is the exact unavoidable copy documented for W7b-7.
     */
    internal fun openBytes(source: File, password: ByteArray?): DigitalPdfHandle {
        val text = password?.toString(Charsets.UTF_8)
        try {
            return open(source, text)
        } finally {
            password?.fill(0)
        }
    }

    /** Byte-oriented inspect; same exact boundary and wipe rule as [openBytes]. */
    internal fun inspectBytes(source: File, password: ByteArray?): PdfInspection {
        val text = password?.toString(Charsets.UTF_8)
        try {
            return inspect(source, text)
        } finally {
            password?.fill(0)
        }
    }

    override fun beginEdit(source: DigitalPdfHandle): DigitalPdfHandle = execute {
        checkHandle(source)
        val started = System.nanoTime()
        val copy = privateTemp("edit")
        var success = false
        try {
            io { Durable.copyFile(source.file, copy) }
            val count = pageCountOf(copy, started)
            if (count > 0) gate.requirePageCount(count)
            success = true
            DigitalPdfHandle(copy, count, writable = true, owned = true, digest = fileDigest(copy))
        } finally {
            if (!success) copy.delete()
        }
    }

    override fun createEmpty(destination: File): DigitalPdfHandle = execute {
        val started = System.nanoTime()
        preflight(destination, 0L, 1, MIN_CANDIDATE_BYTES)
        val staged = privateTemp("empty")
        try {
            io {
                PDDocument().use { doc ->
                    FileOutputStream(staged).use { stream ->
                        doc.save(BoundedOutputStream(stream, started))
                    }
                }
                Durable.syncFile(staged)
            }
            publish(staged, destination)
            DigitalPdfHandle(destination.canonicalFile, 0, writable = false, owned = false, digest = fileDigest(destination))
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
        requireDistinct(destination, listOf(source.file))
        val started = System.nanoTime()
        preflight(destination, source.file.length(), 1, min(caps.maxOutputBytes, max(source.file.length(), MIN_CANDIDATE_BYTES)))
        val staged = privateTemp("copy")
        try {
            beforeDelegateOperation?.invoke()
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
            DigitalPdfHandle(destination.canonicalFile, result.pageCount, false, false, fileDigest(destination))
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
        requireDistinct(destination, sources.map { it.file })
        val inputBytes = sources.sumOf { it.file.length() }
        val started = System.nanoTime()
        preflight(destination, inputBytes, 1, max(inputBytes, MIN_CANDIDATE_BYTES))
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
            DigitalPdfHandle(destination.canonicalFile, result.pageCount, false, false, fileDigest(destination))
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
        handle.digest = fileDigest(handle.file)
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
        handle.digest = fileDigest(handle.file)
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
        handle.digest = fileDigest(handle.file)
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
        handle.digest = fileDigest(handle.file)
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
        requireDistinct(destination, listOf(source.file))
        val started = System.nanoTime()
        preflight(
            destination,
            source.file.length(),
            1,
            min(caps.maxOutputBytes, max(source.file.length(), MIN_CANDIDATE_BYTES))
        )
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
            DigitalPdfHandle(destination.canonicalFile, result.pageCount, false, false, fileDigest(destination))
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    override fun saveFull(handle: DigitalPdfHandle, destination: File): DigitalPdfHandle = execute {
        checkHandle(handle)
        requireDistinct(destination, listOf(handle.file))
        val started = System.nanoTime()
        preflight(
            destination,
            handle.file.length(),
            1,
            min(caps.maxOutputBytes, max(handle.file.length(), MIN_CANDIDATE_BYTES))
        )
        val staged = privateTemp("full")
        try {
            loadPlainDocument(handle.file, started).use { doc ->
                if (doc.numberOfPages != handle.pageCount) {
                    throw PdfEngineError.VerificationFailed("the handle page count is stale")
                }
                deadline(started)
                io {
                    FileOutputStream(staged).use { stream ->
                        doc.save(BoundedOutputStream(stream, started))
                    }
                }
            }
            io { Durable.syncFile(staged) }
            requireSameText(
                textPages(handle.file, allPages(handle), started),
                textPages(staged, allPages(handle), started),
                "the full save"
            )
            publish(staged, destination)
            DigitalPdfHandle(destination.canonicalFile, handle.pageCount, false, false, fileDigest(destination))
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
        if (ranges.size > MAX_SPLIT_PARTS) throw PdfEngineError.LimitExceeded("split parts")
        gate.requirePageCount(ranges.sumOf { it.count() })
        if (destinationDir.exists() && !destinationDir.isDirectory) {
            throw PdfEngineError.MalformedDocument("the split destination is not a folder")
        }
        if (!destinationDir.exists() && !destinationDir.mkdirs()) {
            throw PdfEngineError.Io(IOException("Could not prepare the split folder"))
        }
        val started = System.nanoTime()
        val written = ArrayList<File>(ranges.size)
        try {
            ranges.forEachIndexed { part, range ->
                checkCancelled()
                deadline(started)
                if (range.isEmpty() || range.first < 0 || range.last >= source.pageCount) {
                    throw PdfEngineError.MalformedDocument("a split range is outside the document")
                }
                val indices = range.toList().toIntArray()
                val staged = privateTemp("split-$part")
                val target = File(destinationDir, "part-$part.pdf")
                if (target.exists()) throw PdfEngineError.Io(IOException("A split part already exists"))
                try {
                    beforeDelegateOperation?.invoke()
                    val result = delegate.copyPages(
                        PdfHandle(source.file, source.pageCount), indices, staged.absolutePath
                    )
                    deadline(started)
                    requireSameText(
                        textPages(source.file, indices, started),
                        textPages(staged, IntArray(indices.size) { it }, started),
                        "split part ${part + 1}"
                    )
                    if (result.pageCount != indices.size) {
                        throw PdfEngineError.VerificationFailed("a split part has the wrong page count")
                    }
                    publish(staged, target)
                    written += target
                } finally {
                    if (staged.exists()) staged.delete()
                }
            }
            written.mapIndexed { index, file ->
                DigitalPdfHandle(
                    file.canonicalFile,
                    ranges[index].count(),
                    writable = false,
                    owned = false,
                    digest = fileDigest(file)
                )
            }
        } catch (t: Throwable) {
            // The group is all-or-nothing inside the adapter's own staging folder: a failed or
            // cancelled part removes every part this call already wrote.
            written.forEach { it.delete() }
            throw t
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

    override fun inspectPages(handle: DigitalPdfHandle): List<PdfPageInfo> = execute {
        checkHandle(handle)
        val started = System.nanoTime()
        loadPlainDocument(handle.file, started).use { doc ->
            val count = doc.numberOfPages
            if (count != handle.pageCount) {
                throw PdfEngineError.MalformedDocument("the page count changed after it was opened")
            }
            gate.requirePageCount(count)
            (0 until count).map { index ->
                checkCancelled()
                deadline(started)
                val page = doc.getPage(index)
                PdfPageInfo(
                    index = index,
                    mediaBox = page.mediaBox.toPdfRect(),
                    cropBox = page.cropBox.toPdfRect(),
                    rotation = normaliseRotation(page.rotation)
                )
            }
        }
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
        loadPlainDocument(handle.file, started).use { doc ->
            if (doc.numberOfPages != handle.pageCount) {
                throw PdfEngineError.MalformedDocument("the page count changed after it was opened")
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

    internal fun resetCancellation() {
        cancelled.set(false)
        delegate.resetCancellation()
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
        synchronized(LIVE_LOCK) { liveAdapterDirs.remove(dir.absolutePath) }
        dir.deleteRecursively()
    }

    private fun PDRectangle.toPdfRect(): PdfRect = PdfRect(lowerLeftX, lowerLeftY, width, height)

    private fun normaliseRotation(degrees: Int): Int = ((degrees % 360) + 360) % 360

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
        const val SCAN_WINDOW = 64 * 1024
        const val MIN_CANDIDATE_BYTES = 1L * 1024 * 1024
        const val MAX_SPLIT_PARTS = 100
        val WHITESPACE = Regex("\\s+")
        val COS_XFA: COSName = COSName.getPDFName("XFA")
        val COS_ACRO_FORM: COSName = COSName.getPDFName("AcroForm")
        val COS_EMBEDDED_FILES: COSName = COSName.getPDFName("EmbeddedFiles")
        val COS_JAVASCRIPT: COSName = COSName.getPDFName("JavaScript")
        val COS_COLLECTION: COSName = COSName.getPDFName("Collection")
        val COS_AA: COSName = COSName.getPDFName("AA")
        val COS_PERMS: COSName = COSName.getPDFName("Perms")
        val COS_OPEN_ACTION: COSName = COSName.getPDFName("OpenAction")
        val liveAdapterDirs = mutableSetOf<String>()
        val LIVE_LOCK = Any()
        val ACTION_KEYS = listOf(
            "Root", "Pages", "AcroForm", "Outlines", "A", "AA", "Next", "Fields", "Kids",
            "First", "Last", "Annots", "OpenAction", "Names", "JavaScript", "JS"
        )
    }
}
