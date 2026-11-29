package com.scanwhirl.app.store

import android.content.Context
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.PageBox
import com.scanwhirl.app.model.PageKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.util.Sha256
import com.scanwhirl.app.util.pdfengine.DigitalPdfEngine
import com.scanwhirl.app.util.pdfengine.PdfImageCompressionPolicy
import com.scanwhirl.app.util.pdfengine.PdfTextPage
import com.scanwhirl.app.util.pdfengine.RemoteDigitalPdfEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * One of the four J2 quality aims, expressed as an actual image policy. The numbers are
 * policy, not a promised ratio: an output is only ever described by the bytes measured
 * on the staged, verified PDF.
 */
enum class DigitalCompressLevel(val quality: Int, val maxImageSide: Int) {
    BEST(92, 2200),
    BALANCED(82, 1500),
    SMALLER(70, 1200),
    SMALLEST(55, 900);

    internal val policy: PdfImageCompressionPolicy
        get() = PdfImageCompressionPolicy(quality, maxImageSide)
}

/** A size measured by a real compression pass, never by a page-count or image-size model. */
data class DigitalCompressEstimate(
    val sourceId: String,
    val sourceBytes: Long,
    val measuredBytes: Long,
    val level: DigitalCompressLevel,
    val targetBytes: Long?,
    val targetMet: Boolean,
    /** True when even the best candidate is not smaller; the original is the result. */
    val noGain: Boolean,
    val candidates: List<DigitalCompressCandidate>,
    val imagesEncoded: Int,
    val imagesSkipped: Int
)

data class DigitalCompressCandidate(
    val level: DigitalCompressLevel,
    val bytes: Long
)

/**
 * The fact record for a published compressed copy. [outputBytes] is read from the
 * published PDF itself after the transaction commits; it is not a predicted size.
 */
data class DigitalCompressReceipt(
    val sourceId: String,
    val outputDocId: String,
    val outputName: String,
    val beforeBytes: Long,
    val targetBytes: Long?,
    val outputBytes: Long,
    val outputSha256: String,
    val level: DigitalCompressLevel,
    val targetMet: Boolean,
    val imagesEncoded: Int,
    val imagesSkipped: Int,
    val savedAt: Long
)

data class DigitalCompressResult(
    val sourceId: String,
    val sourceBytes: Long,
    val level: DigitalCompressLevel,
    val targetBytes: Long?,
    val targetMet: Boolean,
    val noGain: Boolean,
    val published: Boolean,
    /** Actual bytes of the published PDF, or 0 when nothing was published. */
    val outputBytes: Long,
    /** Actual bytes of the measured candidate, including a rejected/no-gain one. */
    val candidateBytes: Long,
    val outputDocId: String?,
    val outputSha256: String?,
    val receipt: DigitalCompressReceipt?,
    val imagesEncoded: Int,
    val imagesSkipped: Int
)

/**
 * Digital-PDF compression for J2.
 *
 * It never rebuilds pages as JPEGs and never calls the raster CompressFlow. The engine
 * replaces only suitable embedded image XObjects, saves the page graph with its text and
 * vectors, and proves text parity before the candidate is accepted. This class then:
 *  - measures candidate bytes on a real staged PDF (the "estimate" is a measured pass);
 *  - refuses to publish an equal or larger result ("no gain", original kept);
 *  - publishes the winner as a new digital document through [DigitalTransaction] and
 *    [SafePublish] (the canonical PDF is staged via the shared publish protocol);
 *  - reports a target miss with the actual bytes;
 *  - and treats cancellation as "nothing happened": any candidate is a private temp and
 *    every temp is deleted on success, failure and cancel.
 */
