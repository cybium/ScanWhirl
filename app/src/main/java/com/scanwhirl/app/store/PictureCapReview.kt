package com.scanwhirl.app.store

import android.content.Context
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.tools.SizeFit
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.PdfGenerator
import com.scanwhirl.app.util.PdfPageRenderer
import com.scanwhirl.app.util.PdfVerifier
import com.scanwhirl.app.util.Sha256
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** One foreground private preview; no Android route, path, intent, URI or user file picker. */
internal class PictureCapReview private constructor(
    private val repo: ScanRepository,
    private val source: Source,
    private val workspace: File,
    private val images: List<File>,
    private val pdf: File,
    val preview: Preview
) {
    internal data class Catalog(val name: String, val thumbnails: List<Bitmap>)

    internal data class Request(val first: Int, val last: Int, val maxBytes: Long) {
        init {
            require(first in 1..MAX_SOURCE_PAGES && last in first..MAX_SOURCE_PAGES)
            require(last - first < MAX_SELECTED_PAGES && maxBytes in 1..MAX_PDF_BYTES)
        }
        val ordinals: List<Int> get() = (first..last).toList()
    }

    /** Inclusive byte limit. Only the finished PDF, not an image estimate, supplies [actualBytes]. */
    internal data class Preview(val request: Request, val actualBytes: Long, val sha256: String) {
        val fits: Boolean get() = actualBytes in 1..request.maxBytes
    }

    internal data class Source(
        val id: String,
        val revision: Long,
        val category: String?,
        val token: String,
        val pdfBytes: Long,
        val pdfHash: String,
        val pagesHash: String,
        val sourceOrdinals: List<Int>,
        val allPoints: List<Pair<Int, Int>>
    ) {
        val points: List<Pair<Int, Int>> get() = sourceOrdinals.map { allPoints[it - 1] }
    }

    enum class Rejection { UNAVAILABLE_SOURCE, SEARCHABLE, FINISH_EDITS, CHANGED_SOURCE, CHANGED_PREVIEW, NOT_INSPECTED, CLOSED }
    class Refused(val reason: Rejection) : IOException(reason.name)

    sealed interface Save {
        data class Saved(val document: ScanDocument, val actualBytes: Long, val sha256: String) : Save
        data object OverLimit : Save
        /** Rename already happened. Do not retry; the Library owns this identity. */
        data class Unconfirmed(val documentId: String) : Save
    }

    private val mutex = Mutex()
    private val cancelRequested = AtomicBoolean(false)
    private var closed = false
    private var inspected = false
    @Volatile private var committedId: String? = null

    private fun checkActive() {
        if (cancelRequested.get()) throw CancellationException("Preview closed")
        if (closed) throw Refused(Rejection.CLOSED)
    }

    /** Renders from the checked PDF, not a source/estimated raster. Slot is one-based. */
    suspend fun renderPage(slot: Int): ByteArray {
        val rendered = withContext(Dispatchers.IO) {
            mutex.withLock {
                checkActive()
                require(slot in 1..images.size)
                repo.requirePictureCapSource(source, preview.request, full = false)
                checkCandidate()
                val page = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfPageRenderer.withRenderer(fd) { reader ->
                        if (reader.pageCount != images.size) throw Refused(Rejection.CHANGED_PREVIEW)
                        PdfPageRenderer.renderPageJpeg(reader, slot - 1, dpi = 150f, maxDim = 1600, quality = 90)
                    }
                }
                currentCoroutineContext().ensureActive()
                checkActive()
                repo.requirePictureCapSource(source, preview.request, full = false)
                page
            }
        }
        mutex.withLock {
            currentCoroutineContext().ensureActive()
            checkActive()
            inspected = true
        }
        return rendered
    }

    /** One deliberate publication attempt; no mutation while reviewing or on a limit miss. */
    suspend fun save(copyName: String): Save = withContext(Dispatchers.IO) {
        mutex.withLock {
            checkActive()
            if (!preview.fits) return@withLock Save.OverLimit
            if (!inspected) throw Refused(Rejection.NOT_INSPECTED)
            require(copyName.isNotBlank() && copyName.length <= 100 && copyName.none { it.isISOControl() })
            closed = true
            try {
                checkCandidate()
                val active = currentCoroutineContext()
                repo.publishPictureCap(
                    source, pdf, images, preview, copyName.trim(),
                    beforeCommit = {
                        active.ensureActive()
                        if (cancelRequested.get()) throw CancellationException("Preview closed")
                    },
                    didCommit = { committedId = it }
                )
                reconcileCommit() ?: throw Refused(Rejection.CHANGED_PREVIEW)
            } catch (cancelled: CancellationException) {
                // A cancellation can race a successful rename. The owner may reconcile by id;
                // it must not retry the same Save or attempt to remove a committed copy.
                throw cancelled
            } catch (failure: Exception) {
                if (committedId == null) throw failure
                reconcileCommit() ?: Save.Unconfirmed(requireNotNull(committedId))
            } finally {
                PictureCapScratch.release(workspace)
            }
        }
    }

    /** If an Activity/observer lost the result after rename, read only; never publish again. */
    suspend fun observedCommit(): Save? = withContext(Dispatchers.IO) { reconcileCommit() }

    private fun reconcileCommit(): Save? {
        val id = committedId ?: return null
        return try {
            repo.withImportDiscardLock {
                val saved = repo.getDocument(id)
                val verified = saved != null && !saved.isLocked && !saved.isVaulted &&
                    saved.pageFiles.size == images.size && saved.pdfFile.length() == preview.actualBytes &&
                    Sha256.of(saved.pdfFile) == preview.sha256
                if (verified) Save.Saved(requireNotNull(saved), preview.actualBytes, preview.sha256)
                else Save.Unconfirmed(id)
            }
        } catch (_: Exception) {
            Save.Unconfirmed(id)
        }
    }

    suspend fun cancel(): Boolean {
        cancelRequested.set(true)
        return withContext(Dispatchers.IO + NonCancellable) {
            mutex.withLock {
                closed = true
                PictureCapScratch.release(workspace)
            }
        }
    }

    private fun checkCandidate() {
        if (!pdf.isFile || pdf.length() != preview.actualBytes || Sha256.of(pdf) != preview.sha256)
            throw Refused(Rejection.CHANGED_PREVIEW)
    }

    companion object {
        const val MAX_SOURCE_PAGES = 24
        const val MAX_SELECTED_PAGES = 8
        const val MAX_RASTER_SIDE = 4096
        const val MAX_RASTER_PIXELS = 10_000_000L
        const val MAX_JPEG_BYTES = 4L * 1024L * 1024L
        const val MAX_SOURCE_BYTES = 20L * 1024L * 1024L
        const val MAX_PDF_BYTES = MAX_SOURCE_BYTES + 64L * 1024L

        /** Only the exact owned source can supply these private candidate bytes. */
        suspend fun prepare(
            repo: ScanRepository,
            id: String,
            revision: Long,
            request: Request
        ): PictureCapReview {
            var allocated: File? = null
            try {
                return withContext(Dispatchers.IO) {
                    val active = currentCoroutineContext()
                    val dir = PictureCapScratch.create(repo.appContext()).also { allocated = it }
                    val originals = request.ordinals.map { File(dir, "page-$it.jpg") }
                    val source = repo.stagePictureCapSource(id, revision, request, dir, originals) {
                        active.ensureActive()
                    }
                    val candidate = File(dir, "checked.pdf")
                    PdfGenerator.imagesToPdf(originals, candidate, pageSizes = source.points)
                    active.ensureActive()
                    if (candidate.length() > request.maxBytes) {
                        // Try a streaming repack without silently dropping pages or geometry.
                        val budget = (request.maxBytes - (originals.size * 600L + 1000L)).coerceAtLeast(2048L)
                        val total = originals.sumOf { it.length() }
                        originals.forEach { page ->
                            active.ensureActive()
                            val input = page.readBytes()
                            val share = (budget * input.size / total).coerceAtLeast(1024L)
                            val fitted = SizeFit.fitToShare(input, share) { !active.isActive }
                            active.ensureActive()
                            if (fitted !== input) Durable.writeFile(page, fitted)
                        }
                        PdfGenerator.imagesToPdf(originals, candidate, pageSizes = source.points)
                    }
                    active.ensureActive()
                    PdfVerifier.verify(candidate, expectedImages = originals)
                    if (candidate.length() !in 1..MAX_PDF_BYTES) throw Refused(Rejection.CHANGED_PREVIEW)
                    val receipt = Preview(request, candidate.length(), Sha256.of(candidate))
                    repo.requirePictureCapSource(source, request, full = true)
                    PictureCapReview(repo, source, dir, originals, candidate, receipt)
                }
            } catch (failure: Throwable) {
                withContext(Dispatchers.IO + NonCancellable) {
                    allocated?.let(PictureCapScratch::release)
                }
                throw failure
            }
        }
    }
}

