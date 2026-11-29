package com.scanwhirl.app.store

import android.content.Context
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.PageBox
import com.scanwhirl.app.model.PageKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.util.PdfImport
import com.scanwhirl.app.util.pdfengine.DigitalPdfEngine
import com.scanwhirl.app.util.pdfengine.DigitalPdfHandle
import com.scanwhirl.app.util.pdfengine.PdfInspection
import com.scanwhirl.app.util.pdfengine.PdfPageInfo
import com.scanwhirl.app.util.pdfengine.RemoteDigitalPdfEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * W7b-3: the one production entry to the contained PDF engine.
 *
 * Release code uses [RemoteDigitalPdfEngine] (all parsing/rendering in the private
 * `:pdfengine` process). Tests substitute the real in-process engine through [factory]
 * so the store/UI behaviour can be proven in Robolectric; no production caller ever
 * sets it.
 */
object DigitalEngineProvider {
    @Volatile
    internal var factory: ((Context) -> DigitalPdfEngine)? = null

    fun create(context: Context): DigitalPdfEngine =
        factory?.invoke(context.applicationContext) ?: RemoteDigitalPdfEngine.create(context)

    internal fun resetForTests() {
        factory = null
    }
}

/**
 * W7b-3 import classification and publication.
 *
 * Eligible = a plain PDF small enough for the digital budget whose interactive
 * features (XFA, AcroForm, JavaScript, attachments) would make an editable digital
 * copy unsafe. A signed/certified PDF stays view-and-share only (lead decision, section 7):
 * it is imported byte-exact and every edit tool refuses it.
 *
 * Anything refused keeps the D1 raster path, with the user's explicit consent. A
 * refusal never falls back by itself, and no source URI is ever used after staging.
 */
internal class DigitalImport(private val repo: ScanRepository) {

    /** A staged private copy of the picked PDF plus the verified facts the UI needs. */
    class Prepared(
        val file: File,
        val bytes: Long,
        val hash: String,
        val inspection: PdfInspection
    )

    sealed interface Probe {
        data class Ready(val prepared: Prepared, val offer: DigitalOffer.KeepText) : Probe
        data class Refused(val refusal: DigitalRefusal, val pageCount: Int = 0) : Probe
        data object Unavailable : Probe
    }

    companion object {
        /** Test seam: runs immediately before the irreversible digital publish. */
        @Volatile
        internal var beforePublish: (suspend () -> Unit)? = null

        private const val MAX_DIGITAL_PAGES = 500
    }