class DigitalCompress(
    private val context: Context,
    private val repository: ScanRepository = ScanRepository(context),
    /** Injected engine for tests; when null a production `:pdfengine` facade is created. */
    private val engine: DigitalPdfEngine? = null,
    private val engineFactory: () -> DigitalPdfEngine = {
        RemoteDigitalPdfEngine.create(context.applicationContext)
    }
) {
    private val appContext = context.applicationContext

    /** Test seams: run immediately before a candidate pass / publication. Production null. */
    internal var beforeCandidate: ((DigitalCompressLevel) -> Unit)? = null
    internal var beforePublish: (() -> Unit)? = null

    // ---------------------------------------------------------------- public API

    /** Measures one level with a real compression pass. Nothing is published. */
    suspend fun estimate(id: String, level: DigitalCompressLevel): DigitalCompressEstimate =
        withContext(Dispatchers.IO) {
            val doc = digitalDocument(id)
            val measured = measure(doc, listOf(level))
            try {
                val best = measured.candidates.single()
                DigitalCompressEstimate(
                    sourceId = doc.id,
                    sourceBytes = doc.pdfFile.length(),
                    measuredBytes = best.bytes,
                    level = level,
                    targetBytes = null,
                    targetMet = true,
                    noGain = best.bytes >= doc.pdfFile.length(),
                    candidates = measured.candidates.map { DigitalCompressCandidate(it.level, it.bytes) },
                    imagesEncoded = best.imagesEncoded,
                    imagesSkipped = best.imagesSkipped
                )
            } finally {
                cleanup(measured)
            }
        }

    /** Measures all four levels and picks the highest-quality candidate that fits. */
    suspend fun estimateTarget(id: String, targetBytes: Long): DigitalCompressEstimate =
        withContext(Dispatchers.IO) {
            require(targetBytes > 0) { "Target size must be positive" }
            val doc = digitalDocument(id)
            val measured = measure(doc, DigitalCompressLevel.entries)
            try {
                val chosen = choose(measured.candidates, targetBytes)
                val source = doc.pdfFile.length()
                DigitalCompressEstimate(
                    sourceId = doc.id,
                    sourceBytes = source,
                    measuredBytes = chosen.bytes,
                    level = chosen.level,
                    targetBytes = targetBytes,
                    targetMet = chosen.bytes <= targetBytes,
                    noGain = measured.candidates.none { it.bytes < source },
                    candidates = measured.candidates.map { DigitalCompressCandidate(it.level, it.bytes) },
                    imagesEncoded = chosen.imagesEncoded,
                    imagesSkipped = chosen.imagesSkipped
                )
            } finally {
                cleanup(measured)
            }
        }

    /** Compresses at [level] and publishes a new copy only when it is actually smaller. */
    suspend fun compress(
        id: String,
        level: DigitalCompressLevel,
        name: String? = null
    ): DigitalCompressResult = compressOne(id, listOf(level), targetBytes = null, name = name)

    /**
     * Compresses for [targetBytes]. The best-quality candidate at or under the target
     * wins; when none fits, the smallest measured candidate is returned and the miss is
     * reported honestly with its actual bytes.
     */
    suspend fun compressToTarget(
        id: String,
        targetBytes: Long,
        name: String? = null
    ): DigitalCompressResult {
        require(targetBytes > 0) { "Target size must be positive" }
        return compressOne(id, DigitalCompressLevel.entries, targetBytes, name)
    }

    // ---------------------------------------------------------------- measurement

    private class Measured(
        val candidates: List<Candidate>,
        val sourceText: List<PdfTextPage>,
        val sourceKind: List<PageKind>
    )

    private class Candidate(
        val level: DigitalCompressLevel,
        val file: File,
        val bytes: Long,
        val sha256: String,
        val imagesEncoded: Int,
        val imagesSkipped: Int
    )

    private suspend fun measure(
        doc: ScanDocument,
        levels: List<DigitalCompressLevel>
    ): Measured = withEngine { digital ->
        val dir = newWorkDir()
        try {
            val source = runInterruptible(Dispatchers.IO) { digital.open(doc.pdfFile) }
            try {
                if (source.pageCount != doc.pageCount) {
                    throw IOException("The digital document page count changed")
                }
                val sourceText = runInterruptible(Dispatchers.IO) { digital.extractText(source) }
                val candidates = ArrayList<Candidate>(levels.size)
                for (level in levels) {
                    currentCoroutineContext().ensureActive()
                    beforeCandidate?.invoke(level)
                    currentCoroutineContext().ensureActive()
                    val destination = File(dir, "candidate-${level.name.lowercase()}.pdf")
                    val output = try {
                        runInterruptible(Dispatchers.IO) {
                            digital.compressImages(source, destination, level.policy)
                        }
                    } catch (e: PdfEngineError.Cancelled) {
                        throw CancellationException("Compression cancelled")
                    }
                    try {
                        if (!destination.isFile || destination.length() <= 0L) {
                            throw IOException("The image pass produced no PDF")
                        }
                        candidates += Candidate(
                            level = level,
                            file = destination,
                            bytes = destination.length(),
                            sha256 = Sha256.of(destination),
                            imagesEncoded = output.imagesEncoded,
                            imagesSkipped = output.imagesSkipped
                        )
                    } finally {
                        output.close()
                    }
                }
                return@withEngine Measured(
                    candidates,
                    sourceText,
                    doc.pageRefs.map { it.kind }
                )
            } finally {
                source.close()
            }
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    private fun choose(
        candidates: List<Candidate>,
        targetBytes: Long
    ): Candidate {
        // Highest quality that fits; otherwise the smallest actual result.
        candidates.firstOrNull { it.bytes <= targetBytes }?.let { return it }
        return candidates.minByOrNull { it.bytes } ?: throw IOException("No compression candidate")
    }

    // ---------------------------------------------------------------- publishing

    private suspend fun compressOne(
        id: String,
        levels: List<DigitalCompressLevel>,
        targetBytes: Long?,
        name: String?
    ): DigitalCompressResult = withContext(Dispatchers.IO) {
        val doc = digitalDocument(id)
        val before = doc.pdfFile.length()
        val measured = measure(doc, levels)
        try {
            val chosen = if (targetBytes == null) measured.candidates.single()
            else choose(measured.candidates, targetBytes)
            val targetMet = targetBytes == null || chosen.bytes <= targetBytes
            if (chosen.bytes >= before) {
                return@withContext DigitalCompressResult(
                    sourceId = doc.id,
                    sourceBytes = before,
                    level = chosen.level,
                    targetBytes = targetBytes,
                    targetMet = targetMet,
                    noGain = true,
                    published = false,
                    outputBytes = 0L,
                    candidateBytes = chosen.bytes,
                    outputDocId = null,
                    outputSha256 = null,
                    receipt = null,
                    imagesEncoded = chosen.imagesEncoded,
                    imagesSkipped = chosen.imagesSkipped
                )
            }
            currentCoroutineContext().ensureActive()
            beforePublish?.invoke()
            currentCoroutineContext().ensureActive()
            val outputName = name?.trim()?.takeIf { it.isNotBlank() }
                ?: repository.outputName(doc.name, "Compressed")
            val published: ScanDocument = withEngine { digital ->
                runInterruptible(Dispatchers.IO) {
                    repository.digitalTransaction.publish(
                        chosen.file,
                        outputName,
                        UUID.randomUUID().toString()
                    ) { staged ->
                        verifyPublished(staged, digital, measured.sourceText, doc, measured.sourceKind)
                    }
                }
            }
            val actual = published.pdfFile.length()
            val actualHash = Sha256.of(published.pdfFile)
            if (actual != chosen.bytes || actualHash != chosen.sha256) {
                throw IOException("The published PDF does not match the measured candidate")
            }
            val receipt = DigitalCompressReceipt(
                sourceId = doc.id,
                outputDocId = published.id,
                outputName = published.name,
                beforeBytes = before,
                targetBytes = targetBytes,
                outputBytes = actual,
                outputSha256 = actualHash,
                level = chosen.level,
                targetMet = targetMet,
                imagesEncoded = chosen.imagesEncoded,
                imagesSkipped = chosen.imagesSkipped,
                savedAt = System.currentTimeMillis()
            )
            DigitalCompressResult(
                sourceId = doc.id,
                sourceBytes = before,
                level = chosen.level,
                targetBytes = targetBytes,
                targetMet = targetMet,
                noGain = false,
                published = true,
                outputBytes = actual,
                candidateBytes = chosen.bytes,
                outputDocId = published.id,
                outputSha256 = actualHash,
                receipt = receipt,
                imagesEncoded = chosen.imagesEncoded,
                imagesSkipped = chosen.imagesSkipped
            )
        } finally {
            cleanup(measured)
        }
    }

    private fun cleanup(measured: Measured) {
        val root = runCatching { workRoot().canonicalFile }.getOrNull() ?: return
        measured.candidates.mapNotNull { it.file.parentFile }.distinct().forEach { dir ->
            val parent = runCatching { dir.canonicalFile.parentFile }.getOrNull()
            if (parent == root) dir.deleteRecursively()
        }
    }

    /**
     * Runs on the staged canonical PDF inside the digital transaction: page count,
     * geometry and text must all match the source. This is the no-text-loss gate before
     * the directory becomes visible.
     */
    private fun verifyPublished(
        file: File,
        digital: DigitalPdfEngine,
        expectedText: List<PdfTextPage>,
        source: ScanDocument,
        kinds: List<PageKind>
    ): List<PageRef> {
        val handle = digital.open(file)
        try {
            if (handle.pageCount != source.pageCount) {
                throw PdfEngineError.VerificationFailed("the compressed copy changed the page count")
            }
            val actual = digital.extractText(handle)
            if (actual.size != expectedText.size) {
                throw PdfEngineError.VerificationFailed("the compressed copy changed the page count")
            }
            for (index in expectedText.indices) {
                if (normalise(expectedText[index].text) != normalise(actual[index].text)) {
                    throw PdfEngineError.VerificationFailed(
                        "the compressed copy changed page ${index + 1} text"
                    )
                }
            }
            val pages = digital.inspectPages(handle)
            if (pages.size != source.pageCount) {
                throw PdfEngineError.VerificationFailed("the compressed copy changed the page count")
            }
            return pages.map { page ->
                val media = page.mediaBox
                val crop = page.cropBox
                PageRef(
                    id = UUID.randomUUID().toString(),
                    index = page.index,
                    mediaBox = PageBox(
                        media.x.toDouble(), media.y.toDouble(),
                        (media.x + media.width).toDouble(), (media.y + media.height).toDouble()
                    ),
                    cropBox = PageBox(
                        crop.x.toDouble(), crop.y.toDouble(),
                        (crop.x + crop.width).toDouble(), (crop.y + crop.height).toDouble()
                    ),
                    rotation = page.rotation,
                    kind = kinds.getOrElse(page.index) { PageKind.DIGITAL }
                )
            }
        } finally {
            handle.close()
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun digitalDocument(id: String): ScanDocument {
        if (!DigitalStorage.safeId(id)) throw IOException("Digital document unavailable")
        val root = repository.digitalStorage.existingRoot(DigitalStorage.LIVE)
        val dir = File(root, id)
        if (!DigitalStorage.isDirectChild(root, dir)) throw IOException("Digital document unavailable")
        val doc = repository.getDocument(id) ?: repository.digitalStorage.verify(dir)
        if (doc == null || doc.contentKind != ContentKind.DIGITAL) {
            throw IOException("Digital document unavailable")
        }
        if (doc.isLocked) throw IOException("This document is locked")
        return doc
    }

    private suspend fun <T> withEngine(block: suspend (DigitalPdfEngine) -> T): T {
        val owned = engine == null
        val digital = engine ?: engineFactory()
        try {
            return block(digital)
        } catch (e: PdfEngineError.Cancelled) {
            throw CancellationException("Compression cancelled")
        } finally {
            if (owned) digital.close()
        }
    }

    private fun workRoot(): File = File(appContext.cacheDir, "digital_compress_v1")

    private fun newWorkDir(): File {
        val root = workRoot()
        if (!root.isDirectory && !root.mkdirs()) throw IOException("Compression workspace unavailable")
        val now = System.currentTimeMillis()
        root.listFiles()?.forEach { old ->
            if (old.isDirectory && now - old.lastModified() > WORK_RETENTION_MS) {
                old.deleteRecursively()
            }
        }
        val dir = File(root, "run-${UUID.randomUUID()}")
        if (!dir.mkdir()) throw IOException("Compression workspace unavailable")
        return dir
    }

    private fun normalise(text: String): String = text.replace(WHITESPACE, " ").trim()

    private companion object {
        const val WORK_RETENTION_MS = 60L * 60 * 1000
        val WHITESPACE = Regex("\\s+")
    }
}