/** Narrow cache ownership. Not FileProvider, Library, recovery staging, backup or PendingScans. */
internal object PictureCapScratch {
    private const val ROOT = "picture_cap_private"
    private val name = Regex("review-[0-9a-f-]{36}")
    private val active = mutableSetOf<File>()

    private fun root(context: Context): File = File(context.applicationContext.cacheDir.canonicalFile, ROOT)

    @Synchronized fun create(context: Context): File {
        val parent = root(context)
        if ((!parent.isDirectory && !parent.mkdir()) || parent != parent.canonicalFile)
            throw IOException("Private preview cache unavailable")
        val dir = File(parent, "review-" + UUID.randomUUID())
        if (!dir.mkdir() || dir != dir.canonicalFile) throw IOException("Private preview cache unavailable")
        active.add(dir)
        return dir
    }

    @Synchronized fun release(dir: File): Boolean {
        if (!active.remove(dir)) return !dir.exists()
        return runCatching { !dir.exists() || deleteFlat(dir) }.getOrDefault(false)
    }

    @Synchronized fun sweep(context: Context): Int {
        val parent = root(context)
        if (parent != parent.canonicalFile) return 0
        return parent.listFiles().orEmpty().count { dir ->
            dir !in active && name.matches(dir.name) && runCatching { deleteFlat(dir) }.getOrDefault(false)
        }
    }

    private fun deleteFlat(dir: File): Boolean {
        if (dir != dir.canonicalFile || !dir.isDirectory) return false
        val entries = dir.listFiles() ?: return false
        // Only producer-owned flat files; never recurse through unknown entries or links.
        entries.forEach { it.delete() }
        return dir.delete()
    }
}