    /** Copies the source once and establishes whether it is eligible. Always deletes a refusal copy. */
    suspend fun probe(context: Context, uri: android.net.Uri): Probe {
        if (!DigitalCapabilities.writesEnabled(context)) return Probe.Unavailable
        val copy = File(copyDir(context), "probe-${UUID.randomUUID()}.pdf")
        var keep = false
        return try {
            val bytes = copyBounded(context, uri, copy)
            val engine = DigitalEngineProvider.create(context)
            try {
                val inspection = engine.inspect(copy)
                val refusal = classify(inspection)
                if (refusal != null) Probe.Refused(refusal, inspection.pageCount)
                else {
                    val offer = DigitalOffer.KeepText(bytes, inspection.pageCount, inspection.hasText)
                    val prepared = Prepared(copy, bytes, DigitalStorage.boundedHash(copy), inspection)
                    keep = true
                    Probe.Ready(prepared, offer)
                }
            } finally {
                engine.close()
            }
        } catch (e: PdfImport.ImportException) {
            when (e.reason) {
                PdfImport.Reason.TOO_LARGE, PdfImport.Reason.LOW_MEMORY ->
                    Probe.Refused(DigitalRefusal.BUDGET)
                else -> throw e
            }
        } catch (e: PdfEngineError.InvalidPassword) {
            Probe.Refused(DigitalRefusal.ENCRYPTED)
        } catch (e: PdfEngineError.MalformedDocument) {
            Probe.Refused(DigitalRefusal.MALFORMED)
        } catch (e: PdfEngineError.UnsupportedFeature) {
            Probe.Refused(DigitalRefusal.UNSUPPORTED)
        } catch (e: PdfEngineError.LimitExceeded) {
            Probe.Refused(DigitalRefusal.BUDGET)
        } catch (e: PdfEngineError.VerificationFailed) {
            Probe.Refused(DigitalRefusal.MALFORMED)
        } catch (e: PdfEngineError.Cancelled) {
            throw CancellationException("Digital import cancelled")
        } catch (e: PdfEngineError.Crashed) {
            Probe.Refused(DigitalRefusal.UNAVAILABLE)
        } catch (e: PdfEngineError.Io) {
            throw PdfImport.classifyWrite(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Probe.Refused(DigitalRefusal.UNAVAILABLE)
        } finally {
            if (!keep) copy.delete()
        }
    }

    private fun classify(inspection: PdfInspection): DigitalRefusal? = when {
        inspection.sourceWasEncrypted -> DigitalRefusal.ENCRYPTED
        inspection.hasXfa -> DigitalRefusal.XFA
        inspection.hasAcroForm -> DigitalRefusal.INTERACTIVE_FORM
        inspection.hasJavaScript -> DigitalRefusal.SCRIPT
        inspection.hasEmbeddedFiles -> DigitalRefusal.ATTACHMENTS
        inspection.pageCount !in 1..MAX_DIGITAL_PAGES -> DigitalRefusal.BUDGET
        else -> null
    }

    /**
     * Publishes the prepared source, full or as a fresh PDF of [indices].
     * Cancel before this call and nothing is visible. [prepared] is always deleted.
     */
    suspend fun publish(
        context: Context,
        prepared: Prepared,
        name: String,
        indices: List<Int>?
    ): ScanDocument {
        try {
            val token = UUID.randomUUID().toString()
            val sourceText = if (indices == null) null else sourceText(context, prepared, indices)
            val output = if (indices == null) {
                prepared.file
            } else {
                val out = File(copyDir(context), "range-${UUID.randomUUID()}.pdf")
                val engine = DigitalEngineProvider.create(context)
                try {
                    engine.open(prepared.file).use { handle ->
                        requireHandle(handle, prepared.hash)
                        engine.copyPages(handle, indices.toIntArray(), out).close()
                    }
                } finally {
                    engine.close()
                }
                out
            }
            try {
                // The probe copy is the source of truth; re-check its exact digest after
                // any suspension and before the transaction stages it.
                if (DigitalStorage.boundedHash(prepared.file) != prepared.hash) {
                    throw PdfEngineError.VerificationFailed("source changed before import")
                }
                beforePublish?.invoke()
                val coroutine = currentCoroutineContext()
                coroutine.ensureActive()
                // runInterruptible makes job.cancel() set the thread interrupt flag, which
                // the transaction observes at the copy, the seal and immediately before the
                // rename (not only here).
                return runInterruptible(Dispatchers.IO) {
                    repo.digitalTransaction.publish(
                        output, name, token,
                        cancelled = {
                            !coroutine.isActive || Thread.currentThread().isInterrupted
                        }
                    ) { staged ->
                        val engine = DigitalEngineProvider.create(context)
                        try {
                            engine.open(staged).use { handle ->
                                val pages = pageRefs(engine, handle, full = indices == null)
                                if (indices != null) verifyRangeText(engine, handle, sourceText.orEmpty(), indices)
                                pages
                            }
                        } finally {
                            engine.close()
                        }
                    }
                }
            } finally {
                if (indices != null) output.delete()
            }
        } finally {
            prepared.file.delete()
        }
    }

    /**
     * The canonical text of a digital document, with the same verification the import
     * used: the bytes on disk must still be the revision the document advertises.
     * Used by the text index and by an explicit re-read; never writes the PDF.
     */
    fun extractForIndex(doc: ScanDocument): List<OcrStore.Recognized> {
        val sha = doc.contentSha256 ?: throw IOException("Digital revision unavailable")
        val engine = DigitalEngineProvider.create(repo.appContext())
        try {
            engine.open(doc.authoritativePdf).use { handle ->
                if (handle.digest.isNotBlank() && handle.digest != sha) {
                    throw IOException("Digital revision changed")
                }
                if (DigitalStorage.boundedHash(doc.authoritativePdf) != sha) {
                    throw IOException("Digital revision changed")
                }
                val texts = engine.extractText(handle)
                if (texts.size != doc.pageRefs.size) throw IOException("Digital page count changed")
                return doc.pageRefs.mapIndexed { i, page ->
                    OcrStore.Recognized(page.id, sha, texts[i].text, null)
                }
            }
        } finally {
            engine.close()
        }
    }

    private fun requireHandle(handle: DigitalPdfHandle, expectedHash: String) {
        if (handle.digest.isNotBlank() && handle.digest != expectedHash) {
            throw PdfEngineError.VerificationFailed("source changed before import")
        }
    }

    private fun pageRefs(
        engine: DigitalPdfEngine,
        handle: DigitalPdfHandle,
        full: Boolean
    ): List<PageRef> {
        val infos: List<PdfPageInfo> = engine.inspectPages(handle)
        if (infos.isEmpty()) throw PdfEngineError.VerificationFailed("no pages")
        return infos.map { info ->
            PageRef(
                UUID.randomUUID().toString(),
                info.index,
                box(info.mediaBox),
                box(info.cropBox),
                info.rotation,
                PageKind.DIGITAL,
                // A selected-page copy has no stable source position in this slice; the
                // provenance label is deliberately not invented (DIGITAL_PDF_INTEGRATION section 1).
                originIndex = if (full) info.index else null
            )
        }
    }

    private fun box(rect: com.scanwhirl.app.pdf.engine.PdfRect): PageBox =
        PageBox(
            rect.x.toDouble(),
            rect.y.toDouble(),
            (rect.x + rect.width).toDouble(),
            (rect.y + rect.height).toDouble()
        )

    /** Actual glyph text of the chosen source pages, compared with the fresh copy. */
    private fun sourceText(context: Context, prepared: Prepared, indices: List<Int>): List<String> {
        val engine = DigitalEngineProvider.create(context)
        return try {
            engine.open(prepared.file).use { handle ->
                requireHandle(handle, prepared.hash)
                engine.extractText(handle, indices.toIntArray()).map { it.text }.also {
                    if (it.size != indices.size) throw PdfEngineError.VerificationFailed("source pages changed")
                }
            }
        } finally {
            engine.close()
        }
    }

    /**
     * The proof behind "text kept": the output's text equals the source's text for every
     * chosen page. Exact full import needs no second read: its bytes are the source's.
     */
    private fun verifyRangeText(
        engine: DigitalPdfEngine,
        handle: DigitalPdfHandle,
        expected: List<String>,
        indices: List<Int>
    ) {
        val actual = engine.extractText(handle).map { it.text }
        if (actual.size != indices.size || actual != expected) {
            throw PdfEngineError.VerificationFailed("selected page text changed")
        }
    }

    /** One bounded private copy; the hash is taken later from the copy, never the provider. */
    private fun copyBounded(context: Context, uri: android.net.Uri, out: File): Long {
        val input = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: SecurityException) {
            throw PdfImport.ImportException(PdfImport.Reason.NO_ACCESS, "No permission to read this file", e)
        } catch (e: java.io.FileNotFoundException) {
            throw PdfImport.ImportException(PdfImport.Reason.NO_ACCESS, "The file is no longer available", e)
        } ?: throw PdfImport.ImportException(PdfImport.Reason.NO_ACCESS, "The file is no longer available")
        val tmp = File(out.parentFile, out.name + ".tmp")
        try {
            val total = input.use { src ->
                tmp.outputStream().use { dst ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    while (true) {
                        val n = src.read(buffer)
                        if (n < 0) break
                        written += n
                        if (written > DigitalStorage.MAX_PDF_BYTES) {
                            throw PdfImport.ImportException(
                                PdfImport.Reason.TOO_LARGE,
                                "PDF is larger than ${com.scanwhirl.app.util.SizeUnits.format(DigitalStorage.MAX_PDF_BYTES)}"
                            )
                        }
                        dst.write(buffer, 0, n)
                    }
                    dst.flush()
                    dst.fd.sync()
                    written
                }
            }
            if (total == 0L) throw PdfImport.ImportException(PdfImport.Reason.EMPTY, "Empty PDF")
            if (!tmp.renameTo(out)) throw IOException("Could not stage the PDF")
            return total
        } catch (e: IOException) {
            tmp.delete()
            out.delete()
            if (e is PdfImport.ImportException) throw e
            val mapped = PdfImport.classifyWrite(e)
            // A provider read failure is not a save failure; only a disk-full write is.
            throw if (mapped.reason == PdfImport.Reason.SAVE_FAILED) {
                PdfImport.ImportException(PdfImport.Reason.READ_FAILED, "Could not read this PDF", e)
            } else {
                mapped
            }
        }
    }

