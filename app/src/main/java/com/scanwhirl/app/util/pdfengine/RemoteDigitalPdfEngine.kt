package com.scanwhirl.app.util.pdfengine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Looper
import android.os.SystemClock
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.pdf.engine.PdfRect
import com.scanwhirl.app.util.Durable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.jvm.Throws
import kotlin.math.max
import kotlin.math.min

private const val REMOTE_DIR_PREFIX = "pdf-engine-adapter-remote-"
private val REMOTE_PROCESS_START: Long = SystemClock.elapsedRealtime()

/**
 * Main-process implementation of [DigitalPdfEngine]. No PDFBox parse, render, text or
 * write runs here: every operation goes through a [PdfEngineTransport] (the
 * `:pdfengine` process in production, an in-process fake in tests). Only cheap file
 * checks, staging, digest verification and the final fsync+rename live in this process.
 */
class RemoteDigitalPdfEngine internal constructor(
    context: Context,
    internal val gate: DigitalPdfGate,
    private val transport: PdfEngineTransport,
    workDir: File = File(
        context.applicationContext.filesDir,
        "$REMOTE_DIR_PREFIX${android.os.Process.myPid()}-$REMOTE_PROCESS_START-${System.nanoTime()}"
    ),
    private val enforceWorkerThread: Boolean = true
) : DigitalPdfEngine {

    override val caps: DigitalPdfCaps get() = gate.caps

    private val appContext = context.applicationContext
    private val dir = workDir
    private val sequence = AtomicLong(0)
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "scanwhirl-digital-pdf-remote").apply { isDaemon = true }
    }
    private val cancelGeneration = AtomicLong(0)
    private val activeGeneration = AtomicLong(0)
    private val active = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    internal var freeSpaceProbe: (File) -> Long = { it.usableSpace }
    internal var beforePublish: (() -> Unit)? = null
    internal var onSubmitted: (() -> Unit)? = null

    init {
        synchronized(REMOTE_LIVE) {
            REMOTE_LIVE.add(dir.absolutePath)
            appContext.filesDir.listFiles { file ->
                file.isDirectory && file.name.startsWith(REMOTE_DIR_PREFIX) &&
                    file.absolutePath !in REMOTE_LIVE
            }?.forEach { it.deleteRecursively() }
            dir.mkdirs()
        }
    }

    override val isCancelled: Boolean
        get() = active.get() && cancelGeneration.get() != activeGeneration.get()

    private fun <T> execute(block: () -> T): T {
        if (closed.get()) throw PdfEngineError.Cancelled()
        if (enforceWorkerThread && Looper.myLooper() == Looper.getMainLooper()) {
            throw IllegalStateException("DigitalPdfEngine must not be called on the main thread")
        }
        return try {
            val future = worker.submit(Callable {
                val generation = cancelGeneration.get()
                activeGeneration.set(generation)
                active.set(true)
                try {
                    block()
                } catch (t: Throwable) {
                    throw mapError(t)
                } finally {
                    active.set(false)
                }
            })
            onSubmitted?.invoke()
            future.get()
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

    private fun mapError(t: Throwable): PdfEngineError = when (t) {
        is PdfEngineError -> t
        is TransportException.Refused -> when (t.kind) {
            "InvalidPassword" -> PdfEngineError.InvalidPassword()
            "MalformedDocument" -> PdfEngineError.MalformedDocument(t.message ?: "unreadable PDF")
            "UnsupportedFeature" -> PdfEngineError.UnsupportedFeature(t.message ?: "an unsupported PDF feature")
            "LimitExceeded" -> PdfEngineError.LimitExceeded(t.message ?: "PDF budget")
            "VerificationFailed" -> PdfEngineError.VerificationFailed(t.message ?: "output verification")
            "Cancelled" -> PdfEngineError.Cancelled()
            "Crashed" -> PdfEngineError.Crashed(t)
            else -> PdfEngineError.Io(t)
        }
        is TransportException.Crashed -> PdfEngineError.Crashed(t)
        is TransportException.Timeout -> PdfEngineError.LimitExceeded("the PDF engine did not answer")
        is TransportException.Cancelled -> PdfEngineError.Cancelled()
        is OutOfMemoryError -> PdfEngineError.LimitExceeded("memory")
        is StackOverflowError -> PdfEngineError.MalformedDocument("a recursive PDF structure")
        is IOException -> PdfEngineError.Io(t)
        is SecurityException -> PdfEngineError.UnsupportedFeature("a security restriction")
        is InterruptedException -> PdfEngineError.Cancelled()
        is VirtualMachineError, is ThreadDeath -> throw t
        else -> PdfEngineError.Io(t)
    }

    private fun checkCancelled() {
        if (cancelGeneration.get() != activeGeneration.get()) throw PdfEngineError.Cancelled()
    }

    private fun <T> withPassword(password: String?, block: (ByteArray?) -> T): T {
        val bytes = password?.toByteArray(Charsets.UTF_8)
        try {
            return block(bytes)
        } finally {
            bytes?.fill(0)
        }
    }

    private fun staging(name: String): File {
        val file = File(dir, "stage-${sequence.incrementAndGet()}-$name")
        try {
            FileOutputStream(file).use { }
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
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

    private fun requireDistinct(destination: File, sources: List<File>) {
        val target = canonical(destination)
        for (source in sources) {
            if (canonical(source) == target) {
                throw PdfEngineError.UnsupportedFeature("publishing over the source PDF")
            }
        }
    }

    private fun canonical(file: File): String = try {
        file.canonicalPath
    } catch (e: IOException) {
        throw PdfEngineError.Io(e)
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

    private fun preflight(destination: File, inputBytes: Long, candidates: Int, candidateBytes: Long) {
        gate.requireWorkSpace(inputBytes, candidates, candidateBytes, 0L, usableSpace(destination))
    }

    private fun verifyReceipt(receipt: TransportHandle, expectedPages: Int, staged: File) {
        if (canonical(receipt.file) != canonical(staged)) {
            throw PdfEngineError.VerificationFailed("the engine receipt names a different staged file")
        }
        if (!staged.isFile) {
            throw PdfEngineError.VerificationFailed("the engine returned no output")
        }
        if (staged.length() <= 0L || staged.length() > caps.maxOutputBytes) {
            throw PdfEngineError.LimitExceeded("output bytes")
        }
        if (receipt.pageCount != expectedPages) {
            throw PdfEngineError.VerificationFailed("the engine output page count changed")
        }
        if (receipt.digest.isEmpty() || fileDigest(staged) != receipt.digest) {
            throw PdfEngineError.VerificationFailed("the engine output digest did not verify")
        }
    }

    private fun publish(staged: File, destination: File) {
        if (!staged.isFile || staged.length() <= 0L) {
            throw PdfEngineError.VerificationFailed("the staged PDF is missing or empty")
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
        try {
            Durable.syncFile(staged)
        } catch (e: IOException) {
            throw PdfEngineError.Io(e)
        }
        checkCancelled()
        if (!Durable.renameSeam(staged, destination)) {
            throw PdfEngineError.Io(IOException("Could not replace ${destination.name} atomically"))
        }
        parent?.let { Durable.syncDir(it) }
        staged.absoluteFile.parentFile?.let { Durable.syncDir(it) }
    }

    private inline fun <T> withReceipt(receipt: TransportHandle, block: () -> T): T = try {
        block()
    } catch (t: Throwable) {
        transport.release(receipt)
        throw t
    }

    private fun localHandle(receipt: TransportHandle, destination: File): DigitalPdfHandle {
        transport.release(receipt)
        return DigitalPdfHandle(
            destination,
            receipt.pageCount,
            writable = false,
            owned = false,
            digest = receipt.digest
        )
    }

    override fun inspect(source: File, password: String?): PdfInspection = execute {
        gate.screen(source)
        withPassword(password) { transport.inspect(source, it) }
    }

    @Throws(PdfEngineError::class)
    override fun open(source: File, password: String?): DigitalPdfHandle = execute {
        gate.screen(source)
        val receipt = withPassword(password) { transport.open(source, it) }
        DigitalPdfHandle(
            receipt.file,
            receipt.pageCount,
            writable = false,
            owned = false,
            digest = receipt.digest,
            remoteToken = receipt.token,
            release = { transport.release(receipt) }
        )
    }

    override fun beginEdit(source: DigitalPdfHandle): DigitalPdfHandle = execute {
        checkHandle(source)
        val receipt = transport.beginEdit(toTransport(source))
        DigitalPdfHandle(
            receipt.file,
            receipt.pageCount,
            writable = true,
            owned = false,
            digest = receipt.digest,
            remoteToken = receipt.token,
            release = { transport.release(receipt) }
        )
    }

    override fun createEmpty(destination: File): DigitalPdfHandle = execute {
        preflight(destination, 0L, 1, MIN_CANDIDATE)
        val staged = staging("empty.pdf")
        try {
            val receipt = transport.createEmpty(staged)
            withReceipt(receipt) {
                verifyReceipt(receipt, 0, staged)
                publish(staged, destination)
                localHandle(receipt, destination)
            }
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    override fun copyPages(
        source: DigitalPdfHandle,
        indices: IntArray,
        destination: File
    ): DigitalPdfHandle = execute {
        checkHandle(source)
        if (indices.isEmpty()) throw PdfEngineError.MalformedDocument("no pages were selected")
        gate.requirePageCount(indices.size)
        requireDistinct(destination, listOf(source.file))
        preflight(destination, source.file.length(), 1, min(caps.maxOutputBytes, max(source.file.length(), MIN_CANDIDATE)))
        val staged = staging("copy.pdf")
        try {
            val receipt = transport.copyPages(toTransport(source), indices, staged)
            withReceipt(receipt) {
                verifyReceipt(receipt, indices.size, staged)
                publish(staged, destination)
                localHandle(receipt, destination)
            }
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    override fun merge(sources: List<DigitalPdfHandle>, destination: File): DigitalPdfHandle = execute {
        if (sources.size < 2) throw PdfEngineError.MalformedDocument("merge needs at least two files")
        sources.forEach { checkHandle(it) }
        val total = sources.sumOf { it.pageCount }
        gate.requirePageCount(total)
        requireDistinct(destination, sources.map { it.file })
        val input = sources.sumOf { it.file.length() }
        preflight(destination, input, 1, max(input, MIN_CANDIDATE))
        val staged = staging("merge.pdf")
        try {
            val receipt = transport.merge(sources.map { toTransport(it) }, staged)
            withReceipt(receipt) {
                verifyReceipt(receipt, total, staged)
                publish(staged, destination)
                localHandle(receipt, destination)
            }
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    override fun reorder(handle: DigitalPdfHandle, order: IntArray) = execute {
        checkHandle(handle)
        transport.reorder(toTransport(handle), order)
        handle.digest = fileDigest(handle.file)
        Unit
    }

    override fun rotate(handle: DigitalPdfHandle, pageIndex: Int, degrees: Int) = execute {
        checkHandle(handle)
        transport.rotate(toTransport(handle), pageIndex, degrees)
        handle.digest = fileDigest(handle.file)
        Unit
    }

    override fun delete(handle: DigitalPdfHandle, indices: IntArray) = execute {
        checkHandle(handle)
        val count = transport.delete(toTransport(handle), indices)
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
        checkHandle(handle)
        val payload = staging("overlay.bin")
        try {
            PdfOverlayFile.write(payload, pageIndex, signaturePng, rect, text, date, caps)
            transport.overlay(toTransport(handle), payload)
            handle.digest = fileDigest(handle.file)
            Unit
        } finally {
            if (payload.exists()) payload.delete()
        }
    }

    override fun redact(
        source: DigitalPdfHandle,
        pageIndex: Int,
        boxes: List<PdfRect>,
        destination: File
    ): DigitalPdfHandle = execute {
        checkHandle(source)
        if (boxes.isEmpty()) throw PdfEngineError.MalformedDocument("no areas were selected")
        requireDistinct(destination, listOf(source.file))
        preflight(destination, source.file.length(), 1, min(caps.maxOutputBytes, max(source.file.length(), MIN_CANDIDATE)))
        val staged = staging("redacted.pdf")
        try {
            val receipt = transport.redact(toTransport(source), pageIndex, boxes, staged)
            withReceipt(receipt) {
                verifyReceipt(receipt, source.pageCount, staged)
                publish(staged, destination)
                localHandle(receipt, destination)
            }
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    override fun saveFull(handle: DigitalPdfHandle, destination: File): DigitalPdfHandle = execute {
        checkHandle(handle)
        requireDistinct(destination, listOf(handle.file))
        preflight(destination, handle.file.length(), 1, min(caps.maxOutputBytes, max(handle.file.length(), MIN_CANDIDATE)))
        val staged = staging("full.pdf")
        try {
            val receipt = transport.saveFull(toTransport(handle), staged)
            withReceipt(receipt) {
                verifyReceipt(receipt, handle.pageCount, staged)
                publish(staged, destination)
                localHandle(receipt, destination)
            }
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
        if (destinationDir.exists() && destinationDir.listFiles()?.isNotEmpty() == true) {
            throw PdfEngineError.UnsupportedFeature("a split into a non-empty folder")
        }
        if (!destinationDir.exists() && !destinationDir.mkdirs()) {
            throw PdfEngineError.Io(IOException("Could not prepare the split folder"))
        }
        preflight(destinationDir, source.file.length(), ranges.size, max(source.file.length(), MIN_CANDIDATE))
        val receipts = try {
            transport.split(toTransport(source), ranges, destinationDir)
        } catch (t: Throwable) {
            destinationDir.deleteRecursively()
            throw t
        }
        if (receipts.size != ranges.size) {
            receipts.forEach { transport.release(it) }
            destinationDir.deleteRecursively()
            throw PdfEngineError.VerificationFailed("the engine returned an incomplete split")
        }
        val handles = ArrayList<DigitalPdfHandle>(receipts.size)
        try {
            receipts.forEachIndexed { index, receipt ->
                val part = File(destinationDir, "part-$index.pdf")
                verifyReceipt(receipt, ranges[index].count(), part)
                handles += DigitalPdfHandle(
                    part, receipt.pageCount, writable = false, owned = false,
                    digest = receipt.digest, remoteToken = receipt.token,
                    release = { transport.release(receipt) }
                )
            }
            handles
        } catch (t: Throwable) {
            handles.forEach { runCatching { it.close() } }
            receipts.forEach { transport.release(it) }
            destinationDir.deleteRecursively()
            throw t
        }
    }

    override fun extractText(handle: DigitalPdfHandle, pages: IntArray?): List<PdfTextPage> = execute {
        checkHandle(handle)
        val staged = staging("text.bin")
        try {
            transport.extractText(toTransport(handle), pages, staged)
            PdfTextFile.read(staged, caps)
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    override fun inspectPages(handle: DigitalPdfHandle): List<PdfPageInfo> = execute {
        checkHandle(handle)
        transport.inspectPages(toTransport(handle))
    }

    override fun renderPage(
        handle: DigitalPdfHandle,
        pageIndex: Int,
        maxWidthPx: Int,
        maxHeightPx: Int
    ): Bitmap = execute {
        checkHandle(handle)
        val staged = staging("render.png")
        try {
            transport.renderPage(toTransport(handle), pageIndex, maxWidthPx, maxHeightPx, staged)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(staged.absolutePath, options)
            gate.requireRenderPixels(options.outWidth, options.outHeight)
            val bitmap = BitmapFactory.decodeFile(staged.absolutePath)
                ?: throw PdfEngineError.VerificationFailed("the rendered page could not be read")
            bitmap
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    override fun compressImages(
        handle: DigitalPdfHandle,
        destination: File,
        quality: Int
    ): DigitalPdfHandle = execute {
        throw PdfEngineError.UnsupportedFeature("digital image compression, which arrives with W7b-6")
    }

    override fun cancel() {
        if (active.get()) {
            cancelGeneration.incrementAndGet()
            transport.cancel()
        }
    }

    /** Test-only: ask the contained service to kill itself; production flag is false. */
    @Throws(PdfEngineError::class)
    fun forceServiceDeathForTests() {
        val service = transport as? ServicePdfEngineTransport ?: return
        try {
            service.forceDeathForTests()
        } catch (t: Throwable) {
            throw mapError(t)
        }
    }

    /** Test-only: PID of the live service process, for the death/rebind assertion. */
    @Throws(PdfEngineError::class)
    fun servicePidForTests(): Int {
        val service = transport as? ServicePdfEngineTransport
            ?: throw PdfEngineError.UnsupportedFeature("the service transport is not active")
        try {
            return service.servicePidForTests()
        } catch (t: Throwable) {
            throw mapError(t)
        }
    }

    /** Test-only: force a real client-side timeout while the service is sleeping. */
    @Throws(PdfEngineError::class)
    fun testTimeoutForTests() {
        val service = transport as? ServicePdfEngineTransport
            ?: throw PdfEngineError.UnsupportedFeature("the service transport is not active")
        try {
            service.testTimeoutForTests()
        } catch (t: Throwable) {
            throw mapError(t)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        active.set(false)
        worker.shutdown()
        try {
            if (!worker.awaitTermination(5, TimeUnit.SECONDS)) worker.shutdownNow()
        } catch (_: InterruptedException) {
            worker.shutdownNow()
            Thread.currentThread().interrupt()
        }
        transport.close()
        synchronized(REMOTE_LIVE) { REMOTE_LIVE.remove(dir.absolutePath) }
        dir.deleteRecursively()
    }

    private fun toTransport(handle: DigitalPdfHandle): TransportHandle {
        val token = handle.remoteToken ?: run {
            val opened = transport.open(handle.file, null)
            handle.remoteToken = opened.token
            if (handle.release == null) {
                handle.release = { transport.release(opened) }
            }
            opened.token
        }
        return TransportHandle(token, handle.file, handle.pageCount, handle.writable, handle.digest)
    }

    companion object {
        private const val MIN_CANDIDATE = 1L * 1024 * 1024
        private const val MAX_SPLIT_PARTS = 100
        private val REMOTE_LIVE = mutableSetOf<String>()

        /** Production factory: a main-process facade bound to the `:pdfengine` service. */
        @JvmStatic
        @JvmOverloads
        fun create(context: Context, caps: DigitalPdfCaps = DigitalPdfCaps()): RemoteDigitalPdfEngine =
            RemoteDigitalPdfEngine(
                context.applicationContext,
                DigitalPdfGate(caps),
                ServicePdfEngineTransport(context.applicationContext)
            )
    }
}