    private fun copyDir(context: Context): File =
        File(context.cacheDir.canonicalFile, "digital_import").apply { mkdirs() }
}

/**
 * Preview cache: a derived, bounded view of the authoritative PDF.
 *
 * Nothing here is ever the source of an edit, share or page count. Losing the whole
 * cache changes no page and no stored text (the canonical PDF and the text index are
 * separate). A failed render is reported as unavailable, never substituted by an
 * image of another revision.
 */
object DigitalPreviews {
    const val MAX_BYTES = 32L * 1024 * 1024

    @Volatile
    internal var engineFactory: ((Context) -> DigitalPdfEngine)? = null

    fun cacheDir(context: Context, doc: ScanDocument): File {
        val generation = doc.contentGeneration ?: "unknown"
        return File(File(context.cacheDir.canonicalFile, "digital_previews"), "${doc.id}/$generation")
    }

    fun file(context: Context, doc: ScanDocument, index: Int): File? {
        val ref = doc.pageRefs.getOrNull(index) ?: return null
        return File(cacheDir(context, doc), "${ref.id}.png")
    }

    /**
     * A page preview through the adapter, or null when it cannot be rendered.
     * [engine] is reused by a viewer for its whole session; otherwise one is created
     * and closed here.
     */
    fun render(
        context: Context,
        doc: ScanDocument,
        index: Int,
        maxDim: Int = 1600,
        engine: DigitalPdfEngine? = null
    ): android.graphics.Bitmap? {
        if (doc.contentKind != ContentKind.DIGITAL || doc.pageRefs.isEmpty()) return null
        val target = file(context, doc, index) ?: return null
        decode(target)?.let { return it }
        val own = engine == null
        val use = engine ?: (engineFactory?.invoke(context) ?: DigitalEngineProvider.create(context))
        return try {
            use.open(doc.authoritativePdf).use { handle ->
                if (handle.digest.isNotBlank() && doc.contentSha256 != null &&
                    handle.digest != doc.contentSha256) return null
                val bmp = use.renderPage(handle, index, maxDim, maxDim) ?: return null
                store(target, bmp)
                prune(context)
                bmp
            }
        } catch (_: Exception) {
            null
        } finally {
            if (own) try { use.close() } catch (_: Exception) {}
        }
    }

    fun invalidate(context: Context, id: String) {
        val dir = File(File(context.cacheDir.canonicalFile, "digital_previews"), id)
        if (dir.exists()) DigitalStorage.deleteOwnedTree(dir)
    }

    private fun decode(file: File): android.graphics.Bitmap? = try {
        if (!file.isFile || file.length() !in 1..(16L * 1024 * 1024)) null
        else android.graphics.BitmapFactory.decodeFile(file.path)
    } catch (_: Exception) {
        null
    }

    private fun store(target: File, bitmap: android.graphics.Bitmap) {
        try {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, target.name + ".tmp")
            java.io.FileOutputStream(tmp).use { out ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) tmp.delete()
        } catch (_: Exception) {
            target.delete()
        }
    }

    /** Bounded LRU across the whole digital preview cache; a live document never owns it. */
    internal fun prune(context: Context, budget: Long = MAX_BYTES) {
        val root = File(context.cacheDir.canonicalFile, "digital_previews")
        if (!root.isDirectory) return
        val files = root.walkTopDown().filter { it.isFile && it.name.endsWith(".png") }
            .map { it to it.lastModified() }.sortedBy { it.second }.toList()
        var total = files.sumOf { it.first.length() }
        for ((file, _) in files) {
            if (total <= budget) break
            val size = file.length()
            if (file.delete()) total -= size
        }
    }
}
